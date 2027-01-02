package it.brm4t.desktopmode.presentation.emu

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import it.brm4t.desktopmode.presentation.GameButton
import it.brm4t.desktopmode.presentation.InternalGame
import it.brm4t.desktopmode.presentation.PadControl
import it.brm4t.desktopmode.presentation.PadSink
import it.brm4t.desktopmode.presentation.PadState
import it.brm4t.desktopmode.presentation.RemotePads
import it.brm4t.desktopmode.remote.api.RemoteStreamApi
import java.util.concurrent.Executors

/** Gioco dell'elenco di un emulatore: [id] stabile (chiave dell'elenco e dell'icona). */
class EmuGame(val id: Long, val path: String, val name: String, val detail: String = "") {
    var icon by mutableStateOf<ImageBitmap?>(null)
}

/**
 * Stato della finestra di un emulatore che gira in un plugin (WeYou, FunCenter2): elenco dei giochi,
 * partita in corso, Surface della TV, controller e tastiera verso il gioco, modo Mouse, barra in alto.
 * Il plugin disegna nella Surface che gli passiamo; i comandi gli arrivano tramite il suo binder.
 *
 * È anche un "gioco interno" (InternalGame) solo per avere i comandi sul telefono al posto del
 * touchpad: i comandi veri (controller, tastiera) arrivano da GamepadInput e [key].
 *
 * Le differenze fra i plugin (interfaccia AIDL, tasti, schermi in più) stanno nelle sottoclassi:
 * qui solo le chiamate astratte al servizio [S].
 */
abstract class EmuState<S : Any>(context: Context, val controls: EmuControls) : InternalGame, EmuGuestConsole {
    protected val appContext: Context = context.applicationContext
    protected val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { Thread(it, "$tag-binder") }

    // --- Da dare nelle sottoclassi

    /** Nome per i log e i thread. */
    protected abstract val tag: String

    /** Nome dell'emulatore (titolo della finestra, notifica). */
    abstract val title: String

    /** Riga sotto il titolo nell'elenco dei giochi. */
    abstract val subtitle: String

    /** Avviso all'avvio della partita (tasti utili). */
    protected abstract val runningHint: String

    /** Notifica "partita in pausa" di questo emulatore. */
    internal abstract val pauseNotice: EmuPauseNotice

    protected abstract fun bindPlugin(conn: ServiceConnection): Boolean

    protected abstract fun asService(binder: IBinder?): S

    /** Versione del contratto del plugin collegato e quella che vuole l'app. */
    protected abstract fun pluginVersion(s: S): Int
    protected abstract val expectedVersion: Int

    protected abstract fun pluginProblem(s: S): String?
    protected abstract fun pluginGames(s: S): List<EmuGame>
    protected abstract fun pluginIcon(s: S, game: EmuGame): ByteArray?

    /** Avvia [path] nella Surface [tv]: lo stato arriva a [onPluginState] dal callback della sottoclasse. */
    protected abstract fun pluginStart(s: S, path: String, tv: Surface, width: Int, height: Int)
    protected abstract fun pluginTvSurface(s: S, tv: Surface?, width: Int, height: Int)
    protected abstract fun pluginStop(s: S)
    /** [pressure] da 0 a 1 (1 = a fondo): minore di 1 solo con [analogTriggers], dai grilletti del controller. */
    protected abstract fun pluginButton(s: S, player: Int, button: Int, down: Boolean, pressure: Float = 1f)

    /**
     * I grilletti analogici del controller premono il loro tasto con la pressione vera (DualShock 2: i
     * tasti sono sensibili alla pressione) e già da un filo di corsa, invece che a metà come un tasto.
     */
    protected open val analogTriggers: Boolean = false

    /** Levetta [stick] (0 = sinistra, 1 = destra), x e y da -1 a 1, y positiva in basso. */
    protected abstract fun pluginStick(s: S, player: Int, stick: Int, x: Float, y: Float)

    /** Il plugin fa una partita per processo (Cemu): dopo una partita si chiude e si ricollega. */
    protected open val onePerProcess: Boolean = true

    /** Plugin collegato o perso (per i consumi: WeYou.usage). */
    protected open fun onAttached(s: S) = Unit
    protected open fun onDetached(s: S?) = Unit

    /** Partita avviata / chiusa: per le sottoclassi (giroscopio, tastiera del gioco…). */
    protected open fun onGameRunning() = Unit
    protected open fun onGameClosed() = Unit

