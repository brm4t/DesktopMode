// SPDX-License-Identifier: MPL-2.0
package it.brm4t.desktopmode.weyou

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import androidx.compose.ui.graphics.asAndroidBitmap
import info.cemu.cemu.nativeinterface.NativeEmulation
import info.cemu.cemu.nativeinterface.NativeGameTitles
import info.cemu.cemu.nativeinterface.NativeInput
import info.cemu.cemu.nativeinterface.NativeSettings
import info.cemu.cemu.nativeinterface.NativeSwkbd
import it.brm4t.desktopmode.weyou.api.IWeYou
import it.brm4t.desktopmode.weyou.api.IWeYouCallback
import it.brm4t.desktopmode.weyou.api.WeYouApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.system.exitProcess

/**
 * Servizio a cui si collega il desktop (IWeYou). Cemu lavora con variabili globali e non sa
 * chiudere un gioco per aprirne un altro: una partita per processo, a fine partita il processo
 * termina e il desktop, alla prossima, si ricollega (Android lo riavvia).
 *
 * Le chiamate native che toccano lo stato dell'emulatore (avvio, Surface) passano tutte da un solo
 * thread ([worker]), nell'ordine del port (EmulationViewModel). I comandi (tasti, levette, tocchi)
 * arrivano dai thread del binder e vanno dritti a Cemu, come fa il port dal thread dell'interfaccia.
 */
