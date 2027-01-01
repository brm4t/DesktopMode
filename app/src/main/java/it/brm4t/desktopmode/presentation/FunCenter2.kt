package it.brm4t.desktopmode.presentation

import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.BitmapFactory
import android.hardware.input.InputManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.KeyEvent
import android.view.Surface
import androidx.compose.foundation.background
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.brm4t.desktopmode.R
import it.brm4t.desktopmode.funcenter2.api.FunCenter2Api
import it.brm4t.desktopmode.funcenter2.api.IFunCenter2
import it.brm4t.desktopmode.funcenter2.api.IFunCenter2Callback
import it.brm4t.desktopmode.presentation.emu.EmuChip
import it.brm4t.desktopmode.presentation.emu.EmuControls
import it.brm4t.desktopmode.presentation.emu.EmuGame
import it.brm4t.desktopmode.presentation.emu.EmuGuestsIcon
import it.brm4t.desktopmode.presentation.emu.EmuGuestsPhoneOverlay
import it.brm4t.desktopmode.presentation.emu.chipLabel
import it.brm4t.desktopmode.presentation.emu.EmuPadSpec
import it.brm4t.desktopmode.presentation.emu.EmuPauseNotice
import it.brm4t.desktopmode.presentation.emu.EmuSideIcon
import it.brm4t.desktopmode.presentation.emu.EmuState
import it.brm4t.desktopmode.presentation.emu.EmuWindow
import kotlinx.coroutines.delay

/**
 * FunCenter2: giochi PS2 nel plugin omonimo (APK separato basato su ARMSX2, vedi :ps2 e
 * :funcenter2-api). Il nucleo gira nel processo del plugin e disegna nella TV della finestra sul
 * monitor; la finestra è quella comune degli emulatori (presentation/emu, nata da WeYou).
 */
object FunCenter2 {
    private fun bindIntent() = Intent(FunCenter2Api.ACTION_BIND).setPackage(FunCenter2Api.PLUGIN_PACKAGE)

    fun isInstalled(ctx: Context): Boolean =
        runCatching { ctx.packageManager.queryIntentServices(bindIntent(), 0).isNotEmpty() }.getOrDefault(false)

    internal fun bind(ctx: Context, conn: ServiceConnection): Boolean = runCatching {
        ctx.bindService(bindIntent(), conn, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT or Context.BIND_INCLUDE_CAPABILITIES)
    }.getOrDefault(false)

    /** Plugin collegato adesso (l'ultima finestra che l'ha agganciato), per i consumi. */
    @Volatile
    private var live: IFunCenter2? = null

    internal fun attached(s: IFunCenter2) { live = s }

    internal fun detached(s: IFunCenter2?) { if (s != null && live === s) live = null }

    /** [pid, ms di CPU] del processo del plugin (come WeYou.usage). Non dal thread principale. */
    fun usage(): LongArray? = live?.let { s -> runCatching { s.usage() }.getOrNull()?.takeIf { it.size >= 2 } }