    /** La TV se ne va (vista distrutta): prima di liberarla (WeYou: anche lo schermo del GamePad). */
    protected open fun onTvGone() = Unit

    /** Tasto speciale della sottoclasse a partita avviata (dopo Esc e combinazioni). true = usato. */
    protected open fun specialKey(e: KeyEvent): Boolean = false

    // --- Stato per l'interfaccia

    enum class Phase { LIBRARY, LOADING, RUNNING, ERROR }

    var phase by mutableStateOf(Phase.LIBRARY)
        protected set
    var message by mutableStateOf<String?>(null)
        protected set
    var games by mutableStateOf<List<EmuGame>>(emptyList())
        private set
    var loadingGames by mutableStateOf(true)
        private set
    var problem by mutableStateOf<String?>(null)
        private set
    var current by mutableStateOf<EmuGame?>(null)
        private set

    /** A schermo intero (come Sunflower): niente barra del titolo, SurfaceView. F11 entra/esce. */
    var fullscreen by mutableStateOf(true)

    /** Avviso breve in sovrimpressione (null = nessuno). */
    var hint by mutableStateOf<String?>(null)

    /** Pannello 🎮 Comandi aperto. */
    var controlsOpen by mutableStateOf(false)
        private set

    /** Riassegnazione in corso nel pannello: il prossimo comando va a quel tasto. */
    var capture by mutableStateOf<EmuCapture?>(null)

    /** Sale quando cambiano i controller collegati o i giocatori (il pannello rifà l'elenco). */
    var devicesTick by mutableStateOf(0)
        private set

    open fun openControls() {
        devicesTick++
        controlsOpen = true
    }

    fun closeControls() {
        controlsOpen = false
        capture = null
    }

    /** Giocatori cambiati nel pannello: si rilascia tutto e i controller ripartono col posto nuovo. */
    open fun playersChanged() {
        pads.allGone()
        devicesTick++
        // Un controller messo sul giocatore di un amico vince: l'amico passa a un altro giocatore.
        guests.refresh()
    }

    // --- 👥 Amici: controller dal browser del telefono degli amici (EmuGuests)

    val guests by lazy { EmuGuests(appContext, this) }

    override val guestTitle: String get() = title
    override val guestPad: String get() = controls.spec.guestPad
    override val guestMaxPlayers: Int get() = controls.spec.maxPlayers
    override fun guestControllers(): Map<Int, String> = controls.controllersByPlayer()

    /** Tasti premuti da ogni amico (giocatore → tasti della console), per rilasciarli quando esce. */
    private val guestHeld = HashMap<Int, Set<Int>>()

    override fun guestInput(player: Int, pressed: Set<PadControl>, lx: Float, ly: Float, rx: Float, ry: Float) {
        if (!running || service == null) return
        // Stessa traduzione dei controller fisici (disposizione per posizione, riassegnazioni del pannello).
        val now = pressed.mapNotNullTo(HashSet()) { c -> controls.buttonFor(c).takeIf { it > 0 } }
        val old = guestHeld[player].orEmpty()
        guestHeld[player] = now
        call { s ->
            for (b in old - now) pluginButton(s, player, b, false)
            for (b in now - old) pluginButton(s, player, b, true)
            pluginStick(s, player, 0, lx, ly)
            pluginStick(s, player, 1, rx, ry)
        }
    }

    override fun guestRelease(player: Int) {
        val held = guestHeld.remove(player) ?: return
        call { s ->
            held.forEach { pluginButton(s, player, it, false) }
            pluginStick(s, player, 0, 0f, 0f)
            pluginStick(s, player, 1, 0f, 0f)
        }
    }

    val running get() = phase == Phase.RUNNING

    /**
     * L'emulatore lavora davvero (per i consumi): caricamento, o partita con la TV. Senza TV il gioco è in
     * pausa e quasi non consuma: contarlo come partita insegnava un costo troppo basso (2/1/2027).
     */
    val busy get() = phase == Phase.LOADING || (phase == Phase.RUNNING && surface != null)
    val immersive get() = running && fullscreen

    /**
     * SurfaceView (schermo intero) o TextureView (finestra) per la TV. Decisa già dal caricamento:
     * cambiare vista mentre l'emulatore prepara il disegno lo fa chiudere (Cemu).
     */
    val tvOnSurfaceView get() = fullscreen && phase != Phase.LIBRARY && phase != Phase.ERROR

