package it.brm4t.desktopmode.presentation

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.input.InputManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import it.brm4t.desktopmode.desktop.PadDevices
import it.brm4t.desktopmode.presentation.emu.EmuGuestConsole
import it.brm4t.desktopmode.presentation.emu.EmuGuests
import it.brm4t.desktopmode.presentation.emu.EmuGuestsIcon
import it.brm4t.desktopmode.presentation.emu.EmuGuestsPanel
import it.brm4t.desktopmode.presentation.emu.EmuGuestsPhoneOverlay
import it.brm4t.desktopmode.presentation.emu.chipLabel
import it.brm4t.desktopmode.remote.api.RemoteStreamApi
import it.brm4t.desktopmode.weyou.api.IWeYou
import it.brm4t.desktopmode.weyou.api.IWeYouCallback
import it.brm4t.desktopmode.weyou.api.WeYouApi
import kotlinx.coroutines.delay
import java.util.concurrent.Executors

/**
 * WeYou: emulatore Wii U (Cemu) nel plugin omonimo, APK separato (vedi :wiiu e :weyou-api).
 * L'emulatore gira nel processo del plugin e disegna nelle nostre Surface: la TV nella finestra
 * sul monitor, il GamePad sullo schermo del telefono (comandi del gioco di TrackpadScreen).
 */
object WeYou {
    private fun bindIntent() = Intent(WeYouApi.ACTION_BIND).setPackage(WeYouApi.PLUGIN_PACKAGE)

    fun isInstalled(ctx: Context): Boolean =
        runCatching { ctx.packageManager.queryIntentServices(bindIntent(), 0).isNotEmpty() }.getOrDefault(false)

    internal fun bind(ctx: Context, conn: ServiceConnection): Boolean = runCatching {
        ctx.bindService(bindIntent(), conn, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT or Context.BIND_INCLUDE_CAPABILITIES)
    }.getOrDefault(false)

    /**
     * Plugin collegato adesso (l'ultima finestra che l'ha agganciato). Lo legge [usage] dal thread dei
     * Consumi, per questo è volatile.
     */
    @Volatile
    private var live: IWeYou? = null

    internal fun attached(s: IWeYou) { live = s }

    internal fun detached(s: IWeYou?) { if (s != null && live === s) live = null }

    /**
     * [pid, ms di CPU] del processo del plugin per Attività → Consumi: Cemu gira sul suo uid, che noi
     * non possiamo leggere, e prima i minuti di gioco (~2 A, 31/12/2026) risultavano quasi senza CPU e
     * il consumo finiva sul lucchetto del telefono. null = plugin non collegato (o non risponde).
     * Chiamata sincrona al suo processo: non dal thread principale.
     */
    fun usage(): LongArray? = live?.let { s -> runCatching { s.usage() }.getOrNull()?.takeIf { it.size >= 2 } }