    /** Impostazioni del plugin (BIOS, cartelle dei giochi): si aprono sul telefono. */
    fun openSettings(ctx: Context) {
        runCatching {
            ctx.startActivity(
                Intent(FunCenter2Api.ACTION_SETTINGS).setPackage(FunCenter2Api.PLUGIN_PACKAGE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    internal val pauseNotice = EmuPauseNotice.register(
        EmuPauseNotice("funcenter2_pause", 9301, "it.brm4t.desktopmode.FUNCENTER2_CLOSE", "FunCenter2", R.drawable.ic_app_funcenter2),
    )
}

/** Tasti del DualShock 2: pannello Comandi, pad Xbox e tastiera di serie. */
private val DualShock2 = EmuPadSpec(
    buttons = listOf(
        FunCenter2Api.BTN_CROSS to "✕ Croce", FunCenter2Api.BTN_CIRCLE to "○ Cerchio",
        FunCenter2Api.BTN_SQUARE to "□ Quadrato", FunCenter2Api.BTN_TRIANGLE to "△ Triangolo",
        FunCenter2Api.BTN_L1 to "L1", FunCenter2Api.BTN_R1 to "R1", FunCenter2Api.BTN_L2 to "L2", FunCenter2Api.BTN_R2 to "R2",
        FunCenter2Api.BTN_START to "Start", FunCenter2Api.BTN_SELECT to "Select", FunCenter2Api.BTN_ANALOG to "Analog",
        FunCenter2Api.BTN_UP to "Croce ▲", FunCenter2Api.BTN_DOWN to "Croce ▼", FunCenter2Api.BTN_LEFT to "Croce ◀", FunCenter2Api.BTN_RIGHT to "Croce ▶",
        FunCenter2Api.BTN_L3 to "L3 (clic sx)", FunCenter2Api.BTN_R3 to "R3 (clic dx)",
    ),
    // Per posizione come sul DualShock: il tasto in basso del pad Xbox (A) è ✕, quello a destra ○…
    defaultPad = { c ->
        when (c) {
            PadControl.A -> FunCenter2Api.BTN_CROSS
            PadControl.B -> FunCenter2Api.BTN_CIRCLE
            PadControl.X -> FunCenter2Api.BTN_SQUARE
            PadControl.Y -> FunCenter2Api.BTN_TRIANGLE
            PadControl.LB -> FunCenter2Api.BTN_L1
            PadControl.RB -> FunCenter2Api.BTN_R1
            PadControl.LT -> FunCenter2Api.BTN_L2
            PadControl.RT -> FunCenter2Api.BTN_R2
            PadControl.START -> FunCenter2Api.BTN_START
            PadControl.BACK -> FunCenter2Api.BTN_SELECT
            PadControl.GUIDE -> FunCenter2Api.BTN_ANALOG
            PadControl.LS -> FunCenter2Api.BTN_L3
            PadControl.RS -> FunCenter2Api.BTN_R3
            PadControl.UP -> FunCenter2Api.BTN_UP
            PadControl.DOWN -> FunCenter2Api.BTN_DOWN
            PadControl.LEFT -> FunCenter2Api.BTN_LEFT
            PadControl.RIGHT -> FunCenter2Api.BTN_RIGHT
        }
    },
    // Tastiera: Invio/Spazio = ✕, Backspace = ○, F = □, R = △, Q/E = L1/R1, Z/C = L2/R2, frecce = croce,
    // + = Start, - = Select, H = Analog, V/N = L3/R3. WASD e IJKL sono le levette (fisse).
    defaultKeys = mapOf(
        KeyEvent.KEYCODE_ENTER to FunCenter2Api.BTN_CROSS,
        KeyEvent.KEYCODE_NUMPAD_ENTER to FunCenter2Api.BTN_CROSS,
        KeyEvent.KEYCODE_SPACE to FunCenter2Api.BTN_CROSS,
        KeyEvent.KEYCODE_DEL to FunCenter2Api.BTN_CIRCLE,
        KeyEvent.KEYCODE_F to FunCenter2Api.BTN_SQUARE,
        KeyEvent.KEYCODE_R to FunCenter2Api.BTN_TRIANGLE,
        KeyEvent.KEYCODE_Q to FunCenter2Api.BTN_L1,
        KeyEvent.KEYCODE_E to FunCenter2Api.BTN_R1,
        KeyEvent.KEYCODE_Z to FunCenter2Api.BTN_L2,
        KeyEvent.KEYCODE_C to FunCenter2Api.BTN_R2,
        KeyEvent.KEYCODE_DPAD_UP to FunCenter2Api.BTN_UP,
        KeyEvent.KEYCODE_DPAD_DOWN to FunCenter2Api.BTN_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT to FunCenter2Api.BTN_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT to FunCenter2Api.BTN_RIGHT,
        KeyEvent.KEYCODE_PLUS to FunCenter2Api.BTN_START,
        KeyEvent.KEYCODE_NUMPAD_ADD to FunCenter2Api.BTN_START,
        KeyEvent.KEYCODE_EQUALS to FunCenter2Api.BTN_START,
        KeyEvent.KEYCODE_MINUS to FunCenter2Api.BTN_SELECT,
        KeyEvent.KEYCODE_NUMPAD_SUBTRACT to FunCenter2Api.BTN_SELECT,
        KeyEvent.KEYCODE_H to FunCenter2Api.BTN_ANALOG,
        KeyEvent.KEYCODE_V to FunCenter2Api.BTN_L3,
        KeyEvent.KEYCODE_N to FunCenter2Api.BTN_R3,
    ),
    maxPlayers = FunCenter2Api.MAX_PLAYERS,
    playerLabel = { p ->
        when (p) {
            null, -1 -> "Non usato"
            else -> "Giocatore ${p + 1}"
        }
    },
    playersHint = "Giocatore 1 = tastiera e pad del telefono compresi, giocatore 2 = la seconda porta della PS2.",
    faceHint = "Per posizione: come sul DualShock, il tasto in basso fa ✕ e quello a destra ○ (pad Xbox: A = ✕). " +
        "Per nome: per i controller con A a destra (Nintendo), così A fa ○ e B fa ✕.",
    padName = "DualShock 2",
    guestPad = "ps2",
)

/** Impostazioni dei comandi di FunCenter2 (pannello 🎮 Comandi), salvate a parte da quelle di WeYou. */
object FunCenter2Controls : EmuControls("funcenter2_controls", DualShock2)

/**
 * Stato della finestra FunCenter2. Diversamente da WeYou il plugin tiene più partite nello stesso
 * processo (ARMSX2 sa chiudere un gioco e aprirne un altro) e non c'è uno schermo in più: il telefono
 * fa da DualShock 2 se non ha un controller collegato.
 */
class FunCenter2State(context: Context) : EmuState<IFunCenter2>(context, FunCenter2Controls) {
    override val tag = "FunCenter2"
    override val title = "FunCenter2"
    override val subtitle = "Giochi PS2 (basato su ARMSX2, non ufficiale)"
    override val runningHint = "F11 schermo intero · F6 16:9 · F7 risoluzione · F1 salva · F3 carica · F2 slot"
    override val pauseNotice get() = FunCenter2.pauseNotice
    override val expectedVersion = FunCenter2Api.VERSION
    override val onePerProcess = false

    /** Slot dei salvataggi istantanei (1-10), come F2 di PCSX2. */
    var slot by mutableStateOf(1)
        private set

    /** Immagine 16:9 (patch widescreen) per il gioco in corso: la scelta la ricorda il plugin, per gioco. */
    var widescreen by mutableStateOf(false)
        private set

    /** Risoluzione interna (1x nativa, 2x, 3x) del gioco in corso: anche questa la ricorda il plugin, per gioco. */
    var resolution by mutableStateOf(1)
        private set

    private val callback = object : IFunCenter2Callback.Stub() {
        override fun onState(state: Int, message: String?) = onPluginState(state, message)

        // Motore grande = bassa frequenza (come il pad Xbox), motore piccolo = alta.
        override fun onRumble(player: Int, large: Int, small: Int) = rumble(player, large * 257, small * 257)
    }

    init {
        connect()
    }

    override fun bindPlugin(conn: ServiceConnection) = FunCenter2.bind(appContext, conn)
    override fun asService(binder: IBinder?): IFunCenter2 = IFunCenter2.Stub.asInterface(binder)
    override fun pluginVersion(s: IFunCenter2) = s.apiVersion()
    override fun pluginProblem(s: IFunCenter2): String? = s.setupProblem()
    override fun pluginGames(s: IFunCenter2) = s.games().map {
        EmuGame(
            id = it.getLong(FunCenter2Api.GAME_ID),
            path = it.getString(FunCenter2Api.GAME_PATH).orEmpty(),
            name = it.getString(FunCenter2Api.GAME_NAME).orEmpty(),
            detail = it.getString(FunCenter2Api.GAME_SERIAL).orEmpty(),
        )
    }
    /**
     * Copertina: quella del plugin se ne ha una, altrimenti quella già scaricata per codice del disco;
     * se manca si scarica in sottofondo (Ps2Covers) e compare appena arriva.
     */
    override fun pluginIcon(s: IFunCenter2, game: EmuGame): ByteArray? {
        runCatching { s.icon(game.id) }.getOrNull()?.let { return it }
        if (game.detail.isEmpty()) return null
        Ps2Covers.cached(appContext, game.detail)?.let { return it }
        Ps2Covers.fetch(appContext, game.detail) { bytes ->
            val bmp = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
            if (bmp != null) main.post { game.icon = bmp }
        }
        return null
    }

    /** Custodia del DVD, più alta che larga. */
    override val coverAspect = 0.72f
    override fun pluginStart(s: IFunCenter2, path: String, tv: Surface, width: Int, height: Int) = s.start(path, tv, width, height, callback)
    override fun pluginTvSurface(s: IFunCenter2, tv: Surface?, width: Int, height: Int) = s.tvSurface(tv, width, height)
    override fun pluginStop(s: IFunCenter2) = s.stop()
    // L2/R2 (e qualunque tasto messo su un grilletto) con la pressione vera del grilletto del controller.
    override val analogTriggers = true
    override fun pluginButton(s: IFunCenter2, player: Int, button: Int, down: Boolean, pressure: Float) =
        s.button(player, button, down, pressure)
    override fun pluginStick(s: IFunCenter2, player: Int, stick: Int, x: Float, y: Float) =
        s.stick(player, if (stick == 0) FunCenter2Api.STICK_LEFT else FunCenter2Api.STICK_RIGHT, x, y)
    override fun onGameRunning() {
        call { s ->
            val w = runCatching { s.widescreen() }.getOrDefault(false)
            val r = runCatching { s.resolution() }.getOrDefault(1)
            main.post {
                widescreen = w
                resolution = r
            }
        }
    }

    /**
     * 1x → 2x → 3x → 1x. Più alta = immagine più nitida sul monitor ma GPU più carica (e batteria):
     * se il gioco rallenta si torna a 1x.
     */
    fun nextResolution() {
        if (!running) return
        val r = resolution % FunCenter2Api.RESOLUTION_MAX + 1
        resolution = r
        call { it.setResolution(r) }
        showHint("Risoluzione ${r}x" + if (r == 1) " (nativa)" else "")
    }

    fun toggleWidescreen() {
        if (!running) return
        val on = !widescreen
        widescreen = on
        call { it.setWidescreen(on) }
        showHint(if (on) "16:9" else "4:3")
    }

    override fun onAttached(s: IFunCenter2) = FunCenter2.attached(s)
    override fun onDetached(s: IFunCenter2?) = FunCenter2.detached(s)

    fun saveState() {
        val n = slot
        call { s ->
            val ok = runCatching { s.saveState(n) }.getOrDefault(false)
            main.post { showHint(if (ok) "Salvato (slot $n)" else "Salvataggio non riuscito") }
        }
    }

    fun loadState() {
        val n = slot
        call { s ->
            val ok = runCatching { s.loadState(n) }.getOrDefault(false)
            main.post { showHint(if (ok) "Caricato (slot $n)" else "Slot $n vuoto") }
        }
    }

    fun nextSlot() {
        slot = slot % SLOTS + 1
        showHint("Slot $slot")
    }

    /** F1/F2/F3 come PCSX2: salva, cambia slot, carica; F6 (proporzioni in PCSX2) = 16:9 sì/no; F7 = risoluzione. */
    override fun specialKey(e: KeyEvent): Boolean {
        val down = e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0
        when (e.keyCode) {
            KeyEvent.KEYCODE_F1 -> if (down) saveState()
            KeyEvent.KEYCODE_F2 -> if (down) nextSlot()
            KeyEvent.KEYCODE_F3 -> if (down) loadState()
            KeyEvent.KEYCODE_F6 -> if (down) toggleWidescreen()
            KeyEvent.KEYCODE_F7 -> if (down) nextResolution()
            else -> return false
        }
        return true
    }

    @Composable
    override fun PhoneControls(modifier: Modifier, onTouchpad: () -> Unit) = FunCenter2Pad(this, onTouchpad)

    companion object {
        private const val SLOTS = 10
    }
}

// ---------------------------------------------------------------- Finestra sul monitor

@Composable
fun FunCenter2App(window: InternalWindow, controller: PresentationController, cursor: it.brm4t.desktopmode.desktop.CursorController) {
    val state = window.state as? FunCenter2State ?: return
    val context = LocalContext.current
    // La TV a 16:9: il nucleo mette da sé le bande per i giochi in 4:3 (e i giochi con la patch widescreen la riempiono).
    EmuWindow(
        state, window, controller, cursor,
        onSettings = { FunCenter2.openSettings(context) },
        screenChips = { _ ->
            EmuChip("💾 Salva") { state.saveState() }
            EmuChip("📂 Carica") { state.loadState() }
            EmuChip("#${state.slot}") { state.nextSlot() }
            EmuChip(if (state.widescreen) "▭ 16:9" else "▭ 4:3") { state.toggleWidescreen() }
            EmuChip("▦ ${state.resolution}x") { state.nextResolution() }
        },
    )
}

// ---------------------------------------------------------------- DualShock 2 sul telefono

/**
 * Il telefono fa da DualShock 2 del giocatore 1: levette, croce, tasti e grilletti. I tasti arrivano
 * a RemotePads come quelli del pad Xbox nella stessa posizione (A = in basso = ✕). Con un controller
 * collegato al telefono niente pad: solo i tasti per tornare al touchpad, salvare, caricare e chiudere.
 */
@Composable
private fun FunCenter2Pad(state: FunCenter2State, onTouchpad: () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        FunCenter2PadBody(state, onTouchpad)
        EmuGuestsPhoneOverlay(state.guests)
    }
}

@Composable
private fun FunCenter2PadBody(state: FunCenter2State, onTouchpad: () -> Unit) {
    LandscapeFullscreenEffect()
    val context = LocalContext.current
    val pads = state.pads
    // Rifatto anche quando cambiano i giocatori nel pannello Comandi (devicesTick).
    var devChange by remember { mutableStateOf(0) }
    val controllerHere = remember(devChange, state.devicesTick) { FunCenter2Controls.phoneHasController() }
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
        // Controller collegato: si gioca con quello guardando il monitor. Al centro un promemoria, ai lati
        // le icone (a sinistra Touchpad, Salva, Carica; a destra Chiudi, lontano dagli altri).
        Row(
            Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                Modifier.width(64.dp).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                EmuSideIcon("🖱", "Touchpad", onClick = onTouchpad)
                EmuSideIcon("💾", "Salva nello slot ${state.slot}") { state.saveState() }
                EmuSideIcon("📂", "Carica lo slot ${state.slot}") { state.loadState() }
                EmuSideIcon("▭", if (state.widescreen) "16:9 acceso" else "16:9 spento", active = state.widescreen) { state.toggleWidescreen() }
                EmuSideIcon("${state.resolution}x", "Risoluzione ${state.resolution}x (tocca per cambiare)", active = state.resolution > 1) { state.nextResolution() }
                EmuGuestsIcon(state.guests)
            }
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                Text(
                    "Controller collegato: si gioca sul monitor.\nSlot dei salvataggi: ${state.slot}",
                    color = Color(0xFF8A90A0), fontSize = 15.sp, textAlign = TextAlign.Center,
                )
            }
            Column(
                Modifier.width(64.dp).fillMaxHeight(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Due tocchi per chiudere: al primo l'icona diventa rossa (torna normale dopo 3 s).
                EmuSideIcon("✕", if (confirmClose) "Tocca ancora per chiudere il gioco" else "Chiudi gioco", danger = confirmClose) {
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
            GameSmallButton("💾 Salva (${state.slot})", Modifier.weight(1f)) { state.saveState() }
            GameSmallButton("📂 Carica (${state.slot})", Modifier.weight(1f)) { state.loadState() }
            GameSmallButton(if (state.widescreen) "▭ 16:9" else "▭ 4:3", Modifier.weight(0.7f)) { state.toggleWidescreen() }
            GameSmallButton("▦ ${state.resolution}x", Modifier.weight(0.6f)) { state.nextResolution() }
            GameSmallButton(state.guests.chipLabel(), Modifier.weight(0.8f)) { state.guests.toggle() }
            GameSmallButton(if (confirmClose) "Tocca ancora per chiudere" else "✕ Chiudi gioco", Modifier.weight(1.2f)) {
                if (confirmClose) state.closeGame() else confirmClose = true
            }
        }
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Sinistra: L2/L1, croce, levetta sinistra (in basso, come sul DualShock).
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.height(40.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    key("L2", KeyEvent.KEYCODE_BUTTON_L2, gray, Modifier.weight(1f), 12f)
                    key("L1", KeyEvent.KEYCODE_BUTTON_L1, gray, Modifier.weight(1f), 12f)
                }
                Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    val c = Color(0xFF6B7180)
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        key("▲", KeyEvent.KEYCODE_DPAD_UP, c, Modifier.fillMaxHeight().aspectRatio(1.2f), 14f)
                    }
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally)) {
                        key("◀", KeyEvent.KEYCODE_DPAD_LEFT, c, Modifier.fillMaxHeight().aspectRatio(1.2f), 14f)
                        Spacer(Modifier.fillMaxHeight().aspectRatio(0.6f))
                        key("▶", KeyEvent.KEYCODE_DPAD_RIGHT, c, Modifier.fillMaxHeight().aspectRatio(1.2f), 14f)
                    }
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        key("▼", KeyEvent.KEYCODE_DPAD_DOWN, c, Modifier.fillMaxHeight().aspectRatio(1.2f), 14f)
                    }
                }
                Row(Modifier.weight(1.2f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    GameJoystick("fcL", Color(0xFF6EA8FE), "Levetta", Modifier.weight(1f).fillMaxHeight()) {
                        left = it
                        pads.phoneSticks(left, right)
                    }
                    key("L3", KeyEvent.KEYCODE_BUTTON_THUMBL, gray, Modifier.weight(0.3f).fillMaxHeight(), 10f)
                }
            }
            // Centro: Select, Analog, Start.
            Column(
                Modifier.weight(0.8f).fillMaxHeight(),
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(Modifier.height(34.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                    key("Select", KeyEvent.KEYCODE_BUTTON_SELECT, gray, Modifier.weight(1f).fillMaxHeight(), 11f)
                    key("Start", KeyEvent.KEYCODE_BUTTON_START, gray, Modifier.weight(1f).fillMaxHeight(), 11f)
                }
                key("Analog", KeyEvent.KEYCODE_BUTTON_MODE, gray, Modifier.width(80.dp).height(30.dp), 11f)
            }
            // Destra: R1/R2, tasti (△ in alto, ○ a destra, ✕ in basso, □ a sinistra), levetta destra.
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.height(40.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    key("R1", KeyEvent.KEYCODE_BUTTON_R1, gray, Modifier.weight(1f), 12f)
                    key("R2", KeyEvent.KEYCODE_BUTTON_R2, gray, Modifier.weight(1f), 12f)
                }
                Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        key("△", KeyEvent.KEYCODE_BUTTON_Y, Color(0xFF3FBF9F), Modifier.fillMaxHeight().aspectRatio(1.2f), 16f)
                    }
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally)) {
                        key("□", KeyEvent.KEYCODE_BUTTON_X, Color(0xFFD98FC8), Modifier.fillMaxHeight().aspectRatio(1.2f), 16f)
                        Spacer(Modifier.fillMaxHeight().aspectRatio(0.6f))
                        key("○", KeyEvent.KEYCODE_BUTTON_B, Color(0xFFE5737B), Modifier.fillMaxHeight().aspectRatio(1.2f), 16f)
                    }
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        key("✕", KeyEvent.KEYCODE_BUTTON_A, Color(0xFF7DA7E8), Modifier.fillMaxHeight().aspectRatio(1.2f), 16f)
                    }
                }
                Row(Modifier.weight(1.2f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    key("R3", KeyEvent.KEYCODE_BUTTON_THUMBR, gray, Modifier.weight(0.3f).fillMaxHeight(), 10f)
                    GameJoystick("fcR", Color(0xFFB9AEF0), "Levetta", Modifier.weight(1f).fillMaxHeight()) {
                        right = it
                        pads.phoneSticks(left, right)
                    }
                }
            }
        }
    }
}
