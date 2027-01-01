package it.brm4t.desktopmode.presentation

import android.content.Context
import android.view.InputDevice
import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.brm4t.desktopmode.desktop.PadDevices
import it.brm4t.desktopmode.remote.api.RemoteStreamApi
import it.brm4t.desktopmode.weyou.api.WeYouApi
import org.json.JSONObject

/** Comandi del pad Xbox come li vede RemotePads (PadState): da riassegnare ai tasti del GamePad. */
enum class PadControl(val label: String, val flag: Int) {
    A("A", RemoteStreamApi.PAD_A),
    B("B", RemoteStreamApi.PAD_B),
    X("X", RemoteStreamApi.PAD_X),
    Y("Y", RemoteStreamApi.PAD_Y),
    LB("LB", RemoteStreamApi.PAD_LB),
    RB("RB", RemoteStreamApi.PAD_RB),
    LT("LT", 0),
    RT("RT", 0),
    START("Start/Menu", RemoteStreamApi.PAD_START),
    BACK("View/Back", RemoteStreamApi.PAD_BACK),
    GUIDE("Guida", RemoteStreamApi.PAD_GUIDE),
    LS("Clic levetta sx", RemoteStreamApi.PAD_LS_CLICK),
    RS("Clic levetta dx", RemoteStreamApi.PAD_RS_CLICK),
    UP("Croce ▲", RemoteStreamApi.PAD_UP),
    DOWN("Croce ▼", RemoteStreamApi.PAD_DOWN),
    LEFT("Croce ◀", RemoteStreamApi.PAD_LEFT),
    RIGHT("Croce ▶", RemoteStreamApi.PAD_RIGHT),
}

/**
 * Impostazioni dei comandi di WeYou (pannello 🎮 Comandi), uguali per tutti i giochi e salvate.
 * Sono stato Compose: il pannello e la traduzione dei tasti leggono sempre i valori correnti.
 */
object WeYouControls {
    private const val PREFS = "weyou_controls"

    /**
     * Disposizione A/B/X/Y per controller (descriptor): false = per posizione come sul GamePad (il tasto
     * in basso fa B), true = per nome come sul pad Xbox (il tasto in basso fa A). Senza scelta vale
     * [defaultByName] (la vecchia impostazione unica per tutti).
     */
    var faceByName by mutableStateOf<Map<String, Boolean>>(emptyMap())
        private set
    private var defaultByName = false
    var deadzone by mutableStateOf(0.15f)
        private set
    var invertLeftY by mutableStateOf(false)
        private set
    var invertRightY by mutableStateOf(false)
        private set
    /** Sensori del GamePad: GYRO_OFF, GYRO_PHONE (con lo schermo del GamePad aperto sul telefono) o GYRO_CONTROLLER. */
    var gyroSource by mutableStateOf(GYRO_PHONE)
        private set

    const val GYRO_OFF = 0
    const val GYRO_PHONE = 1
    const val GYRO_CONTROLLER = 2
    var phoneRumble by mutableStateOf(true)
        private set
    var padRumble by mutableStateOf(true)
        private set

    /** Riassegnazioni del controller: comando Xbox → tasto del GamePad (0 = nessuno). Sopra la disposizione scelta. */
    var padOverrides by mutableStateOf<Map<PadControl, Int>>(emptyMap())
        private set

    /** Riassegnazioni della tastiera: codice tasto Android → tasto del GamePad (0 = nessuno). */
    var keyOverrides by mutableStateOf<Map<Int, Int>>(emptyMap())
        private set

    /** Giocatore scelto per ogni controller (descriptor): 0 = GamePad, 1-3 = Pro Controller, -1 = non usato. */
    var players by mutableStateOf<Map<String, Int>>(emptyMap())
        private set

