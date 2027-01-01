// SPDX-License-Identifier: GPL-3.0-or-later
package it.brm4t.desktopmode.funcenter2

import android.content.Context
import android.net.Uri
import android.os.Build
import kr.co.iefriends.pcsx2.NativeApp
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * Driver GPU personalizzati (Turnip per Adreno), caricati dal nucleo con libadrenotools al posto di
 * quello di sistema: lo stesso formato di WeYou e di ARMSX2 (zip con meta.json e la libreria). Con WeYou
 * il driver Qualcomm di serie perdeva la GPU in alcuni giochi; Turnip no.
 *
 * Stanno nella cartella privata (files/drivers): la libreria va caricata da lì, non dalla memoria
 * esterna. Il nucleo ricarica la libreria Vulkan a ogni partita, quindi la scelta vale dalla prossima.
 */
object Drivers {
    private const val KEY_DRIVER = "driver"

    data class Driver(val dir: File, val name: String, val version: String, val library: String)

    private fun root(context: Context) = File(context.filesDir, "drivers")

    fun installed(context: Context): List<Driver> =
        root(context).listFiles().orEmpty().filter { it.isDirectory }.mapNotNull { read(it) }.sortedBy { it.name }

    private fun read(dir: File): Driver? = runCatching {
        val m = JSONObject(File(dir, "meta.json").readText())
        val lib = m.optString("libraryName").ifEmpty { "libvulkan_freedreno.so" }
        if (!File(dir, lib).isFile) return null
        Driver(dir, m.optString("name", dir.name), m.optString("driverVersion", m.optString("packageVersion")), lib)
    }.getOrNull()

    /** Driver scelto (null = quello di sistema). */
    fun selected(context: Context): Driver? {
        val name = Core.prefs(context).getString(KEY_DRIVER, null) ?: return null
        return installed(context).firstOrNull { it.dir.name == name }
    }

    fun select(context: Context, driver: Driver?) {
        Core.prefs(context).edit().putString(KEY_DRIVER, driver?.dir?.name).apply()
    }

    fun delete(context: Context, driver: Driver) {
        if (selected(context)?.dir == driver.dir) select(context, null)
        driver.dir.deleteRecursively()
    }

    /** Prima di ogni partita (prima che il nucleo apra Vulkan): il driver scelto o quello di sistema. */
    fun apply(context: Context) {
        val d = selected(context)
        if (d == null) {
            NativeApp.setCustomVulkanDriver("", "", "", "")
            return
        }
        val redirect = File(d.dir, "cache").apply { mkdirs() }
        NativeApp.setCustomVulkanDriver(
            d.dir.absolutePath + "/", d.library, redirect.absolutePath + "/", context.applicationInfo.nativeLibraryDir,
        )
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
                ?: return fail(dir, "Lo zip non contiene meta.json: non è un driver per adrenotools.")
            if (meta.optInt("minApi") > Build.VERSION.SDK_INT) return fail(dir, "Il driver vuole un Android più recente.")
            val driver = read(dir) ?: return fail(dir, "Nello zip manca la libreria del driver.")
            if (installed(context).any { it.dir != dir && it.name == driver.name && it.version == driver.version }) {
                return fail(dir, "Driver già installato.")
            }
            select(context, driver)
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
