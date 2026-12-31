// SPDX-License-Identifier: MPL-2.0
package it.brm4t.desktopmode.weyou

import android.content.Context
import android.net.Uri
import android.os.Build
import info.cemu.cemu.nativeinterface.NativeSettings
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * Driver GPU personalizzati (Turnip per Adreno), caricati da Cemu con libadrenotools al posto di
 * quello di sistema. Stesso formato e stessa cartella del port (customDrivers/, zip con meta.json e
 * la libreria): Cemu riceve la cartella del driver scelto con setCustomDriverPath.
 * Serve perché il driver Adreno di serie perde la GPU con Mario Kart 8 a schermo diviso
 * (VK_ERROR_DEVICE_LOST, 31/12 anche con le barriere accurate).
 */
object CustomDrivers {
    data class Driver(val dir: File, val name: String, val version: String)

    private fun root(context: Context) = File(WeYouApp.userFolder(context), "customDrivers")

    fun installed(context: Context): List<Driver> =
        root(context).listFiles().orEmpty().filter { it.isDirectory }.mapNotNull { read(it) }.sortedBy { it.name }

    private fun read(dir: File): Driver? = runCatching {
        val m = JSONObject(File(dir, "meta.json").readText())
        if (m.optInt("schemaVersion") != 1) return null
        if (!File(dir, m.getString("libraryName")).isFile) return null
        Driver(dir, m.optString("name", dir.name), m.optString("driverVersion", m.optString("packageVersion")))
    }.getOrNull()

    /** Driver scelto (null = quello di sistema). */
    fun selected(): String? = runCatching { NativeSettings.getCustomDriverPath() }.getOrNull()?.takeIf { it.isNotEmpty() }

    fun select(driver: Driver?) {
        NativeSettings.setCustomDriverPath(driver?.dir?.path)
        NativeSettings.saveSettings()
    }

    fun delete(driver: Driver) {
        if (selected() == driver.dir.path) select(null)
        driver.dir.deleteRecursively()
    }

    /** Installa lo zip [uri]: null = fatto, altrimenti il motivo per cui non va. */
    fun install(context: Context, uri: Uri): String? {
        val dir = File(root(context), UUID.randomUUID().toString())
        return try {
            dir.mkdirs()
            context.contentResolver.openInputStream(uri)?.use { input ->
                ZipInputStream(input).use { zip ->
                    while (true) {
                        val e = zip.nextEntry ?: break
                        val out = File(dir, e.name)
                        // Niente percorsi che escono dalla cartella (zip slip).
                        if (!out.canonicalPath.startsWith(dir.canonicalPath + File.separator)) continue
                        if (e.isDirectory) out.mkdirs() else {
                            out.parentFile?.mkdirs()
                            out.outputStream().use { zip.copyTo(it) }
                        }
                    }
                }
            } ?: return fail(dir, "Non riesco a leggere il file.")
            val meta = runCatching { JSONObject(File(dir, "meta.json").readText()) }.getOrNull()
                ?: return fail(dir, "Lo zip non contiene meta.json: non è un driver per Cemu/adrenotools.")
            if (meta.optInt("schemaVersion") != 1) return fail(dir, "Versione del driver non supportata.")
            if (meta.optInt("minApi") > Build.VERSION.SDK_INT) return fail(dir, "Il driver vuole un Android più recente.")
            if (!File(dir, meta.optString("libraryName")).isFile) return fail(dir, "Nello zip manca la libreria del driver.")
            val name = meta.optString("name")
            if (installed(context).any { it.dir != dir && it.name == name && it.version == meta.optString("driverVersion") }) {
                return fail(dir, "Driver già installato.")
            }
            null
        } catch (t: Throwable) {
            fail(dir, "Installazione non riuscita: ${t.message}")
        }
    }

    private fun fail(dir: File, why: String): String {
        dir.deleteRecursively()
        return why
    }
}
