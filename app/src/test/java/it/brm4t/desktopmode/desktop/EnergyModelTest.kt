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
        assertEquals(900.0, m.learnedMinutes, 1e-9)
    }

    @Test
    fun diCuiSommaAlTotaleDellaVoce() {
        // Touchpad con luminosità e CPU, gioco con CPU: ognuno ricorda da dove arriva il suo consumo.
        val rows = (0 until 200).map { i ->
            row(i, 600.0, mapOf("phone:trackpad" to 60, "app:tondino" to 60, "cast:altro" to 60), cpuApp = 40_000)
                .copy(brightness = 400)
        }
        val shares = EnergyModels.attribute(rows, EnergyModels.fit(rows), isWeb)
        shares.values.forEach { assertEquals(it.usedMah, it.parts.values.sum(), 1e-6) }
        val pad = shares.getValue("phone:trackpad")
        assertTrue((pad.parts[EnergyModels.PART_BRIGHT] ?: 0.0) > 0)
        val game = shares.getValue("app:tondino")
        assertTrue((game.parts[EnergyModels.PART_CPU] ?: 0.0) > 0)
        assertTrue(EnergyModels.PART_BRIGHT !in game.parts) // la luminosità non va alle app
        assertEquals(setOf(EnergyModels.PART_OWN), shares.getValue("cast:altro").parts.keys)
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

    @Test
    fun weyouSenzaCpuDiCemuNonInsegnaAlLucchetto() {
        // Come il 31/12/2026: 40 minuti a ~2 A, lucchetto e WeYou sempre insieme, quasi senza CPU contata.
        val lock = mapOf("phone:locked" to 60, "cast:cavo" to 60, EnergyStats.WEYOU_TAG to 60)
        val old = (0 until 40).map { row(it, 2000.0, lock, cpuApp = 7_000) }
        val m = EnergyModels.fit(old)
        assertEquals(0.0, m.learnedMinutes, 1e-9)
        assertEquals(EnergyModels.priorOf("phone:locked"), m.cost("phone:locked"), 1e-9)
        // Dal giorno della correzione (CPU di Cemu dentro cpu_app) quelle righe insegnano.
        val since = EnergyStats.WEYOU_CPU_SINCE_MS / 60_000L
        val new = (0 until 40).map { row((since + it).toInt(), 2000.0, lock, cpuApp = 180_000) }
        assertEquals(40.0, EnergyModels.fit(new).learnedMinutes, 1e-9)
    }

    @Test
    fun weyouConCpuDiCemuVaAlGiocoENonAlLucchetto() {
        val since = EnergyStats.WEYOU_CPU_SINCE_MS / 60_000L
        val lock = mapOf("phone:locked" to 60, "cast:cavo" to 60, EnergyStats.WEYOU_TAG to 60)
        val rows = (0 until 40).map { row((since + it).toInt(), 2000.0, lock, cpuApp = 180_000) }
        val shares = EnergyModels.attribute(rows, EnergyModels.fit(rows), isWeb)
        val game = shares.getValue(EnergyStats.WEYOU_TAG).usedMah
        val locked = shares.getValue("phone:locked").usedMah
        assertTrue("WeYou $game mAh, lucchetto $locked mAh", game > 5 * locked)
    }

    @Test
    fun cpuDelPluginEmulatore() {
        assertEquals(1500L, EnergyStats.emuCpuDelta(longArrayOf(10, 1000), longArrayOf(10, 2500)))
        // Processo ripartito (nuova partita): conta tutta la CPU del nuovo.
        assertEquals(800L, EnergyStats.emuCpuDelta(longArrayOf(10, 5000), longArrayOf(11, 800)))
        assertEquals(0L, EnergyStats.emuCpuDelta(null, longArrayOf(11, 800)))
    }

    @Test
    fun funCenter2SenzaCpuDiArmsx2NonInsegna() {
        val lock = mapOf("phone:locked" to 60, "cast:cavo" to 60, EnergyStats.FUNCENTER2_TAG to 60)
        val sinceWeYou = EnergyStats.WEYOU_CPU_SINCE_MS / 60_000L
        // Dopo la correzione di WeYou ma prima di quella di FunCenter2: fuori.
        val old = (0 until 40).map { row((sinceWeYou + it).toInt(), 1500.0, lock, cpuApp = 7_000) }
        assertEquals(0.0, EnergyModels.fit(old).learnedMinutes, 1e-9)
        val since = EnergyStats.FUNCENTER2_CPU_SINCE_MS / 60_000L
        val rows = (0 until 40).map { row((since + it).toInt(), 1500.0, lock, cpuApp = 120_000) }
        assertEquals(40.0, EnergyModels.fit(rows).learnedMinutes, 1e-9)
        val shares = EnergyModels.attribute(rows, EnergyModels.fit(rows), isWeb)
        val game = shares.getValue(EnergyStats.FUNCENTER2_TAG).usedMah
        val locked = shares.getValue("phone:locked").usedMah
        assertTrue("FunCenter2 $game mAh, lucchetto $locked mAh", game > 3 * locked)
    }

    @Test
    fun cpuDelBrowserABlocchiSpalmataSuiMinuti() {
        // Come nel CSV del 28/12: 0, 0, 40 s, 0, 0, 135 s col browser aperto; poi un blocco arrivato col
        // browser già chiuso (va ai minuti di prima), una pausa e un blocco isolato.
        val fire = mapOf("phone" to 60, "app:firebrowser" to 60)
        val web = listOf(0L, 0L, 40_000L, 0L, 0L, 135_000L, 0L)
        val rows = web.mapIndexed { i, ms -> row(i, 400.0, fire, cpuWeb = ms) } +
            row(7, 400.0, mapOf("phone" to 60, "app:desktop" to 60), cpuWeb = 16_000) +
            row(20, 400.0, fire, cpuWeb = 30_000) // dopo 12 minuti di pausa: resta suo
        val s = EnergyModels.spreadWebCpu(rows.shuffled(Random(2)))
        assertEquals(
            listOf(13_333L, 13_333L, 13_334L, 45_000L, 45_000L, 45_000L, 16_000L, 0L, 30_000L),
            s.map { it.cpuWebMs },
        )
        assertEquals(rows.sumOf { it.cpuWebMs }, s.sumOf { it.cpuWebMs })
    }

    @Test
    fun luminositaImparataEDataAlloStatoDelTelefono() {
        // Schermo del telefono: +100 mA fissi più 500 mA alla luminosità massima.
        val rnd = Random(11)
        val rows = (0 until 600).map { i ->
            val on = rnd.nextBoolean()
            val b = rnd.nextInt(50, 900)
            val ma = 120.0 + (if (on) 100.0 + 500.0 * b / 1000 else 0.0) + rnd.nextDouble(-20.0, 20.0)
            row(i, ma, mapOf((if (on) "phone" else "phone:dark") to 60)).copy(brightness = if (on) b else -1)
        }
        val m = EnergyModels.fit(rows)
        // Schermo e luminosità sono sempre accesi insieme: a dividerli è solo quanto varia la luminosità,
        // quindi la stima è meno precisa delle altre.
        assertEquals(500.0, m.cost(EnergyModels.BRIGHT), 70.0)
        assertEquals(100.0, m.cost("phone"), 40.0)
        val shares = EnergyModels.attribute(rows, m, isWeb)
        assertTrue(EnergyModels.BRIGHT !in shares) // va allo schermo, non è una riga a sé
        val total = rows.sumOf { it.usedUah } / 1000.0
        assertEquals(total, shares.values.sumOf { it.usedMah }, 1e-6)
    }
}
