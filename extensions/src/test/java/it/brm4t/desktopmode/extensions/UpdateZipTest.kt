package it.brm4t.desktopmode.extensions

import it.brm4t.desktopmode.extensions.UpdateZip.Candidate
import it.brm4t.desktopmode.extensions.UpdateZip.Verdict
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class UpdateZipTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val app = "it.brm4t.desktopmode"
    private val plugin = "$app.extensions"

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            entries.forEach { (name, data) ->
                z.putNextEntry(ZipEntry(name))
                z.write(data)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun verdict(
        pkg: String = app,
        version: Long = 10,
        installed: Long? = 9,
        watch: Boolean = false,
        sameSignature: Boolean? = true,
        fromPlay: Boolean = false,
    ) = UpdateZip.verdict(Candidate(pkg, version, installed, watch, sameSignature, fromPlay), app)

    @Test
    fun estraeSoloGliApk() {
        val big = ByteArray(700_000) { (it % 251).toByte() }
        val files = UpdateZip.extractApks(
            zip("app.apk" to big, "leggimi.txt" to byteArrayOf(1), "../fuori.apk" to byteArrayOf(2)).inputStream(),
            tmp.root,
        )
        assertEquals(2, files.size)
        assertArrayEquals(big, files[0].readBytes())
        // Il nome con "../" non esce dalla cartella.
        assertTrue(files.all { it.parentFile == tmp.root })
    }

    @Test
    fun guardaDentroLoZipDegliArtifacts() {
        val inner = zip("app.apk" to byteArrayOf(1, 2), "estensioni.apk" to byteArrayOf(3))
        val files = UpdateZip.extractApks(zip("DesktopMode.zip" to inner, "wear.apk" to byteArrayOf(4)).inputStream(), tmp.root)
        assertEquals(listOf(2, 1, 1), files.map { it.readBytes().size })
        assertArrayEquals(byteArrayOf(4), files[2].readBytes())
    }

    @Test
    fun versioni() {
        assertEquals(Verdict.UPDATE, verdict())
        assertEquals(Verdict.SAME, verdict(installed = 10))
        assertEquals(Verdict.OLDER, verdict(installed = 11))
        assertEquals(Verdict.NEW, verdict(pkg = "$app.moonlight", installed = null))
    }

    @Test
    fun orologioMaiSulTelefono() {
        assertEquals(Verdict.WATCH, verdict(watch = true))
    }

    @Test
    fun appDelPlaySoloIPlugin() {
        assertEquals(Verdict.FROM_PLAY, verdict(fromPlay = true))
        assertEquals(Verdict.UPDATE, verdict(pkg = plugin))
    }

    @Test
    fun firmaEPacchetto() {
        assertEquals(Verdict.WRONG_SIGNATURE, verdict(sameSignature = false))
        assertEquals(Verdict.UPDATE, verdict(sameSignature = null))
        assertEquals(Verdict.WRONG_SIGNATURE, verdict(installed = null, sameSignature = null))
        assertEquals(Verdict.FOREIGN, verdict(pkg = "it.brm4t.desktopmodefinto"))
    }

    @Test
    fun ilPluginPerUltimo() {
        val order = listOf(plugin, app, "$app.moonlight").sortedBy { UpdateZip.order(it, app, plugin) }
        assertEquals(listOf("$app.moonlight", app, plugin), order)
    }
}
