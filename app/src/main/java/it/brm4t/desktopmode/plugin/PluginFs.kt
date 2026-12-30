package it.brm4t.desktopmode.plugin

import android.content.Context
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import it.brm4t.desktopmode.extensions.api.ExtensionsApi
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

/** Una voce di una cartella (letta dal plugin o dal disco). */
data class FsEntry(
    val file: File,
    val isDirectory: Boolean,
    val length: Long,
    val lastModified: Long,
    val hidden: Boolean,
)

/**
 * File della memoria condivisa per gestore file, lettori, PDF e archivi.
 *
 * L'app del Play non ha "Accesso a tutti i file": legge e scrive tramite il plugin Estensioni
 * (provider content://…files/percorso), che quel permesso ce l'ha. I percorsi restano gli stessi
 * di prima (/storage/emulated/0/…), così il resto del codice cambia poco.
 * Senza plugin si usa il disco direttamente: vede solo i file creati dall'app (download, note,
 * backup) e le cartelle private dell'app.
 */
object PluginFs {
    private var appContext: Context? = null

    fun init(context: Context) {
        if (appContext == null) appContext = context.applicationContext
    }

    private val ctx: Context get() = appContext ?: throw IllegalStateException("PluginFs non inizializzato")

    /** Si passa dal plugin per questo file? (No per le cartelle private dell'app: il plugin non le vede.) */
    private fun viaPlugin(f: File): Boolean {
        if (!Extensions.files) return false
        val p = f.absolutePath
        val c = appContext ?: return false
        val own = listOfNotNull(c.filesDir, c.cacheDir, c.getExternalFilesDir(null)?.parentFile, c.externalCacheDir)
            .map { it.absolutePath }
        val shared = p.startsWith("/storage") || p.startsWith("/sdcard") || p.startsWith("/mnt/media_rw")
        return shared && own.none { p == it || p.startsWith("$it/") }
    }

    /** content:// del plugin per [f] (lettori video/audio, ImageDecoder, GeckoView). */
    fun uri(f: File): Uri =
        Uri.Builder().scheme("content").authority(ExtensionsApi.FILES_AUTHORITY).path(f.absolutePath).build()

    /** Uri da dare a chi legge il file da solo: del plugin se serve, altrimenti file://. */
    fun readableUri(f: File): Uri = if (viaPlugin(f)) uri(f) else Uri.fromFile(f)

    private fun call(method: String, f: File, extras: Bundle? = null): Bundle? = runCatching {
        ctx.contentResolver.call(Uri.parse("content://" + ExtensionsApi.FILES_AUTHORITY), method, f.absolutePath, extras)
    }.getOrNull()

    // ---------------------------------------------------------------- Lettura delle cartelle

    /** Contenuto di [dir], o null se non si può leggere. */
    fun list(dir: File): List<FsEntry>? {
        if (!viaPlugin(dir)) {
            val files = dir.listFiles() ?: return null
            return files.map { FsEntry(it, it.isDirectory, if (it.isFile) it.length() else 0L, it.lastModified(), it.isHidden) }
        }
        val b = call(ExtensionsApi.CALL_LIST, dir) ?: return null
        if (!b.getBoolean(ExtensionsApi.KEY_OK)) return null
        val names = b.getStringArray(ExtensionsApi.KEY_NAMES) ?: return null
        val dirs = b.getBooleanArray(ExtensionsApi.KEY_DIRS) ?: return null
        val sizes = b.getLongArray(ExtensionsApi.KEY_SIZES) ?: return null
        val dates = b.getLongArray(ExtensionsApi.KEY_DATES) ?: return null
        val hidden = b.getBooleanArray(ExtensionsApi.KEY_HIDDEN) ?: return null
        return names.indices.map { i -> FsEntry(File(dir, names[i]), dirs[i], sizes[i], dates[i], hidden[i]) }
    }

    fun stat(f: File): FsEntry? {
        if (!viaPlugin(f)) {
            return if (f.exists()) FsEntry(f, f.isDirectory, if (f.isFile) f.length() else 0L, f.lastModified(), f.isHidden) else null
        }
        val b = call(ExtensionsApi.CALL_STAT, f) ?: return null
        if (!b.getBoolean(ExtensionsApi.KEY_EXISTS)) return null
        return FsEntry(
            f,
            b.getBoolean(ExtensionsApi.KEY_IS_DIR),
            b.getLong(ExtensionsApi.KEY_SIZE),
            b.getLong(ExtensionsApi.KEY_DATE),
            f.name.startsWith("."),
        )
    }

