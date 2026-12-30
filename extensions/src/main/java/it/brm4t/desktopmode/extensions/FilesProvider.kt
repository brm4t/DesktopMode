package it.brm4t.desktopmode.extensions

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import it.brm4t.desktopmode.extensions.api.ExtensionsApi
import java.io.File
import java.io.FileNotFoundException

/**
 * File di tutta la memoria (e delle chiavette USB) per l'app, che sul Play non può avere
 * "Accesso a tutti i file". content://it.brm4t.desktopmode.extensions.files/percorso/assoluto:
 * openFile per leggere e scrivere (anche i lettori video e PDF), call() per elenco e cartelle.
 *
 * openFile e query li protegge Android (read/writePermission nel manifest); call() no, quindi lo
 * controlliamo noi. Fuori dalla memoria condivisa (/storage, /sdcard) non si va: niente dati di
 * altre app né del plugin.
 */
class FilesProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    private fun fileOf(uri: Uri): File = fileOf(uri.path)

    private fun fileOf(path: String?): File {
        val f = File(path ?: throw FileNotFoundException("percorso mancante"))
        val canonical = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
        if (ALLOWED_ROOTS.none { canonical == it || canonical.startsWith("$it/") }) {
            throw SecurityException("Percorso non ammesso: $path")
        }
        return f
    }

    private fun checkCaller() {
        val ctx = context ?: throw SecurityException("provider non pronto")
        if (ctx.checkCallingPermission(ExtensionsApi.PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("Permesso mancante")
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val f = fileOf(uri)
        if (mode.contains('w')) f.parentFile?.mkdirs()
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.parseMode(mode))
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        checkCaller()
        val f = fileOf(arg)
        return when (method) {
            ExtensionsApi.CALL_LIST -> list(f)
            ExtensionsApi.CALL_STAT -> Bundle().apply {
                putBoolean(ExtensionsApi.KEY_EXISTS, f.exists())
                putBoolean(ExtensionsApi.KEY_IS_DIR, f.isDirectory)
                putLong(ExtensionsApi.KEY_SIZE, if (f.isFile) f.length() else 0L)
                putLong(ExtensionsApi.KEY_DATE, f.lastModified())
            }
            ExtensionsApi.CALL_MKDIRS -> ok(f.isDirectory || f.mkdirs())
            ExtensionsApi.CALL_DELETE -> ok(
                if (extras?.getBoolean(ExtensionsApi.KEY_RECURSIVE) == true) f.deleteRecursively() else f.delete(),
            )
            ExtensionsApi.CALL_RENAME -> {
                val target = fileOf(extras?.getString(ExtensionsApi.KEY_TARGET))
                ok(f.renameTo(target))
            }
            else -> throw IllegalArgumentException("Metodo sconosciuto: $method")
        }
    }

    private fun ok(v: Boolean) = Bundle().apply { putBoolean(ExtensionsApi.KEY_OK, v) }

    private fun list(dir: File): Bundle {
        val files = dir.listFiles().orEmpty()
        return Bundle().apply {
            putBoolean(ExtensionsApi.KEY_OK, dir.isDirectory)
            putStringArray(ExtensionsApi.KEY_NAMES, files.map { it.name }.toTypedArray())
            putBooleanArray(ExtensionsApi.KEY_DIRS, files.map { it.isDirectory }.toBooleanArray())
            putLongArray(ExtensionsApi.KEY_SIZES, files.map { if (it.isFile) it.length() else 0L }.toLongArray())
            putLongArray(ExtensionsApi.KEY_DATES, files.map { it.lastModified() }.toLongArray())
            putBooleanArray(ExtensionsApi.KEY_HIDDEN, files.map { it.isHidden }.toBooleanArray())
        }
    }

    override fun getType(uri: Uri): String? {
        val ext = uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase().orEmpty()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    /** Nome e dimensione (OpenableColumns), per chi li chiede (lettori, installer). */
    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val f = fileOf(uri)
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(cols).apply {
            if (f.exists()) {
                addRow(cols.map { c ->
                    when (c) {
                        OpenableColumns.DISPLAY_NAME -> f.name
                        OpenableColumns.SIZE -> f.length()
                        else -> null
                    }
                })
            }
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    private companion object {
        /** Memoria condivisa e unità esterne (chiavette, schede SD). */
        val ALLOWED_ROOTS = listOf("/storage", "/sdcard", "/mnt/media_rw")
    }
}

/**
 * APK passati all'installer di Android (content:// col permesso dato solo all'installer).
 * Al posto di FileProvider di androidx, per non portarsi dietro librerie nel plugin.
 */
class ApkFileProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val f = File(uri.path ?: throw FileNotFoundException())
        if (!f.name.endsWith(".apk", ignoreCase = true)) throw SecurityException("Solo APK")
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = "application/vnd.android.package-archive"

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val f = File(uri.path.orEmpty())
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(cols).apply {
            addRow(cols.map { c ->
                when (c) {
                    OpenableColumns.DISPLAY_NAME -> f.name
                    OpenableColumns.SIZE -> f.length()
                    else -> null
                }
            })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
