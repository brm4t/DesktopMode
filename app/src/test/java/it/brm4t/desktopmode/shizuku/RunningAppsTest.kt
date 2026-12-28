package it.brm4t.desktopmode.shizuku

import org.junit.Assert.assertEquals
import org.junit.Test

/** Lettura dell'uscita di `dumpsys meminfo` (app Attività → Processi). */
class RunningAppsTest {

    private val output = """
        Applications Memory Usage (in Kilobytes):
        Uptime: 123 Realtime: 456

        Total PSS by process:
            512,300K: it.brm4t.desktopmode (pid 1234 / activities)
            210,000K: it.brm4t.desktopmode:tab12 (pid 2345)
             90,500K: com.android.systemui (pid 999)
              1.024K: com.esempio.app (pid 777)
             50,000K: it.brm4t.desktopmode (pid 1234 / activities)

        Total RSS by process:
            900,000K: com.android.systemui (pid 999)
    """.trimIndent()

    @Test
    fun sommaPerPacchettoEOrdina() {
        val list = RunningApps.parseMeminfo(output)
        assertEquals(listOf("it.brm4t.desktopmode", "com.android.systemui", "com.esempio.app"), list.map { it.packageName })
        val own = list[0]
        // Il pid ripetuto conta una volta sola; i processi restano separati per nome.
        assertEquals(722_300L, own.memoryKb)
        assertEquals(mapOf("it.brm4t.desktopmode" to 512_300L, "it.brm4t.desktopmode:tab12" to 210_000L), own.processes)
        // Separatore delle migliaia col punto (alcune lingue).
        assertEquals(1_024L, list[2].memoryKb)
    }

    @Test
    fun soloRssQuandoManca() {
        val rss = "Total RSS by process:\n    300K: com.a (pid 1)\n\nAltro"
        assertEquals(listOf(300L), RunningApps.parseMeminfo(rss).map { it.memoryKb })
    }

    @Test
    fun cpuSommataPerPacchetto() {
        val cpu = """
            CPU usage from 61234ms to 1234ms ago (2026-12-28 10:00:00 to 2026-12-28 10:01:00):
              12% 1234/it.brm4t.desktopmode: 8% user + 4% kernel / faults: 100 minor
              5.5% 2345/it.brm4t.desktopmode:tab12: 4% user + 1.5% kernel
              3% 999/com.android.systemui: 2% user + 1% kernel
              0,5% 345/kswapd0: 0% user + 0.5% kernel
            34% TOTAL: 20% user + 14% kernel
        """.trimIndent()
        val map = RunningApps.parseCpuinfo(cpu)
        assertEquals(17.5f, map.getValue("it.brm4t.desktopmode"), 0.001f)
        assertEquals(3f, map.getValue("com.android.systemui"), 0.001f)
        assertEquals(0.5f, map.getValue("kswapd0"), 0.001f)
        assertEquals(3, map.size)
    }

    @Test
    fun uscitaVuota() {
        assertEquals(emptyList<RunningApps.Proc>(), RunningApps.parseMeminfo("niente"))
    }
}
