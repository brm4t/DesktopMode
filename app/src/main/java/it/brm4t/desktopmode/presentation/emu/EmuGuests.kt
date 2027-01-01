package it.brm4t.desktopmode.presentation.emu

import android.content.Context
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import it.brm4t.desktopmode.presentation.PadControl
import it.brm4t.desktopmode.web.Party
import it.brm4t.desktopmode.web.PartyHost
import it.brm4t.desktopmode.web.PartyPlayer
import org.json.JSONObject

/**
 * Emulatore che accetta gli amici come controller (👥 Amici): lo implementano EmuState e WeYouState.
 * Tutto dal thread principale.
 */
interface EmuGuestConsole {
    /** Nome dell'emulatore (pagina degli amici, errori). */
    val guestTitle: String
    /** Pad da mostrare agli amici: "wiiu" (Pro Controller) o "ps2" (DualShock 2). */
    val guestPad: String
    val guestMaxPlayers: Int
    /** Controller fisici collegati per giocatore (nome del controller): quei giocatori non vanno agli amici. */
    fun guestControllers(): Map<Int, String>
    /** Comandi di un amico: tasti nella posizione del pad Xbox, levette -1..1 con Y positiva in basso. */
    fun guestInput(player: Int, pressed: Set<PadControl>, lx: Float, ly: Float, rx: Float, ry: Float)
    /** L'amico del giocatore [player] non c'è più (o ha cambiato giocatore): si rilascia tutto. */
    fun guestRelease(player: Int)
    fun showHint(text: String)
}

/**
 * Amici che fanno da controller ai giocatori liberi dell'emulatore, dal browser del loro telefono.
 * Usa la festa della rete locale (web/Party: QR, posti, nomi, ricollegamento, posto tenuto un minuto)
 * con una pagina sua (assets/party/emu-pad.html): i posti della festa diventano giocatori con
 * [EmuGuestSeats.assign]. Si apre col pulsante 👥 Amici e finisce quando si chiude il gioco.
 */
class EmuGuests(context: Context, private val console: EmuGuestConsole) : PartyHost {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    /** Riquadro col QR aperto (sul monitor e sul telefono). */
    var panelOpen by mutableStateOf(false)
        private set

    /** Festa aperta per questo emulatore. */
    var active by mutableStateOf(false)
        private set

    /** Motivo per cui la festa non si è aperta (usata da un altro gioco). */
    var error by mutableStateOf<String?>(null)
        private set

    /** Posto della festa → giocatore (0-based). I posti senza giocatore aspettano. */
    var assigned by mutableStateOf<Map<Int, Int>>(emptyMap())
        private set

    /** Controller fisici per giocatore (per l'elenco del riquadro). */
    var controllers by mutableStateOf<Map<Int, String>>(emptyMap())
        private set

    /** Giocatori della console (per il riquadro). */
    val maxPlayers: Int get() = console.guestMaxPlayers

    /** Amici seduti (anche scollegati da poco). */
    val players: List<PartyPlayer> get() = Party.playersOf(this)

    /** Amici collegati adesso (il numero sul pulsante). */
    val connectedCount: Int get() = if (active) players.count { it.connected } else 0

    /** Ultima vibrazione mandata a ogni posto (per non ripetere sempre la stessa). */
    private val lastRumble = HashMap<Int, Boolean>()

    /** Amici collegati o no all'ultimo giro (per l'avviso "scollegato" / "è tornato"). */
    private val wasConnected = HashMap<Int, Boolean>()

