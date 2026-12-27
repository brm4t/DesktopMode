package it.brm4t.desktopmode.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** RAM dell'app divisa per funzione. */
class AppMemoryTest {
    private val pkg = "it.brm4t.desktopmode"

    @Test
    fun processiRiconosciutiDalNome() {
        assertEquals(AppMemory.Part.WEB_PAGES, AppMemory.partOf(pkg, "$pkg:tab12"))
        assertEquals(AppMemory.Part.WEB_PAGES, AppMemory.partOf(pkg, "$pkg:isolatedTab3:org.mozilla.gecko.process.Servizio"))
        assertEquals(AppMemory.Part.WEB_GPU, AppMemory.partOf(pkg, "$pkg:gpu"))
        assertEquals(AppMemory.Part.WEB_MEDIA, AppMemory.partOf(pkg, "$pkg:utility"))
        assertEquals(AppMemory.Part.WEB_OTHER, AppMemory.partOf(pkg, "$pkg:socket"))
        assertEquals(AppMemory.Part.SHELL, AppMemory.partOf(pkg, "$pkg:shell"))
        assertNull(AppMemory.partOf(pkg, pkg))
        assertNull(AppMemory.partOf(pkg, "altra.app:tab1"))
    }

    @Test
    fun leVociSommanoAlTotale() {
        val s = AppMemory.split(pkg, 3_000, 2_200, mapOf("$pkg:tab1" to 300L, "$pkg:tab2" to 200L, "$pkg:gpu" to 100L))
        assertEquals(3_600L, s.sumOf { it.second })
        assertEquals(AppMemory.Part.AI to 2_200L, s.first())
        assertEquals(500L, s.first { it.first == AppMemory.Part.WEB_PAGES }.second)
        assertEquals(800L, s.first { it.first == AppMemory.Part.MAIN }.second)
    }

    @Test
    fun modelloTagliatoAQuelloCheCe() {
        val s = AppMemory.split(pkg, 1_000, 5_000, emptyMap())
        assertEquals(listOf(AppMemory.Part.AI to 1_000L), s)
        assertEquals(listOf(AppMemory.Part.MAIN to 1_000L), AppMemory.split(pkg, 1_000, 0, emptyMap()))
    }
}
