package it.brm4t.desktopmode.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Statistiche dei consumi: formato del file, totali, sessioni, etichette (la ripartizione è in EnergyModelTest). */
class EnergyStatsTest {

    private fun row(
        start: Long,
        uah: Long = 10_000,
        charging: Boolean = false,
        tags: Map<String, Int> = emptyMap(),
        dur: Int = 60,
        cpuApp: Long = 0,
    ) = EnergyRow(start, dur, uah, charging, 80, 300, cpuApp, 0, 0, 0, tags)

    @Test
    fun rigaAndataERitorno() {
        val r = EnergyRow(1_766_740_000_000, 61, 9_500, true, 77, 312, 1200, 340, 5000, 700,
            mapOf("cast:cavo" to 61, "app:firebrowser" to 40))
        assertEquals(r, EnergyRow.decode(r.encode()))
        val noTags = r.copy(tags = emptyMap())
        assertEquals(noTags, EnergyRow.decode(noTags.encode()))
        val lit = r.copy(brightness = 176)
        assertEquals(lit, EnergyRow.decode(lit.encode()))
        // Le etichette di Sunflower (con i due punti) passano dal file intatte.
        val sun = r.copy(tags = mapOf(EnergyStats.SUNFLOWER_FULL to 60, EnergyStats.SUNFLOWER_WINDOW to 1))
        assertEquals(sun, EnergyRow.decode(sun.encode()))
    }

    @Test
    fun pluginDiSunflower() {
        // pid, CPU ms, ricevuti, inviati
        val b = longArrayOf(100, 5_000, 1_000_000, 50_000)
        assertEquals(listOf(2_000L, 9_000_000L, 20_000L),
            EnergyStats.pluginDelta(b, longArrayOf(100, 7_000, 10_000_000, 70_000)).toList())
        // Plugin ripartito: la CPU riparte da zero, la rete (dell'uid) no.
        assertEquals(listOf(300L, 1_000L, 0L),
            EnergyStats.pluginDelta(b, longArrayOf(200, 300, 1_001_000, 50_000)).toList())
        // Collegato a un solo capo del minuto: non si sa, zero.
        assertEquals(listOf(0L, 0L, 0L), EnergyStats.pluginDelta(null, b).toList())
        assertEquals(listOf(0L, 0L, 0L), EnergyStats.pluginDelta(b, null).toList())
        assertEquals("Sunflower a schermo intero", EnergyStats.label(EnergyStats.SUNFLOWER_FULL) { it })
        assertEquals("Sunflower in finestra", EnergyStats.label(EnergyStats.SUNFLOWER_WINDOW) { it })
    }

    @Test
    fun righeSenzaLuminositaSiLeggonoAncora() {
        // Formato di prima del 28/12/2026: 11 campi.
        val old = EnergyRow.decode("1000;60;5000;0;80;300;10;0;0;0;phone=60")!!
        assertEquals(-1, old.brightness)
        assertNull(old.brightnessFraction)
    }

    @Test
    fun righeRovinateSiSaltano() {
        assertNull(EnergyRow.decode(""))
        assertNull(EnergyRow.decode("1;60;100"))
        assertNull(EnergyRow.decode("x;60;1;0;1;1;1;1;1;1;"))
        assertNull(EnergyRow.decode("1;0;1;0;1;1;1;1;1;1;")) // durata zero
    }

    @Test
    fun separatoriTolti() {
        assertEquals("a_b_c_d", EnergyRow.cleanTag("a;b|c=d"))
    }

    @Test
    fun milliampereDelMinuto() {
        // 10 mAh in un minuto = 600 mA.
        assertEquals(600.0, row(0).milliAmps, 1e-9)
    }

    @Test
    fun iMinutiInCaricaNonContanoPerIMilliampere() {
        val rows = listOf(
            row(0, uah = 10_000, tags = mapOf("cast:cavo" to 60)),
            row(60_000, uah = -20_000, charging = true, tags = mapOf("cast:cavo" to 60)),
        )
        val s = EnergyStats.summarize(rows)
        assertEquals(120, s.seconds)
        assertEquals(60, s.batterySeconds)
        assertEquals(10.0, s.usedMah, 1e-9)
        assertEquals(600.0, s.avgMilliAmps!!, 1e-9)
        val cavo = s.tags.single { it.tag == "cast:cavo" }
        assertEquals(120.0, cavo.seconds, 1e-9)
        assertEquals(60.0, cavo.batterySeconds, 1e-9)
        assertEquals(600.0, cavo.avgMilliAmps!!, 1e-9)
    }

    @Test
    fun quoteDelMinutoPerFunzione() {
        // Browser attivo metà minuto: gli va metà dei mAh e metà della CPU.
        val s = EnergyStats.summarize(listOf(row(0, uah = 12_000, cpuApp = 1000, tags = mapOf("app:firebrowser" to 30))))
        val b = s.tags.single()
        assertEquals(6.0, b.usedMah, 1e-9)
        assertEquals(500.0, b.cpuMs, 1e-9)
        assertNull(b.avgMilliAmps) // solo 30 s a batteria: troppo poco
    }