    private val deviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = refresh()
        override fun onInputDeviceRemoved(deviceId: Int) = refresh()
        override fun onInputDeviceChanged(deviceId: Int) = Unit
    }

    fun toggle() {
        if (panelOpen) {
            panelOpen = false
            return
        }
        panelOpen = true
        if (!active) start()
    }

    fun closePanel() {
        panelOpen = false
    }

    private fun start() {
        // Party.start passa da sola la festa a un host della stesso tipo: con WeYou e FunCenter2 aperti
        // insieme il primo resterebbe convinto di averla. Qui si dice di chiuderla, come per gli altri giochi.
        val other = Party.owner
        if (Party.active && other is EmuGuests && other !== this) {
            error = "Il collegamento per gli amici è già usato da «${other.title}»: chiudilo e riprova"
            return
        }
        val e = Party.start(appContext, this)
        error = e
        if (e != null) return
        active = true
        runCatching { appContext.getSystemService(InputManager::class.java)?.registerInputDeviceListener(deviceListener, main) }
        refresh()
    }

    /** Fine partita o finestra chiusa: gli amici vedono "festa finita", i loro tasti si rilasciano. */
    fun stop() {
        panelOpen = false
        error = null
        if (!active) return
        active = false
        runCatching { appContext.getSystemService(InputManager::class.java)?.unregisterInputDeviceListener(deviceListener) }
        assigned.values.forEach { console.guestRelease(it) }
        assigned = emptyMap()
        lastRumble.clear()
        wasConnected.clear()
        Party.stop(this)
    }

    /**
     * Rifà i giocatori: controller collegati o scollegati, giocatori cambiati nel pannello Comandi,
     * amici entrati o usciti. Chi cambia giocatore (o lo perde) viene rilasciato e avvisato.
     */
    fun refresh() {
        if (!active) return
        val ctrl = console.guestControllers()
        controllers = ctrl
        val seated = players
        val old = assigned
        val now = EmuGuestSeats.assign(seated.map { it.seat }, ctrl.keys, console.guestMaxPlayers, old)
        for ((seat, p) in old) if (now[seat] != p) console.guestRelease(p)
        // Scollegati (la festa tiene il posto un minuto): il giocatore resta loro ma senza tasti premuti.
        for (pl in seated) if (!pl.connected) now[pl.seat]?.let { console.guestRelease(it) }
        assigned = now
        for (pl in seated) {
            val p = now[pl.seat]
            val was = wasConnected.put(pl.seat, pl.connected)
            if (was != null && was != pl.connected && p == old[pl.seat]) {
                console.showHint(if (pl.connected) "👥 ${pl.name} è tornato" else "👥 ${pl.name} scollegato" + (p?.let { ": Giocatore ${it + 1} tenuto per un minuto" } ?: ""))
            }
            if (p != old[pl.seat]) {
                Party.send(pl.seat, padMessage(pl.seat))
                if (pl.connected) console.showHint(if (p != null) "👥 ${pl.name} → Giocatore ${p + 1}" else "👥 ${pl.name} aspetta un giocatore libero")
            }
        }
    }

    /**
     * Messaggio per il pad dell'amico: che pad mostrare, con quale giocatore (0 = aspetta) e il gioco in
     * corso (la pagina ricorda i tasti nascosti per gioco; la festa finisce col gioco, quindi non cambia).
     * Il gioco c'è per gli emulatori su EmuState; WeYouState non lo dà ancora (la pagina usa la console).
     */
    private fun padMessage(seat: Int): String {
        val p = assigned[seat]
        val game = (console as? EmuState<*>)?.current?.name.orEmpty()
        return JSONObject().put("t", "emu").put("pad", console.guestPad).put("title", console.guestTitle)
            .put("game", game).put("player", p?.plus(1) ?: 0).put("color", playerColor(p)).toString()
    }

    /** Vibrazione del giocatore [player] (motori 0-65535): al pad dell'amico che lo usa. */
    fun rumble(player: Int, low: Int, high: Int, durationMs: Long) {
        if (!active) return
        val seat = assigned.entries.firstOrNull { it.value == player }?.key ?: return
        val on = low > 0 || high > 0
        // Solo i cambi acceso/spento (il telefono non regola la forza): niente fiume di messaggi.
        if (lastRumble[seat] == on && durationMs == 0L) return
        lastRumble[seat] = on
        Party.send(seat, """{"t":"rumble","on":$on,"ms":$durationMs}""")
    }

    // ------------------------------------------------------------------ PartyHost

    override val page: String get() = "emu-pad.html"
    override val title: String get() = console.guestTitle
    override val seats: Int get() = (console.guestMaxPlayers - 1).coerceIn(1, Party.MAX_SEATS)
    override fun seatColor(seat: Int): String = if (seat == 0) playerColor(0) else playerColor(assigned[seat])

    /** Thread del server: si passa al thread principale (i tasti vanno al plugin da lì, in ordine). */
    override fun onInput(seat: Int, data: ByteArray) {
        val input = EmuGuestSeats.parse(data) ?: return
        main.post {
            if (!active) return@post
            val p = assigned[seat] ?: return@post
            val controls = PadControl.entries.filterTo(HashSet()) { input.buttons and (1 shl it.ordinal) != 0 }
            console.guestInput(p, controls, input.lx, input.ly, input.rx, input.ry)
        }
    }

    override fun onSeatFreed(seat: Int) {
        assigned[seat]?.let { console.guestRelease(it) }
        lastRumble.remove(seat)
        wasConnected.remove(seat)
    }

    override fun onPlayers(players: List<PartyPlayer>) {
        val before = assigned
        refresh()
        // Uscita di un amico (posto liberato): l'avviso, come per chi entra.
        for ((seat, _) in before) if (seat !in assigned && players.none { it.seat == seat }) console.showHint("👥 Un amico è uscito")
    }

    override fun welcomeMessages(seat: Int): List<String> = listOf(padMessage(seat))

    companion object {
        private val COLORS = listOf("#60A5FA", "#F87171", "#4ADE80", "#FACC15")

        fun playerColor(player: Int?): String = player?.let { COLORS[it % COLORS.size] } ?: "#888888"
    }
}
