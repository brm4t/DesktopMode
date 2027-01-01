package it.brm4t.desktopmode.presentation

import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.input.InputManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.KeyEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import it.brm4t.desktopmode.R
import it.brm4t.desktopmode.desktop.PadDevices
import it.brm4t.desktopmode.presentation.emu.EmuChip
import it.brm4t.desktopmode.presentation.emu.EmuGame
import it.brm4t.desktopmode.presentation.emu.EmuGuestsIcon
import it.brm4t.desktopmode.presentation.emu.EmuGuestsPhoneOverlay
import it.brm4t.desktopmode.presentation.emu.EmuPauseNotice
import it.brm4t.desktopmode.presentation.emu.EmuState
import it.brm4t.desktopmode.presentation.emu.EmuWindow
import it.brm4t.desktopmode.presentation.emu.chipLabel
import it.brm4t.desktopmode.weyou.api.IWeYou
import it.brm4t.desktopmode.weyou.api.IWeYouCallback
import it.brm4t.desktopmode.weyou.api.WeYouApi
import kotlinx.coroutines.delay

/**
 * WeYou: emulatore Wii U (Cemu) nel plugin omonimo, APK separato (vedi :wiiu e :weyou-api).
 * L'emulatore gira nel processo del plugin e disegna nelle nostre Surface: la TV nella finestra
 * sul monitor, il GamePad sullo schermo del telefono (comandi del gioco di TrackpadScreen).
 * La finestra è quella comune degli emulatori a plugin (presentation/emu, come FunCenter2).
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

    /**
     * Notifica "partita in pausa" quando la TV non si vede più (hub staccato, finestra ridotta a icona):
     * Cemu resta fermo in memoria (~1,5 GB) finché il monitor non torna, e da lì lo si chiude. Stessi
     * canale, id e azione di prima dello spostamento su presentation/emu.
     */
    internal val pauseNotice = EmuPauseNotice.register(
        EmuPauseNotice("weyou_pause", 9300, "it.brm4t.desktopmode.WEYOU_CLOSE", "WeYou", R.drawable.ic_app_weyou),
    )
}

/**
 * Stato della finestra WeYou: la parte comune (elenco, partita, TV, controller, tastiera, modo Mouse,
 * amici) è in EmuState; qui quello che ha solo la Wii U: lo schermo del GamePad sul telefono, lo
 * scambio TV/GamePad, la tastiera del gioco, il giroscopio e i tocchi sull'immagine.
 * Cemu fa una partita per processo: dopo stop() il plugin si chiude e ci si ricollega (onePerProcess).
 */
class WeYouState(context: Context) : EmuState<IWeYou>(context, WeYouControls) {
    override val tag = "WeYou"
    override val title = "WeYou"
    override val subtitle = "Emulatore Wii U (basato su Cemu, non ufficiale)"
    override val runningHint = "F11 schermo intero · Tab scambia TV e GamePad"
    override val pauseNotice get() = WeYou.pauseNotice
    override val expectedVersion = WeYouApi.VERSION

    /** Immagini scambiate: GamePad sulla TV e TV sul telefono. */
    var swapped by mutableStateOf(false)
        private set

    /** Il gioco chiede un testo (tastiera della Wii U): testo scritto finora; null = nessuna richiesta. */
    var keyboardText by mutableStateOf<String?>(null)
        private set
    private var keyboardMax = 0

    private var padSurface: Surface? = null
    private var padW = 0
    private var padH = 0

    private val callback = object : IWeYouCallback.Stub() {
        override fun onState(state: Int, msg: String?) = onPluginState(state, msg)

        // Intensità unica (0-255) a entrambi i motori; durata 0 = finché non arriva lo spento.
        override fun onRumble(player: Int, amplitude: Int, durationMs: Long) {
            val v = amplitude.coerceIn(0, 255) * 257
            rumble(player, v, v, durationMs)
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

    // Dopo callback (serve già al collegamento): ci si collega subito, serve l'elenco dei giochi.
    init {
        connect()
    }

    // --- Plugin

    override fun bindPlugin(conn: ServiceConnection) = WeYou.bind(appContext, conn)
    override fun asService(binder: IBinder?): IWeYou = IWeYou.Stub.asInterface(binder)
    override fun pluginVersion(s: IWeYou) = s.apiVersion()
    override fun pluginProblem(s: IWeYou): String? = s.setupProblem()
    override fun pluginGames(s: IWeYou) = s.games().map {
        val minutes = it.getInt(WeYouApi.GAME_MINUTES)
        EmuGame(
            id = it.getLong(WeYouApi.GAME_TITLE_ID),
            path = it.getString(WeYouApi.GAME_PATH).orEmpty(),
            name = it.getString(WeYouApi.GAME_NAME).orEmpty(),
            detail = if (minutes > 0) "${minutes / 60} h ${minutes % 60} min" else "",
        )
    }
    override fun pluginIcon(s: IWeYou, game: EmuGame): ByteArray? = s.icon(game.id)
    override fun pluginStart(s: IWeYou, path: String, tv: Surface, width: Int, height: Int) = s.start(path, tv, width, height, callback)
    override fun pluginTvSurface(s: IWeYou, tv: Surface?, width: Int, height: Int) = s.tvSurface(tv, width, height)
    override fun pluginStop(s: IWeYou) = s.stop()
    override fun pluginButton(s: IWeYou, player: Int, button: Int, down: Boolean, pressure: Float) = s.button(player, button, down)
    override fun pluginStick(s: IWeYou, player: Int, stick: Int, x: Float, y: Float) =
        s.stick(player, if (stick == 0) WeYouApi.STICK_LEFT else WeYouApi.STICK_RIGHT, x, y)
    override fun onAttached(s: IWeYou) = WeYou.attached(s)
    override fun onDetached(s: IWeYou?) = WeYou.detached(s)

    override fun onGameRunning() {
        swapped = false
        gyroChanged()
    }

    override fun onGameClosed() {
        stopControllerGyro()
        keyboardText = null
    }

    override fun openControls() {
        super.openControls()
        // Anche per ritrovare un controller collegato dopo l'avvio.
        gyroChanged()
    }

    override fun playersChanged() {
        super.playersChanged()
        gyroChanged()
    }

    /** Tastiera della Wii U aperta: si scrive il testo (Invio conferma). Tab scambia TV e GamePad. */
    override fun specialKey(e: KeyEvent): Boolean {
        keyboardText?.let { t -> return keyboardKey(e, t) }
        if (e.keyCode == KeyEvent.KEYCODE_TAB) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) toggleSwap()
            return true
        }
        return false
    }

