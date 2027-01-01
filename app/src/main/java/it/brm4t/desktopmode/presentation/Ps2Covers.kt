package it.brm4t.desktopmode.presentation

import android.content.Context
import android.graphics.BitmapFactory
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Copertine dei giochi di FunCenter2, scaricate per codice del disco (SLES-50330…) dall'archivio pubblico
 * che usa anche PCSX2 ("Scarica copertine"): xlenore/ps2-covers su GitHub. Scelta dell'utente (1/1/2027).
 *
 * Le scarica l'app e non il plugin: così il plugin (GPL, ARMSX2) resta senza permesso di rete. Ognuna si
 * scarica una volta e resta nella cartella dell'app; un codice che l'archivio non ha si riprova dopo
 * [MISS_RETRY_MS] (l'archivio cresce). Senza rete resta l'icona 🎮.
 */
object Ps2Covers {
    private const val TAG = "FunCenter2"
    private const val URL_TEMPLATE = "https://raw.githubusercontent.com/xlenore/ps2-covers/main/covers/default/%s.jpg"
    private const val MISS_RETRY_MS = 7L * 24 * 3600_000
    /** Copertine di qualche centinaio di KB: oltre questo non è una copertina. */
    private const val MAX_BYTES = 4 * 1024 * 1024

    /** Un solo scaricamento alla volta: niente raffica di connessioni con un elenco lungo. */
    private val net = Executors.newSingleThreadExecutor { Thread(it, "FunCenter2-covers") }

    /** Codice del disco come lo vuole l'archivio ("SLES-50330"); null se non sembra un codice. */
    internal fun normalize(serial: String): String? {
        val s = serial.trim().uppercase().replace('_', '-').replace(".", "")
        return s.takeIf { Regex("[A-Z]{4}-\\d{5}").matches(it) }
    }

    private fun dir(ctx: Context) = File(ctx.filesDir, "ps2_covers").apply { mkdirs() }

    /** Copertina già scaricata (byte JPEG), senza rete. */
    fun cached(ctx: Context, serial: String): ByteArray? {
        val code = normalize(serial) ?: return null
        val f = File(dir(ctx), "$code.jpg")
        return if (f.isFile) runCatching { f.readBytes() }.getOrNull() else null
    }

    /**
     * Scarica in sottofondo la copertina di [serial] se non c'è (e non è un codice mancato da poco);
     * [done] riceve i byte sul thread dello scaricamento.
     */
    fun fetch(ctx: Context, serial: String, done: (ByteArray) -> Unit) {
        val code = normalize(serial) ?: return
        val app = ctx.applicationContext
        net.execute {
            val d = dir(app)
            val file = File(d, "$code.jpg")
            val miss = File(d, "$code.none")
            if (file.isFile) return@execute
            if (miss.isFile && System.currentTimeMillis() - miss.lastModified() < MISS_RETRY_MS) return@execute
            val bytes = download(String.format(URL_TEMPLATE, code))
            when {
                bytes == null -> Unit // rete assente o errore: si riprova alla prossima apertura
                bytes.isEmpty() -> runCatching { miss.writeText("") }
                // Solo se è davvero un'immagine: una pagina d'errore non deve finire in cache.
                isImage(bytes) -> {
                    val tmp = File(d, "$code.tmp")
                    runCatching {
                        tmp.writeBytes(bytes)
                        tmp.renameTo(file)
                        miss.delete()
                    }
                    done(bytes)
                }
            }
        }
    }

    private fun isImage(bytes: ByteArray): Boolean {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        return o.outWidth > 0 && o.outHeight > 0
    }

    /** Byte dell'immagine; vuoto = l'archivio non ce l'ha (404); null = errore di rete (da riprovare). */
    private fun download(url: String): ByteArray? = runCatching {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8_000
        c.readTimeout = 15_000
        c.instanceFollowRedirects = true
        try {
            when (c.responseCode) {
                HttpURLConnection.HTTP_OK -> c.inputStream.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > MAX_BYTES) return@runCatching ByteArray(0)
                    }
                    out.toByteArray()
                }
                HttpURLConnection.HTTP_NOT_FOUND -> ByteArray(0)
                else -> null
            }
        } finally {
            c.disconnect()
        }
    }.onFailure { Log.i(TAG, "Copertina non scaricata: ${it.javaClass.simpleName}") }.getOrNull()
}
