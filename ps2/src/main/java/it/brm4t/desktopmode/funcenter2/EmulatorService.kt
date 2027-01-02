// SPDX-License-Identifier: GPL-3.0-or-later
package it.brm4t.desktopmode.funcenter2

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import android.util.Log
import android.view.Surface
import it.brm4t.desktopmode.funcenter2.api.FunCenter2Api
import it.brm4t.desktopmode.funcenter2.api.IFunCenter2
import it.brm4t.desktopmode.funcenter2.api.IFunCenter2Callback
import kr.co.iefriends.pcsx2.NativeApp
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Servizio a cui si collega il desktop (IFunCenter2). Il nucleo di ARMSX2 gira in questo processo e
 * disegna nella Surface della finestra sul monitor.
 *
 * Thread, come l'app di ARMSX2 (MainActivityRuntime): [vm] è il thread della CPU emulata, occupato da
 * NativeApp.runVMThread per tutta la partita; [control] fa in fila tutto il resto che tocca lo stato
 * (Surface, pausa, chiusura), così gli ordini non si scavalcano. Tasti e levette arrivano dai thread
 * del binder e vanno dritti al nucleo (applyPadButton è fatto per questo).
 *
 * A differenza di Cemu, ARMSX2 sa chiudere un gioco e avviarne un altro nello stesso processo: il
 * processo resta vivo fra una partita e l'altra.
 */
class EmulatorService : Service() {
    private val vm = Executors.newSingleThreadExecutor { Thread(it, "FunCenter2-vm") }
    private val control = Executors.newSingleThreadExecutor { Thread(it, "FunCenter2-ctl") }
    private val lock = Any()

    private var callback: IFunCenter2Callback? = null

    @Volatile
    private var state = FunCenter2Api.STATE_IDLE

    /** runVMThread in corso (dall'avvio finché non ritorna). */
    @Volatile
    private var vmBusy = false

    /** La Surface della TV c'è (altrimenti il gioco è fermo). */
    private var tvSet = false

    /** Gioco della partita in corso (chiave della scelta 16:9). */
    @Volatile
    private var currentPath: String? = null

    /** Chiusura chiesta dal desktop: quando runVMThread ritorna è una fine normale, non un errore. */
    @Volatile
    private var stopRequested = false

    private val listener = object : NativeApp.Listener {
        override fun onPaused(paused: Boolean) {
            if (paused) return
            // Chiuso mentre caricava: shutdown() prima che la macchina ci fosse non aveva effetto.
            if (stopRequested) {
                control.execute { if (NativeApp.hasActiveVM()) NativeApp.shutdown() }
                return
            }
            // La macchina nasce in pausa e parte subito: il primo "non in pausa" è il gioco avviato.
            if (state == FunCenter2Api.STATE_LOADING) {
                setState(FunCenter2Api.STATE_RUNNING, null)
                // L'avviso "software libero" è comparso con questo gioco: dal prossimo non più.
                Core.prefs(this@EmulatorService).edit().putBoolean(NOTICE_SHOWN, true).apply()
            }
        }

        override fun onRumble(pad: Int, large: Int, small: Int) {
            send { it.onRumble(pad, large.coerceIn(0, 255), small.coerceIn(0, 255)) }
        }
    }

    // --- Interfaccia per il desktop

