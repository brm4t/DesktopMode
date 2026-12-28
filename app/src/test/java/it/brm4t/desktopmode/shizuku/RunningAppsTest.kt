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
    fun uscitaVuota() {
        assertEquals(emptyList<RunningApps.Proc>(), RunningApps.parseMeminfo("niente"))
    }
}
