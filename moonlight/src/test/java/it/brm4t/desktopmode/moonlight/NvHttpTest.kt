// SPDX-License-Identifier: GPL-3.0-or-later
package it.brm4t.desktopmode.moonlight

import android.view.KeyEvent
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import javax.crypto.Cipher

/** Parti pure del dialogo con Sunshine: XML, esadecimale, AES dell'associazione, tasti. */
class NvHttpTest {
    private val serverInfo = """
        <?xml version="1.0" encoding="utf-8"?>
        <root status_code="200">
        <hostname>PC-Casa</hostname>
        <appversion>7.1.431.-1</appversion>
        <GfeVersion>3.23.0.74</GfeVersion>
        <uniqueid>ABC123</uniqueid>
        <HttpsPort>47984</HttpsPort>
        <ServerCodecModeSupport>3843</ServerCodecModeSupport>
        <PairStatus>1</PairStatus>
        <currentgame>0</currentgame>
        </root>
    """.trimIndent()

    @Test
    fun leggeLeRisposte() {
        assertEquals("PC-Casa", Xml.tag(serverInfo, "hostname"))
        assertEquals("7.1.431.-1", Xml.tag(serverInfo, "appversion"))
        assertEquals("1", Xml.tag(serverInfo, "PairStatus"))
        assertNull(Xml.tag(serverInfo, "sessionUrl0"))
        assertEquals("Tom & Jerry", Xml.tag("<AppTitle>Tom &amp; Jerry</AppTitle>", "AppTitle"))
    }

    @Test
    fun elencoDelleApp() {
        val list = "<root><App><AppTitle>Desktop</AppTitle><ID>881448767</ID></App>" +
            "<App><AppTitle>Steam Big Picture</AppTitle><ID>1093255277</ID></App></root>"
        val apps = Xml.blocks(list, "App")
        assertEquals(2, apps.size)
        assertEquals("881448767", Xml.tag(apps[0], "ID"))
        assertEquals("Steam Big Picture", Xml.tag(apps[1], "AppTitle"))
    }

    @Test
    fun esadecimaleAndataERitorno() {
        val b = byteArrayOf(0, 1, 0x7F, -128, -1, 0x2A)
        assertEquals("00017f80ff2a", NvHttp.hex(b))
        assertArrayEquals(b, NvHttp.unhex("00017F80FF2A"))
    }

    @Test
    fun aesDellAssociazione() {
        // Chiave = primi 16 byte di SHA-256(sale + PIN); cifratura e decifratura si annullano.
        val key = NvHttp.sha256(ByteArray(16) + "1234".toByteArray()).copyOf(16)
        val data = ByteArray(32) { it.toByte() }
        val enc = NvHttp.aes(key, data, Cipher.ENCRYPT_MODE)
        assertEquals(32, enc.size)
        assertArrayEquals(data, NvHttp.aes(key, enc, Cipher.DECRYPT_MODE))
    }

    @Test
    fun pinDiQuattroCifre() {
        repeat(50) { assertEquals(4, NvHttp.newPin().length) }
    }

    @Test
    fun indirizziIpv6TraParentesi() {
        assertEquals("192.168.1.2", NvHttp.hostForUrl("192.168.1.2"))
        assertEquals("[fd7a::1]", NvHttp.hostForUrl("fd7a::1"))
    }

    @Test
    fun tastiVersoWindows() {
        assertEquals(0x41, KeyMap.vk(KeyEvent.KEYCODE_A))
        assertEquals(0x5A, KeyMap.vk(KeyEvent.KEYCODE_Z))
        assertEquals(0x0D, KeyMap.vk(KeyEvent.KEYCODE_ENTER))
        assertEquals(0x5B, KeyMap.vk(KeyEvent.KEYCODE_META_LEFT))
        assertEquals(0x73, KeyMap.vk(KeyEvent.KEYCODE_F4))
        assertNull(KeyMap.vk(KeyEvent.KEYCODE_BACK))
        assertEquals(
            MoonBridge.MODIFIER_ALT or MoonBridge.MODIFIER_CTRL,
            KeyMap.modifiers(KeyEvent.META_ALT_ON or KeyEvent.META_CTRL_ON),
        )
    }
}