    protected var service: S? = null
        private set

    /** start() già chiamato nel processo del plugin collegato. */
    protected var started = false
        private set
    private var pending: EmuGame? = null
    private var closed = false

    @Volatile
    private var surface: Surface? = null
    private var surfaceOwner: Any? = null
    protected var surfaceW = 0
        private set
    protected var surfaceH = 0
        private set

    // --- Collegamento col plugin

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val s = asService(binder)
            if (io.isShutdown) return
            io.execute {
                val version = runCatching { pluginVersion(s) }.getOrDefault(-1)
                main.post {
                    if (closed) return@post
                    if (version != expectedVersion) {
                        loadingGames = false
                        problem = "Versione del plugin $title diversa da quella dell'app: aggiorna entrambi."
                        return@post
                    }
                    service = s
                    onAttached(s)
                    started = false
                    refreshGames()
                    startIfReady()
                }
            }
        }

        // Fine partita (plugin a una partita per processo) o plugin morto: Android lo ricollega da solo.
        override fun onServiceDisconnected(name: ComponentName?) {
            onDetached(service)
            service = null
            started = false
            // Il plugin manda le vibrazioni senza durata (finché non arriva lo spento): se muore, si ferma qui.
            stopAllRumble()
            pads.allGone()
            // Plugin morto: niente da rilasciare di là, ma gli amici ripartono da zero.
            guestHeld.clear()
            if (phase == Phase.RUNNING || (phase == Phase.LOADING && pending == null)) {
                phase = Phase.ERROR
                message = "L'emulatore si è chiuso."
            }
        }

        override fun onBindingDied(name: ComponentName?) {
            runCatching { appContext.unbindService(this) }
            if (!closed) bindPlugin(this)
        }
    }

    /** Da chiamare all'inizio della sottoclasse (dopo i suoi campi): ci si collega subito per l'elenco. */
    protected fun connect() {
        controls.load(appContext)
        if (!bindPlugin(connection)) {
            loadingGames = false
            problem = "Il plugin $title non risponde: è installato?"
        }
    }

    /** Stato dal plugin (STATE_* uguali nei contratti: 1 caricamento, 2 in corso, 3 errore, 4 chiuso). Da qualunque thread. */
    protected fun onPluginState(state: Int, msg: String?) {
        main.post {
            if (closed) return@post
            when (state) {
                STATE_LOADING -> if (phase == Phase.LOADING) message = msg
                STATE_RUNNING -> {
                    pending = null
                    phase = Phase.RUNNING
                    message = null
                    onGameRunning()
                    showHint(runningHint)
                }
                STATE_ERROR -> {
                    pending = null
                    phase = Phase.ERROR
                    message = msg ?: "Errore dell'emulatore."
                }
                STATE_CLOSED -> if (pending == null) {
                    // Partita finita dal gioco stesso: finisce anche la festa.
                    guests.stop()
                    if (phase != Phase.ERROR) {
                        phase = Phase.LIBRARY
                        current = null
                    }
                } else if (onePerProcess) {
                    // Il plugin si riavvia per la nuova partita: si riparte al ricollegamento.
                    message = msg ?: "Riavvio dell'emulatore…"
                } else {
                    // Partita precedente chiusa: parte quella nuova nello stesso processo.
                    started = false
                    startIfReady()
                }
            }
        }
    }

    /** Vibrazione del giocatore [player]: motori 0-65535 (0 e 0 = ferma); [durationMs] 0 = finché non cambia. */
    protected fun rumble(player: Int, low: Int, high: Int, durationMs: Long = 0) {
        main.post {
            if (player !in 0 until controls.spec.maxPlayers) return@post
            pads.rumble(player, low, high, phone = controls.phoneRumble, devices = controls.padRumble)
            guests.rumble(player, low, high, durationMs)
            main.removeCallbacks(stopRumble[player])
            if ((low > 0 || high > 0) && durationMs > 0) main.postDelayed(stopRumble[player], durationMs)
        }
    }

    private val stopRumble by lazy {
        Array(controls.spec.maxPlayers) { p ->
            Runnable {
                pads.rumble(p, 0, 0)
                guests.rumble(p, 0, 0, 0)
            }
        }
    }

    private fun stopAllRumble() {
        for (p in 0 until controls.spec.maxPlayers) main.removeCallbacks(stopRumble[p])
    }

    /** Chiamata al plugin sul thread del binder (in fila): niente attese sul thread principale. */
    protected fun call(block: (S) -> Unit) {
        val s = service ?: return
        if (io.isShutdown) return
        io.execute { runCatching { block(s) }.onFailure { Log.w(tag, "Chiamata al plugin non riuscita", it) } }
    }

    fun refreshGames() {
        val s = service ?: return
        if (io.isShutdown) return
        loadingGames = true
        io.execute {
            val p = runCatching { pluginProblem(s) }.getOrNull()
            val list = runCatching { pluginGames(s) }.getOrDefault(emptyList())
            main.post {
                problem = p
                games = list
                loadingGames = false
            }
            for (g in list) {
                val png = runCatching { pluginIcon(s, g) }.getOrNull() ?: continue
                val bmp = runCatching { BitmapFactory.decodeByteArray(png, 0, png.size)?.asImageBitmap() }.getOrNull() ?: continue
                main.post { g.icon = bmp }
            }
        }
    }

    // --- Partita

    fun play(game: EmuGame) {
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
            // Processo già usato da una partita: il plugin chiude quella (e, se serve, si riavvia).
            call { pluginStop(it) }
            return
        }
        started = true
        val w = surfaceW
        val h = surfaceH
        io.execute {
            runCatching { pluginStart(s, g.path, surf, w, h) }.onFailure {
                main.post {
                    pending = null
                    phase = Phase.ERROR
                    message = "Il plugin non risponde."
                }
            }
        }
    }

    /** Chiude il gioco e torna all'elenco. */
    fun closeGame() {
        main.removeCallbacks(pauseNoticeTask)
        pauseNotice.hide(appContext, this)
        // Prima del plugin: i tasti degli amici si rilasciano finché il gioco c'è ancora.
        guests.stop()
        pending = null
        onGameClosed()
        if (started) call { pluginStop(it) }
        if (!onePerProcess) started = false
        pads.allGone()
        releaseKeys()
        current = null
        phase = Phase.LIBRARY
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
        onDetached(service)
        pads.dispose()
        runCatching { appContext.unbindService(connection) }
        io.shutdown()
    }

    // --- Surface della TV (finestra sul monitor)

    fun surfaceReady(s: Surface, width: Int, height: Int, owner: Any) {
        // La vista nuova può arrivare prima che la vecchia se ne vada (schermo intero ↔ finestra):
        // l'emulatore deve lasciare la Surface vecchia PRIMA che la liberiamo, sennò Vulkan disegna su
        // una Surface morta e l'emulatore si chiude (WeYou, 31/12).
        if (surfaceOwner != null && surfaceOwner !== owner) {
            if (started) runCatching { service?.let { pluginTvSurface(it, null, 0, 0) } }
            releaseSurface()
        }
        surface = s
        surfaceOwner = owner
        surfaceW = width
        surfaceH = height
        // La TV si vede di nuovo (monitor ricollegato, finestra riaperta): niente più avviso di pausa.
        main.removeCallbacks(pauseNoticeTask)
        pauseNotice.hide(appContext, this)
        if (started) call { pluginTvSurface(it, s, width, height) } else startIfReady()
    }

    fun surfaceResized(width: Int, height: Int, owner: Any) {
        if (owner !== surfaceOwner) return
        surfaceW = width
        surfaceH = height
        val s = surface ?: return
        if (started) call { pluginTvSurface(it, s, width, height) }
    }

    /** Sincrona: al ritorno l'emulatore non disegna più su questa Surface, che il sistema sta per distruggere. */
    fun surfaceGone(owner: Any) {
        if (owner !== surfaceOwner) return
        if (started) runCatching { service?.let { pluginTvSurface(it, null, 0, 0) } }
        onTvGone()
        padStateGone()
        releaseSurface()
        // Il gioco è in pausa senza TV. Avviso solo se resta così: passando da schermo intero a finestra
        // la vista vecchia se ne va e quella nuova arriva subito dopo.
        main.removeCallbacks(pauseNoticeTask)
        if (running) main.postDelayed(pauseNoticeTask, PAUSE_NOTICE_MS)
    }

    private val pauseNoticeTask = Runnable {
        if (running && surface == null && !closed) pauseNotice.show(appContext, this, current?.name)
    }

    private fun releaseSurface() {
        if (surfaceOwner is SurfaceTexture) surface?.release()
        surface = null
        surfaceOwner = null
    }

    // --- Controller (GamepadInput) → giocatori

    private val lastButtons = HashMap<Int, Set<Int>>()
    private val lastControls = HashMap<Int, Set<PadControl>>()

    /** Ultimo gradino di pressione mandato per controller e tasto (solo con [analogTriggers]). */
    private val lastPressure = HashMap<Int, HashMap<Int, Int>>()

    /** Comandi del pad Xbox premuti in [s] (grilletti oltre metà corsa = premuti, con [analogTriggers] da poco). */
    private fun pressed(s: PadState): Set<PadControl> = PadControl.entries.filterTo(HashSet()) {
        val on = if (analogTriggers) TRIGGER_ANALOG_ON else TRIGGER_ON
        when (it) {
            PadControl.LT -> s.lt > on
            PadControl.RT -> s.rt > on
            else -> s.buttons and it.flag != 0
        }
    }

    /**
     * Pressione in gradini (1..[PRESSURE_STEPS]) dei tasti premuti solo dai grilletti: a gradini per non
     * mandare al plugin una chiamata per ogni minimo movimento. Un tasto premuto anche da un comando
     * digitale vale a fondo.
     */
    private fun triggerSteps(s: PadState, controls: Set<PadControl>): Map<Int, Int> {
        if (!analogTriggers) return emptyMap()
        val c = this.controls
        val digital = (controls - PadControl.LT - PadControl.RT).mapTo(HashSet()) { c.buttonFor(it) }
        val out = HashMap<Int, Int>()
        for ((t, v) in listOf(PadControl.LT to s.lt, PadControl.RT to s.rt)) {
            if (t !in controls) continue
            val b = c.buttonFor(t).takeIf { it > 0 } ?: continue
            // Quasi a fondo = a fondo: molti grilletti non arrivano proprio a 255.
            val step = if (b in digital || v >= TRIGGER_FULL) PRESSURE_STEPS
            else (v * PRESSURE_STEPS / TRIGGER_FULL).coerceIn(1, PRESSURE_STEPS)
            out[b] = maxOf(out[b] ?: 0, step)
        }
        return out
    }

    internal val pads by lazy {
        RemotePads(appContext, object : PadSink {
            override fun sendPad(controller: Int, activeMask: Int, s: PadState) {
                val controls = pressed(s)
                val before = lastControls[controller].orEmpty()
                lastControls[controller] = controls
                // Riassegnazione dal pannello: il primo comando premuto va al tasto scelto (e non al gioco).
                capture?.takeIf { !it.keyboard }?.let { cap ->
                    val fresh = (controls - before).firstOrNull()
                    if (fresh != null) {
                        main.post {
                            this@EmuState.controls.assignPad(fresh, cap.button)
                            capture = null
                        }
                    }
                    return
                }
                val s0 = service ?: return
                if (!running) return
                val now = controls.mapNotNullTo(HashSet()) { c -> this@EmuState.controls.buttonFor(c).takeIf { it > 0 } }
                val old = lastButtons[controller].orEmpty()
                lastButtons[controller] = now
                val c = this@EmuState.controls
                val lx = s.lsx / 32767f
                val ly = -s.lsy / 32767f * (if (c.invertLeftY) -1f else 1f)
                val rx = s.rsx / 32767f
                val ry = -s.rsy / 32767f * (if (c.invertRightY) -1f else 1f)
                val steps = triggerSteps(s, controls)
                val sent = lastPressure.getOrPut(controller) { HashMap() }
                runCatching {
                    for (b in old - now) {
                        sent.remove(b)
                        pluginButton(s0, controller, b, false)
                    }
                    for (b in now - old) {
                        val st = steps[b] ?: PRESSURE_STEPS
                        sent[b] = st
                        pluginButton(s0, controller, b, true, st.toFloat() / PRESSURE_STEPS)
                    }
                    // Grilletto già premuto che cambia corsa: stesso tasto, pressione nuova.
                    for ((b, st) in steps) {
                        if (b in old && b in now && sent[b] != st) {
                            sent[b] = st
                            pluginButton(s0, controller, b, true, st.toFloat() / PRESSURE_STEPS)
                        }
                    }
                    pluginStick(s0, controller, 0, lx, ly)
                    pluginStick(s0, controller, 1, rx, ry)
                }
            }

            override fun removePad(controller: Int, activeMask: Int) {
                val s0 = service ?: return
                val held = lastButtons.remove(controller).orEmpty()
                lastPressure.remove(controller)
                runCatching {
                    for (b in held) pluginButton(s0, controller, b, false)
                    pluginStick(s0, controller, 0, 0f, 0f)
                    pluginStick(s0, controller, 1, 0f, 0f)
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
        }, slotFor = { controls.playerOf(it) }, deadzone = { controls.deadzone }, deviceFlat = false,
            keyMap = controls::faceKey)
    }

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

    // --- Tastiera fisica → primo giocatore

    /** Tasti premuti → tasto che hanno premuto. */
    private val heldKeys = HashMap<Int, Int>()
    private val stickKeys = HashSet<Int>()

    /** Tasto della tastiera con la finestra in primo piano. true = usato. */
    open fun key(e: KeyEvent): Boolean {
        val code = e.keyCode
        val down = e.action == KeyEvent.ACTION_DOWN
        val up = e.action == KeyEvent.ACTION_UP
        // Riassegnazione dal pannello (anche dall'elenco dei giochi): il tasto premuto va al tasto scelto.
        capture?.takeIf { it.keyboard }?.let { cap ->
            if (code == KeyEvent.KEYCODE_ESCAPE) {
                if (down) capture = null
                return true
            }
            if (down && e.repeatCount == 0 && code !in EmuControls.STICK_KEYS && !KeyEvent.isModifierKey(code)) {
                controls.assignKey(code, cap.button)
                capture = null
            }
            return true
        }
        if (!running) return false
        // Combinazioni e Esc restano al desktop (Ctrl+Esc, Alt+Tab…).
        if (e.isCtrlPressed || e.isAltPressed || e.isMetaPressed || code == KeyEvent.KEYCODE_ESCAPE) return false
        if (specialKey(e)) return true
        if (code in EmuControls.STICK_KEYS) {
            if (down) stickKeys.add(code) else if (up) stickKeys.remove(code)
            applyStickKeys()
            return true
        }
        if (down && e.repeatCount == 0) {
            val btn = controls.buttonForKey(code) ?: return false
            heldKeys[code] = btn
            call { pluginButton(it, 0, btn, true) }
        } else if (up) {
            // Il tasto rilasciato è quello premuto allora, anche se nel frattempo è stato riassegnato.
            val btn = heldKeys.remove(code) ?: return controls.buttonForKey(code) != null
            call { pluginButton(it, 0, btn, false) }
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
            pluginStick(it, 0, 0, lx, ly)
            pluginStick(it, 0, 1, rx, ry)
        }
    }

    private fun releaseKeys() {
        val held = heldKeys.values.toList()
        heldKeys.clear()
        val sticks = stickKeys.isNotEmpty()
        stickKeys.clear()
        if (held.isEmpty() && !sticks) return
        call { s ->
            held.forEach { pluginButton(s, 0, it, false) }
            pluginStick(s, 0, 0, 0f, 0f)
            pluginStick(s, 0, 1, 0f, 0f)
        }
    }

    // --- InternalGame: solo per i comandi sul telefono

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

    companion object {
        const val STATE_LOADING = 1
        const val STATE_RUNNING = 2
        const val STATE_ERROR = 3
        const val STATE_CLOSED = 4
        private const val HINT_MS = 5_000L
        private const val TRIGGER_ON = 100
        /** Con [analogTriggers]: premuto da un filo di corsa (~5%), sotto è rumore del grilletto a riposo. */
        private const val TRIGGER_ANALOG_ON = 12
        private const val TRIGGER_FULL = 250
        private const val PRESSURE_STEPS = 32
        /** Rotella del modo Mouse: pixel per scatto. */
        private const val SCROLL_PX = 40f
        private const val TOP_BAR_MS = 5_000L
        private const val TOP_BAR_LEAVE_MS = 1_200L
        /** Barra in alto chiamata dalla tacca del desktop sul telefono. */
        const val TOP_BAR_PHONE_MS = 3_000L
        /** TV sparita da tanto così = pausa vera (non un cambio di vista): notifica col tasto per chiudere. */
        private const val PAUSE_NOTICE_MS = 3_000L
    }
}