    @Test
    fun sessioniDivisePerPause() {
        val rows = listOf(
            row(0), row(60_000), row(120_000 + 2 * 60_000), // pausa di 2 min: stessa sessione
            row(10 * 60_000 + 3 * 60_000 + 1), // pausa di più di 3 min: nuova
        )
        val s = EnergyStats.sessions(rows.shuffled(Random(1)))
        assertEquals(listOf(3, 1), s.map { it.size })
    }

    @Test
    fun sessioneNuovaSeCambiaIlCollegamento() {
        val m = { s: Int -> mapOf("cast:miracast" to s, "phone" to 60) }
        val rows = listOf(
            row(0, tags = mapOf("phone" to 60)), // solo telefono: si unisce a quello che viene dopo
            row(60_000, tags = m(60)),
            row(120_000, tags = mapOf("phone" to 60)), // pausa dal monitor: stessa sessione
            row(180_000, tags = m(60)),
            row(240_000, tags = mapOf("cast:miracast" to 20, "cast:cavo" to 40)), // passaggio: vince il cavo
            row(300_000, tags = mapOf("cast:cavo" to 60)),
            row(360_000, tags = mapOf("web" to 60)),
        )
        assertEquals(listOf(4, 2, 1), EnergyStats.sessions(rows).map { it.size })
    }

    @Test
    fun statoDelTelefono() {
        assertTrue(EnergyStats.hasPhoneState(row(0, tags = mapOf("phone:dark" to 60))))
        assertTrue(EnergyStats.hasPhoneState(row(0, tags = mapOf("phone" to 60))))
        // Righe di prima del 27/12/2026: col monitor e senza etichetta del telefono non si sa cosa faceva.
        assertTrue(!EnergyStats.hasPhoneState(row(0, tags = mapOf("cast:cavo" to 60))))
    }

    @Test
    fun schermoDelBrowserNonPiuContatoDueVolte() {
        val old = row(0, tags = mapOf("web" to 60, "cast:altro" to 60, "app:desktop" to 60))
        assertEquals(mapOf("web" to 60, "app:desktop" to 60), EnergyStats.fixLegacyTags(old).tags)
        val monitor = row(0, tags = mapOf("cast:altro" to 60))
        assertEquals(monitor, EnergyStats.fixLegacyTags(monitor))
    }

    @Test
    fun csvConEtichetteLeggibili() {
        val csv = EnergyStats.toCsv(
            listOf(row(0, uah = 1_500, tags = mapOf("app:kart" to 60))),
            time = { "ora" },
            label = { EnergyStats.label(it) { id -> if (id == "kart") "Curva" else id } },
        )
        val lines = csv.trim().lines()
        assertEquals(2, lines.size)
        assertEquals("ora;60;1,500;no;80;30,0;0;0;0;0;Curva 60s;", lines[1])
        val lit = EnergyStats.toCsv(listOf(row(0).copy(brightness = 176)), { "ora" }, { it }).trim().lines()[1]
        assertTrue(lit.endsWith(";17,6"))
    }

    @Test
    fun sessioneNuovaDalDesktopSulTelefonoAlMonitor() {
        val phone = mapOf("phone:desktop" to 60, "app:tasks" to 60)
        val launcher = mapOf("phone" to 60)
        val cast = mapOf("phone:trackpad" to 60, "cast:altro" to 60)
        val rows = listOf(phone, launcher, phone, cast, cast, phone).mapIndexed { i, t -> row(i * 60_000L, tags = t) }
        assertEquals(listOf(3, 2, 1), EnergyStats.sessions(rows).map { it.size })
        // Desktop sul telefono e nel browser insieme: conta sempre il browser, senza saltare dall'uno all'altro.
        assertEquals("web", EnergyStats.connection(mapOf("phone:desktop" to 1, "web" to 1)))
        assertNull(EnergyStats.connection(launcher))
    }

    @Test
    fun batteriaScesaMentreNonSiRegistrava() {
        val min = 60_000L
        fun r(start: Long, level: Int, charging: Boolean = false) =
            EnergyRow(start * min, 60, 40_000, charging, level, 300, 0, 0, 0, 0, emptyMap())
        // 90% → un'ora di buco → 80% alla fine di una riga che ha usato 1 punto (40 mAh su 4000).
        val u = EnergyStats.unrecorded(listOf(r(0, 90), r(61, 80)), 0, Long.MAX_VALUE, 4000.0)!!
        assertEquals(3600L, u.seconds)
        assertEquals(9.0, u.percent, 1e-9)
        // Righe di fila, buchi in carica, livello salito o capacità ignota: niente.
        assertNull(EnergyStats.unrecorded(listOf(r(0, 90), r(1, 89)), 0, Long.MAX_VALUE, 4000.0))
        assertNull(EnergyStats.unrecorded(listOf(r(0, 90), r(61, 80, charging = true)), 0, Long.MAX_VALUE, 4000.0))
        assertNull(EnergyStats.unrecorded(listOf(r(0, 50), r(61, 80)), 0, Long.MAX_VALUE, 4000.0))
        assertNull(EnergyStats.unrecorded(listOf(r(0, 90), r(61, 80)), 0, Long.MAX_VALUE, 0.0))
    }
}