    /** Impostazioni del plugin (cartelle dei giochi, keys.txt): si aprono sul telefono. */
    fun openSettings(ctx: Context) {
        runCatching {
            ctx.startActivity(
                Intent(WeYouApi.ACTION_SETTINGS).setPackage(WeYouApi.PLUGIN_PACKAGE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}

/**
 * Notifica "partita in pausa" quando la TV non si vede più (hub staccato, finestra ridotta a icona):
 * Cemu resta fermo in memoria (~1,5 GB) finché il monitor non torna, e da qui lo si chiude senza
 * ricollegare niente. La mostra l'app e non il plugin, che il permesso delle notifiche non ce l'ha.
 */
internal object WeYouPauseNotice {
    private const val CHANNEL = "weyou_pause"
    private const val ID = 9300
    internal const val ACTION_CLOSE = "it.brm4t.desktopmode.WEYOU_CLOSE"

    /** Partita a cui si riferisce la notifica (il tasto "Chiudi gioco" chiude questa). */
    @Volatile
    internal var state: WeYouState? = null

    fun show(context: Context, s: WeYouState, game: String?) {
        val app = context.applicationContext
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return
        val nm = app.getSystemService(android.app.NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            android.app.NotificationChannel(CHANNEL, "WeYou in pausa", android.app.NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Gioco fermo perché il monitor si è scollegato: tasto per chiuderlo"
                setSound(null, null)
            },
        )
        state = s
        val close = android.app.PendingIntent.getBroadcast(
            app, 0, Intent(app, WeYouNotificationReceiver::class.java).setAction(ACTION_CLOSE),
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val open = app.packageManager.getLaunchIntentForPackage(app.packageName)?.let {
            android.app.PendingIntent.getActivity(app, 0, it, android.app.PendingIntent.FLAG_IMMUTABLE)
        }
        val text = "Ricollega il monitor (o apri il desktop sul telefono) per continuare da dove eri. " +
            "Chiudendo, i progressi non salvati nel gioco si perdono."
        val n = android.app.Notification.Builder(app, CHANNEL)
            .setSmallIcon(it.brm4t.desktopmode.R.drawable.ic_app_weyou)
            .setContentTitle(game?.let { "$it in pausa" } ?: "WeYou in pausa")
            .setContentText(text)
            .setStyle(android.app.Notification.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .apply { open?.let { setContentIntent(it) } }
            .addAction(android.app.Notification.Action.Builder(null, "Chiudi gioco", close).build())
            .build()
        runCatching { nm.notify(ID, n) }
    }

    fun hide(context: Context, s: WeYouState) {
        if (state !== s) return
        state = null
        runCatching { context.getSystemService(android.app.NotificationManager::class.java)?.cancel(ID) }
    }

    internal fun onClose(context: Context) {
        val s = state
        state = null
        runCatching { context.getSystemService(android.app.NotificationManager::class.java)?.cancel(ID) }
        s?.closeGame()
    }
}

/** Tasto "Chiudi gioco" della notifica di WeYou in pausa. */
class WeYouNotificationReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == WeYouPauseNotice.ACTION_CLOSE) WeYouPauseNotice.onClose(context)
    }
}

class WeYouGame(val titleId: Long, val path: String, val name: String, val minutes: Int) {
    var icon by mutableStateOf<ImageBitmap?>(null)
}

/**
 * Stato della finestra WeYou: elenco dei giochi, partita in corso, Surface di TV e GamePad.
 * È anche un "gioco interno" (InternalGame) solo per avere i comandi sul telefono al posto del
 * touchpad: i comandi veri (controller, tastiera) arrivano da GamepadInput e keyboardKey.
 */
class WeYouState(context: Context) : InternalGame, EmuGuestConsole {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { Thread(it, "WeYou-binder") }

    enum class Phase { LIBRARY, LOADING, RUNNING, ERROR }

    var phase by mutableStateOf(Phase.LIBRARY)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var games by mutableStateOf<List<WeYouGame>>(emptyList())
        private set
    var loadingGames by mutableStateOf(true)
        private set
    var problem by mutableStateOf<String?>(null)
        private set
    var current by mutableStateOf<WeYouGame?>(null)
        private set

    /** A schermo intero (come Sunflower): niente barra del titolo, SurfaceView. F11 entra/esce. */
    var fullscreen by mutableStateOf(true)

    /** Immagini scambiate: GamePad sulla TV e TV sul telefono. */
    var swapped by mutableStateOf(false)
        private set

    /** Il gioco chiede un testo (tastiera della Wii U): testo scritto finora; null = nessuna richiesta. */
    var keyboardText by mutableStateOf<String?>(null)
        private set
    private var keyboardMax = 0

    /** Avviso breve in sovrimpressione (null = nessuno). */
    var hint by mutableStateOf<String?>(null)

    /** Pannello 🎮 Comandi aperto. */
    var controlsOpen by mutableStateOf(false)
        private set

    /** Riassegnazione in corso nel pannello: il prossimo comando va a quel tasto. */
    var capture by mutableStateOf<WeYouCapture?>(null)

    /** Sale quando cambiano i controller collegati o i giocatori (il pannello rifà l'elenco). */
    var devicesTick by mutableStateOf(0)
        private set

    fun openControls() {
        devicesTick++
        controlsOpen = true
        // Anche per ritrovare un controller collegato dopo l'avvio.
        gyroChanged()
    }

    fun closeControls() {
        controlsOpen = false
        capture = null
    }

    /** Giocatori cambiati nel pannello: si rilascia tutto e i controller ripartono col posto nuovo. */
    fun playersChanged() {
        pads.allGone()
        devicesTick++
        gyroChanged()
        // Un controller messo sul giocatore di un amico vince: l'amico passa a un altro giocatore.
        guests.refresh()
    }

    // --- 👥 Amici: Pro Controller dal browser del telefono degli amici (EmuGuests, come gli emulatori
    // su EmuState: quando WeYou ci passa, questa parte sparisce)

    val guests by lazy { EmuGuests(appContext, this) }

    override val guestTitle: String get() = "WeYou"
    override val guestPad: String get() = "wiiu"
    override val guestMaxPlayers: Int get() = WeYouApi.MAX_PLAYERS
    override fun guestControllers(): Map<Int, String> = WeYouControls.controllersByPlayer()

    /** Tasti premuti da ogni amico (giocatore → bit dei tasti del GamePad), per rilasciarli quando esce. */
    private val guestHeld = HashMap<Int, Int>()

    override fun guestInput(player: Int, pressed: Set<PadControl>, lx: Float, ly: Float, rx: Float, ry: Float) {
        if (!running || service == null) return
        // Stessa traduzione dei controller fisici (disposizione per posizione, riassegnazioni del pannello).
        var now = 0
        for (c in pressed) {
            val btn = WeYouControls.buttonFor(c)
            if (btn > 0) now = now or (1 shl btn)
        }
        val changed = now xor (guestHeld[player] ?: 0)
        guestHeld[player] = now
        call { s ->
            for (b in 1..WeYouApi.BTN_HOME) if (changed and (1 shl b) != 0) s.button(player, b, now and (1 shl b) != 0)
            s.stick(player, WeYouApi.STICK_LEFT, lx, ly)
            s.stick(player, WeYouApi.STICK_RIGHT, rx, ry)
        }
    }

    override fun guestRelease(player: Int) {
        val held = guestHeld.remove(player) ?: return
        call { s ->
            for (b in 1..WeYouApi.BTN_HOME) if (held and (1 shl b) != 0) s.button(player, b, false)
            s.stick(player, WeYouApi.STICK_LEFT, 0f, 0f)
            s.stick(player, WeYouApi.STICK_RIGHT, 0f, 0f)
        }
    }

    val running get() = phase == Phase.RUNNING
    val immersive get() = running && fullscreen

    /**
     * SurfaceView (schermo intero) o TextureView (finestra) per la TV. Decisa già dal caricamento:
     * cambiare vista mentre Cemu prepara il disegno lo fa chiudere.
     */
    val tvOnSurfaceView get() = fullscreen && phase != Phase.LIBRARY && phase != Phase.ERROR

    private var service: IWeYou? = null

    /** start() già chiamato nel processo del plugin collegato (Cemu: una partita per processo). */
    private var started = false
    private var pending: WeYouGame? = null
    private var closed = false

    private var surface: Surface? = null
    private var surfaceOwner: Any? = null
    private var surfaceW = 0
    private var surfaceH = 0

    private var padSurface: Surface? = null
    private var padW = 0
    private var padH = 0

    // --- Collegamento col plugin

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val s = IWeYou.Stub.asInterface(binder)
            if (io.isShutdown) return
            io.execute {
                val version = runCatching { s.apiVersion() }.getOrDefault(-1)
                main.post {
                    if (closed) return@post
                    if (version != WeYouApi.VERSION) {
                        loadingGames = false
                        problem = "Versione del plugin WeYou diversa da quella dell'app: aggiorna entrambi."
                        return@post
                    }
                    service = s
                    WeYou.attached(s)
                    started = false
                    refreshGames()
                    startIfReady()
                }
            }
        }

        // Fine partita: il processo del plugin termina apposta e Android lo ricollega da solo.
        override fun onServiceDisconnected(name: ComponentName?) {
            WeYou.detached(service)
            service = null
            started = false
            // Il plugin manda le vibrazioni senza durata (finché non arriva lo spento): se muore, si ferma qui.
            for (p in 0 until WeYouApi.MAX_PLAYERS) main.removeCallbacks(stopRumble[p])
            pads.allGone()
            // Plugin chiuso: niente da rilasciare di là, gli amici ripartono da zero.
            guestHeld.clear()
            if (phase == Phase.RUNNING || (phase == Phase.LOADING && pending == null)) {
                phase = Phase.ERROR
                message = "L'emulatore si è chiuso."
            }
        }

        override fun onBindingDied(name: ComponentName?) {
            runCatching { appContext.unbindService(this) }
            if (!closed) WeYou.bind(appContext, this)
        }
    }

    private val callback = object : IWeYouCallback.Stub() {
        override fun onState(state: Int, msg: String?) {
            main.post {
                if (closed) return@post
                when (state) {
                    WeYouApi.STATE_LOADING -> if (phase == Phase.LOADING) message = msg
                    WeYouApi.STATE_RUNNING -> {
                        pending = null
                        phase = Phase.RUNNING
                        gyroChanged()
                        message = null
                        swapped = false
                        showHint("F11 schermo intero · Tab scambia TV e GamePad")
                    }
                    WeYouApi.STATE_ERROR -> {
                        pending = null
                        phase = Phase.ERROR
                        message = msg ?: "Errore dell'emulatore."
                    }
                    WeYouApi.STATE_CLOSED -> if (pending == null) {
                        // Partita finita dal gioco stesso: finisce anche la festa degli amici.
                        guests.stop()
                        phase = Phase.LIBRARY
                        current = null
                    } else {
                        // Il plugin si riavvia per la nuova partita: si riparte al ricollegamento.
                        message = msg ?: "Riavvio dell'emulatore…"
                    }
                }
            }
        }

        override fun onRumble(player: Int, amplitude: Int, durationMs: Long) {
            main.post {
                if (player !in 0 until WeYouApi.MAX_PLAYERS) return@post
                val v = amplitude.coerceIn(0, 255) * 257
                pads.rumble(player, v, v, phone = WeYouControls.phoneRumble, devices = WeYouControls.padRumble)
                guests.rumble(player, v, v, durationMs)
                main.removeCallbacks(stopRumble[player])
                if (v > 0 && durationMs > 0) main.postDelayed(stopRumble[player], durationMs)
            }
        }

        // Arriva anche a ogni testo aggiornato (il plugin rimanda quello che gli scriviamo): la tastiera
        // del telefono si chiede solo all'apertura della richiesta.
        override fun onKeyboard(text: String?, maxLength: Int) {
            main.post {
                val opening = keyboardText == null
                keyboardText = text ?: ""
                keyboardMax = maxLength
                if (opening) requestTextInput()
            }
        }

        override fun onKeyboardClosed() {
            main.post { keyboardText = null }
        }
    }

    private val stopRumble = Array(WeYouApi.MAX_PLAYERS) { p ->
        Runnable {
            pads.rumble(p, 0, 0)
            guests.rumble(p, 0, 0, 0)
        }
    }

    // Dopo connection e callback (servono già qui). Ci si collega subito: serve l'elenco dei giochi.
    init {
        WeYouControls.load(appContext)
        if (!WeYou.bind(appContext, connection)) {
            loadingGames = false
            problem = "Il plugin WeYou non risponde: è installato?"
        }
    }

    private fun call(block: (IWeYou) -> Unit) {
        val s = service ?: return
        if (io.isShutdown) return
        io.execute { runCatching { block(s) }.onFailure { Log.w(TAG, "Chiamata al plugin non riuscita", it) } }
    }

    fun refreshGames() {
        val s = service ?: return
        if (io.isShutdown) return
        loadingGames = true
        io.execute {
            val p = runCatching { s.setupProblem() }.getOrNull()
            val list = runCatching {
                s.games().map {
                    WeYouGame(
                        titleId = it.getLong(WeYouApi.GAME_TITLE_ID),
                        path = it.getString(WeYouApi.GAME_PATH).orEmpty(),
                        name = it.getString(WeYouApi.GAME_NAME).orEmpty(),
                        minutes = it.getInt(WeYouApi.GAME_MINUTES),
                    )
                }
            }.getOrDefault(emptyList())
            main.post {
                problem = p
                games = list
                loadingGames = false
            }
            for (g in list) {
                val png = runCatching { s.icon(g.titleId) }.getOrNull() ?: continue
                val bmp = runCatching { BitmapFactory.decodeByteArray(png, 0, png.size)?.asImageBitmap() }.getOrNull() ?: continue
                main.post { g.icon = bmp }
            }
        }
    }

    // --- Partita

    fun play(game: WeYouGame) {
        if (phase == Phase.LOADING || phase == Phase.RUNNING) return
        current = game
        pending = game
        phase = Phase.LOADING
        message = "Avvio di ${game.name}…"
        fullscreen = true
        startIfReady()
    }

    /** Serve tutto: plugin collegato, gioco scelto e Surface della TV (arriva quando la finestra mostra la TV). */
    private fun startIfReady() {
        val s = service ?: return
        val g = pending ?: return
        val surf = surface ?: return
        if (started) {
            // Processo già usato da una partita: il plugin si chiude e si ricollega pulito.
            call { it.stop() }
            return
        }
        started = true
        val w = surfaceW
        val h = surfaceH
        io.execute {
            runCatching { s.start(g.path, surf, w, h, callback) }.onFailure {
                main.post {
                    pending = null
                    phase = Phase.ERROR
                    message = "Il plugin non risponde."
                }
            }
        }
    }

    /** Chiude il gioco e torna all'elenco (il processo del plugin si riavvia per la prossima partita). */
    fun closeGame() {
        main.removeCallbacks(pauseNotice)
        WeYouPauseNotice.hide(appContext, this)
        // Prima del plugin: i tasti degli amici si rilasciano finché il gioco c'è ancora.
        guests.stop()
        pending = null
        stopControllerGyro()
        if (started) call { it.stop() }
        pads.allGone()
        releaseKeys()
        keyboardText = null
        current = null
        phase = Phase.LIBRARY
    }

    fun toggleSwap() {
        if (!running) return
        swapped = !swapped
        val s = swapped
        call { it.swapScreens(s) }
    }

    override fun showHint(text: String) {
        hint = text
        main.removeCallbacks(clearHint)
        main.postDelayed(clearHint, HINT_MS)
    }

    private val clearHint = Runnable { hint = null }

    /** Finestra chiusa: niente più partita né collegamento. */
    fun close() {
        if (closed) return
        closeGame()
        closed = true
        WeYou.detached(service)
        pads.dispose()
        runCatching { appContext.unbindService(connection) }
        io.shutdown()
    }

    // --- Surface della TV (finestra sul monitor)

    fun surfaceReady(s: Surface, width: Int, height: Int, owner: Any) {
        // La vista nuova può arrivare prima che la vecchia se ne vada (schermo intero ↔ finestra):
        // Cemu deve lasciare la Surface vecchia PRIMA che la liberiamo, sennò Vulkan disegna su una
        // Surface morta e l'emulatore si chiude (successo al primo avvio, 31/12).
        if (surfaceOwner != null && surfaceOwner !== owner) {
            if (started) runCatching { service?.tvSurface(null, 0, 0) }
            releaseSurface()
        }
        surface = s
        surfaceOwner = owner
        surfaceW = width
        surfaceH = height
        // La TV si vede di nuovo (monitor ricollegato, finestra riaperta): niente più avviso di pausa.
        main.removeCallbacks(pauseNotice)
        WeYouPauseNotice.hide(appContext, this)
        if (started) call { it.tvSurface(s, width, height) } else startIfReady()
    }

    fun surfaceResized(width: Int, height: Int, owner: Any) {
        if (owner !== surfaceOwner) return
        surfaceW = width
        surfaceH = height
        val s = surface ?: return
        if (started) call { it.tvSurface(s, width, height) }
    }

    /** Sincrona: al ritorno Cemu non disegna più su questa Surface, che il sistema sta per distruggere. */
    fun surfaceGone(owner: Any) {
        if (owner !== surfaceOwner) return
        if (started) runCatching { service?.tvSurface(null, 0, 0) }
        padStateGone()
        releaseSurface()
        // Il gioco è in pausa senza TV. Avviso solo se resta così: passando da schermo intero a finestra
        // la vista vecchia se ne va e quella nuova arriva subito dopo.
        main.removeCallbacks(pauseNotice)
        if (running) main.postDelayed(pauseNotice, PAUSE_NOTICE_MS)
    }

    private val pauseNotice = Runnable {
        if (running && surface == null && !closed) WeYouPauseNotice.show(appContext, this, current?.name)
    }

    private fun releaseSurface() {
        if (surfaceOwner is SurfaceTexture) surface?.release()
        surface = null
        surfaceOwner = null
    }

    // --- Surface del GamePad (telefono)

    fun padReady(s: Surface, width: Int, height: Int) {
        padSurface = s
        padW = width
        padH = height
        if (started) call { it.padSurface(s, width, height) }
    }

    fun padGone() {
        if (padSurface == null) return
        padSurface = null
        if (started) runCatching { service?.padSurface(null, 0, 0) }
    }

    /** Tocco sullo schermo del GamePad (pixel della sua Surface). */
    fun padTouch(down: Boolean, x: Float, y: Float) {
        if (!running) return
        val px = x.toInt().coerceIn(0, maxOf(0, padW - 1))
        val py = y.toInt().coerceIn(0, maxOf(0, padH - 1))
        padHold.touch(down, px, py)
    }

    /**
     * Tocco tenuto almeno [MIN_TOUCH_MS]. Il clic del cursore arriva come premuto e rilasciato nello
     * stesso istante: Cemu legge il tocco a ogni fotogramma e spesso non lo vedeva proprio (clic col
     * mouse che andavano a caso, 1/1/2027), col dito invece la pressione dura sempre un po'.
     */
    private inner class TouchHold(private val send: (IWeYou, Boolean, Int, Int) -> Unit) {
        private var downAt = 0L
        private var pendingUp: Runnable? = null

        fun touch(down: Boolean, x: Int, y: Int) {
            pendingUp?.let { main.removeCallbacks(it) }
            pendingUp = null
            val now = android.os.SystemClock.uptimeMillis()
            if (down) {
                if (downAt == 0L) downAt = now
                call { send(it, true, x, y) }
                return
            }
            val left = MIN_TOUCH_MS - (now - downAt)
            downAt = 0L
            if (left <= 0) {
                call { send(it, false, x, y) }
                return
            }
            val r = Runnable {
                pendingUp = null
                call { send(it, false, x, y) }
            }
            pendingUp = r
            main.postDelayed(r, left)
        }
    }

    private val padHold = TouchHold { s, d, x, y -> s.touch(d, x, y) }
    private val tvHold = TouchHold { s, d, x, y -> s.touchTv(d, x, y) }

    // --- Giroscopio del controller del giocatore 1 (Pro Controller, DualSense…)

    /** Nome del controller da cui arrivano i sensori (null = nessuno), per il pannello. */
    var gyroControllerName by mutableStateOf<String?>(null)
        private set

    private var padSensors: Pair<android.hardware.SensorManager, android.hardware.SensorEventListener>? = null

    /** Fonte del giroscopio, giocatori o controller cambiati: si riaggancia ai sensori giusti. */
    fun gyroChanged() {
        stopControllerGyro()
        if (!running || WeYouControls.gyroSource != WeYouControls.GYRO_CONTROLLER) {
            gyroControllerName = controllerWithGyro()?.name
            return
        }
        startControllerGyro()
    }

    /** Primo controller del giocatore 1 che ha giroscopio e accelerometro (i sensori dei controller: Android 12). */
    private fun controllerWithGyro(): android.view.InputDevice? {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) return null
        return PadDevices.connected().mapNotNull { android.view.InputDevice.getDevice(it.id) }.firstOrNull { d ->
            WeYouControls.playerOf(d) == 0 &&
                d.sensorManager.getDefaultSensor(android.hardware.Sensor.TYPE_GYROSCOPE) != null &&
                d.sensorManager.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER) != null
        }
    }

    private fun startControllerGyro() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) return
        val d = controllerWithGyro()
        gyroControllerName = d?.name
        if (d == null) return
        val sm = d.sensorManager
        val gyro = sm.getDefaultSensor(android.hardware.Sensor.TYPE_GYROSCOPE) ?: return
        val accel = sm.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER) ?: return
        val g = FloatArray(3)
        val a = FloatArray(3)
        var haveG = false
        var haveA = false
        val listener = object : android.hardware.SensorEventListener {
            override fun onSensorChanged(e: android.hardware.SensorEvent) {
                if (e.sensor.type == android.hardware.Sensor.TYPE_GYROSCOPE) {
                    e.values.copyInto(g, 0, 0, 3)
                    haveG = true
                } else {
                    e.values.copyInto(a, 0, 0, 3)
                    haveA = true
                }
                if (haveG && haveA) {
                    haveG = false
                    haveA = false
                    // Android dà gli assi del controller come un telefono in orizzontale appoggiato: X verso i
                    // grilletti, Y a sinistra, Z in su (piatto = gravità su Z). Il GamePad per Cemu (come il
                    // telefono in orizzontale in mano) ha X a destra, Y in su, Z verso chi gioca ed è "dritto"
                    // tenuto in piedi. Quindi pad(x, y, z) = controller(−y, z, −x): piatto = GamePad dritto,
                    // inclinarlo a destra/sinistra sterza (come il Pro Controller su Switch). Rotazione vera
                    // (determinante +1): giroscopio e accelerometro restano d'accordo.
                    val k = android.hardware.SensorManager.GRAVITY_EARTH
                    sendMotion(e.timestamp, -g[1], g[2], -g[0], -a[1] / k, a[2] / k, -a[0] / k)
                }
            }

            override fun onAccuracyChanged(sensor: android.hardware.Sensor?, accuracy: Int) = Unit
        }
        sm.registerListener(listener, gyro, android.hardware.SensorManager.SENSOR_DELAY_GAME)
        sm.registerListener(listener, accel, android.hardware.SensorManager.SENSOR_DELAY_GAME)
        padSensors = sm to listener
    }

    private fun stopControllerGyro() {
        padSensors?.let { (sm, l) -> runCatching { sm.unregisterListener(l) } }
        padSensors = null
    }

    /** Clic/tocco sull'immagine della TV, in pixel della sua Surface. */
    fun tvTouch(down: Boolean, x: Float, y: Float) {
        if (!running) return
        val px = x.toInt().coerceIn(0, maxOf(0, surfaceW - 1))
        val py = y.toInt().coerceIn(0, maxOf(0, surfaceH - 1))
        tvHold.touch(down, px, py)
    }

    /** Giroscopio del telefono (schermo del GamePad aperto): solo se è la fonte scelta. */
    fun motion(t: Long, gx: Float, gy: Float, gz: Float, ax: Float, ay: Float, az: Float) {
        if (WeYouControls.gyroSource != WeYouControls.GYRO_PHONE) return
        sendMotion(t, gx, gy, gz, ax, ay, az)
    }

    private fun sendMotion(t: Long, gx: Float, gy: Float, gz: Float, ax: Float, ay: Float, az: Float) {
        if (!running) return
        val s = service ?: return
        // oneway: non blocca, niente coda sull'executor (arrivano ~100 volte al secondo).
        runCatching { s.motion(t, gx, gy, gz, ax, ay, az) }
    }

    // --- Controller (GamepadInput) → GamePad / Pro Controller

    private val lastButtons = IntArray(WeYouApi.MAX_PLAYERS)
    private val lastControls = arrayOfNulls<Set<PadControl>>(WeYouApi.MAX_PLAYERS)

    /** Comandi del pad Xbox premuti in [s] (grilletti oltre metà corsa = premuti). */
    private fun pressed(s: PadState): Set<PadControl> = PadControl.entries.filterTo(HashSet()) {
        when (it) {
            PadControl.LT -> s.lt > TRIGGER_ON
            PadControl.RT -> s.rt > TRIGGER_ON
            else -> s.buttons and it.flag != 0
        }
    }

    internal val pads = RemotePads(appContext, object : PadSink {
        override fun sendPad(controller: Int, activeMask: Int, s: PadState) {
            val controls = pressed(s)
            val before = lastControls[controller].orEmpty()
            lastControls[controller] = controls
            // Riassegnazione dal pannello: il primo comando premuto va al tasto scelto (e non al gioco).
            capture?.takeIf { !it.keyboard }?.let { cap ->
                val fresh = (controls - before).firstOrNull()
                if (fresh != null) {
                    main.post {
                        WeYouControls.assignPad(fresh, cap.button)
                        capture = null
                    }
                }
                return
            }
            val s0 = service ?: return
            if (!running) return
            var now = 0
            for (c in controls) {
                val btn = WeYouControls.buttonFor(c)
                if (btn > 0) now = now or (1 shl btn)
            }
            val changed = now xor lastButtons[controller]
            lastButtons[controller] = now
            val lx = s.lsx / 32767f
            val ly = -s.lsy / 32767f * (if (WeYouControls.invertLeftY) -1f else 1f)
            val rx = s.rsx / 32767f
            val ry = -s.rsy / 32767f * (if (WeYouControls.invertRightY) -1f else 1f)
            runCatching {
                for (b in 1..WeYouApi.BTN_HOME) if (changed and (1 shl b) != 0) s0.button(controller, b, now and (1 shl b) != 0)
                s0.stick(controller, WeYouApi.STICK_LEFT, lx, ly)
                s0.stick(controller, WeYouApi.STICK_RIGHT, rx, ry)
            }
        }

        override fun removePad(controller: Int, activeMask: Int) {
            val s0 = service ?: return
            val held = lastButtons[controller]
            lastButtons[controller] = 0
            runCatching {
                for (b in 1..WeYouApi.BTN_HOME) if (held and (1 shl b) != 0) s0.button(controller, b, false)
                s0.stick(controller, WeYouApi.STICK_LEFT, 0f, 0f)
                s0.stick(controller, WeYouApi.STICK_RIGHT, 0f, 0f)
            }
        }

        // Modo Mouse (Start tenuto 1 s, come Sunflower): il controller muove il NOSTRO cursore, per
        // uscire dallo schermo intero, usare la barra in alto o le altre finestre senza mouse.
        override fun mouseButton(button: Int, down: Boolean) {
            when (button) {
                RemoteStreamApi.BUTTON_LEFT -> if (down) cursor.beginDrag() else cursor.endDrag()
                RemoteStreamApi.BUTTON_RIGHT -> if (!down) cursor.secondaryClick()
            }
        }
        override fun mouseScroll(dx: Float, dy: Float) {
            cursor.beginScroll()
            cursor.scrollBy(Offset(-dx * SCROLL_PX, dy * SCROLL_PX))
            cursor.endScroll()
        }
        override fun mouseMove(d: Offset) = cursor.moveBy(d)
        // LB in modo Mouse: la barra in alto (qui non ci sono monitor del PC da cambiare).
        override fun nextPcMonitor() = showTopBar()
        override fun toggleFullscreen() {
            fullscreen = !fullscreen
        }
        override fun pcKey(code: Int, down: Boolean) = Unit
        override fun hint(text: String) = showHint(
            when {
                text.startsWith("Controller in modo Mouse") ->
                    "Modo Mouse: levetta dx = cursore, A clic, B clic destro, LB barra · Start tenuto = gioco"
                text.startsWith("Controller in modo Gioco") -> "Controller al gioco · Start tenuto = mouse"
                else -> text
            },
        )
        override fun startMenu() = openStartMenu()
    }, slotFor = { WeYouControls.playerOf(it) }, deadzone = { WeYouControls.deadzone }, deviceFlat = false,
        keyMap = WeYouControls::faceKey)

    /** Cursore della plancia che mostra la finestra (sul telefono non è quello dei monitor). Lo mette la finestra. */
    var cursor: it.brm4t.desktopmode.desktop.CursorController = it.brm4t.desktopmode.desktop.DesktopSession.cursor

    /** Apre/chiude il menu Start della plancia della finestra (View tenuto in modo Mouse). Lo mette la finestra. */
    var openStartMenu: () -> Unit = {}

    /** Barra in alto a schermo intero (cursore sul bordo, LB in modo Mouse, tre dita ↑ sul telefono). */
    var topBar by mutableStateOf(false)
        private set

    fun showTopBar(ms: Long = TOP_BAR_MS) {
        topBar = true
        main.removeCallbacks(hideTopBar)
        main.postDelayed(hideTopBar, ms)
    }

    /** Il cursore è sulla barra: resta finché non se ne va. */
    fun holdTopBar(on: Boolean) {
        main.removeCallbacks(hideTopBar)
        if (on) topBar = true else main.postDelayed(hideTopBar, TOP_BAR_LEAVE_MS)
    }

    private val hideTopBar = Runnable { topBar = false }

    /** Tocco o clic fuori dalla barra: se ne va subito. */
    fun hideTopBarNow() {
        main.removeCallbacks(hideTopBar)
        topBar = false
    }

    fun padKey(e: KeyEvent): Boolean = pads.key(e)

    fun padMotion(e: MotionEvent) = pads.motion(e)

    /** La finestra non riceve più i controller (in secondo piano, Start aperto): si rilascia tutto. */
    fun padStateGone() = pads.allGone()

    // --- Tastiera fisica → GamePad (giocatore 1)

    /** Tasti premuti → tasto del GamePad che hanno premuto. */
    private val heldKeys = HashMap<Int, Int>()
    private val stickKeys = HashSet<Int>()

    /** Tasto della tastiera con la finestra in primo piano. true = usato. */
    fun key(e: KeyEvent): Boolean {
        val code = e.keyCode
        val down = e.action == KeyEvent.ACTION_DOWN
        val up = e.action == KeyEvent.ACTION_UP
        // Riassegnazione dal pannello (anche dall'elenco dei giochi): il tasto premuto va al tasto scelto.
        capture?.takeIf { it.keyboard }?.let { cap ->
            if (code == KeyEvent.KEYCODE_ESCAPE) {
                if (down) capture = null
                return true
            }
            if (down && e.repeatCount == 0 && code !in WeYouControls.STICK_KEYS && !KeyEvent.isModifierKey(code)) {
                WeYouControls.assignKey(code, cap.button)
                capture = null
            }
            return true
        }
        if (!running) return false
        // Tastiera della Wii U aperta: si scrive il testo (Invio conferma).
        keyboardText?.let { t -> return keyboardKey(e, t) }
        // Combinazioni e Esc restano al desktop (Ctrl+Esc, Alt+Tab…).
        if (e.isCtrlPressed || e.isAltPressed || e.isMetaPressed || code == KeyEvent.KEYCODE_ESCAPE) return false
        if (code == KeyEvent.KEYCODE_TAB) {
            if (down && e.repeatCount == 0) toggleSwap()
            return true
        }
        if (code in WeYouControls.STICK_KEYS) {
            if (down) stickKeys.add(code) else if (up) stickKeys.remove(code)
            applyStickKeys()
            return true
        }
        if (down && e.repeatCount == 0) {
            val btn = WeYouControls.buttonForKey(code) ?: return false
            heldKeys[code] = btn
            call { it.button(0, btn, true) }
        } else if (up) {
            // Il tasto rilasciato è quello premuto allora, anche se nel frattempo è stato riassegnato.
            val btn = heldKeys.remove(code) ?: return WeYouControls.buttonForKey(code) != null
            call { it.button(0, btn, false) }
        }
        return true
    }

    private fun applyStickKeys() {
        fun axis(neg: Int, pos: Int) = (if (pos in stickKeys) 1f else 0f) - (if (neg in stickKeys) 1f else 0f)
        val lx = axis(KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_D)
        val ly = axis(KeyEvent.KEYCODE_W, KeyEvent.KEYCODE_S)
        val rx = axis(KeyEvent.KEYCODE_J, KeyEvent.KEYCODE_L)
        val ry = axis(KeyEvent.KEYCODE_I, KeyEvent.KEYCODE_K)
        call {
            it.stick(0, WeYouApi.STICK_LEFT, lx, ly)
            it.stick(0, WeYouApi.STICK_RIGHT, rx, ry)
        }
    }

    private fun releaseKeys() {
        val held = heldKeys.values.toList()
        heldKeys.clear()
        val sticks = stickKeys.isNotEmpty()
        stickKeys.clear()
        if (held.isEmpty() && !sticks) return
        call { s ->
            held.forEach { s.button(0, it, false) }
            s.stick(0, WeYouApi.STICK_LEFT, 0f, 0f)
            s.stick(0, WeYouApi.STICK_RIGHT, 0f, 0f)
        }
    }

    private fun keyboardKey(e: KeyEvent, text: String): Boolean {
        if (e.action != KeyEvent.ACTION_DOWN) return true
        when (e.keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> call { it.keyboardDone() }
            KeyEvent.KEYCODE_DEL -> if (text.isNotEmpty()) updateKeyboardText(text.substring(0, text.offsetByCodePoints(text.length, -1)))
            KeyEvent.KEYCODE_ESCAPE -> return false
            else -> {
                val c = e.unicodeChar
                if (c == 0 || e.isCtrlPressed || e.isAltPressed) return false
                val next = text + String(Character.toChars(c))
                if (keyboardMax <= 0 || next.length <= keyboardMax) updateKeyboardText(next)
            }
        }
        return true
    }

    private fun updateKeyboardText(t: String) {
        keyboardText = t
        call { it.keyboardText(t) }
    }

    /** Testo tagliato alla lunghezza massima chiesta dal gioco (0 = nessun limite). */
    private fun clipKeyboard(t: String): String =
        if (keyboardMax > 0 && t.codePointCount(0, t.length) > keyboardMax) t.substring(0, t.offsetByCodePoints(0, keyboardMax)) else t

    /** Testo scritto dalla riga sullo schermo del GamePad (tastiera del telefono). */
    fun typeKeyboard(t: String) {
        if (keyboardText == null) return
        updateKeyboardText(clipKeyboard(t))
    }

    /** Invio: il gioco riceve il testo e chiude la sua tastiera. */
    fun submitKeyboard() {
        if (keyboardText != null) call { it.keyboardDone() }
    }

    /**
     * Il riquadro della tastiera della Wii U come campo di testo: ci scrivono il tasto ⌨ del touchpad,
     * la tastiera PC integrata e la tastiera del desktop sul telefono, come nei campi delle altre app.
     */
    val textTarget: it.brm4t.desktopmode.desktop.TextTarget = object : it.brm4t.desktopmode.desktop.TextTarget {
        override val text: String get() = keyboardText.orEmpty()

        override fun setText(text: String): Boolean {
            if (keyboardText == null) return false
            updateKeyboardText(clipKeyboard(text))
            return true
        }

        override fun submit(): Boolean {
            if (keyboardText == null) return false
            submitKeyboard()
            return true
        }

        override val closeOnSubmit: Boolean get() = true
    }

    /** Il gioco ha aperto la sua tastiera: apre quella del telefono dove serve. La mette la finestra. */
    var requestTextInput: () -> Unit = {}

    // --- InternalGame: solo per i comandi sul telefono (GamePad)

    override var padMove: Offset = Offset.Zero
    override var padAim: Offset = Offset.Zero
    override var touchMove: Offset = Offset.Zero
    override var keyUp = false
    override var keyDown = false
    override var keyLeft = false
    override var keyRight = false
    override fun onButton(button: GameButton, pressed: Boolean) = false
    override fun togglePause() = Unit
    override fun pause() = Unit
    /** Indietro (gesto, Esc, B del controller fuori dal gioco): chiude il pannello Comandi se aperto. */
    override fun handleBack(): Boolean {
        if (!controlsOpen) return false
        closeControls()
        return true
    }
    override val fullScreenControls: Boolean get() = true

    @Composable
    override fun PhoneControls(modifier: Modifier, onTouchpad: () -> Unit) = WeYouGamePad(this, onTouchpad)

    companion object {
        private const val TAG = "WeYou"
        private const val HINT_MS = 5_000L
        private const val TRIGGER_ON = 100
        /** Rotella del modo Mouse: pixel per scatto. */
        private const val SCROLL_PX = 40f
        private const val TOP_BAR_MS = 5_000L
        private const val TOP_BAR_LEAVE_MS = 1_200L
        /** TV sparita da tanto così = pausa vera (non un cambio di vista): notifica col tasto per chiudere. */
        private const val PAUSE_NOTICE_MS = 3_000L
        /** Durata minima di un tocco per Cemu (5 fotogrammi a 60 fps). */
        private const val MIN_TOUCH_MS = 80L
        /** Barra in alto chiesta dalla tacca in basso del desktop sul telefono (come Sunflower). */
        const val TOP_BAR_PHONE_MS = 3_000L
    }
}

