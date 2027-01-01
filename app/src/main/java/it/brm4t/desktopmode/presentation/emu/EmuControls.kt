package it.brm4t.desktopmode.presentation.emu

import android.content.Context
import android.content.SharedPreferences
import android.view.InputDevice
import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import it.brm4t.desktopmode.presentation.PadControl
import org.json.JSONObject

/**
 * Tasti di una console emulata, per [EmuControls]: l'elenco del pannello, cosa fa di serie ogni comando
 * del pad Xbox e ogni tasto della tastiera, quanti giocatori e come si chiamano.
 * I numeri dei tasti sono quelli del contratto del plugin (WeYouApi.BTN_*, FunCenter2Api.BTN_*).
 */
class EmuPadSpec(
    /** Tasti nell'ordine del pannello, col loro nome. */
    val buttons: List<Pair<Int, String>>,
    /** Tasto per un comando del pad Xbox (0 = nessuno), con la disposizione "per posizione". */
    val defaultPad: (PadControl) -> Int,
    /** Tastiera di serie: codice tasto Android → tasto. */
    val defaultKeys: Map<Int, Int>,
    val maxPlayers: Int,
    /** Nome del giocatore [p] (0 = primo) nel pannello; null/-1 = non usato. */
    val playerLabel: (Int?) -> String,
    /** Spiegazione dei giocatori sotto l'elenco dei controller. */
    val playersHint: String,
    /** Spiegazione della disposizione per posizione / per nome. */
    val faceHint: String,
    /** Nome del controller emulato nei suggerimenti ("GamePad", "DualShock 2"). */
    val padName: String,
    /** Pad sul telefono degli amici (👥 Amici, emu-pad.html): "wiiu" o "ps2". */
    val guestPad: String,
)

/**
 * Impostazioni dei comandi di un emulatore (pannello 🎮 Comandi), uguali per tutti i giochi e salvate
 * nelle preferenze [prefsName]. Sono stato Compose: il pannello e la traduzione dei tasti leggono sempre
 * i valori correnti. Nate da quelle di WeYou: le chiavi delle preferenze sono le stesse.
 */
open class EmuControls(private val prefsName: String, val spec: EmuPadSpec) {
    /**
     * Disposizione A/B/X/Y per controller (descriptor): false = per posizione (il tasto in basso del pad
     * fa quello in basso della console), true = per nome (A fa A). Senza scelta vale [defaultByName].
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
    var phoneRumble by mutableStateOf(true)
        private set
    var padRumble by mutableStateOf(true)
        private set

    /** Riassegnazioni del controller: comando Xbox → tasto (0 = nessuno). Sopra la disposizione scelta. */
    var padOverrides by mutableStateOf<Map<PadControl, Int>>(emptyMap())
        private set

    /** Riassegnazioni della tastiera: codice tasto Android → tasto (0 = nessuno). */
    var keyOverrides by mutableStateOf<Map<Int, Int>>(emptyMap())
        private set

    /** Giocatore scelto per ogni controller (descriptor): 0 = primo, -1 = non usato. */
    var players by mutableStateOf<Map<String, Int>>(emptyMap())
        private set

