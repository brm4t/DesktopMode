package it.brm4t.desktopmode.presentation

import android.content.SharedPreferences
import android.view.KeyEvent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.brm4t.desktopmode.presentation.emu.EmuControls
import it.brm4t.desktopmode.presentation.emu.EmuHint
import it.brm4t.desktopmode.presentation.emu.EmuPadSpec
import it.brm4t.desktopmode.presentation.emu.EmuPanelChip
import it.brm4t.desktopmode.presentation.emu.EmuSection
import it.brm4t.desktopmode.remote.api.RemoteStreamApi
import it.brm4t.desktopmode.weyou.api.WeYouApi

/** Comandi del pad Xbox come li vede RemotePads (PadState): da riassegnare ai tasti della console emulata. */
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

/** Tasti del GamePad della Wii U: pannello Comandi, pad Xbox e tastiera di serie. */
private val WiiUGamePad = EmuPadSpec(
    buttons = listOf(
        WeYouApi.BTN_A to "A", WeYouApi.BTN_B to "B", WeYouApi.BTN_X to "X", WeYouApi.BTN_Y to "Y",
        WeYouApi.BTN_L to "L", WeYouApi.BTN_R to "R", WeYouApi.BTN_ZL to "ZL", WeYouApi.BTN_ZR to "ZR",
        WeYouApi.BTN_PLUS to "+", WeYouApi.BTN_MINUS to "−", WeYouApi.BTN_HOME to "HOME",
        WeYouApi.BTN_UP to "Croce ▲", WeYouApi.BTN_DOWN to "Croce ▼", WeYouApi.BTN_LEFT to "Croce ◀", WeYouApi.BTN_RIGHT to "Croce ▶",
        WeYouApi.BTN_STICK_L to "Clic levetta sx", WeYouApi.BTN_STICK_R to "Clic levetta dx",
    ),
    // Per posizione: il tasto in basso del pad Xbox è B sul GamePad, quello a destra A… I pad scelti
    // "per nome" arrivano già con A↔B e X↔Y scambiati (EmuControls.faceKey).
    defaultPad = { c ->
        when (c) {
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
    },
    // Tastiera di serie: Invio/Spazio = A, Backspace = B, X, Y, Q/E = L/R, Z/C = ZL/ZR, frecce = croce, +/-, H = HOME.
    defaultKeys = mapOf(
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
    ),
    maxPlayers = WeYouApi.MAX_PLAYERS,
    playerLabel = { p ->
        when (p) {
            null, -1 -> "Non usato"
            0 -> "Giocatore 1 (GamePad)"
            else -> "Giocatore ${p + 1} (Pro Controller)"
        }
    },
    playersHint = "Giocatore 1 = GamePad (tastiera e pad del telefono compresi), 2-4 = Pro Controller: il gioco deve accettarli.",
    faceHint = "Per posizione: come sul GamePad, il tasto in basso fa B e quello a destra A. Per nome: ogni tasto fa quello scritto sopra (pad Xbox: A fa A).",
    padName = "GamePad",
    guestPad = "wiiu",
)

/**
 * Impostazioni dei comandi di WeYou (pannello 🎮 Comandi): quelle comuni degli emulatori (EmuControls,
 * stesse chiavi di prima nelle preferenze "weyou_controls") più i sensori del GamePad.
 */
object WeYouControls : EmuControls("weyou_controls", WiiUGamePad) {
    /** Sensori del GamePad: GYRO_OFF, GYRO_PHONE (con lo schermo del GamePad aperto sul telefono) o GYRO_CONTROLLER. */
    var gyroSource by mutableStateOf(GYRO_PHONE)
        private set

    const val GYRO_OFF = 0
    const val GYRO_PHONE = 1
    const val GYRO_CONTROLLER = 2

    // Prima era un interruttore ("gyro"): spento = GYRO_OFF.
    override fun loadExtra(p: SharedPreferences) {
        gyroSource = p.getInt("gyro_source", if (p.getBoolean("gyro", true)) GYRO_PHONE else GYRO_OFF)
    }

    override fun saveExtra(e: SharedPreferences.Editor) {
        e.putInt("gyro_source", gyroSource)
    }

    fun changeGyroSource(v: Int) { gyroSource = v; save() }
}

/** Sezione in più del pannello 🎮 Comandi di WeYou: da dove arrivano giroscopio e accelerometro del GamePad. */
@Composable
fun WeYouGyroSection(state: WeYouState) {
    val c = WeYouControls
    EmuSection("Giroscopio")
    Text("Giroscopio e accelerometro del GamePad:", color = Color(0xFFDDE1EA), fontSize = 14.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        EmuPanelChip("Spento", selected = c.gyroSource == WeYouControls.GYRO_OFF) { c.changeGyroSource(WeYouControls.GYRO_OFF); state.gyroChanged() }
        EmuPanelChip("Telefono", selected = c.gyroSource == WeYouControls.GYRO_PHONE) { c.changeGyroSource(WeYouControls.GYRO_PHONE); state.gyroChanged() }
        EmuPanelChip("Controller", selected = c.gyroSource == WeYouControls.GYRO_CONTROLLER) { c.changeGyroSource(WeYouControls.GYRO_CONTROLLER); state.gyroChanged() }
    }
    EmuHint(
        when (c.gyroSource) {
            WeYouControls.GYRO_PHONE -> "Inclinare il telefono: col monitor con lo schermo del GamePad aperto (🎮), sul desktop del telefono sempre."
            WeYouControls.GYRO_CONTROLLER -> state.gyroControllerName?.let { name -> "Sensori di: $name" }
                ?: "Nessun controller del giocatore 1 con giroscopio (Pro Controller e DualSense di solito li hanno)."
            else -> "Niente sensori al gioco."
        },
    )
}