// ---------------------------------------------------------------- Finestra sul monitor

@Composable
fun WeYouApp(window: InternalWindow, controller: PresentationController, cursor: it.brm4t.desktopmode.desktop.CursorController) {
    val state = window.state as? WeYouState ?: return
    val context = LocalContext.current
    // Cursore di questa plancia (sul telefono non è quello dei monitor): lo muove il modo Mouse.
    SideEffect {
        state.cursor = cursor
        state.openStartMenu = { controller.toggleWindows(controller.screenOf(window)) }
        // Tastiera della Wii U sul desktop del telefono: si apre da sola quella del telefono. Col monitor
        // la riga per scrivere sta sullo schermo del GamePad (e dal touchpad c'è il tasto ⌨).
        state.requestTextInput = { if (controller.touchMode) controller.requestKeyboard(state.textTarget) }
    }
    LaunchedEffect(state.current, state.phase) {
        window.title = state.current?.takeIf { state.phase != WeYouState.Phase.LIBRARY }?.let { "WeYou – ${it.name}" } ?: "WeYou"
    }
    // Finestra in secondo piano, menu Start o notifiche sopra: i controller tornano al desktop.
    val foreground = controller.isForeground(window)
    LaunchedEffect(foreground) { if (!foreground) state.padStateGone() }
    // Desktop sul telefono: il telefono stesso è lo schermo, niente schermata del GamePad che accenda i
    // sensori. Li si accende qui in partita (valgono solo se la fonte scelta è il telefono).
    if (controller.touchMode && state.running) PhoneMotionEffect(state)

    Box(Modifier.fillMaxSize().background(Color(0xFF0E1016))) {
        when (state.phase) {
            WeYouState.Phase.LIBRARY -> WeYouLibrary(state) { WeYou.openSettings(context) }
            else -> WeYouScreen(state)
        }
        // 👥 Amici: in alto a destra sopra il gioco, che continua (sotto la barra in alto a schermo intero).
        if (state.guests.panelOpen && state.running) {
            EmuGuestsPanel(
                state.guests,
                Modifier.align(Alignment.TopEnd).padding(top = if (state.immersive) 64.dp else 56.dp, end = 16.dp, start = 16.dp).widthIn(max = 300.dp),
            )
        }
        if (state.controlsOpen) {
            // Sfondo scurito: un tocco o clic fuori dal pannello lo chiude.
            Box(
                Modifier.fillMaxSize().background(Color(0x55000000)).pointerInput(state) {
                    detectTapGestures { state.closeControls() }
                },
            )
            WeYouControlsPanel(state, Modifier.align(Alignment.CenterEnd))
        }
        state.hint?.let { h ->
            Box(
                Modifier.align(Alignment.TopCenter).padding(top = 16.dp)
                    .clip(RoundedCornerShape(10.dp)).background(Color(0xCC000000))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) { Text(h, color = Color.White, fontSize = 14.sp) }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun WeYouLibrary(state: WeYouState, onSettings: () -> Unit) = androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
    // Stretta (telefono in verticale): titolo sopra e pulsanti sotto, che vanno a capo; giochi più piccoli.
    val narrow = maxWidth < 600.dp
    Column(Modifier.fillMaxSize().padding(if (narrow) 14.dp else 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        val title: @Composable () -> Unit = {
            Column {
                Text("WeYou", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text("Emulatore Wii U (basato su Cemu, non ufficiale)", color = Color(0xFF9AA0AC), fontSize = 13.sp)
            }
        }
        val chips: @Composable () -> Unit = {
            WeYouChip("↻ Aggiorna") { state.refreshGames() }
            WeYouChip("🎮 Comandi") { if (state.controlsOpen) state.closeControls() else state.openControls() }
            WeYouChip(if (narrow) "⚙ Impostazioni" else "⚙ Impostazioni (sul telefono)", onClick = onSettings)
        }
        if (narrow) {
            title()
            androidx.compose.foundation.layout.FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) { chips() }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f)) { title() }
                chips()
            }
        }
        state.problem?.let { p ->
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0xFF2A1F12))
                    .padding(14.dp),
            ) { Text(p, color = Color(0xFFFFD08A), fontSize = 15.sp) }
        }
        when {
            state.loadingGames -> Text("Cerco i giochi…", color = Color(0xFFB8BCC8), fontSize = 15.sp)
            state.games.isEmpty() && state.problem == null ->
                Text("Nessun gioco trovato nelle cartelle scelte. Aggiungile dalle impostazioni di WeYou (⚙).", color = Color(0xFFB8BCC8), fontSize = 15.sp)
            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(if (narrow) 140.dp else 170.dp),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(if (narrow) 10.dp else 14.dp),
                verticalArrangement = Arrangement.spacedBy(if (narrow) 10.dp else 14.dp),
            ) {
                items(state.games, key = { it.titleId }) { g -> WeYouGameCard(g) { state.play(g) } }
            }
        }
    }
}