    fun toggleSwap() {
        if (!running) return
        swapped = !swapped
        val s = swapped
        call { it.swapScreens(s) }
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

    /** Clic/tocco sull'immagine della TV, in pixel della sua Surface: touchscreen del GamePad (come Cemu per PC). */
    fun tvTouch(down: Boolean, x: Float, y: Float) {
        if (!running) return
        val px = x.toInt().coerceIn(0, maxOf(0, surfaceW - 1))
        val py = y.toInt().coerceIn(0, maxOf(0, surfaceH - 1))
        tvHold.touch(down, px, py)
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

    private var padSensors: Pair<SensorManager, SensorEventListener>? = null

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
                d.sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null &&
                d.sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null
        }
    }

    private fun startControllerGyro() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S) return
        val d = controllerWithGyro()
        gyroControllerName = d?.name
        if (d == null) return
        val sm = d.sensorManager
        val gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) ?: return
        val accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        val g = FloatArray(3)
        val a = FloatArray(3)
        var haveG = false
        var haveA = false
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                if (e.sensor.type == Sensor.TYPE_GYROSCOPE) {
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
                    val k = SensorManager.GRAVITY_EARTH
                    sendMotion(e.timestamp, -g[1], g[2], -g[0], -a[1] / k, a[2] / k, -a[0] / k)
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sm.registerListener(listener, gyro, SensorManager.SENSOR_DELAY_GAME)
        sm.registerListener(listener, accel, SensorManager.SENSOR_DELAY_GAME)
        padSensors = sm to listener
    }

    private fun stopControllerGyro() {
        padSensors?.let { (sm, l) -> runCatching { sm.unregisterListener(l) } }
        padSensors = null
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

    // --- Tastiera della Wii U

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

    // --- Comandi sul telefono (GamePad)

    @Composable
    override fun PhoneControls(modifier: Modifier, onTouchpad: () -> Unit) = WeYouGamePad(this, onTouchpad)

    companion object {
        /** Durata minima di un tocco per Cemu (5 fotogrammi a 60 fps). */
        private const val MIN_TOUCH_MS = 80L
    }
}

// ---------------------------------------------------------------- Finestra sul monitor

@Composable
fun WeYouApp(window: InternalWindow, controller: PresentationController, cursor: it.brm4t.desktopmode.desktop.CursorController) {
    val state = window.state as? WeYouState ?: return
    val context = LocalContext.current
    SideEffect {
        // Tastiera della Wii U sul desktop del telefono: si apre da sola quella del telefono. Col monitor
        // la riga per scrivere sta sullo schermo del GamePad (e dal touchpad c'è il tasto ⌨).
        state.requestTextInput = { if (controller.touchMode) controller.requestKeyboard(state.textTarget) }
    }
    // Desktop sul telefono: il telefono stesso è lo schermo, niente schermata del GamePad che accenda i
    // sensori. Li si accende qui in partita (valgono solo se la fonte scelta è il telefono).
    if (controller.touchMode && state.running) PhoneMotionEffect(state)

    EmuWindow(
        state, window, controller, cursor,
        onSettings = { WeYou.openSettings(context) },
        screenChips = { EmuChip("⇄ Scambia") { state.toggleSwap() } },
        // Clic del cursore e tocchi sull'immagine: touchscreen del GamePad (come Cemu per PC).
        onTvPointer = { down, x, y -> state.tvTouch(down, x, y) },
        tvOverlay = {
            state.keyboardText?.let { t ->
                Column(
                    Modifier.align(Alignment.Center).clip(RoundedCornerShape(14.dp)).background(Color(0xEE1A1D25)).padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Il gioco chiede un testo: scrivi, Invio per confermare", color = Color(0xFFB8BCC8), fontSize = 13.sp)
                    Text(t.ifEmpty { " " } + "▏", color = Color.White, fontSize = 22.sp)
                }
            }
        },
        panelExtra = { WeYouGyroSection(state) },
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
        EmuChip("✓ Invio") { state.submitKeyboard() }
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