    private val binder = object : IFunCenter2.Stub() {
        override fun apiVersion() = FunCenter2Api.VERSION

        override fun setupProblem(): String? = when {
            Core.biosFile(this@EmulatorService) == null ->
                "Manca il BIOS della PS2: importa quello della tua console nelle impostazioni di FunCenter2 (⚙)."
            Games.folders(this@EmulatorService).isEmpty() ->
                "Nessuna cartella dei giochi: sceglila nelle impostazioni di FunCenter2 (⚙)."
            else -> null
        }

        override fun games(): List<Bundle> = Games.scan(this@EmulatorService).map { g ->
            Bundle().apply {
                putLong(FunCenter2Api.GAME_ID, g.id)
                putString(FunCenter2Api.GAME_PATH, g.path)
                putString(FunCenter2Api.GAME_NAME, g.name)
                putString(FunCenter2Api.GAME_SERIAL, g.serial)
            }
        }

        // Copertine: non ancora (il segnaposto lo mette il desktop).
        override fun icon(id: Long): ByteArray? = null

        override fun start(path: String, tv: Surface, width: Int, height: Int, cb: IFunCenter2Callback) {
            synchronized(lock) { callback = cb }
            goForeground()
            control.execute { launch(path, tv, width, height) }
        }

        override fun tvSurface(surface: Surface?, width: Int, height: Int) = onControl { applyTv(surface, width, height) }

        override fun stop() {
            stopRequested = true
            control.execute {
                if (vmBusy && NativeApp.hasActiveVM()) NativeApp.shutdown()
                // Chiuso durante il caricamento (nessuna macchina ancora): si avvisa subito.
                if (!vmBusy) setState(FunCenter2Api.STATE_CLOSED, null)
            }
        }

        override fun button(player: Int, button: Int, down: Boolean, pressure: Float) {
            if (state != FunCenter2Api.STATE_RUNNING || player !in 0 until FunCenter2Api.MAX_PLAYERS) return
            // range 0 = premuto a fondo; altrimenti la pressione da 1 a 32767.
            val range = if (!down || pressure >= 1f) 0 else (pressure * AXIS_MAX).toInt().coerceIn(1, AXIS_MAX)
            NativeApp.setPadButtonForPort(player, button, range, down)
        }

        override fun stick(player: Int, stick: Int, x: Float, y: Float) {
            if (state != FunCenter2Api.STATE_RUNNING || player !in 0 until FunCenter2Api.MAX_PLAYERS) return
            // Il nucleo vuole le quattro mezze levette separate (110-113 sinistra, 120-123 destra:
            // su, destra, giù, sinistra), ciascuna premuta con la sua inclinazione.
            val base = if (stick == FunCenter2Api.STICK_LEFT) 110 else 120
            halfAxes(player, base + 1, base + 3, x)
            halfAxes(player, base + 2, base, y)
        }

        override fun saveState(slot: Int): Boolean =
            state == FunCenter2Api.STATE_RUNNING && runCatching { NativeApp.saveStateToSlot(slot) }.getOrDefault(false)

        override fun loadState(slot: Int): Boolean =
            state == FunCenter2Api.STATE_RUNNING && runCatching { NativeApp.loadStateFromSlot(slot) }.getOrDefault(false)

        override fun widescreen(): Boolean = currentPath?.let { isWide(it) } ?: false

        override fun setWidescreen(on: Boolean) {
            val path = currentPath ?: return
            Core.prefs(this@EmulatorService).edit().putBoolean(WIDE_PREFIX + path, on).apply()
            control.execute { if (vmBusy) applyWide(on, live = true) }
        }

        override fun resolution(): Int = currentPath?.let { scaleOf(it) } ?: 1

        override fun setResolution(scale: Int) {
            val path = currentPath ?: return
            val s = scale.coerceIn(1, FunCenter2Api.RESOLUTION_MAX)
            Core.prefs(this@EmulatorService).edit().putInt(SCALE_PREFIX + path, s).apply()
            control.execute { if (vmBusy) applyScale(s, live = true) }
        }

        override fun usage(): LongArray = longArrayOf(Process.myPid().toLong(), Process.getElapsedCpuTime())
    }

    private fun isWide(path: String) = Core.prefs(this).getBoolean(WIDE_PREFIX + path, false)

    private fun scaleOf(path: String) = Core.prefs(this).getInt(SCALE_PREFIX + path, 1).coerceIn(1, FunCenter2Api.RESOLUTION_MAX)

    /**
     * Risoluzione interna: moltiplicatore di quella della PS2. renderUpscalemultiplier la mette nel livello
     * base delle impostazioni (quello che legge l'avvio) e, a partita avviata, la passa subito al GS.
     */
    private fun applyScale(scale: Int, live: Boolean) {
        if (live) NativeApp.renderUpscalemultiplier(scale.toFloat())
        else NativeApp.setSetting("EmuCore/GS", "upscale_multiplier", "float", scale.toFloat().toString())
    }