    private var loaded = false
    private var appContext: Context? = null

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        appContext = context.applicationContext
        val p = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        defaultByName = p.getBoolean("by_name", false)
        faceByName = readMap(p.getString("face_by_name", null)).mapValues { it.value != 0 }
        deadzone = p.getFloat("deadzone", 0.15f)
        invertLeftY = p.getBoolean("invert_left_y", false)
        invertRightY = p.getBoolean("invert_right_y", false)
        phoneRumble = p.getBoolean("phone_rumble", true)
        padRumble = p.getBoolean("pad_rumble", true)
        padOverrides = readMap(p.getString("pad_overrides", null)).mapNotNull { (k, v) ->
            PadControl.entries.firstOrNull { it.name == k }?.let { it to v }
        }.toMap()
        keyOverrides = readMap(p.getString("key_overrides", null)).mapNotNull { (k, v) -> k.toIntOrNull()?.let { it to v } }.toMap()
        players = readMap(p.getString("players", null))
        loadExtra(p)
    }

    /** Impostazioni in più di un emulatore (WeYou: giroscopio). */
    protected open fun loadExtra(p: SharedPreferences) = Unit

    protected open fun saveExtra(e: SharedPreferences.Editor) = Unit

    private fun readMap(json: String?): Map<String, Int> = runCatching {
        val o = JSONObject(json ?: return emptyMap())
        o.keys().asSequence().associateWith { o.getInt(it) }
    }.getOrDefault(emptyMap())

    protected fun save() {
        val ctx = appContext ?: return
        ctx.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit()
            .putString("face_by_name", JSONObject(faceByName.mapValues { if (it.value) 1 else 0 }).toString())
            .putFloat("deadzone", deadzone)
            .putBoolean("invert_left_y", invertLeftY)
            .putBoolean("invert_right_y", invertRightY)
            .putBoolean("phone_rumble", phoneRumble)
            .putBoolean("pad_rumble", padRumble)
            .putString("pad_overrides", JSONObject(padOverrides.mapKeys { it.key.name }).toString())
            .putString("key_overrides", JSONObject(keyOverrides.mapKeys { it.key.toString() }).toString())
            .putString("players", JSONObject(players).toString())
            .also { saveExtra(it) }
            .apply()
    }

    /** Il controller [descriptor] ha A/B/X/Y per nome. */
    fun byNameOf(descriptor: String?): Boolean = descriptor?.let { faceByName[it] } ?: defaultByName

    fun setByName(descriptor: String, v: Boolean) { faceByName = faceByName + (descriptor to v); save() }

    /**
     * Tasto di un controller fisico letto con la sua disposizione: per nome si scambiano A↔B e X↔Y,
     * così i tasti arrivano come se fossero nella posizione del loro nome.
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

    /** Tasto per un comando del pad Xbox (0 = nessuno). */
    fun buttonFor(c: PadControl): Int = padOverrides[c] ?: spec.defaultPad(c)

    /** Tasto per un tasto della tastiera (null = nessuno). */
    fun buttonForKey(code: Int): Int? = (keyOverrides[code] ?: spec.defaultKeys[code])?.takeIf { it > 0 }

    /** Tasti della tastiera che fanno il tasto [button]. */
    fun keysFor(button: Int): List<Int> = (spec.defaultKeys.keys + keyOverrides.keys).distinct().filter { buttonForKey(it) == button }

    /**
     * Giocatore di un controller fisico. Senza una scelta salvata: come Sunflower (interni = primo
     * giocatore, esterni = i seguenti nell'ordine dei posti). null = non usato.
     */
    fun playerOf(d: InputDevice?): Int? {
        if (d == null) return 0
        players[d.descriptor]?.let { return it.takeIf { p -> p >= 0 } }
        return if (PadDevices.isExternal(d)) PadDevices.slotOf(d).takeIf { it in 1 until spec.maxPlayers } else 0
    }

    /** Controller fisici collegati per giocatore (nomi, se più d'uno sullo stesso). */
    fun controllersByPlayer(): Map<Int, String> = PadDevices.connected()
        .mapNotNull { dev -> InputDevice.getDevice(dev.id)?.let { d -> playerOf(d)?.let { it to dev.name } } }
        .groupBy({ it.first }, { it.second })
        .mapValues { it.value.joinToString(" + ") }

    /**
     * C'è un controller sul giocatore 1: il telefono mostra solo le icone invece del pad sullo schermo.
     * Con la scelta del pannello Comandi (prima contava solo Interno/Esterno: un controller interno
     * messo sul giocatore 2 lasciava il giocatore 1 senza comandi).
     */
    fun phoneHasController(): Boolean = controllersByPlayer().containsKey(0)

    companion object {
        /** WASD = levetta sinistra, IJKL = levetta destra (fisse). */
        val STICK_KEYS = setOf(
            KeyEvent.KEYCODE_W, KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_S, KeyEvent.KEYCODE_D,
            KeyEvent.KEYCODE_I, KeyEvent.KEYCODE_J, KeyEvent.KEYCODE_K, KeyEvent.KEYCODE_L,
        )

        fun keyName(code: Int): String = KeyEvent.keyCodeToString(code).removePrefix("KEYCODE_")
            .replace("DPAD_", "Freccia ").replace("NUMPAD_", "Tastierino ").replace("DEL", "Backspace")
            .lowercase().replaceFirstChar { it.uppercase() }
    }
}

/** Riassegnazione in corso: il prossimo comando premuto va al tasto [button]. */
data class EmuCapture(val button: Int, val keyboard: Boolean)