@Composable
private fun WeYouGameCard(game: WeYouGame, onClick: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(14.dp)).background(Color(0xFF1A1D25))
            .border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick).padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(10.dp)).background(Color(0xFF262A34)), contentAlignment = Alignment.Center) {
            val icon = game.icon
            if (icon != null) Image(icon, contentDescription = null, modifier = Modifier.fillMaxSize())
            else Text("🎮", fontSize = 40.sp)
        }
        Text(game.name, color = Color.White, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        if (game.minutes > 0) Text("${game.minutes / 60} h ${game.minutes % 60} min", color = Color(0xFF8A90A0), fontSize = 12.sp)
    }
}

@Composable
private fun WeYouChip(label: String, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(10.dp)).background(Color(0xFF242833)).clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) { Text(label, color = Color(0xFFDDE1EA), fontSize = 14.sp) }
}

/** Partita: la TV (16:9) al centro, barra dei comandi in finestra, errori e tastiera del gioco sopra. */
@Composable
private fun WeYouScreen(state: WeYouState) {
    Column(Modifier.fillMaxSize()) {
        if (!state.fullscreen || state.phase != WeYouState.Phase.RUNNING) {
            Row(
                Modifier.fillMaxWidth().background(Color(0xFF15171E)).padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(state.current?.name.orEmpty(), color = Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (state.running) {
                    // Testi brevi: le scorciatoie (F11, Tab) le dice l'avviso all'avvio della partita.
                    WeYouChip("⛶ Intero") { state.fullscreen = true }
                    WeYouChip("⇄ Scambia") { state.toggleSwap() }
                    WeYouChip("🎮 Comandi") { if (state.controlsOpen) state.closeControls() else state.openControls() }
                    WeYouChip(state.guests.chipLabel()) { state.guests.toggle() }
                }
                WeYouChip(if (state.phase == WeYouState.Phase.ERROR) "← Giochi" else "✕ Chiudi") { state.closeGame() }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black), contentAlignment = Alignment.Center) {
            if (state.phase != WeYouState.Phase.ERROR) {
                Box(Modifier.aspectRatio(16f / 9f)) {
                    key(state.tvOnSurfaceView) { WeYouSurface(surfaceView = state.tvOnSurfaceView, state = state) }
                    // Clic del cursore e tocchi sull'immagine: touchscreen del GamePad (come Cemu per PC).
                    Box(
                        Modifier.fillMaxSize().pointerInput(state) {
                            awaitPointerEventScope {
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    val p = ev.changes.firstOrNull() ?: continue
                                    // Barra in alto aperta: il tocco (o clic) fuori la chiude e basta.
                                    if (ev.type == androidx.compose.ui.input.pointer.PointerEventType.Press && state.topBar) {
                                        state.hideTopBarNow()
                                        ev.changes.forEach { it.consume() }
                                        continue
                                    }
                                    if (ev.type == androidx.compose.ui.input.pointer.PointerEventType.Press ||
                                        ev.type == androidx.compose.ui.input.pointer.PointerEventType.Release ||
                                        (ev.type == androidx.compose.ui.input.pointer.PointerEventType.Move && p.pressed)
                                    ) {
                                        state.tvTouch(p.pressed, p.position.x, p.position.y)
                                        ev.changes.forEach { it.consume() }
                                    }
                                }
                            }
                        },
                    )
                }
            }
            if (state.phase != WeYouState.Phase.RUNNING) {
                Text(
                    state.message.orEmpty(),
                    color = if (state.phase == WeYouState.Phase.ERROR) Color(0xFFFFB4A8) else Color.White,
                    fontSize = 17.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(30.dp),
                )
            }
            if (state.immersive) WeYouTopBar(state, Modifier.align(Alignment.TopCenter))
            state.keyboardText?.let { t ->
                Column(
                    Modifier.clip(RoundedCornerShape(14.dp)).background(Color(0xEE1A1D25)).padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Il gioco chiede un testo: scrivi con la tastiera, Invio per confermare", color = Color(0xFFB8BCC8), fontSize = 13.sp)
                    Text(t.ifEmpty { " " } + "▏", color = Color.White, fontSize = 22.sp)
                }
            }
        }
    }
}

