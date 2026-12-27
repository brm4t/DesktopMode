package it.brm4t.desktopmode.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Statistiche dei consumi: formato del file, totali, sessioni, stima del costo aggiuntivo. */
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
    fun costoAggiuntivoRitrovato() {
        // Telefono finto: base 400 mA, il cavo aggiunge 300, il browser (rispetto al desktop vuoto) 200, KDE 15.
        val rnd = Random(7)
        val rows = (0 until 600).map { i ->
            val cavo = rnd.nextBoolean()
            val browser = if (cavo) rnd.nextInt(0, 61) else 0
            val kde = rnd.nextInt(0, 2) * 60
            val ma = 400.0 + (if (cavo) 300.0 else 0.0) + 200.0 * browser / 60 + 15.0 * kde / 60 + rnd.nextDouble(-40.0, 40.0)
            val tags = buildMap {
                if (cavo) {
                    put("cast:cavo", 60)
                    if (browser > 0) put("app:firebrowser", browser)
                    if (browser < 60) put("app:desktop", 60 - browser)
                }
                if (kde > 0) put("kde", kde)
            }
            row(i * 60_000L, uah = (ma * 1000 / 60).toLong(), tags = tags)
        }
        val extra = EnergyStats.extraCosts(rows)
        assertEquals(300.0, extra.getValue("cast:cavo").ma, 15.0)
        assertEquals(200.0, extra.getValue("app:firebrowser").ma, 15.0)
        assertEquals(15.0, extra.getValue("kde").ma, 10.0)
        assertTrue("il desktop vuoto è il riferimento", "app:desktop" !in extra)
        // Con tanti dati e funzioni indipendenti le stime grandi sono sicure, e il margine contiene il valore vero.
        assertTrue(!extra.getValue("cast:cavo").uncertain)
        assertTrue(!extra.getValue("app:firebrowser").uncertain)
        assertTrue(extra.getValue("cast:cavo").marginMa < 30)
    }

    @Test
    fun funzioniSempreInsiemeDannoDatiInsufficienti() {
        // Come browser e KDE nei dati veri: quasi sempre accesi insieme, un minuto a testa da soli.
        // Insieme costano +300 mA, ma come dividerli non si sa: il margine deve essere più grande della stima.
        val rnd = Random(3)
        val rows = (0 until 200).map { i ->
            val both = i in 50 until 110
            val webOnly = i == 110
            val kdeOnly = i == 111
            val tags = buildMap {
                if (both || webOnly) put("web", 60)
                if (both || kdeOnly) put("kde", 60)
            }
            val ma = 300.0 + (if (both) 300.0 else if (webOnly || kdeOnly) 150.0 else 0.0) + rnd.nextDouble(-120.0, 120.0)
            row(i * 60_000L, uah = (ma * 1000 / 60).toLong(), tags = tags)
        }
        val extra = EnergyStats.extraCosts(rows)
        assertTrue(extra.getValue("web").uncertain || extra.getValue("kde").uncertain)
    }

    @Test
    fun costoAggiuntivoSenzaDatiBastanti() {
        // Pochi minuti, o funzione sempre accesa (non c'è il confronto): niente stima.
        assertTrue(EnergyStats.extraCosts((0 until 20).map { row(it * 60_000L, tags = mapOf("kde" to 60)) }).isEmpty())
        assertTrue(EnergyStats.extraCosts((0 until 200).map { row(it * 60_000L, tags = mapOf("kde" to 60)) }).isEmpty())
        // In carica non conta.
        assertTrue(EnergyStats.extraCosts((0 until 200).map { row(it * 60_000L, charging = true, tags = mapOf("kde" to it % 2 * 60)) }).isEmpty())
    }

    @Test
    fun minutiABatteriaQuasiScaricaFuoriDallaStima() {
        // KDE non costa niente, ma i suoi minuti sotto il 20% consumano il triplo: non devono contare.
        val rows = (0 until 200).map { i ->
            val kde = i % 2 == 0
            val low = kde && i % 4 == 0
            row(i * 60_000L, uah = if (low) 30_000 else 10_000, tags = if (kde) mapOf("kde" to 60) else emptyMap())
                .copy(level = if (low) 15 else 60)
        }
        assertEquals(0.0, EnergyStats.extraCosts(rows).getValue("kde").ma, 1.0)
        // Livello sconosciuto: le righe restano, e allora KDE sembra costare (+600 mA in media).
        assertEquals(600.0, EnergyStats.extraCosts(rows.map { it.copy(level = -1) }).getValue("kde").ma, 30.0)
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
        assertEquals("ora;60;1,500;no;80;30,0;0;0;0;0;Curva 60s", lines[1])
    }
}
