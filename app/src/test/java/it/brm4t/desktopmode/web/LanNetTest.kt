package it.brm4t.desktopmode.web

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Chi può entrare nei server del telefono: rete locale e VPN sì, Internet no. */
class LanNetTest {
    private fun v4(a: Int, b: Int, c: Int, d: Int) = byteArrayOf(a.toByte(), b.toByte(), c.toByte(), d.toByte())

    private fun v6(vararg head: Int): ByteArray = ByteArray(16).also { head.forEachIndexed { i, v -> it[i] = v.toByte() } }

    @Test
    fun reteDiCasaEHotspot() {
        assertTrue(LanNet.isLanOrVpn(v4(192, 168, 1, 37)))
        assertTrue(LanNet.isLanOrVpn(v4(10, 0, 0, 5)))
        assertTrue(LanNet.isLanOrVpn(v4(172, 16, 0, 1)))
        assertTrue(LanNet.isLanOrVpn(v4(172, 31, 255, 254)))
        assertTrue(LanNet.isLanOrVpn(v4(169, 254, 3, 4)))
        assertTrue(LanNet.isLanOrVpn(v4(127, 0, 0, 1)))
    }

    @Test
    fun vpnTailscale() {
        // 100.64.0.0/10: da 100.64.x.x a 100.127.x.x.
        assertTrue(LanNet.isLanOrVpn(v4(100, 64, 0, 1)))
        assertTrue(LanNet.isLanOrVpn(v4(100, 101, 7, 9)))
        assertTrue(LanNet.isLanOrVpn(v4(100, 127, 255, 255)))
        // IPv6 di Tailscale (fd7a:115c:a1e0::/48) e altri locali.
        assertTrue(LanNet.isLanOrVpn(v6(0xFD, 0x7A, 0x11, 0x5C)))
        assertTrue(LanNet.isLanOrVpn(v6(0xFE, 0x80)))
        assertTrue(LanNet.isLanOrVpn(v6().also { it[15] = 1 }))
    }

    @Test
    fun internetRestaFuori() {
        assertFalse(LanNet.isLanOrVpn(v4(100, 63, 255, 255)))
        assertFalse(LanNet.isLanOrVpn(v4(100, 128, 0, 1)))
        assertFalse(LanNet.isLanOrVpn(v4(172, 15, 0, 1)))
        assertFalse(LanNet.isLanOrVpn(v4(172, 32, 0, 1)))
        assertFalse(LanNet.isLanOrVpn(v4(8, 8, 8, 8)))
        assertFalse(LanNet.isLanOrVpn(v4(192, 169, 1, 1)))
        assertFalse(LanNet.isLanOrVpn(v6(0x20, 0x01, 0x0D, 0xB8)))
        assertFalse(LanNet.isLanOrVpn(v6()))
        assertFalse(LanNet.isLanOrVpn(ByteArray(3)))
    }
}
