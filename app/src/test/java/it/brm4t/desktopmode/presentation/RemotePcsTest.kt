package it.brm4t.desktopmode.presentation

import org.junit.Assert.assertEquals
import org.junit.Test

/** Gioco dal PC: bitrate automatico in base a risoluzione e fotogrammi (come Moonlight). */
class RemotePcsTest {
    @Test
    fun bitrateDiRiferimento() {
        assertEquals(20_000, RemotePcs.autoBitrate(1920, 1080, 60))
    }

    @Test
    fun bitrateInProporzione() {
        assertEquals(8_500, RemotePcs.autoBitrate(1280, 720, 60))
        assertEquals(35_500, RemotePcs.autoBitrate(2560, 1440, 60))
        assertEquals(40_000, RemotePcs.autoBitrate(1920, 1080, 120))
    }

    @Test
    fun bitrateNeiLimiti() {
        assertEquals(3_000, RemotePcs.autoBitrate(640, 360, 30))
        assertEquals(150_000, RemotePcs.autoBitrate(7680, 4320, 120))
    }
}