/**
 * Barra a schermo intero: compare col cursore sul bordo in alto (come Sunflower), con LB in modo
 * Mouse o con tre dita ↑ sul desktop del telefono. Resta finché il cursore ci sta sopra.
 */
@Composable
private fun WeYouTopBar(state: WeYouState, modifier: Modifier) {
    Box(
        modifier.fillMaxWidth().pointerInput(state) {
            awaitPointerEventScope {
                while (true) {
                    val ev = awaitPointerEvent()
                    // Solo il cursore la tiene: col dito non arriva mai l'uscita e la barra restava per sempre
                    // (col tocco se ne va da sola dopo qualche secondo, o toccando fuori).
                    if (ev.changes.firstOrNull()?.type == androidx.compose.ui.input.pointer.PointerType.Touch) continue
                    when (ev.type) {
                        androidx.compose.ui.input.pointer.PointerEventType.Enter,
                        androidx.compose.ui.input.pointer.PointerEventType.Move -> state.holdTopBar(true)
                        androidx.compose.ui.input.pointer.PointerEventType.Exit -> state.holdTopBar(false)
                    }
                }
            }
        },
        contentAlignment = Alignment.TopCenter,
    ) {
        if (!state.topBar) {
            // Striscia invisibile sul bordo: avvicinandosi col cursore la barra compare.
            Box(Modifier.fillMaxWidth().height(14.dp))
        } else {
            Row(
                Modifier.padding(top = 10.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xE61A1D25))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Nome corto e pulsanti brevi: la barra deve stare in una riga.
                Text(state.current?.name.orEmpty(), color = Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 6.dp).widthIn(max = 180.dp))
                WeYouChip("❒ Finestra") { state.fullscreen = false }
                WeYouChip("⇄ Scambia") { state.toggleSwap() }
                WeYouChip("🎮 Comandi") { if (state.controlsOpen) state.closeControls() else state.openControls() }
                WeYouChip(state.guests.chipLabel()) { state.guests.toggle() }
                WeYouChip("✕ Chiudi") { state.closeGame() }
            }
        }
    }
}

