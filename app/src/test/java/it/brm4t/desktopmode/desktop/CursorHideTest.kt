package it.brm4t.desktopmode.desktop

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Puntatore nascosto sopra i video: quando sparisce e quando no. */
class CursorHideTest {
    private val nothing = CursorSpot()
    private val fullscreen = CursorSpot(immersive = true)
    private val video = CursorSpot(playingVideo = true)
    private val pageNone = CursorSpot(pageHidesPointer = true)

    @Test
    fun desktopSenzaVideo_maiNascosto() {
        assertFalse(shouldHideCursor(enabled = true, idle = true, spot = nothing))
    }

    @Test
    fun schermoIntero_nascostoSoloDaFermo() {
        assertTrue(shouldHideCursor(enabled = true, idle = true, spot = fullscreen))
        assertFalse(shouldHideCursor(enabled = true, idle = false, spot = fullscreen))
    }

    @Test
    fun videoInFinestra_nascostoSoloDaFermo() {
        assertTrue(shouldHideCursor(enabled = true, idle = true, spot = video))
        assertFalse(shouldHideCursor(enabled = true, idle = false, spot = video))
    }

    @Test
    fun paginaConCursorNone_nascostoSubito() {
        assertTrue(shouldHideCursor(enabled = true, idle = false, spot = pageNone))
    }

    @Test
    fun impostazioneSpenta_maiNascosto() {
        listOf(fullscreen, video, pageNone, CursorSpot(true, true, true)).forEach {
            assertFalse(shouldHideCursor(enabled = false, idle = true, spot = it))
        }
    }

    @Test
    fun rettangolo_bordiInclusiEdEsclusi() {
        assertTrue(inRect(0f, 0f, 0f, 0f, 100f, 50f))
        assertTrue(inRect(99.5f, 49.5f, 0f, 0f, 100f, 50f))
        assertFalse(inRect(100f, 10f, 0f, 0f, 100f, 50f))
        assertFalse(inRect(10f, 50f, 0f, 0f, 100f, 50f))
        assertFalse(inRect(-1f, 10f, 0f, 0f, 100f, 50f))
    }
}