// ---------------------------------------------------------------- Pannello

/**
 * Pannello 🎮 Comandi della finestra di un emulatore (a destra, sopra l'elenco o la TV): giocatori,
 * levette, riassegnazione dei tasti, vibrazione. [extra] = sezioni in più dell'emulatore (WeYou: giroscopio).
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun EmuControlsPanel(state: EmuState<*>, modifier: Modifier, extra: @Composable ColumnScope.() -> Unit = {}) {
    val c = state.controls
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
            EmuPanelChip("✕ Chiudi") { state.closeControls() }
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
            EmuSection("Giocatori")
            val devices = remember(state.devicesTick) { PadDevices.connected() }
            if (devices.isEmpty()) EmuHint("Nessun controller collegato.")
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
                        // Clic = giocatore successivo, poi "non usato".
                        EmuPanelChip(c.spec.playerLabel(p)) {
                            val next = when (p) { null -> 0; c.spec.maxPlayers - 1 -> -1; else -> p + 1 }
                            c.setPlayer(d.descriptor, next)
                            state.playersChanged()
                        }
                        // Disposizione A/B/X/Y di questo controller: clic = l'altra.
                        EmuPanelChip(if (byName) "A B X Y per nome" else "A B X Y per posizione") {
                            c.setByName(d.descriptor, !byName)
                            state.playersChanged()
                        }
                    }
                }
            }
            EmuHint(c.spec.playersHint)
            EmuHint(c.spec.faceHint)

            EmuSection("Levette")
            Text("Zona morta: ${(c.deadzone * 100).toInt()}%", color = Color(0xFFDDE1EA), fontSize = 14.sp)
            // Da 0: le levette TMR/hall non derivano e non hanno bisogno di zona morta.
            Slider(value = c.deadzone, onValueChange = { c.changeDeadzone(it) }, valueRange = 0f..0.30f)
            EmuToggle("Inverti Y della levetta destra (telecamera)", c.invertRightY) { c.changeInvertRightY(!c.invertRightY) }
            EmuToggle("Inverti Y della levetta sinistra", c.invertLeftY) { c.changeInvertLeftY(!c.invertLeftY) }

            EmuSection("Riassegna tasti")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EmuPanelChip("Controller", selected = tab == 0) { tab = 0; state.capture = null }
                EmuPanelChip("Tastiera", selected = tab == 1) { tab = 1; state.capture = null }
            }
            EmuHint(
                if (tab == 0) "Clicca un tasto del ${c.spec.padName} e premi il comando del controller che lo deve fare."
                else "Clicca un tasto del ${c.spec.padName} e premi il tasto della tastiera. WASD e IJKL restano le levette.",
            )
            for ((btn, name) in c.spec.buttons) {
                val waiting = state.capture?.let { it.button == btn && it.keyboard == (tab == 1) } == true
                val current = if (tab == 0) {
                    PadControl.entries.filter { c.buttonFor(it) == btn }.joinToString(", ") { it.label }
                } else {
                    c.keysFor(btn).joinToString(", ") { EmuControls.keyName(it) }
                }
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                        .background(if (waiting) Color(0xFF2A3550) else Color(0xFF1E222C))
                        .clickable { state.capture = if (waiting) null else EmuCapture(btn, keyboard = tab == 1) }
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
            EmuPanelChip("Ripristina predefiniti") {
                c.resetButtons()
                state.capture = null
            }

            extra()

            EmuSection("Vibrazione")
            EmuToggle("Vibrazione del telefono", c.phoneRumble) { c.changePhoneRumble(!c.phoneRumble) }
            EmuToggle("Vibrazione dei controller", c.padRumble) { c.changePadRumble(!c.padRumble) }
        }
    }
}

@Composable
fun EmuSection(title: String) {
    Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
}

@Composable
fun EmuHint(text: String) {
    Text(text, color = Color(0xFF8A90A0), fontSize = 12.sp)
}

@Composable
fun EmuToggle(label: String, on: Boolean, onClick: () -> Unit) {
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
fun EmuPanelChip(label: String, selected: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(10.dp)).background(if (selected) Color(0xFF3B82F6) else Color(0xFF242833))
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 7.dp),
    ) { Text(label, color = Color(0xFFDDE1EA), fontSize = 13.sp) }
}