class EmulatorService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "WeYou-emu") }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()

    private var callback: IWeYouCallback? = null
    private var state = WeYouApi.STATE_IDLE

    /** Partita avviata in questo processo (anche finita male): al prossimo gioco si riparte da zero. */
    private var launched = false
    private var rendererReady = false
    private var tvSet = false
    private var tvLost = false
    private var padSet = false

    /** Surface del GamePad arrivata prima del renderer (o con la TV nascosta): si applica dopo. */
    private var pendingPad: Triple<Surface, Int, Int>? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        NativeGameTitles.setGameTitleLoadedCallback { game ->
            synchronized(games) {
                if (games.none { it.titleId == game.titleId || it.path == game.path }) games.add(game)
                lastGameAt = SystemClock.uptimeMillis()
            }
        }
        reloadGames()
        NativeInput.setDeviceCallbacks(object : NativeInput.DeviceCallbacks {
            override fun vibrate(milliseconds: Long, amplitude: Int) = rumble[0].start(amplitude, milliseconds)
            override fun cancelVibration() = rumble[0].stop()
        })
        // Vibrazione dei Pro Controller (giocatori 2-4): arriva ai controller "fittizi" col nome
        // weyou-player-N agganciati in ensurePlayer, e da qui al desktop.
        NativeInput.setControllerCallbacks(object : NativeInput.ControllerCallbacks {
            override fun vibrateController(descriptor: String, milliseconds: Long, amplitude: Int) {
                val p = playerOfDescriptor(descriptor) ?: return
                rumble[p].start(amplitude, milliseconds)
            }

            override fun cancelControllerVibration(descriptor: String) {
                val p = playerOfDescriptor(descriptor) ?: return
                rumble[p].stop()
            }
        })
        // Tastiera della Wii U (nome del personaggio, ricerche): la scrive il desktop.
        scope.launch {
            NativeSwkbd.SwkbdState.data.collect { s ->
                if (s == null) send { it.onKeyboardClosed() } else send { it.onKeyboard(s.text, s.maxLength) }
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        NativeGameTitles.setGameTitleLoadedCallback(null)
        instance = null
        super.onDestroy()
    }

    // --- Elenco dei giochi

    private val games = ArrayList<NativeGameTitles.Game>()
    private var lastGameAt = 0L
    private var reloadAt = 0L

    private fun reloadGames() {
        synchronized(games) {
            games.clear()
            reloadAt = SystemClock.uptimeMillis()
            lastGameAt = reloadAt
        }
        NativeGameTitles.reloadGameTitles()
    }

    /** La ricerca è asincrona: si aspetta che smettano di arrivare giochi (o al massimo qualche secondo). */
    private fun awaitGames(): List<NativeGameTitles.Game> {
        val deadline = reloadAt + GAMES_MAX_WAIT_MS
        while (true) {
            val now = SystemClock.uptimeMillis()
            val quiet = synchronized(games) { now - lastGameAt >= GAMES_QUIET_MS }
            if (quiet || now >= deadline) break
            SystemClock.sleep(100)
        }
        return synchronized(games) { games.sortedBy { (it.name ?: "").lowercase() } }
    }

    // --- Interfaccia per il desktop

    private val binder = object : IWeYou.Stub() {
        override fun apiVersion() = WeYouApi.VERSION

        override fun setupProblem(): String? {
            val paths = runCatching { NativeSettings.getGamesPaths() }.getOrDefault(emptyArray())
            return if (paths.isEmpty()) "Nessuna cartella dei giochi: sceglila nelle impostazioni di WeYou (⚙)." else null
        }

        override fun games(): List<Bundle> = awaitGames().map { g ->
            Bundle().apply {
                putLong(WeYouApi.GAME_TITLE_ID, g.titleId)
                putString(WeYouApi.GAME_PATH, g.path)
                putString(WeYouApi.GAME_NAME, g.name ?: g.path.substringAfterLast('/'))
                putInt(WeYouApi.GAME_MINUTES, g.minutesPlayed)
            }
        }

        override fun icon(titleId: Long): ByteArray? {
            val g = synchronized(games) { games.firstOrNull { it.titleId == titleId } } ?: return null
            val bmp = runCatching { g.icon?.asAndroidBitmap() }.getOrNull() ?: return null
            return ByteArrayOutputStream().use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.toByteArray()
            }
        }

        override fun start(path: String, tv: Surface, width: Int, height: Int, cb: IWeYouCallback) {
            synchronized(lock) {
                callback = cb
                if (launched) {
                    // Cemu non riparte nello stesso processo: il desktop si ricollega dopo STATE_CLOSED.
                    setState(WeYouApi.STATE_CLOSED, "Riavvio dell'emulatore…")
                    quitProcessSoon()
                    return
                }
                launched = true
            }
            goForeground()
            worker.execute { launch(path, tv, width, height) }
        }

        override fun tvSurface(surface: Surface?, width: Int, height: Int) = onWorker { applyTv(surface, width, height) }

        override fun padSurface(surface: Surface?, width: Int, height: Int) = onWorker { applyPad(surface, width, height) }

        override fun stop() {
            setState(WeYouApi.STATE_CLOSED, null)
            quitProcessSoon()
        }

        override fun button(player: Int, button: Int, down: Boolean) {
            if (state != WeYouApi.STATE_RUNNING) return
            val id = if (player == 0) button else proButton(button) ?: return
            ensurePlayer(player)
            NativeInput.onOverlayButton(player, id, down)
        }

        override fun stick(player: Int, stick: Int, x: Float, y: Float) {
            if (state != WeYouApi.STATE_RUNNING) return
            ensurePlayer(player)
            // Cemu vuole le quattro direzioni separate, da 0 a 1 (come la levetta a schermo del port).
            val base = when {
                player == 0 && stick == WeYouApi.STICK_LEFT -> NativeInput.VPADButton.STICKL_UP
                player == 0 -> NativeInput.VPADButton.STICKR_UP
                stick == WeYouApi.STICK_LEFT -> NativeInput.ProButton.STICKL_UP
                else -> NativeInput.ProButton.STICKR_UP
            }
            NativeInput.onOverlayAxis(player, base, max(0f, -y))
            NativeInput.onOverlayAxis(player, base + 1, max(0f, y))
            NativeInput.onOverlayAxis(player, base + 2, max(0f, -x))
            NativeInput.onOverlayAxis(player, base + 3, max(0f, x))
        }

        override fun touch(down: Boolean, x: Int, y: Int) {
            if (state != WeYouApi.STATE_RUNNING) return
            if (down) NativeInput.onTouchMove(x, y, false) else NativeInput.onTouchUp(x, y, false)
        }

        override fun touchTv(down: Boolean, x: Int, y: Int) {
            if (state != WeYouApi.STATE_RUNNING) return
            if (down) NativeInput.onTouchMove(x, y, true) else NativeInput.onTouchUp(x, y, true)
        }

        override fun motion(t: Long, gx: Float, gy: Float, gz: Float, ax: Float, ay: Float, az: Float) {
            if (state != WeYouApi.STATE_RUNNING) return
            NativeInput.onDeviceMotion(t, gx, gy, gz, ax, ay, az)
        }

        override fun swapScreens(swapped: Boolean) {
            if (state == WeYouApi.STATE_RUNNING) NativeEmulation.setReplaceTVWithPadView(swapped)
        }

        override fun keyboardText(text: String?) = NativeSwkbd.SwkbdState.updateText(text ?: "")

        override fun keyboardDone() = NativeSwkbd.onFinishedInputEdit()

        override fun usage(): LongArray = longArrayOf(Process.myPid().toLong(), Process.getElapsedCpuTime())
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onUnbind(intent: Intent?): Boolean {
        // Il desktop se n'è andato (chiuso o morto) a partita avviata: si chiude tutto.
        if (launched) quitProcessSoon() else stopSelf()
        return false
    }

    // --- Avvio della partita (sul worker)

    private fun launch(path: String, tv: Surface, width: Int, height: Int) {
        setState(WeYouApi.STATE_LOADING, "Caricamento…")
        try {
            NativeEmulation.setSurfaceSize(width, height, true)
            NativeEmulation.setSurface(tv, true)
            tvSet = true
            when (NativeEmulation.prepareTitle(path)) {
                NativeEmulation.PrepareTitleResult.SUCCESSFUL -> Unit
                NativeEmulation.PrepareTitleResult.ERROR_GAME_BASE_FILES_NOT_FOUND ->
                    return fail("Mancano i file del gioco (base). Se è un aggiornamento o un DLC, serve anche il gioco.")
                NativeEmulation.PrepareTitleResult.ERROR_NO_DISC_KEY ->
                    return fail("Manca la chiave del disco: importa il tuo keys.txt nelle impostazioni di WeYou (⚙).")
                NativeEmulation.PrepareTitleResult.ERROR_NO_TITLE_TIK ->
                    return fail("Manca il file title.tik del gioco.")
                else -> return fail("Gioco non riconosciuto da Cemu.")
            }
            NativeEmulation.initializeSystems()
            setupControllers()
            NativeEmulation.initializeRenderer()
            NativeEmulation.initializeSurface(true)
            rendererReady = true
            pendingPad?.let { (s, w, h) ->
                pendingPad = null
                applyPad(s, w, h)
            }
            NativeEmulation.launchTitle()
            setState(WeYouApi.STATE_RUNNING, null)
        } catch (t: Throwable) {
            Log.e(TAG, "Avvio non riuscito", t)
            fail("Errore di Cemu: ${t.message ?: t.javaClass.simpleName}")
        }
    }

    /** Giocatore 1 = GamePad (controller 0 di Cemu), col giroscopio e la vibrazione del telefono. */
    private fun setupControllers() {
        if (NativeInput.isControllerDisabled(0) || NativeInput.getControllerType(0) != NativeInput.EmulatedControllerType.VPAD) {
            NativeInput.setControllerType(0, NativeInput.EmulatedControllerType.VPAD)
        }
        // Mette il "controller del dispositivo" sul GamePad: da lì passano giroscopio e vibrazione.
        NativeInput.setDeviceControllerIndex(0)
        NativeInput.setDeviceMotionEnabled(true)
        NativeInput.setDeviceRumble(1f)
    }

    private val playersReady = BooleanArray(WeYouApi.MAX_PLAYERS).also { it[0] = true }

    /** Giocatori 2-4: Pro Controller, creati al primo comando. */
    private fun ensurePlayer(player: Int) {
        if (player !in 1 until WeYouApi.MAX_PLAYERS || playersReady[player]) return
        playersReady[player] = true
        if (NativeInput.isControllerDisabled(player) || NativeInput.getControllerType(player) != NativeInput.EmulatedControllerType.PRO) {
            NativeInput.setControllerType(player, NativeInput.EmulatedControllerType.PRO)
        }
        // Un controller Android "fittizio" sul Pro Controller, senza tasti: serve solo a ricevere la
        // vibrazione (i comandi arrivano dall'overlay come per il GamePad).
        runCatching {
            NativeInput.setControllers(
                Array(WeYouApi.MAX_PLAYERS - 1) { i ->
                    NativeInput.ControllerInfo(RUMBLE_ID_BASE + i, rumbleDescriptor(i + 1), "WeYou ${i + 2}", hasRumble = true, hasMotion = false)
                },
            )
            NativeInput.setControllerSettings(
                player, rumbleDescriptor(player), "WeYou ${player + 1}",
                NativeInput.ControllerSettings(rumble = 1f),
            )
        }.onFailure { Log.w(TAG, "Vibrazione del giocatore ${player + 1} non disponibile", it) }
    }

    /**
     * Vibrazione di un giocatore verso il desktop. I giochi Wii U danno la forza con sequenze di acceso/
     * spento a ogni fotogramma (il motore del GamePad le "media"): Cemu le passa così, ~60 cambi al
     * secondo, e sul telefono o sul controller ogni spento cancellava la vibrazione, che non si sentiva
     * quasi (1/1/2027). Qui uno spento vale solo se dura [RUMBLE_OFF_MS]: le sequenze diventano una
     * vibrazione continua e al desktop arrivano due chiamate invece di decine al secondo.
     */
    private inner class Rumble(private val player: Int) {
        private var amplitude = 0
        private val off = Runnable {
            amplitude = 0
            send { it.onRumble(player, 0, 0) }
        }

        /**
         * Cemu chiede 5 s a ogni acceso, ma qui gli acceso uguali non si ripetono: durata 0 = finché non
         * arriva lo spento (se il plugin muore, il desktop ferma tutto chiudendo il gioco).
         */
        @Suppress("UNUSED_PARAMETER")
        fun start(amp: Int, ms: Long) {
            val a = amp.coerceIn(0, 255)
            main.post {
                main.removeCallbacks(off)
                if (a == amplitude) return@post
                amplitude = a
                send { it.onRumble(player, a, 0) }
            }
        }

        fun stop() {
            main.post {
                main.removeCallbacks(off)
                if (amplitude > 0) main.postDelayed(off, RUMBLE_OFF_MS)
            }
        }
    }

    private val rumble = Array(WeYouApi.MAX_PLAYERS) { Rumble(it) }

    private fun rumbleDescriptor(player: Int) = "weyou-player-${player + 1}"

    private fun playerOfDescriptor(d: String): Int? =
        d.removePrefix("weyou-player-").toIntOrNull()?.minus(1)?.takeIf { it in 1 until WeYouApi.MAX_PLAYERS }

    /** Tasto del GamePad → stesso tasto del Pro Controller (numeri diversi da HOME in poi). */
    private fun proButton(b: Int): Int? = when (b) {
        in WeYouApi.BTN_A..WeYouApi.BTN_MINUS -> b
        WeYouApi.BTN_HOME -> NativeInput.ProButton.HOME
        WeYouApi.BTN_UP -> NativeInput.ProButton.UP
        WeYouApi.BTN_DOWN -> NativeInput.ProButton.DOWN
        WeYouApi.BTN_LEFT -> NativeInput.ProButton.LEFT
        WeYouApi.BTN_RIGHT -> NativeInput.ProButton.RIGHT
        WeYouApi.BTN_STICK_L -> NativeInput.ProButton.STICKL
        WeYouApi.BTN_STICK_R -> NativeInput.ProButton.STICKR
        else -> null
    }

    // --- Surface (sul worker, come i callback delle SurfaceView del port)

    private fun applyTv(surface: Surface?, width: Int, height: Int) {
        if (!launched) return
        if (surface == null) {
            if (!tvSet) return
            // Prima il GamePad (il port fa così), poi la pausa: senza TV il gioco si ferma.
            clearPad(keepPending = true)
            if (rendererReady) NativeEmulation.pauseTitle()
            tvSet = false
            tvLost = true
            return
        }
        NativeEmulation.setSurfaceSize(width, height, true)
        if (tvSet && !tvLost) {
            // Stessa finestra, solo dimensioni nuove: una vista nuova arriva sempre dopo un null.
            // Non si ridà la Surface a Cemu: arrivando dal binder è un oggetto nuovo, Cemu la
            // prenderebbe per un'altra finestra e rifarebbe la superficie Vulkan per niente.
            return
        }
        NativeEmulation.setSurface(surface, true)
        tvSet = true
        if (tvLost && rendererReady) NativeEmulation.resumeTitle()
        tvLost = false
        pendingPad?.let { (s, w, h) ->
            pendingPad = null
            applyPad(s, w, h)
        }
    }

    private fun applyPad(surface: Surface?, width: Int, height: Int) {
        if (surface == null) {
            pendingPad = null
            lastPad = null
            clearPad(keepPending = false)
            return
        }
        if (!rendererReady || !tvSet) {
            pendingPad = Triple(surface, width, height)
            return
        }
        lastPad = Triple(surface, width, height)
        NativeEmulation.setSurfaceSize(width, height, false)
        if (padSet) {
            NativeEmulation.setSurface(surface, false)
            return
        }
        NativeEmulation.setSurface(surface, false)
        NativeEmulation.initializeSurface(false)
        padSet = true
    }

    private var lastPad: Triple<Surface, Int, Int>? = null

    private fun clearPad(keepPending: Boolean) {
        if (!padSet) return
        NativeEmulation.clearPadSurface()
        padSet = false
        if (keepPending) lastPad?.let { pendingPad = it }
    }

    /** Le Surface cambiano mentre la vista se ne va: il desktop aspetta che Cemu le abbia lasciate. */
    private fun onWorker(block: () -> Unit) {
        val f = worker.submit {
            runCatching(block).onFailure { Log.e(TAG, "Surface", it) }
        }
        runCatching { f.get(SURFACE_WAIT_S, TimeUnit.SECONDS) }
    }

    // --- Stato e chiusura

    private fun fail(message: String) = setState(WeYouApi.STATE_ERROR, message)

    private fun setState(s: Int, message: String?) {
        state = s
        send { it.onState(s, message) }
    }

    private fun send(block: (IWeYouCallback) -> Unit) {
        val cb = synchronized(lock) { callback } ?: return
        runCatching { block(cb) }
    }

    private var quitting = false

    /** Fine partita: il processo termina (Cemu non si rimette a zero), dopo aver salvato le impostazioni. */
    private fun quitProcessSoon() {
        if (quitting) return
        quitting = true
        runCatching { NativeInput.saveInputs() }
        runCatching { NativeSettings.saveSettings() }
        main.postDelayed({
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            exitProcess(0)
        }, QUIT_DELAY_MS)
    }

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        runCatching {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Partita in corso", NotificationManager.IMPORTANCE_LOW))
        }
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify_weyou)
            .setContentTitle("WeYou")
            .setContentText("Partita in corso sul desktop")
            .setOngoing(true)
            .build()
        // Rifiutato (avvio dallo sfondo)? Il collegamento col desktop tiene comunque vivo il processo.
        runCatching {
            startService(Intent(this, EmulatorService::class.java))
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        }.onFailure { Log.w(TAG, "Servizio in primo piano non concesso", it) }
    }

    companion object {
        private const val TAG = "WeYou"
        private const val CHANNEL = "partita"
        private const val NOTIFICATION_ID = 1
        private const val GAMES_QUIET_MS = 700L
        private const val GAMES_MAX_WAIT_MS = 8_000L
        private const val SURFACE_WAIT_S = 3L
        private const val QUIT_DELAY_MS = 400L
        /** Spento della vibrazione più breve di così = parte della sequenza, si continua a vibrare. */
        private const val RUMBLE_OFF_MS = 90L
        /** id dei controller "fittizi" per la vibrazione (fuori dagli id dei dispositivi veri). */
        private const val RUMBLE_ID_BASE = 100_000

        private var instance: EmulatorService? = null

        /** Cartelle cambiate nelle impostazioni: si rifà la ricerca dei giochi. */
        fun gamesChanged() {
            instance?.reloadGames()
        }
    }
}