    private var loaded = false
    private var appContext: Context? = null

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        appContext = context.applicationContext
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        defaultByName = p.getBoolean("by_name", false)
        faceByName = readMap(p.getString("face_by_name", null)).mapValues { it.value != 0 }
        deadzone = p.getFloat("deadzone", 0.15f)
        invertLeftY = p.getBoolean("invert_left_y", false)
        invertRightY = p.getBoolean("invert_right_y", false)
        // Prima era un interruttore ("gyro"): spento = GYRO_OFF.
        gyroSource = p.getInt("gyro_source", if (p.getBoolean("gyro", true)) GYRO_PHONE else GYRO_OFF)
        phoneRumble = p.getBoolean("phone_rumble", true)
        padRumble = p.getBoolean("pad_rumble", true)
        padOverrides = readMap(p.getString("pad_overrides", null)).mapNotNull { (k, v) ->
            PadControl.entries.firstOrNull { it.name == k }?.let { it to v }
        }.toMap()
        keyOverrides = readMap(p.getString("key_overrides", null)).mapNotNull { (k, v) -> k.toIntOrNull()?.let { it to v } }.toMap()
        players = readMap(p.getString("players", null))
    }

    private fun readMap(json: String?): Map<String, Int> = runCatching {
        val o = JSONObject(json ?: return emptyMap())
        o.keys().asSequence().associateWith { o.getInt(it) }
    }.getOrDefault(emptyMap())

    private fun save() {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("face_by_name", JSONObject(faceByName.mapValues { if (it.value) 1 else 0 }).toString())
            .putFloat("deadzone", deadzone)
            .putBoolean("invert_left_y", invertLeftY)
            .putBoolean("invert_right_y", invertRightY)
            .putInt("gyro_source", gyroSource)
            .putBoolean("phone_rumble", phoneRumble)
            .putBoolean("pad_rumble", padRumble)
            .putString("pad_overrides", JSONObject(padOverrides.mapKeys { it.key.name }).toString())
            .putString("key_overrides", JSONObject(keyOverrides.mapKeys { it.key.toString() }).toString())
            .putString("players", JSONObject(players).toString())
            .apply()
    }

    /** Il controller [descriptor] ha A/B/X/Y per nome (il tasto in basso fa A). */
    fun byNameOf(descriptor: String?): Boolean = descriptor?.let { faceByName[it] } ?: defaultByName

    fun setByName(descriptor: String, v: Boolean) { faceByName = faceByName + (descriptor to v); save() }

    /**
     * Tasto di un controller fisico letto con la sua disposizione: per nome si scambiano A↔B e X↔Y,
     * così il tasto A del pad (in basso) arriva come quello a destra, che per posizione è A del GamePad.
     */
    fun faceKey(d: InputDevice?, code: Int): Int {
        if (!byNameOf(d?.descriptor)) return code
        return when (code) {
            KeyEvent.KEYCODE_BUTTON_A -> KeyEvent.KEYCODE_BUTTON_B
            KeyEvent.KEYCODE_BUTTON_B -> KeyEvent.KEYCODE_BUTTON_A
            KeyEvent.KEYCODE_BUTTON_X -> KeyEvent.KEYCODE_BUTTON_Y
            KeyEvent.KEYCODE_BUTTON_Y -> KeyEvent.KEYCODE_BUTTON_X
            else -> code
        }
    }
    fun changeDeadzone(v: Float) { deadzone = v.coerceIn(0f, 0.30f); save() }
    fun changeInvertLeftY(v: Boolean) { invertLeftY = v; save() }
    fun changeInvertRightY(v: Boolean) { invertRightY = v; save() }
    fun changeGyroSource(v: Int) { gyroSource = v; save() }
    fun changePhoneRumble(v: Boolean) { phoneRumble = v; save() }
    fun changePadRumble(v: Boolean) { padRumble = v; save() }

    fun assignPad(control: PadControl, button: Int) { padOverrides = padOverrides + (control to button); save() }
    fun assignKey(code: Int, button: Int) { keyOverrides = keyOverrides + (code to button); save() }
    fun setPlayer(descriptor: String, player: Int) { players = players + (descriptor to player); save() }

    fun resetButtons() {
        padOverrides = emptyMap()
        keyOverrides = emptyMap()
        save()
    }

    // --- Traduzione

    /** Tasto del GamePad per un comando del pad Xbox (0 = nessuno). */
    fun buttonFor(c: PadControl): Int = padOverrides[c] ?: defaultButton(c)

    private fun defaultButton(c: PadControl): Int = when (c) {
        // Per posizione: il tasto in basso del pad Xbox è B sul GamePad, quello a destra A… I pad scelti
        // "per nome" arrivano già con A↔B e X↔Y scambiati (faceKey).
        PadControl.A -> WeYouApi.BTN_B
        PadControl.B -> WeYouApi.BTN_A
        PadControl.X -> WeYouApi.BTN_Y
        PadControl.Y -> WeYouApi.BTN_X
        PadControl.LB -> WeYouApi.BTN_L
        PadControl.RB -> WeYouApi.BTN_R
        PadControl.LT -> WeYouApi.BTN_ZL
        PadControl.RT -> WeYouApi.BTN_ZR
        PadControl.START -> WeYouApi.BTN_PLUS
        PadControl.BACK -> WeYouApi.BTN_MINUS
        PadControl.GUIDE -> WeYouApi.BTN_HOME
        PadControl.LS -> WeYouApi.BTN_STICK_L
        PadControl.RS -> WeYouApi.BTN_STICK_R
        PadControl.UP -> WeYouApi.BTN_UP
        PadControl.DOWN -> WeYouApi.BTN_DOWN
        PadControl.LEFT -> WeYouApi.BTN_LEFT
        PadControl.RIGHT -> WeYouApi.BTN_RIGHT
    }

    /** Tasto del GamePad per un tasto della tastiera (null = nessuno). */
    fun buttonForKey(code: Int): Int? = (keyOverrides[code] ?: DEFAULT_KEYS[code])?.takeIf { it > 0 }

    /** Tasti della tastiera che fanno il tasto [button] del GamePad. */
    fun keysFor(button: Int): List<Int> = (DEFAULT_KEYS.keys + keyOverrides.keys).distinct().filter { buttonForKey(it) == button }

    /**
     * Giocatore di un controller fisico. Senza una scelta salvata: come Sunflower (interni =
     * giocatore 1, esterni = 2-4 nell'ordine dei posti). null = non usato.
     */
    fun playerOf(d: InputDevice?): Int? {
        if (d == null) return 0
        players[d.descriptor]?.let { return it.takeIf { p -> p >= 0 } }
        return if (PadDevices.isExternal(d)) PadDevices.slotOf(d).takeIf { it in 1 until WeYouApi.MAX_PLAYERS } else 0
    }

    /** Controller fisici collegati per giocatore (nomi, se più d'uno sullo stesso). Come EmuControls. */
    fun controllersByPlayer(): Map<Int, String> = PadDevices.connected()
        .mapNotNull { dev -> InputDevice.getDevice(dev.id)?.let { d -> playerOf(d)?.let { it to dev.name } } }
        .groupBy({ it.first }, { it.second })
        .mapValues { it.value.joinToString(" + ") }

    /**
     * C'è un controller sul giocatore 1 (GamePad): il telefono mostra solo lo schermo del GamePad. Con la
     * scelta del pannello Comandi (prima contava solo Interno/Esterno: un controller interno messo sul
     * giocatore 2 lasciava il GamePad senza comandi).
     */
    fun phoneHasController(): Boolean = controllersByPlayer().containsKey(0)

    /** WASD = levetta sinistra, IJKL = levetta destra (fisse). */
    val STICK_KEYS = setOf(
        KeyEvent.KEYCODE_W, KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_S, KeyEvent.KEYCODE_D,
        KeyEvent.KEYCODE_I, KeyEvent.KEYCODE_J, KeyEvent.KEYCODE_K, KeyEvent.KEYCODE_L,
    )

    /** Tastiera di serie: Invio/Spazio = A, Backspace = B, X, Y, Q/E = L/R, Z/C = ZL/ZR, frecce = croce, +/-, H = HOME. */
    private val DEFAULT_KEYS = mapOf(
        KeyEvent.KEYCODE_ENTER to WeYouApi.BTN_A,
        KeyEvent.KEYCODE_NUMPAD_ENTER to WeYouApi.BTN_A,
        KeyEvent.KEYCODE_SPACE to WeYouApi.BTN_A,
        KeyEvent.KEYCODE_DEL to WeYouApi.BTN_B,
        KeyEvent.KEYCODE_X to WeYouApi.BTN_X,
        KeyEvent.KEYCODE_Y to WeYouApi.BTN_Y,
        KeyEvent.KEYCODE_Q to WeYouApi.BTN_L,
        KeyEvent.KEYCODE_E to WeYouApi.BTN_R,
        KeyEvent.KEYCODE_Z to WeYouApi.BTN_ZL,
        KeyEvent.KEYCODE_C to WeYouApi.BTN_ZR,
        KeyEvent.KEYCODE_DPAD_UP to WeYouApi.BTN_UP,
        KeyEvent.KEYCODE_DPAD_DOWN to WeYouApi.BTN_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT to WeYouApi.BTN_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT to WeYouApi.BTN_RIGHT,
        KeyEvent.KEYCODE_PLUS to WeYouApi.BTN_PLUS,
        KeyEvent.KEYCODE_NUMPAD_ADD to WeYouApi.BTN_PLUS,
        KeyEvent.KEYCODE_EQUALS to WeYouApi.BTN_PLUS,
        KeyEvent.KEYCODE_MINUS to WeYouApi.BTN_MINUS,
        KeyEvent.KEYCODE_NUMPAD_SUBTRACT to WeYouApi.BTN_MINUS,
        KeyEvent.KEYCODE_H to WeYouApi.BTN_HOME,
    )

    /** Tasti del GamePad nell'ordine del pannello, col loro nome. */
    val BUTTONS = listOf(
        WeYouApi.BTN_A to "A", WeYouApi.BTN_B to "B", WeYouApi.BTN_X to "X", WeYouApi.BTN_Y to "Y",
        WeYouApi.BTN_L to "L", WeYouApi.BTN_R to "R", WeYouApi.BTN_ZL to "ZL", WeYouApi.BTN_ZR to "ZR",
        WeYouApi.BTN_PLUS to "+", WeYouApi.BTN_MINUS to "−", WeYouApi.BTN_HOME to "HOME",
        WeYouApi.BTN_UP to "Croce ▲", WeYouApi.BTN_DOWN to "Croce ▼", WeYouApi.BTN_LEFT to "Croce ◀", WeYouApi.BTN_RIGHT to "Croce ▶",
        WeYouApi.BTN_STICK_L to "Clic levetta sx", WeYouApi.BTN_STICK_R to "Clic levetta dx",
    )

    fun keyName(code: Int): String = KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_")
        .replace("DPAD_", "Freccia ").replace("NUMPAD_", "Tastierino ").replace("DEL", "Backspace")
        .lowercase().replaceFirstChar { it.uppercase() }
}