    fun exists(f: File): Boolean = stat(f) != null
    fun isDirectory(f: File): Boolean = stat(f)?.isDirectory == true
    fun isFile(f: File): Boolean = stat(f)?.let { !it.isDirectory } == true
    fun length(f: File): Long = stat(f)?.length ?: 0L

    // ---------------------------------------------------------------- Lettura e scrittura

    fun openInput(f: File): InputStream =
        if (viaPlugin(f)) {
            ctx.contentResolver.openInputStream(uri(f)) ?: throw FileNotFoundException(f.absolutePath)
        } else {
            FileInputStream(f)
        }

    /** Scrittura da capo (il file si crea con le cartelle che mancano). */
    fun openOutput(f: File): OutputStream =
        if (viaPlugin(f)) {
            ctx.contentResolver.openOutputStream(uri(f), "wt") ?: throw FileNotFoundException(f.absolutePath)
        } else {
            f.parentFile?.mkdirs()
            FileOutputStream(f)
        }

    /** Descrittore del file (PdfRenderer, ZipFile tramite /proc). [mode] come ParcelFileDescriptor.parseMode. */
    fun openFd(f: File, mode: String = "r"): ParcelFileDescriptor =
        if (viaPlugin(f)) {
            ctx.contentResolver.openFileDescriptor(uri(f), mode) ?: throw FileNotFoundException(f.absolutePath)
        } else {
            ParcelFileDescriptor.open(f, ParcelFileDescriptor.parseMode(mode))
        }

    fun readBytes(f: File): ByteArray = openInput(f).use { it.readBytes() }
    fun readText(f: File): String = String(readBytes(f), Charsets.UTF_8)
    fun writeText(f: File, text: String) = openOutput(f).use { it.write(text.toByteArray(Charsets.UTF_8)) }

    /** Immagine da decodificare con ImageDecoder. */
    fun imageSource(f: File): ImageDecoder.Source =
        if (viaPlugin(f)) ImageDecoder.createSource(ctx.contentResolver, uri(f)) else ImageDecoder.createSource(f)

    // ---------------------------------------------------------------- Cartelle

    fun mkdirs(f: File): Boolean =
        if (viaPlugin(f)) call(ExtensionsApi.CALL_MKDIRS, f)?.getBoolean(ExtensionsApi.KEY_OK) == true
        else f.isDirectory || f.mkdirs()

    fun delete(f: File, recursive: Boolean = false): Boolean =
        if (viaPlugin(f)) {
            call(ExtensionsApi.CALL_DELETE, f, Bundle().apply { putBoolean(ExtensionsApi.KEY_RECURSIVE, recursive) })
                ?.getBoolean(ExtensionsApi.KEY_OK) == true
        } else if (recursive) {
            f.deleteRecursively()
        } else {
            f.delete()
        }

    fun rename(from: File, to: File): Boolean =
        if (viaPlugin(from)) {
            call(ExtensionsApi.CALL_RENAME, from, Bundle().apply { putString(ExtensionsApi.KEY_TARGET, to.absolutePath) })
                ?.getBoolean(ExtensionsApi.KEY_OK) == true
        } else {
            from.renameTo(to)
        }

    // ---------------------------------------------------------------- Copia locale

    /**
     * Il file così com'è se l'app lo legge da sola, altrimenti una copia nella cache dell'app
     * (per chi vuole per forza un File: mini-app HTML, piste di Curva, controllo degli APK).
     * Da chiamare fuori dal thread principale per i file grandi.
     */
    fun localCopy(f: File): File {
        if (!viaPlugin(f)) return f
        val dir = File(ctx.cacheDir, "plugin-files/" + Integer.toHexString(f.absolutePath.hashCode())).apply { mkdirs() }
        val out = File(dir, f.name)
        val st = stat(f)
        // Già copiato e non cambiato: si riusa.
        if (out.isFile && st != null && out.length() == st.length && out.lastModified() >= st.lastModified) return out
        openInput(f).use { input -> FileOutputStream(out).use { input.copyTo(it) } }
        return out
    }
}
