package it.brm4t.desktopmode.ai

import java.util.Locale

/**
 * I modelli che l'Assistente sa usare, in formato LiteRT-LM (Apache 2.0, liberi su Hugging Face,
 * niente accesso da chiedere). File "generici" che girano su CPU e GPU: quelli col suffisso -gpu
 * sono per il Web, gli altri (Tensor, Qualcomm QCS…) per NPU di altri chip.
 *
 * [size] = dimensione esatta (API di Hugging Face): il file è completo solo se è lungo così.
 */
enum class AiVariant(
    val label: String,
    val short: String,
    val file: String,
    val repo: String,
    val size: Long,
    val detail: String,
    /**
     * Token di contesto del motore (domanda + cronologia + strumenti + risposta). I modelli ne
     * reggono 32k, ma la cache del contesto occupa memoria in proporzione: con E4B a 16k il
     * telefono (12 GB, desktop e browser aperti) ha finito la RAM e il sistema chiudeva l'app.
     */
    val maxTokens: Int,
    /** Caratteri di cronologia ridati al modello: ~metà del contesto, il resto per la risposta. */
    val historyChars: Int,
    /** RAM libera (availMem) sotto la quale non si carica: il sistema chiuderebbe l'app. */
    val minFreeRam: Long,
) {
    E2B(
        "Gemma 4 E2B", "Veloce", "gemma-4-E2B-it.litertlm", "gemma-4-E2B-it-litert-lm", 2_481_831_936L,
        "Risposte rapide, ~1 GB di memoria",
        maxTokens = 16_384, historyChars = 24_000, minFreeRam = 2_000_000_000L,
    ),
    E4B(
        "Gemma 4 E4B", "Più bravo", "gemma-4-E4B-it.litertlm", "gemma-4-E4B-it-litert-lm", 3_486_040_064L,
        "Ragiona e scrive codice meglio, circa a metà velocità, ~3 GB di memoria (chiudi le app che non usi)",
        // 3,5 GB: con 4,5 non caricava mai (27/12: 4,2 GB liberi col desktop aperto). availMem non conta
        // le app in background che il sistema chiude quando serve; con Shizuku le chiudiamo prima noi.
        maxTokens = 12_288, historyChars = 18_000, minFreeRam = 3_500_000_000L,
    ),
    ;

    val url: String get() = "https://huggingface.co/litert-community/$repo/resolve/main/$file"
}

/** Il modello scelto adesso ([AiSettings.variant]): nome, file e dimensione. */
object AiModel {
    val variant: AiVariant get() = AiSettings.variant
    val NAME: String get() = variant.label
    val SIZE: Long get() = variant.size

    /** Spazio da lasciare libero oltre al modello (il telefono non deve restare a zero). */
    const val SPACE_MARGIN = 1_000_000_000L
}

/** Conti dello scaricamento, staccati da Android per i test sul PC. */
internal object DownloadMath {

    /**
     * Cosa fare con la risposta del server quando si avevano già [have] byte:
     * - 206 con [have] > 0 = riprende da lì;
     * - 200 = il server ricomincia dall'inizio (non sa riprendere): si butta il pezzo vecchio;
     * - 416 con [have] == [total] = era già tutto scaricato;
     * - altro = errore.
     */
    enum class Resume { APPEND, RESTART, COMPLETE, FAIL }

    fun resume(code: Int, have: Long, total: Long): Resume = when {
        code == 206 && have > 0 -> Resume.APPEND
        code == 200 -> Resume.RESTART
        code == 416 && have == total -> Resume.COMPLETE
        else -> Resume.FAIL
    }

    /** Intestazione Range per riprendere (null = si parte da zero). */
    fun rangeHeader(have: Long): String? = if (have > 0) "bytes=$have-" else null

    /** Spazio libero sufficiente per i byte che mancano più il margine. */
    fun enoughSpace(free: Long, have: Long, total: Long, margin: Long = AiModel.SPACE_MARGIN): Boolean =
        free >= (total - have).coerceAtLeast(0) + margin

    /** "1.234 / 2.482 MB" (megabyte decimali, come li mostra Android). */
    fun progressText(done: Long, total: Long): String {
        val f = { b: Long -> String.format(Locale.ITALY, "%,d", b / 1_000_000) }
        return "${f(done)} / ${f(total)} MB"
    }

    /** Tempo che manca a [bytesPerSecond]: "circa 3 min", "40 s", "" se non si sa ancora. */
    fun etaText(remaining: Long, bytesPerSecond: Double): String {
        if (bytesPerSecond < 1.0 || remaining <= 0) return ""
        val s = (remaining / bytesPerSecond).toLong()
        return if (s >= 90) "circa ${(s + 30) / 60} min" else "$s s"
    }

    /** "18,4 MB/s". */
    fun speedText(bytesPerSecond: Double): String =
        String.format(Locale.ITALY, "%.1f MB/s", bytesPerSecond / 1_000_000)
}

/** Conti delle risposte (velocità mostrata e scritta nel log). */
internal object AiText {
    /** Parole in [text]: pezzi separati da spazi. */
    fun words(text: String): Int = text.split(Regex("\\s+")).count { it.isNotEmpty() }

    /** Parole al secondo dopo [millis] ms di scrittura (0 se troppo presto per dirlo). */
    fun wordsPerSecond(text: String, millis: Long): Double =
        if (millis < 200) 0.0 else words(text) * 1000.0 / millis

    /**
     * "Oggi è sabato 27 dicembre 2026." per le istruzioni di sistema: il modello non sa la data,
     * e senza non capisce "domani" né se una notizia è recente.
     */
    fun today(date: java.time.LocalDate = java.time.LocalDate.now()): String {
        val it = java.util.Locale.ITALIAN
        return "Oggi è ${date.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, it)} " +
            "${date.dayOfMonth} ${date.month.getDisplayName(java.time.format.TextStyle.FULL, it)} ${date.year}."
    }
}
