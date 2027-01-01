package it.brm4t.desktopmode.presentation.emu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EmuGuestSeatsTest {
    @Test
    fun ilPrimoGiocatoreNonVaMaiAgliAmici() {
        assertEquals(mapOf(1 to 1, 2 to 2, 3 to 3), EmuGuestSeats.assign(listOf(1, 2, 3), emptySet(), 4, emptyMap()))
    }

    @Test
    fun saltaIGiocatoriDeiController() {
        // WeYou: controller esterno sul giocatore 2 (indice 1): gli amici prendono 3 e 4.
        assertEquals(mapOf(1 to 2, 2 to 3), EmuGuestSeats.assign(listOf(1, 2), setOf(0, 1), 4, emptyMap()))
    }

    @Test
    fun senzaGiocatoriLiberiSiAspetta() {
        // FunCenter2 con un controller sulla seconda porta: nessun posto.
        assertEquals(emptyMap<Int, Int>(), EmuGuestSeats.assign(listOf(1), setOf(1), 2, emptyMap()))
        // Tre amici e due giocatori liberi: il terzo aspetta.
        val r = EmuGuestSeats.assign(listOf(1, 2, 3), setOf(1), 4, emptyMap())
        assertEquals(mapOf(1 to 2, 2 to 3), r)
        assertNull(r[3])
    }

    @Test
    fun chiRientraRitrovaIlSuoGiocatore() {
        // Il posto 2 aveva il giocatore 1; il posto 1 (arrivato dopo) aveva il 3: restano così.
        assertEquals(mapOf(1 to 3, 2 to 1), EmuGuestSeats.assign(listOf(1, 2), emptySet(), 4, mapOf(1 to 3, 2 to 1)))
    }

    @Test
    fun vinceIlController() {
        // Un controller arriva sul giocatore dell'amico del posto 1: l'amico passa al primo libero.
        assertEquals(mapOf(1 to 2, 2 to 3), EmuGuestSeats.assign(listOf(1, 2), setOf(1), 4, mapOf(1 to 1, 2 to 3)))
        // Niente di libero: aspetta (e il controller tiene il suo giocatore).
        assertEquals(emptyMap<Int, Int>(), EmuGuestSeats.assign(listOf(1), setOf(1), 2, mapOf(1 to 1)))
    }

    @Test
    fun unGiocatoreLiberatoTornaDisponibile() {
        // Il posto 1 se n'è andato: il posto 3 in attesa prende il suo giocatore.
        assertEquals(mapOf(2 to 2, 3 to 1), EmuGuestSeats.assign(listOf(2, 3), emptySet(), 3, mapOf(1 to 1, 2 to 2)))
    }

    @Test
    fun assegnazioniFuoriDalliIntervalloSiRifanno() {
        assertEquals(mapOf(1 to 1), EmuGuestSeats.assign(listOf(1), emptySet(), 2, mapOf(1 to 5)))
        assertEquals(mapOf(1 to 1), EmuGuestSeats.assign(listOf(1), emptySet(), 2, mapOf(1 to 0)))
    }

    @Test
    fun letturaDeiComandi() {
        val d = byteArrayOf(5, 0x81.toByte(), 0x01, 0x01, 127, -127, 0, 64)
        val i = EmuGuestSeats.parse(d)!!
        assertEquals(0x010181, i.buttons)
        assertEquals(1f, i.lx, 0f)
        assertEquals(-1f, i.ly, 0f)
        assertEquals(0f, i.rx, 0f)
        assertEquals(64 / 127f, i.ry, 0.0001f)
        // -128 non deve uscire da -1.
        assertEquals(-1f, EmuGuestSeats.parse(byteArrayOf(5, 0, 0, 0, -128, 0, 0, 0))!!.lx, 0f)
        assertNull(EmuGuestSeats.parse(byteArrayOf(2, 0, 0, 0)))
        assertNull(EmuGuestSeats.parse(byteArrayOf(5, 0, 0, 0, 0, 0, 0)))
    }
}
