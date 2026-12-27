package it.brm4t.desktopmode.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Ripartizione dei consumi: costi imparati dall'uso e parti che sommano al totale. */
class EnergyModelTest {

    private fun row(
        i: Int,
        ma: Double,
        tags: Map<String, Int>,
        cpuApp: Long = 0,
        cpuWeb: Long = 0,
        bytes: Long = 0,
        charging: Boolean = false,
        level: Int = 80,
    ) = EnergyRow(i * 60_000L, 60, (ma * 1000 / 60).toLong(), charging, level, 300, cpuApp, cpuWeb, bytes, 0, tags)

    private val isWeb: (String) -> Boolean = { it == "firebrowser" || it.startsWith("web.") }

    /** Telefono finto con costi noti: base 150, touchpad +250, cavo +300, CPU 400 mA per core, AI +900. */
    private fun syntheticDay(seed: Int, minutes: Int = 900): List<EnergyRow> {
        val rnd = Random(seed)
        return (0 until minutes).map { i ->
            val screen = rnd.nextBoolean()
            val cavo = rnd.nextBoolean()
            val ai = rnd.nextInt(5) == 0
            val cpu = rnd.nextLong(0, 40_000)
            val ma = 150.0 + (if (screen) 250.0 else 0.0) + (if (cavo) 300.0 else 0.0) + 400.0 * cpu / 60_000 +
                (if (ai) 900.0 else 0.0) + rnd.nextDouble(-30.0, 30.0)
            val tags = buildMap {
                put(if (screen) "phone:trackpad" else "phone:dark", 60)
                if (cavo) put("cast:cavo", 60)
                if (ai) put("ai:busy", 60)
                put("app:desktop", 60)
            }
            row(i, ma, tags, cpuApp = cpu)
        }
    }

    @Test
    fun costiRitrovatiDaiDati() {
        val m = EnergyModels.fit(syntheticDay(7))
        assertEquals(150.0, m.cost(EnergyModels.BASE), 25.0)
        assertEquals(250.0, m.cost("phone:trackpad"), 25.0)
        assertEquals(300.0, m.cost("cast:cavo"), 25.0)
        assertEquals(400.0, m.cost(EnergyModels.CPU_APP), 40.0)
        assertEquals(900.0, m.cost("ai:busy"), 40.0)
        assertTrue(m.learned("cast:cavo"))
        assertEquals(900.0, m.learnedMinutes, 1e-9)
    }

    @Test
    fun lePartiSommanoAlTotale() {
        val rows = syntheticDay(3, minutes = 300) + row(300, 500.0, mapOf("phone" to 60), charging = true)
        val m = EnergyModels.fit(rows)
        val shares = EnergyModels.attribute(rows, m, isWeb)
        val total = rows.filter { !it.charging }.sumOf { it.usedUah } / 1000.0
        assertEquals(total, shares.values.sumOf { it.usedMah }, 1e-6)
        assertTrue(shares.values.all { it.usedMah >= 0 })
        // Il consumo basale è sempre attivo: i suoi secondi sono tutti quelli a batteria.
        assertEquals(300 * 60.0, shares.getValue(EnergyStats.BASE_TAG).batterySeconds, 1e-9)
    }

    @Test
    fun senzaDatiValgonoIValoriDiPartenza() {
        val m = EnergyModels.fit(emptyList())
        assertEquals(0.0, m.learnedMinutes, 1e-9)
        assertEquals(EnergyModels.priorOf("cast:cavo"), m.cost("cast:cavo"), 1e-9)
        // Anche così la ripartizione torna col totale.
        val r = listOf(row(0, 600.0, mapOf("phone" to 60, "cast:cavo" to 60, "app:files" to 60), cpuApp = 6000))
        val shares = EnergyModels.attribute(r, m, isWeb)
        assertEquals(10.0, shares.values.sumOf { it.usedMah }, 1e-6)
        assertTrue(shares.getValue("app:files").usedMah > 0) // la CPU dell'app va all'app in primo piano
    }

    @Test
    fun funzioniSempreInsiemeNonDannoCostiNegativi() {
        // Come browser e KDE nei dati veri: sempre accesi insieme. Il browser usa CPU di Gecko e rete,
        // KDE niente: la differenza la fanno le misure, e KDE non deve prendere un costo negativo né grande.
        val rnd = Random(5)
        val rows = (0 until 400).map { i ->
            val on = i % 3 != 0
            val web = if (on) rnd.nextLong(5_000, 30_000) else 0
            val bytes = if (on) rnd.nextLong(1_000_000, 30_000_000) else 0
            val ma = 300.0 + 300.0 * web / 60_000 + 40.0 * bytes / 1e7 + rnd.nextDouble(-40.0, 40.0)
            val tags = buildMap {
                put("phone", 60)
                if (on) { put("app:firebrowser", 60); put("kde", 60) } else put("app:desktop", 60)
            }
            row(i, ma, tags, cpuWeb = web, bytes = bytes)
        }
        val m = EnergyModels.fit(rows)
        assertTrue(m.costs.values.all { it >= 0 })
        assertTrue(m.cost("kde") < 40)
        val shares = EnergyModels.attribute(rows, m, isWeb)
        assertTrue(shares.getValue("app:firebrowser").usedMah > 3 * (shares["kde"]?.usedMah ?: 0.0))
    }

    @Test
    fun cpuDelBrowserSenzaAppWebVaInSottofondo() {
        val m = EnergyModels.fit(emptyList())
        val r = listOf(row(0, 600.0, mapOf("phone:dark" to 60, "app:files" to 60), cpuWeb = 30_000))
        val shares = EnergyModels.attribute(r, m, isWeb)
        assertTrue(shares.getValue(EnergyModels.BROWSER_BG).usedMah > 0)
    }

    @Test
    fun righeVecchieEScaricheNonInsegnano() {
        val legacy = row(0, 2000.0, mapOf("cast:cavo" to 60)) // senza stato del telefono
        val low = row(1, 2000.0, mapOf("phone:dark" to 60, "cast:cavo" to 60), level = 12)
        val charging = row(2, -500.0, mapOf("phone:dark" to 60), charging = true)
        val m = EnergyModels.fit(listOf(legacy, low, charging))
        assertEquals(0.0, m.learnedMinutes, 1e-9)
        assertEquals(EnergyModels.priorOf("cast:cavo"), m.cost("cast:cavo"), 1e-9)
    }
}