/**
 * Vista della TV. A schermo intero una SurfaceView (livello a parte, consuma meno, come Sunflower);
 * in finestra una TextureView, che segue angoli, trasparenze e animazioni della finestra.
 */
@Composable
private fun WeYouSurface(surfaceView: Boolean, state: WeYouState) {
    AndroidView(
        factory = { ctx ->
            if (surfaceView) {
                SurfaceView(ctx).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(h: SurfaceHolder) {
                            val f = h.surfaceFrame
                            state.surfaceReady(h.surface, f.width(), f.height(), h)
                        }

                        override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) =
                            state.surfaceResized(width, height, h)

                        override fun surfaceDestroyed(h: SurfaceHolder) = state.surfaceGone(h)
                    })
                }
            } else {
                TextureView(ctx).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) =
                            state.surfaceReady(Surface(st), width, height, st)

                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) =
                            state.surfaceResized(width, height, st)

                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            state.surfaceGone(st)
                            return true
                        }

                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                    }
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
    )
}

// ---------------------------------------------------------------- GamePad sul telefono

/**
 * Il telefono fa da GamePad della Wii U: al centro il suo schermo (tocco = touchscreen del GamePad,
 * giroscopio del telefono = sensori del GamePad). Senza controller collegati al telefono, ai lati
 * levette e tasti; con un controller collegato solo lo schermo, più i tasti per tornare al
 * touchpad, scambiare TV e GamePad e chiudere il gioco.
 */
