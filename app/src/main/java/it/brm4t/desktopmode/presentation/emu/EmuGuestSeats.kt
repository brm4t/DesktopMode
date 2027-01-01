package it.brm4t.desktopmode.presentation.emu

/**
 * Giocatori degli amici (👥 Amici): parte pura, testata in EmuGuestSeatsTest.
 *
 * Il giocatore 0 è sempre di chi ha il telefono (tastiera, pad sullo schermo, controller interni) e non
 * va mai a un amico. Gli altri vanno prima ai controller fisici: se un controller arriva sul giocatore
 * di un amico vince il controller e l'amico passa a un altro giocatore libero (o aspetta).
 */
internal object EmuGuestSeats {
    /**
     * Giocatore per ogni posto della festa.
     * [seats] = posti degli amici seduti (anche quelli scollegati da poco, a cui la festa tiene il posto:
     * così chi rientra ritrova il suo giocatore); [busy] = giocatori usati dai controller fisici;
     * [previous] = assegnazione di prima. Chi ha già un giocatore ancora libero lo tiene; gli altri
     * prendono il primo libero in ordine di posto. Un posto senza giocatore non è nella mappa (aspetta).
     */
    fun assign(seats: Collection<Int>, busy: Set<Int>, maxPlayers: Int, previous: Map<Int, Int>): Map<Int, Int> {
        val ordered = seats.distinct().sorted()
        val taken = HashSet<Int>(busy).apply { add(0) }
        val result = LinkedHashMap<Int, Int>()
        for (s in ordered) {
            val p = previous[s] ?: continue
            if (p in 1 until maxPlayers && p !in taken) {
                result[s] = p
                taken.add(p)
            }
        }
        for (s in ordered) {
            if (s in result) continue
            val p = (1 until maxPlayers).firstOrNull { it !in taken } ?: continue
            result[s] = p
            taken.add(p)
        }
        return result
    }

    /** Comandi di un amico dal pad nel browser: tasti (bit = ordinale di PadControl) e levette -1..1 (Y in basso). */
    class Input(val buttons: Int, val lx: Float, val ly: Float, val rx: Float, val ry: Float)

    /** Tipo del messaggio binario del pad degli emulatori (quello generico delle mini-app è 2). */
    const val INPUT_TYPE: Byte = 5

    /**
     * Legge il messaggio binario di emu-pad.html: [5, tasti (3 byte, il primo è il meno significativo),
     * lx, ly, rx, ry] con le levette da -127 a 127. null = non è un messaggio del pad.
     */
    fun parse(data: ByteArray): Input? {
        if (data.size < 8 || data[0] != INPUT_TYPE) return null
        val buttons = (data[1].toInt() and 0xff) or ((data[2].toInt() and 0xff) shl 8) or ((data[3].toInt() and 0xff) shl 16)
        fun axis(b: Byte) = (b.toInt().coerceIn(-127, 127)) / 127f
        return Input(buttons, axis(data[4]), axis(data[5]), axis(data[6]), axis(data[7]))
    }
}