    /**
     * 16:9 sì/no: patch widescreen (il gioco disegna davvero più largo, dove c'è la patch) e proporzioni
     * dell'immagine; i filmati restano nelle loro proporzioni (4:3). Prima della partita bastano le
     * impostazioni (le legge l'avvio); a partita avviata si applicano subito.
     */
    private fun applyWide(on: Boolean, live: Boolean) {
        NativeApp.setSetting("EmuCore", "EnableWideScreenPatches", "bool", on.toString())
        NativeApp.setSetting("EmuCore/GS", "AspectRatio", "string", if (on) "16:9" else "Auto 4:3/3:2")
        NativeApp.setSetting("EmuCore/GS", "FMVAspectRatioSwitch", "string", if (on) "Auto 4:3/3:2" else "Off")
        if (live) {
            NativeApp.commitSettings()
            NativeApp.setAspectRatio(if (on) ASPECT_16_9 else ASPECT_AUTO)
            NativeApp.setFmvAspectRatio(if (on) FMV_AUTO else FMV_OFF)
        }
    }

    /** Un asse della levetta come due mezze levette: premuta quella dalla parte giusta, rilasciata l'altra. */
    private fun halfAxes(player: Int, positive: Int, negative: Int, v: Float) {
        val mag = (abs(v).coerceAtMost(1f) * AXIS_MAX).toInt()
        // Un'inclinazione minima va mandata come rilascio, non come "range 0" (= premuto a fondo).
        val on = mag >= 1
        NativeApp.setPadButtonForPort(player, positive, if (on && v > 0) mag else 0, on && v > 0)
        NativeApp.setPadButtonForPort(player, negative, if (on && v < 0) mag else 0, on && v < 0)
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onUnbind(intent: Intent?): Boolean {
        // Il desktop se n'è andato (chiuso o morto): si chiude la partita e il servizio.
        stopRequested = true
        control.execute {
            if (vmBusy && NativeApp.hasActiveVM()) NativeApp.shutdown()
        }
        stopSelf()
        return false
    }

    override fun onDestroy() {
        NativeApp.setListener(null)
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        // Il processo resta vivo fra un collegamento e l'altro e ogni collegamento crea un servizio nuovo:
        // senza chiuderli, i due thread di ogni servizio restavano lì fermi (2/1/2027: 7 "FunCenter2-ctl"
        // dopo qualche partita). Quello che è già in fila (la chiusura della partita) finisce comunque.
        control.shutdown()
        vm.shutdown()
        super.onDestroy()
    }

    // --- Partita (su control, poi su vm)

    private fun launch(path: String, tv: Surface, width: Int, height: Int) {
        if (vmBusy) {
            // Partita precedente ancora aperta (non dovrebbe succedere): la si chiude prima.
            if (NativeApp.hasActiveVM()) NativeApp.shutdown()
            var waited = 0
            while (vmBusy && waited < VM_EXIT_WAIT_MS) {
                Thread.sleep(50)
                waited += 50
            }
        }
        stopRequested = false
        setState(FunCenter2Api.STATE_LOADING, "Caricamento…")
        try {
            Core.ensure(this)
            NativeApp.setListener(listener)
            if (Core.biosFile(this) == null) return fail("Manca il BIOS della PS2: importalo nelle impostazioni di FunCenter2 (⚙).")
            // Prima la finestra: runVMThread la aspetta senza limite (e shutdown non lo sblocca).
            NativeApp.onNativeSurfaceChanged(tv, width, height)
            tvSet = true
            NativeApp.setAppBackgrounded(false)
            NativeApp.renderVulkan()
            // Giocatore 2 sempre collegato dall'avvio: collegarlo a gioco avviato ferma la macchina (e in
            // passato la faceva cadere, dicono i commenti di ARMSX2).
            NativeApp.setSetting("Pad2", "Type", "string", "DualShock2")
            NativeApp.setSetting("Pad1", "Deadzone", "float", "0")
            NativeApp.setSetting("Pad2", "Deadzone", "float", "0")
            // Avviso di ARMSX2 "software libero, non va venduto né messo dentro altre app" (10 s): solo alla
            // prima partita, scelta dell'utente (1/1/2027). La licenza resta scritta nelle impostazioni.
            NativeApp.setFreeSoftwareNotice(!Core.prefs(this).getBoolean(NOTICE_SHOWN, false))
            currentPath = path
            applyWide(isWide(path), live = false)
            applyScale(scaleOf(path), live = false)
            // Driver GPU scelto nelle impostazioni (Turnip) o quello di sistema: prima che il nucleo apra Vulkan.
            Drivers.apply(this)
        } catch (t: Throwable) {
            Log.e(TAG, "Preparazione non riuscita", t)
            return fail("Errore del nucleo: ${t.message ?: t.javaClass.simpleName}")
        }
        vmBusy = true
        vm.execute {
            val ok = runCatching { NativeApp.runVMThread(path) }.getOrDefault(false)
            val error = runCatching { NativeApp.getLastBootError() }.getOrNull().orEmpty()
            vmBusy = false
            // Servizio già distrutto (desktop scollegato): [control] è chiuso e non c'è più nessuno da avvisare.
            if (control.isShutdown) return@execute
            control.execute {
                when {
                    state == FunCenter2Api.STATE_LOADING && !stopRequested ->
                        fail(error.ifEmpty { if (ok) "Il gioco non è partito." else "Il nucleo non si è avviato." })
                    else -> setState(FunCenter2Api.STATE_CLOSED, null)
                }
                stopForegroundSoon()
            }
        }
    }

    private fun applyTv(surface: Surface?, width: Int, height: Int) {
        if (surface == null) {
            if (!tvSet) return
            // Senza TV il nucleo continuerebbe a girare disegnando nel vuoto: si ferma gioco e audio.
            NativeApp.onNativeSurfaceDestroyed()
            if (vmBusy) NativeApp.setAppBackgrounded(true)
            tvSet = false
            return
        }
        NativeApp.onNativeSurfaceChanged(surface, width, height)
        if (!tvSet && vmBusy) NativeApp.setAppBackgrounded(false)
        tvSet = true
    }

    /** Le Surface cambiano mentre la vista se ne va: il desktop aspetta che il nucleo le abbia lasciate. */
    private fun onControl(block: () -> Unit) {
        val f = control.submit { runCatching(block).onFailure { Log.e(TAG, "Surface", it) } }
        runCatching { f.get(SURFACE_WAIT_S, TimeUnit.SECONDS) }
    }

    // --- Stato

    private fun fail(message: String) = setState(FunCenter2Api.STATE_ERROR, message)

    private fun setState(s: Int, message: String?) {
        state = s
        send { it.onState(s, message) }
    }

    private fun send(block: (IFunCenter2Callback) -> Unit) {
        val cb = synchronized(lock) { callback } ?: return
        runCatching { block(cb) }
    }

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        runCatching {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Partita in corso", NotificationManager.IMPORTANCE_LOW))
        }
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify_funcenter2)
            .setContentTitle("FunCenter2")
            .setContentText("Partita in corso sul desktop")
            .setOngoing(true)
            .build()
        // Rifiutato (avvio dallo sfondo)? Il collegamento col desktop tiene comunque vivo il processo.
        runCatching {
            startService(Intent(this, EmulatorService::class.java))
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        }.onFailure { Log.w(TAG, "Servizio in primo piano non concesso", it) }
    }

    /** Partita finita: niente più servizio in primo piano (il processo resta per la prossima, finché il desktop è collegato). */
    private fun stopForegroundSoon() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
    }

    companion object {
        private const val TAG = "FunCenter2"
        private const val CHANNEL = "partita"
        private const val NOTIFICATION_ID = 1
        private const val SURFACE_WAIT_S = 3L
        private const val VM_EXIT_WAIT_MS = 8_000
        private const val AXIS_MAX = 32767
        private const val WIDE_PREFIX = "wide:"
        private const val SCALE_PREFIX = "scale:"
        private const val NOTICE_SHOWN = "free_notice_shown"
        // Indici di AspectRatioNames e FMVAspectRatioSwitchNames del nucleo (Pcsx2Config.cpp).
        private const val ASPECT_AUTO = 1
        private const val ASPECT_16_9 = 3
        private const val FMV_OFF = 0
        private const val FMV_AUTO = 1
    }
}
