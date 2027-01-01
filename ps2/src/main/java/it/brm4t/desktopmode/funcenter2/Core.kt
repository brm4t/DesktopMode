// SPDX-License-Identifier: GPL-3.0-or-later
package it.brm4t.desktopmode.funcenter2

import android.content.Context
import android.util.Log
import kr.co.iefriends.pcsx2.NativeApp
import java.io.File

/**
 * Preparazione del nucleo di ARMSX2, una volta per processo (NativeApp.initialize non si può ripetere):
 * risorse copiate nella cartella dei dati, cartelle, BIOS scelto e impostazioni di base.
 *
 * Cartelle: i dati (memory card, salvataggi istantanei, impostazioni del nucleo) in quella esterna
 * dell'app, raggiungibile da un file manager; il BIOS in quella privata, come fa ARMSX2 (il nucleo non
 * apre il BIOS in modo affidabile da posti diversi su Android 11+).
 */
object Core {
    private const val TAG = "FunCenter2"
    private const val PREFS = "funcenter2"
    private const val KEY_BIOS = "bios"

    @Volatile
    private var ready = false

    fun dataRoot(ctx: Context): File = ctx.getExternalFilesDir(null) ?: ctx.filesDir

    fun biosDir(ctx: Context): File = File(ctx.filesDir, "bios")

    fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** BIOS scelto (file nella cartella del BIOS), null = nessuno. */
    fun biosFile(ctx: Context): File? =
        prefs(ctx).getString(KEY_BIOS, null)?.let { File(biosDir(ctx), it) }?.takeIf { it.isFile }

    fun setBios(ctx: Context, name: String?) {
        prefs(ctx).edit().putString(KEY_BIOS, name).apply()
        if (ready && name != null) {
            NativeApp.setSetting("Filenames", "BIOS", "string", name)
            NativeApp.commitSettings()
        }
    }

    /** Pronto a usare il nucleo (anche solo per leggere i titoli dei giochi). Lento la prima volta. */
    @Synchronized
    fun ensure(ctx: Context) {
        if (ready) return
        val app = ctx.applicationContext
        val data = dataRoot(app).apply { mkdirs() }
        copyResources(app, File(data, "resources"))
        biosDir(app).mkdirs()
        NativeApp.setContext(app)
        val pine = File(app.filesDir, "pine").apply { mkdirs() }
        NativeApp.initialize(data.absolutePath, biosDir(app).absolutePath, pine.absolutePath, android.os.Build.VERSION.SDK_INT)
        // I controller li legge il desktop e manda i tasti: SDL nel plugin non deve aprire i dispositivi
        // (e così non servono SDLControllerManager.initialize e HIDDeviceManager).
        NativeApp.setSetting("InputSources", "SDL", "bool", "false")
        biosFile(app)?.let { NativeApp.setSetting("Filenames", "BIOS", "string", it.name) }
        NativeApp.commitSettings()
        ready = true
    }

    /**
     * Risorse del nucleo (assets/resources → <dati>/resources), come ARMSX2: senza, l'avvio fallisce.
     * I file già copiati si lasciano; cambiando versione del plugin si ricopia tutto (possono essere
     * cambiati con ARMSX2).
     */
    private fun copyResources(ctx: Context, dest: File) {
        val version = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode }.getOrDefault(0L)
        val stamp = File(dest, ".version")
        val fresh = stamp.isFile && stamp.readText().trim() == version.toString()
        if (fresh) return
        fun copy(path: String) {
            val children = ctx.assets.list(path).orEmpty()
            if (children.isEmpty()) {
                val out = File(dest.parentFile, path)
                out.parentFile?.mkdirs()
                runCatching { ctx.assets.open(path).use { input -> out.outputStream().use { input.copyTo(it) } } }
                    .onFailure { Log.w(TAG, "Risorsa $path non copiata", it) }
            } else {
                for (c in children) copy("$path/$c")
            }
        }
        copy("resources")
        dest.mkdirs()
        stamp.writeText(version.toString())
    }
}
