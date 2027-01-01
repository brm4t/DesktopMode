// SPDX-License-Identifier: GPL-3.0-or-later
package it.brm4t.desktopmode.funcenter2

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import kr.co.iefriends.pcsx2.NativeApp
import org.json.JSONObject
import java.util.zip.CRC32

/**
 * Giochi nelle cartelle scelte col selettore di Android (SAF): niente "accesso a tutti i file", il
 * nucleo apre i content:// attraverso NativeApp.openContentUri (come la versione Play di ARMSX2).
 * Il titolo si legge dal disco (lento: decine di ms a gioco) e resta in memoria nelle preferenze,
 * legato al documento e alla sua dimensione.
 */
object Games {
    private const val TAG = "FunCenter2"
    private const val KEY_FOLDERS = "folders"
    private const val KEY_TITLES = "titles"
    private const val MAX_DEPTH = 4

    /** Come ARMSX2 (LaunchFiles.kt), più cue (che punta ai bin). Niente zip/7z: il nucleo non li apre. */
    private val EXTENSIONS = setOf("iso", "chd", "cso", "zso", "gz", "bin", "cue", "mdf", "img", "nrg", "elf", "m3u")

    class Game(val id: Long, val path: String, val name: String, val serial: String)

    fun folders(ctx: Context): List<String> =
        Core.prefs(ctx).getStringSet(KEY_FOLDERS, emptySet()).orEmpty().sorted()

    fun addFolder(ctx: Context, treeUri: String) {
        Core.prefs(ctx).edit().putStringSet(KEY_FOLDERS, folders(ctx).toSet() + treeUri).apply()
    }

    fun removeFolder(ctx: Context, treeUri: String) {
        Core.prefs(ctx).edit().putStringSet(KEY_FOLDERS, folders(ctx).toSet() - treeUri).apply()
    }

    /** Cerca i giochi in tutte le cartelle (sul thread del chiamante: non quello principale). */
    fun scan(ctx: Context): List<Game> {
        val files = ArrayList<Triple<Uri, String, Long>>()
        for (tree in folders(ctx)) {
            runCatching {
                val t = Uri.parse(tree)
                walk(ctx, t, DocumentsContract.getTreeDocumentId(t), 0, files)
            }.onFailure { Log.w(TAG, "Cartella $tree non leggibile", it) }
        }
        // I .bin accanto a un .cue sono le sue tracce: si mostra solo il .cue.
        val cueBases = files.filter { it.second.endsWith(".cue", true) }.map { it.second.substringBeforeLast('.').lowercase() }.toSet()
        val wanted = files.filterNot { it.second.endsWith(".bin", true) && it.second.substringBeforeLast('.').lowercase() in cueBases }

        val cache = runCatching { JSONObject(Core.prefs(ctx).getString(KEY_TITLES, null) ?: "{}") }.getOrDefault(JSONObject())
        var changed = false
        val games = wanted.map { (uri, display, size) ->
            val key = "$uri|$size"
            val known = cache.optString(key, "")
            val info = known.ifEmpty {
                Core.ensure(ctx)
                val read = runCatching { NativeApp.getGameTitle(uri.toString()) }.getOrNull().orEmpty()
                // Anche vuoto: non si rilegge a ogni ricerca un file che il nucleo non riconosce.
                val v = read.ifEmpty { "|" }
                cache.put(key, v)
                changed = true
                v
            }
            val parts = info.split('|')
            val title = parts.getOrNull(0).orEmpty().ifBlank { display.substringBeforeLast('.') }
            Game(idOf(uri.toString()), uri.toString(), title, parts.getOrNull(1).orEmpty())
        }
        if (changed) Core.prefs(ctx).edit().putString(KEY_TITLES, cache.toString()).apply()
        return games.sortedBy { it.name.lowercase() }
    }

    private fun walk(ctx: Context, tree: Uri, docId: String, depth: Int, out: MutableList<Triple<Uri, String, Long>>) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        ctx.contentResolver.query(children, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1) ?: continue
                if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                    if (depth < MAX_DEPTH) walk(ctx, tree, id, depth + 1, out)
                } else if (name.substringAfterLast('.', "").lowercase() in EXTENSIONS) {
                    out.add(Triple(DocumentsContract.buildDocumentUriUsingTree(tree, id), name, c.getLong(3)))
                }
            }
        }
    }

    /** Identificativo stabile dal percorso (per icon() e per le chiavi dell'elenco sul desktop). */
    private fun idOf(path: String): Long {
        val crc = CRC32().apply { update(path.toByteArray()) }.value
        return (crc shl 32) or (path.hashCode().toLong() and 0xFFFFFFFFL)
    }
}