@Composable
private fun WeYouGamePad(state: WeYouState, onTouchpad: () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        WeYouGamePadContent(state, onTouchpad)
        // Il gioco chiede un testo: riga in alto con la tastiera del telefono (questa schermata copre
        // tutto, anche il pannello della tastiera del touchpad).
        if (state.keyboardText != null) WeYouTextBar(state, Modifier.align(Alignment.TopCenter))
        EmuGuestsPhoneOverlay(state.guests)
    }
}

/**
 * Riga per la tastiera della Wii U sullo schermo del GamePad: si apre da sola la tastiera del telefono,
 * Invio (o ✓) manda il testo al gioco. Segue anche quello scritto dalla tastiera fisica.
 */
@Composable
private fun WeYouTextBar(state: WeYouState, modifier: Modifier) {
    val gameText = state.keyboardText.orEmpty()
    var field by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(gameText, androidx.compose.ui.text.TextRange(gameText.length))) }
    LaunchedEffect(gameText) {
        if (gameText != field.text) field = androidx.compose.ui.text.input.TextFieldValue(gameText, androidx.compose.ui.text.TextRange(gameText.length))
    }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Row(
        modifier.fillMaxWidth().safeDrawingPadding().padding(8.dp)
            .clip(RoundedCornerShape(12.dp)).background(Color(0xF01A1D25))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("Il gioco chiede un testo", color = Color(0xFFB8BCC8), fontSize = 13.sp)
        androidx.compose.foundation.text.BasicTextField(
            value = field,
            onValueChange = { v ->
                field = v
                if (v.text != gameText) state.typeKeyboard(v.text)
            },
            singleLine = true,
            textStyle = androidx.compose.ui.text.TextStyle(color = Color.White, fontSize = 18.sp),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(Color.White),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Done),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { state.submitKeyboard() }),
            modifier = Modifier.weight(1f).focusRequester(focus)
                .clip(RoundedCornerShape(8.dp)).background(Color(0xFF262A34))
                .padding(horizontal = 10.dp, vertical = 8.dp),
        )
        WeYouChip("✓ Invio") { state.submitKeyboard() }
    }
}

