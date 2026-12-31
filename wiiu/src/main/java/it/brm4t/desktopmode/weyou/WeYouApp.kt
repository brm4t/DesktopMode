// SPDX-License-Identifier: MPL-2.0
package it.brm4t.desktopmode.weyou

import android.app.Application
import android.content.Context
import android.util.Log
import info.cemu.cemu.nativeinterface.NativeActiveSettings
import info.cemu.cemu.nativeinterface.NativeEmulation
import info.cemu.cemu.nativeinterface.NativeFiles
import info.cemu.cemu.nativeinterface.NativeGraphicPacks
import info.cemu.cemu.nativeinterface.NativeSettings
import info.cemu.cemu.nativeinterface.NativeSwkbd
import java.io.File

/**
 * Avvio di Cemu, una volta per processo e prima di tutto il resto (servizio e impostazioni), nello
 * stesso ordine di CemuApplication del port: il codice nativo tiene tutto in variabili globali.
 */
class WeYouApp : Application() {
    override fun onCreate() {
        super.onCreate()
        System.loadLibrary("CemuAndroid")
        NativeFiles.initialize(contentResolver)
        copyDataFiles()
        NativeEmulation.setDPI(resources.displayMetrics.density)
        val user = userFolder(this).path
        NativeActiveSettings.initializeActiveSettings(
            userDataPath = user,
            configPath = user,
            dataPath = dataFolder(this).path,
            cachePath = user,
        )
        NativeActiveSettings.setNativeLibDir(applicationInfo.nativeLibraryDir)
        NativeActiveSettings.setInternalDir(dataDir.absolutePath)
        NativeEmulation.initializeEmulation()
        NativeSwkbd.initializeSwkbd()
        NativeGraphicPacks.refreshGraphicPacks()
        applyDefaults()
    }

    /**
     * Impostazioni di Cemu che vogliamo diverse da quelle di serie, applicate una volta sola (poi
     * decide l'utente nelle impostazioni di WeYou).
     * - Barriere accurate: senza, sull'Adreno 750 Mario Kart 8 a schermo diviso fa perdere la GPU
     *   (VK_ERROR_DEVICE_LOST, provato dall'utente il 31/12 anche nell'app Cemu).
     */
    private fun applyDefaults() {
        val p = getSharedPreferences(PREFS, MODE_PRIVATE)
        if (!p.getBoolean("accurate_barriers_default", false)) {
            runCatching {
                NativeSettings.setAccurateBarriers(true)
                NativeSettings.saveSettings()
            }
            p.edit().putBoolean("accurate_barriers_default", true).apply()
        }
    }

    /**
     * gameProfiles/ e resources/ di Cemu (negli asset) vanno su disco: Cemu li legge come file.
     * Si ricopiano solo quando il plugin cambia (data dell'aggiornamento nel file "versione").
     */
    private fun copyDataFiles() {
        val dir = dataFolder(this)
        val stamp = File(dir, "versione")
        val now = runCatching { packageManager.getPackageInfo(packageName, 0).lastUpdateTime.toString() }.getOrDefault("?")
        if (stamp.isFile && stamp.readText() == now) return
        dir.deleteRecursively()
        dir.mkdirs()
        fun copy(path: String) {
            val children = assets.list(path).orEmpty()
            if (children.isEmpty()) {
                val out = File(dir, path)
                out.parentFile?.mkdirs()
                runCatching { assets.open(path).use { input -> out.outputStream().use { input.copyTo(it) } } }
                    .onFailure { Log.w(TAG, "Copia di $path non riuscita", it) }
                return
            }
            children.forEach { copy("$path/$it") }
        }
        copy("gameProfiles")
        copy("resources")
        stamp.writeText(now)
    }

    companion object {
        private const val TAG = "WeYou"
        private const val PREFS = "weyou"

        /** Cartella di Cemu (mlc01, settings.xml, keys.txt, cache degli shader). */
        fun userFolder(context: Context): File = context.getExternalFilesDir(null) ?: context.filesDir

        fun dataFolder(context: Context): File = File(userFolder(context), "data")

        /** keys.txt delle chiavi dei dischi (per i dump .wud/.wux criptati). */
        fun keysFile(context: Context): File = File(userFolder(context), "keys.txt")
    }
}
