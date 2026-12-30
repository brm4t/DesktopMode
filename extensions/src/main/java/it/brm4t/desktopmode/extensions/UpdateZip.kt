package it.brm4t.desktopmode.extensions

import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

/**
 * Zip di aggiornamento (task Gradle `aggiornamentoZip`): un APK per ogni parte del progetto. Qui la
 * parte pura, senza Android: estrarre gli APK e decidere cosa farne. L'installazione è in [UpdateActivity].
 */
internal object UpdateZip {

    /** Un APK dello zip confrontato con quello che c'è sul telefono. */
    data class Candidate(
        val packageName: String,
        val version: Long,
        /** null = non installata. */
        val installed: Long?,
        /** APK dell'orologio: ha lo stesso pacchetto dell'app del telefono, qui non va MAI installato. */
        val watch: Boolean,
        /** Firmato con la nostra chiave. null = Android non ce lo ha saputo dire (succede su Android 10). */
        val sameSignature: Boolean?,
        /** La versione installata viene dal Play Store. */
        val fromPlay: Boolean = false,
    )

    enum class Verdict(val installable: Boolean, val preselected: Boolean) {
        UPDATE(true, true),
        /** Stessa versione: si può reinstallare, ma non è scelta da sola. */
        SAME(true, false),
        /** Parte mai installata (es. Sunflower): la sceglie l'utente. */
        NEW(true, false),
        OLDER(false, false),
        /** App installata dal Play: la aggiorna solo lui. I plugin dello zip restano installabili. */
        FROM_PLAY(false, false),
        WATCH(false, false),
        WRONG_SIGNATURE(false, false),
        FOREIGN(false, false),
    }

    fun verdict(c: Candidate, appPackage: String): Verdict = when {
        c.watch -> Verdict.WATCH
        c.packageName != appPackage && !c.packageName.startsWith("$appPackage.") -> Verdict.FOREIGN
        c.fromPlay -> Verdict.FROM_PLAY
        c.sameSignature == false -> Verdict.WRONG_SIGNATURE
        // Su un'app già installata la firma la ricontrolla Android; su una nuova non lo farebbe nessuno.
        c.installed == null -> if (c.sameSignature == true) Verdict.NEW else Verdict.WRONG_SIGNATURE
        c.version > c.installed -> Verdict.UPDATE
        c.version == c.installed -> Verdict.SAME
        else -> Verdict.OLDER
    }

    /**
     * Ordine di installazione: prima gli altri plugin, poi l'app, per ultimo questo plugin, perché
     * Android chiude chi viene aggiornato e quindi anche chi sta installando.
     */
    fun order(packageName: String, appPackage: String, selfPackage: String): Int = when (packageName) {
        selfPackage -> 2
        appPackage -> 1
        else -> 0
    }

    /**
     * Estrae in [dir] tutti gli APK. I nomi dello zip non si usano per scrivere (niente "../").
     * Guarda anche dentro uno zip nello zip: è così che GitHub consegna gli Artifacts di una build.
     */
    fun extractApks(input: InputStream, dir: File, onProgress: (Long) -> Unit = {}): List<File> {
        val out = mutableListOf<File>()
        var total = 0L
        val buffer = ByteArray(256 * 1024)
        fun read(stream: InputStream, depth: Int) {
            val zip = ZipInputStream(stream)
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                when {
                    entry.name.endsWith(".apk", ignoreCase = true) -> {
                        val file = File(dir, "${out.size}.apk")
                        file.outputStream().use { o ->
                            while (true) {
                                val n = zip.read(buffer)
                                if (n < 0) break
                                o.write(buffer, 0, n)
                                total += n
                                onProgress(total)
                            }
                        }
                        out += file
                    }
                    depth == 0 && entry.name.endsWith(".zip", ignoreCase = true) -> read(KeepOpen(zip), 1)
                }
            }
        }
        read(input, 0)
        return out
    }

    /** Chiudere lo zip interno non deve chiudere quello che lo contiene. */
    private class KeepOpen(stream: InputStream) : FilterInputStream(stream) {
        override fun close() = Unit
    }
}