@Composable
private fun WeYouGamePadContent(state: WeYouState, onTouchpad: () -> Unit) {
    LandscapeFullscreenEffect()
    val context = LocalContext.current
    val pads = state.pads
    // Rifatto anche quando cambiano i giocatori nel pannello Comandi (devicesTick).
    var devChange by remember { mutableStateOf(0) }
    val controllerHere = remember(devChange, state.devicesTick) { WeYouControls.phoneHasController() }
    DisposableEffect(Unit) {
        val im = context.getSystemService(InputManager::class.java)
        val l = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(deviceId: Int) { devChange++ }
            override fun onInputDeviceRemoved(deviceId: Int) { devChange++ }
            override fun onInputDeviceChanged(deviceId: Int) { devChange++ }
        }
        im?.registerInputDeviceListener(l, Handler(Looper.getMainLooper()))
        onDispose {
            im?.unregisterInputDeviceListener(l)
            pads.phoneClosed()
        }
    }
    PhoneMotionEffect(state)
    var confirmClose by remember { mutableStateOf(false) }
    LaunchedEffect(confirmClose) {
        if (confirmClose) {
            delay(3_000)
            confirmClose = false
        }
    }
    var left by remember { mutableStateOf(Offset.Zero) }
    var right by remember { mutableStateOf(Offset.Zero) }
    val gray = Color(0xFF8A8F99)

    @Composable
    fun key(label: String, code: Int, color: Color, modifier: Modifier, size: Float = 15f) {
        GamePadButton(label, color, modifier, fontSize = size, onRelease = { pads.phoneKey(code, false) }) { pads.phoneKey(code, true) }
    }

    if (controllerHere) {
        // Solo lo schermo del GamePad, a tutta altezza in 16:9 e al centro (niente barra sopra). Il
        // telefono è più largo di 16:9: nelle due bande ai lati i tasti, come icone perché ci stiano
        // (a sinistra Touchpad e Scambia, a destra Chiudi, lontano dagli altri).
        Row(
            Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                Modifier.weight(1f).fillMaxHeight().padding(4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                WeYouSideIcon("🖱", "Touchpad", onClick = onTouchpad)
                WeYouSideIcon("⇄", if (state.swapped) "Immagini scambiate" else "Scambia TV e GamePad", active = state.swapped) { state.toggleSwap() }
                EmuGuestsIcon(state.guests)
            }
            PadScreen(state, fullHeight = true)
            Column(
                Modifier.weight(1f).fillMaxHeight().padding(4.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Due tocchi per chiudere: al primo l'icona diventa rossa (torna normale dopo 3 s).
                WeYouSideIcon("✕", if (confirmClose) "Tocca ancora per chiudere il gioco" else "Chiudi gioco", danger = confirmClose) {
                    if (confirmClose) state.closeGame() else confirmClose = true
                }
            }
        }
        return
    }
    Column(
        Modifier.fillMaxSize().background(Color(0xFF0B0D14)).safeDrawingPadding().padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(Modifier.fillMaxWidth().height(36.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            GameSmallButton("Touchpad", Modifier.weight(1f), onClick = onTouchpad)
            GameSmallButton(if (state.swapped) "⇄ Immagini scambiate" else "⇄ Scambia TV e GamePad", Modifier.weight(1.4f)) { state.toggleSwap() }
            GameSmallButton(state.guests.chipLabel(), Modifier.weight(0.8f)) { state.guests.toggle() }
            GameSmallButton(if (confirmClose) "Tocca ancora per chiudere" else "✕ Chiudi gioco", Modifier.weight(1.2f)) {
                if (confirmClose) state.closeGame() else confirmClose = true
            }
        }
        run {
            // Tasti col nome e la posizione del GamePad (A a destra, B in basso…); a RemotePads arrivano
            // come i tasti Xbox nella stessa posizione (A Xbox = in basso = B Wii U).
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.height(40.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        key("ZL", KeyEvent.KEYCODE_BUTTON_L2, gray, Modifier.weight(1f), 12f)
                        key("L", KeyEvent.KEYCODE_BUTTON_L1, gray, Modifier.weight(1f), 12f)
                    }
                    GameJoystick("wyL", Color(0xFF6EA8FE), "Levetta", Modifier.weight(1.2f).fillMaxWidth()) {
                        left = it
                        pads.phoneSticks(left, right)
                    }
                    Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        val c = Color(0xFF6B7180)
                        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                            key("▲", KeyEvent.KEYCODE_DPAD_UP, c, Modifier.fillMaxHeight().aspectRatio(1.2f), 14f)
                        }
                        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally)) {
                            key("◀", KeyEvent.KEYCODE_DPAD_LEFT, c, Modifier.fillMaxHeight().aspectRatio(1.2f), 14f)
                            key("L3", KeyEvent.KEYCODE_BUTTON_THUMBL, c, Modifier.fillMaxHeight().aspectRatio(1f), 10f)
                            key("▶", KeyEvent.KEYCODE_DPAD_RIGHT, c, Modifier.fillMaxHeight().aspectRatio(1.2f), 14f)
                        }
                        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                            key("▼", KeyEvent.KEYCODE_DPAD_DOWN, c, Modifier.fillMaxHeight().aspectRatio(1.2f), 14f)
                        }
                    }
                }
                Column(Modifier.weight(2.4f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { PadScreen(state) }
                    Row(Modifier.height(34.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                        key("−", KeyEvent.KEYCODE_BUTTON_SELECT, gray, Modifier.width(64.dp).fillMaxHeight(), 16f)
                        key("HOME", KeyEvent.KEYCODE_BUTTON_MODE, gray, Modifier.width(74.dp).fillMaxHeight(), 11f)
                        key("+", KeyEvent.KEYCODE_BUTTON_START, gray, Modifier.width(64.dp).fillMaxHeight(), 16f)
                    }
                }
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.height(40.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        key("R", KeyEvent.KEYCODE_BUTTON_R1, gray, Modifier.weight(1f), 12f)
                        key("ZR", KeyEvent.KEYCODE_BUTTON_R2, gray, Modifier.weight(1f), 12f)
                    }
                    Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        val c = Color(0xFF9AA0AC)
                        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                            key("X", KeyEvent.KEYCODE_BUTTON_Y, c, Modifier.fillMaxHeight().aspectRatio(1.2f), 14f)
                        }
                        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally)) {
                            key("Y", KeyEvent.KEYCODE_BUTTON_X, c, Modifier.fillMaxHeight().aspectRatio(1.2f), 14f)
                            Spacer(Modifier.fillMaxHeight().aspectRatio(0.6f))
                            key("A", KeyEvent.KEYCODE_BUTTON_B, c, Modifier.fillMaxHeight().aspectRatio(1.2f), 14f)
                        }
                        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                            key("B", KeyEvent.KEYCODE_BUTTON_A, c, Modifier.fillMaxHeight().aspectRatio(1.2f), 14f)
                        }
                    }
                    Row(Modifier.weight(1.2f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        key("R3", KeyEvent.KEYCODE_BUTTON_THUMBR, gray, Modifier.weight(0.3f).fillMaxHeight(), 10f)
                        GameJoystick("wyR", Color(0xFFB9AEF0), "Levetta", Modifier.weight(1f).fillMaxHeight()) {
                            right = it
                            pads.phoneSticks(left, right)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Tasto-icona nelle bande ai lati dello schermo del GamePad: largo al massimo quanto la banda (che col
 * foro della fotocamera da un lato è stretta), [label] per TalkBack. [active] = acceso (immagini
 * scambiate), [danger] = rosso (conferma della chiusura).
 */
@Composable
private fun WeYouSideIcon(symbol: String, label: String, active: Boolean = false, danger: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.widthIn(max = 56.dp).fillMaxWidth().height(52.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(
                when {
                    danger -> Color(0xFF8C2A22)
                    active -> Color(0xFF2E4A78)
                    else -> Color(0xFF1C1E24)
                },
            )
            .clickable(onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Text(symbol, color = Color(0xFFE2E5EA), fontSize = 22.sp)
    }
}

/**
 * Schermo del GamePad (854×480): SurfaceView, tocco = touchscreen del GamePad. [fullHeight] = alto
 * quanto lo spazio e largo di conseguenza (in una riga col resto accanto), senza angoli arrotondati.
 */
@Composable
private fun PadScreen(state: WeYouState, fullHeight: Boolean = false) {
    AndroidView(
        factory = { ctx ->
            SurfaceView(ctx).apply {
                // Buffer alla risoluzione vera del GamePad: a tutta altezza la vista è ~2135×1200 e Cemu
                // ingrandiva lui l'immagine con la GPU (6 volte i pixel, ~10 fps in meno alla TV, 1/1/2027).
                // Così l'ingrandimento lo fa il compositore del telefono, gratis.
                holder.setFixedSize(WeYouApi.PAD_WIDTH, WeYouApi.PAD_HEIGHT)
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(h: SurfaceHolder) {
                        val f = h.surfaceFrame
                        state.padReady(h.surface, f.width(), f.height())
                    }

                    override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) =
                        state.padReady(h.surface, width, height)

                    override fun surfaceDestroyed(h: SurfaceHolder) = state.padGone()
                })
            }
        },
        modifier = (
            if (fullHeight) {
                Modifier.fillMaxHeight().aspectRatio(WeYouApi.PAD_WIDTH.toFloat() / WeYouApi.PAD_HEIGHT, matchHeightConstraintsFirst = true)
            } else {
                Modifier.aspectRatio(WeYouApi.PAD_WIDTH.toFloat() / WeYouApi.PAD_HEIGHT).clip(RoundedCornerShape(6.dp))
            }
            )
            .pointerInput(state) {
                awaitPointerEventScope {
                    while (true) {
                        val ev = awaitPointerEvent()
                        // Un dito solo, come il touchscreen resistivo del GamePad: vale il primo.
                        val p = ev.changes.firstOrNull() ?: continue
                        if (size.width <= 0 || size.height <= 0) continue
                        // Dai pixel della vista a quelli del buffer (854×480, vedi setFixedSize).
                        state.padTouch(
                            p.pressed,
                            p.position.x * WeYouApi.PAD_WIDTH / size.width,
                            p.position.y * WeYouApi.PAD_HEIGHT / size.height,
                        )
                        ev.changes.forEach { it.consume() }
                    }
                }
            },
    )
}

/**
 * Giroscopio e accelerometro del telefono al GamePad, ruotati come lo schermo (il port fa così).
 * Accesi solo in partita e con la fonte "telefono": prima restavano accesi anche col giroscopio del
 * controller o spento (~100 eventi al secondo buttati, 1/1/2027). Cambiando fonte nel pannello si
 * ricompone e i sensori si accendono o si spengono.
 */
@Composable
private fun PhoneMotionEffect(state: WeYouState) {
    if (!state.running || WeYouControls.gyroSource != WeYouControls.GYRO_PHONE) return
    PhoneMotionListener(state)
}

@Composable
private fun PhoneMotionListener(state: WeYouState) {
    val context = LocalContext.current
    DisposableEffect(state) {
        val sm = context.getSystemService(SensorManager::class.java)
        val gyro = sm?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        val accel = sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        if (sm == null || gyro == null || accel == null) return@DisposableEffect onDispose { }
        val g = FloatArray(3)
        val a = FloatArray(3)
        var haveG = false
        var haveA = false
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                @Suppress("DEPRECATION")
                val rotation = context.display?.rotation ?: Surface.ROTATION_0
                val v = e.values
                val (x, y) = when (rotation) {
                    Surface.ROTATION_90 -> -v[1] to v[0]
                    Surface.ROTATION_180 -> -v[0] to -v[1]
                    Surface.ROTATION_270 -> v[1] to -v[0]
                    else -> v[0] to v[1]
                }
                if (e.sensor.type == Sensor.TYPE_GYROSCOPE) {
                    g[0] = x; g[1] = y; g[2] = v[2]; haveG = true
                } else {
                    a[0] = x; a[1] = y; a[2] = v[2]; haveA = true
                }
                if (haveG && haveA) {
                    haveG = false
                    haveA = false
                    val k = SensorManager.GRAVITY_EARTH
                    state.motion(e.timestamp, g[0], g[1], g[2], a[0] / k, a[1] / k, a[2] / k)
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sm.registerListener(listener, gyro, SensorManager.SENSOR_DELAY_GAME)
        sm.registerListener(listener, accel, SensorManager.SENSOR_DELAY_GAME)
        onDispose { sm.unregisterListener(listener) }
    }
}