/** Riassegnazione in corso: il prossimo comando premuto va al tasto [button]. */
data class WeYouCapture(val button: Int, val keyboard: Boolean)

// ---------------------------------------------------------------- Pannello

/** Pannello 🎮 Comandi della finestra WeYou (a destra, sopra l'elenco o la TV). */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun WeYouControlsPanel(state: WeYouState, modifier: Modifier) {
    val c = WeYouControls
    var tab by remember { mutableStateOf(0) }
    Column(
        modifier
            // Al massimo 420 dp; col telefono in verticale (più stretto) occupa tutta la larghezza.
            .widthIn(max = 420.dp)
            .fillMaxWidth()
            .fillMaxHeight()
            .background(Color(0xF2161921))
            .border(1.dp, Color(0x22FFFFFF))
            // Tocchi e clic sul pannello (anche nei punti vuoti) restano suoi: non arrivano allo sfondo
            // dietro, che chiude il pannello.
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } },
    ) {
        // Titolo e ✕ fuori dallo scorrimento: si vedono sempre.
        Row(Modifier.padding(start = 18.dp, end = 18.dp, top = 18.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("🎮 Comandi", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            PanelChip("✕ Chiudi") { state.closeControls() }
        }
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                // Spazio in fondo: sul telefono la barra delle app (che compare col cursore in basso)
                // copriva le ultime voci, che non si riuscivano a portare su.
                .padding(bottom = 80.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {

        Section("Giocatori")
        val devices = remember(state.devicesTick) { PadDevices.connected() }
        if (devices.isEmpty()) Hint("Nessun controller collegato.")
        for (d in devices) {
            val p = c.playerOf(InputDevice.getDevice(d.id))
            val byName = c.byNameOf(d.descriptor)
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color(0xFF1E222C))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(d.name, color = Color(0xFFDDE1EA), fontSize = 14.sp)
                // Vanno a capo col telefono in verticale.
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // Clic = giocatore successivo: 1 (GamePad), 2, 3, 4 (Pro Controller), non usato.
                    PanelChip(playerLabel(p)) {
                        val next = when (p) { null -> 0; 3 -> -1; else -> p + 1 }
                        c.setPlayer(d.descriptor, next)
                        state.playersChanged()
                    }
                    // Disposizione A/B/X/Y di questo controller: clic = l'altra.
                    PanelChip(if (byName) "A B X Y per nome" else "A B X Y per posizione") {
                        c.setByName(d.descriptor, !byName)
                        state.playersChanged()
                    }
                }
            }
        }
        Hint("Giocatore 1 = GamePad (tastiera e pad del telefono compresi), 2-4 = Pro Controller: il gioco deve accettarli.")
        Hint("Per posizione: come sul GamePad, il tasto in basso fa B e quello a destra A. Per nome: ogni tasto fa quello scritto sopra (pad Xbox: A fa A).")

        Section("Levette")
        Text("Zona morta: ${(c.deadzone * 100).toInt()}%", color = Color(0xFFDDE1EA), fontSize = 14.sp)
        // Da 0: le levette TMR/hall non derivano e non hanno bisogno di zona morta.
        Slider(value = c.deadzone, onValueChange = { c.changeDeadzone(it) }, valueRange = 0f..0.30f)
        Toggle("Inverti Y della levetta destra (telecamera)", c.invertRightY) { c.changeInvertRightY(!c.invertRightY) }
        Toggle("Inverti Y della levetta sinistra", c.invertLeftY) { c.changeInvertLeftY(!c.invertLeftY) }

        Section("Riassegna tasti")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PanelChip("Controller", selected = tab == 0) { tab = 0; state.capture = null }
            PanelChip("Tastiera", selected = tab == 1) { tab = 1; state.capture = null }
        }
        Hint(
            if (tab == 0) "Clicca un tasto del GamePad e premi il comando del controller che lo deve fare."
            else "Clicca un tasto del GamePad e premi il tasto della tastiera. WASD e IJKL restano le levette.",
        )
        for ((btn, name) in WeYouControls.BUTTONS) {
            val waiting = state.capture?.let { it.button == btn && it.keyboard == (tab == 1) } == true
            val current = if (tab == 0) {
                PadControl.entries.filter { c.buttonFor(it) == btn }.joinToString(", ") { it.label }
            } else {
                c.keysFor(btn).joinToString(", ") { WeYouControls.keyName(it) }
            }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                    .background(if (waiting) Color(0xFF2A3550) else Color(0xFF1E222C))
                    .clickable { state.capture = if (waiting) null else WeYouCapture(btn, keyboard = tab == 1) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(name, color = Color.White, fontSize = 14.sp, modifier = Modifier.width(120.dp))
                Text(
                    if (waiting) "Premi un ${if (tab == 0) "comando del controller" else "tasto"}…" else current.ifEmpty { "—" },
                    color = if (waiting) Color(0xFF9CC2FF) else Color(0xFFB8BCC8),
                    fontSize = 13.sp,
                )
            }
        }
        PanelChip("Ripristina predefiniti") {
            c.resetButtons()
            state.capture = null
        }

        Section("Giroscopio e vibrazione")
        Text("Giroscopio e accelerometro del GamePad:", color = Color(0xFFDDE1EA), fontSize = 14.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PanelChip("Spento", selected = c.gyroSource == WeYouControls.GYRO_OFF) { c.changeGyroSource(WeYouControls.GYRO_OFF); state.gyroChanged() }
            PanelChip("Telefono", selected = c.gyroSource == WeYouControls.GYRO_PHONE) { c.changeGyroSource(WeYouControls.GYRO_PHONE); state.gyroChanged() }
            PanelChip("Controller", selected = c.gyroSource == WeYouControls.GYRO_CONTROLLER) { c.changeGyroSource(WeYouControls.GYRO_CONTROLLER); state.gyroChanged() }
        }
        Hint(
            when (c.gyroSource) {
                WeYouControls.GYRO_PHONE -> "Inclinare il telefono: col monitor con lo schermo del GamePad aperto (🎮), sul desktop del telefono sempre."
                WeYouControls.GYRO_CONTROLLER -> state.gyroControllerName?.let { name -> "Sensori di: $name" }
                    ?: "Nessun controller del giocatore 1 con giroscopio (Pro Controller e DualSense di solito li hanno)."
                else -> "Niente sensori al gioco."
            },
        )
        Toggle("Vibrazione del telefono", c.phoneRumble) { c.changePhoneRumble(!c.phoneRumble) }
        Toggle("Vibrazione dei controller", c.padRumble) { c.changePadRumble(!c.padRumble) }
        }
    }
}

private fun playerLabel(p: Int?): String = when (p) {
    null, -1 -> "Non usato"
    0 -> "Giocatore 1 (GamePad)"
    else -> "Giocatore ${p + 1} (Pro Controller)"
}

@Composable
private fun Section(title: String) {
    Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun Hint(text: String) {
    Text(text, color = Color(0xFF8A90A0), fontSize = 12.sp)
}

@Composable
private fun Toggle(label: String, on: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier.width(36.dp).padding(vertical = 2.dp).clip(RoundedCornerShape(10.dp))
                .background(if (on) Color(0xFF3B82F6) else Color(0xFF3A3F4B)),
            contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
        ) { Box(Modifier.padding(2.dp).width(16.dp).clip(RoundedCornerShape(8.dp)).background(Color.White).padding(8.dp)) }
        Text(label, color = Color(0xFFDDE1EA), fontSize = 14.sp)
    }
}

@Composable
private fun PanelChip(label: String, selected: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(10.dp)).background(if (selected) Color(0xFF3B82F6) else Color(0xFF242833))
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 7.dp),
    ) { Text(label, color = Color(0xFFDDE1EA), fontSize = 13.sp) }
}
