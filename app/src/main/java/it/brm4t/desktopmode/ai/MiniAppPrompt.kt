package it.brm4t.desktopmode.ai

/** Tipo di chat dell'Assistente: normale, o «Crea mini-app» (istruzioni da programmatore, niente internet). */
enum class ChatKind(val key: String) {
    CHAT("chat"),
    MINIAPP("miniapp"),
    ;

    companion object {
        fun of(key: String?): ChatKind = entries.firstOrNull { it.key == key } ?: CHAT
    }
}

/**
 * Le istruzioni per scrivere mini-app e il messaggio con gli errori da correggere (logica pura).
 *
 * Le regole vengono dalla prova del 27/12 (un timer scritto da E2B): il codice girava, ma durava 5
 * ore invece di 5 minuti, la durata non si poteva cambiare e il suono cercava un file mp3 che non
 * c'era. Per questo: niente file esterni, suoni con Web Audio, valori regolabili nell'app.
 */
internal object MiniAppPrompt {
    const val SYSTEM =
        "Sei un programmatore esperto che crea mini-app per DesktopMode: pagine web in un solo file HTML che " +
            "si installano sul desktop e si usano in una finestra su un monitor, con mouse e tastiera.\n" +
            "Regole:\n" +
            "1. Rispondi con UN solo blocco di codice ```html che contiene il file completo, da <!doctype html> a " +
            "</html>. Prima del blocco al massimo una frase; dopo il blocco niente.\n" +
            "2. Tutto nel file: CSS in <style>, JavaScript in <script>. Niente file esterni, librerie, CDN, font o " +
            "immagini da internet: disegna con CSS, SVG o canvas. I suoni si fanno con la Web Audio API " +
            "(AudioContext e OscillatorNode), mai con file audio.\n" +
            "3. Metti un <title> col nome dell'app e un'icona emoji nell'<head>, così: <link rel=\"icon\" " +
            "href=\"data:image/svg+xml,<svg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 100 100'><text y='.9em' " +
            "font-size='90'>⏱</text></svg>\"> (scegli l'emoji adatta).\n" +
            "4. Tutto quello che l'utente può voler cambiare (durate, quantità, testi, difficoltà) deve essere " +
            "regolabile nell'app con campi o pulsanti, non fisso nel codice. Controlla i conti con le unità " +
            "(minuti = secondi × 60).\n" +
            "5. Interfaccia scura e leggibile che si adatta a finestre piccole e grandi: usa %, rem, flex o grid. " +
            "NON usare le unità vh, vw, vmin, vmax.\n" +
            "6. Salva dati e impostazioni in localStorage. Aggiungi scorciatoie da tastiera per le azioni " +
            "principali e scrivile nell'interfaccia.\n" +
            "7. Codice semplice ma completo e funzionante: niente parti da completare o commenti come \"aggiungi " +
            "qui\". Ogni id usato nel JavaScript deve esistere nell'HTML; il JavaScript va in fondo al <body>.\n" +
            "8. Testi dell'interfaccia in italiano.\n" +
            "Quando ti chiedono una modifica o ti mandano degli errori, rispondi sempre con il file intero " +
            "aggiornato, non solo con le parti cambiate."

    /** Messaggio da mandare quando la mini-app installata ha dato [errors]. */
    fun fixRequest(errors: List<String>): String = buildString {
        append("La mini-app, aperta sul desktop, ha dato ")
        append(if (errors.size == 1) "questo errore" else "questi errori")
        append(" JavaScript:\n")
        errors.take(MAX_ERRORS).forEach { append("- ").append(it.take(300)).append('\n') }
        append("Trova la causa, correggila e riscrivi il file completo.")
    }

    const val MAX_ERRORS = 5

    /**
     * Messaggio per un difetto descritto dall'utente (la mini-app gira ma fa la cosa sbagliata: niente
     * errori JavaScript da mostrare al modello). La frase sulla causa prima del codice lo obbliga a
     * cercarla, e «cambia solo quello» evita che riscriva l'app da capo con difetti nuovi.
     */
    fun defectRequest(description: String): String =
        "La mini-app funziona ma ha questo difetto: «${description.trim()}».\n" +
            "Trova nel codice la causa e correggila cambiando solo quello che serve; il resto lascialo com'è. " +
            "Prima del blocco scrivi in una frase qual era la causa, poi riscrivi il file completo."
}

/** Blocchi di codice delle risposte (```lingua … ```), per salvarli come file o installarli. */
internal object CodeBlocks {
    data class Block(val lang: String, val code: String, val closed: Boolean) {
        val lines: Int get() = code.count { it == '\n' } + 1
        val isHtml: Boolean get() = lang == "html" || lang == "htm" ||
            (lang.isEmpty() && code.trimStart().let { it.startsWith("<!doctype", true) || it.startsWith("<html", true) })
    }

    private val FENCE = Regex("^\\s*```\\s*([\\w+#.-]*)\\s*$")

    /**
     * I blocchi di [text], in ordine. Un blocco non chiuso (risposta ancora in scrittura o
     * fermata) arriva fino alla fine, con [Block.closed] = false.
     */
    fun extract(text: String): List<Block> {
        val out = mutableListOf<Block>()
        var lang: String? = null
        val body = StringBuilder()
        for (line in text.split('\n')) {
            val fence = FENCE.find(line)
            if (lang == null) {
                if (fence != null) {
                    lang = fence.groupValues[1].lowercase()
                    body.setLength(0)
                }
            } else if (fence != null && fence.groupValues[1].isEmpty()) {
                out += Block(lang, body.toString().trimEnd('\n'), closed = true)
                lang = null
            } else {
                body.append(line).append('\n')
            }
        }
        if (lang != null && body.isNotBlank()) out += Block(lang, body.toString().trimEnd('\n'), closed = false)
        return out
    }

    /** Estensione del file per la lingua del blocco ("txt" se non si sa). */
    fun extension(block: Block): String = when (block.lang) {
        "html", "htm" -> "html"
        "js", "javascript", "mjs" -> "js"
        "ts", "typescript" -> "ts"
        "css" -> "css"
        "json" -> "json"
        "py", "python" -> "py"
        "kt", "kotlin" -> "kt"
        "java" -> "java"
        "c" -> "c"
        "cpp", "c++" -> "cpp"
        "cs", "c#", "csharp" -> "cs"
        "sh", "bash", "shell", "zsh" -> "sh"
        "ps1", "powershell" -> "ps1"
        "bat", "cmd" -> "bat"
        "sql" -> "sql"
        "xml" -> "xml"
        "svg" -> "svg"
        "csv" -> "csv"
        "tsv" -> "tsv"
        "md", "markdown" -> "md"
        "yaml", "yml" -> "yaml"
        "toml" -> "toml"
        "ini" -> "ini"
        else -> if (block.isHtml) "html" else "txt"
    }

    private val TITLE = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    /** Nome del file senza estensione: il `<title>` delle pagine HTML, altrimenti [fallback]. */
    fun baseName(block: Block, fallback: String): String {
        val title = if (block.isHtml) TITLE.find(block.code)?.groupValues?.get(1)?.let(WebText::decodeEntities) else null
        return safeName(title ?: "").ifEmpty { fallback }
    }

    /** "nome.ext", o "nome (2).ext", "nome (3).ext"… se [exists] dice che c'è già. */
    fun uniqueName(base: String, ext: String, exists: (String) -> Boolean): String {
        var name = "$base.$ext"
        var n = 2
        while (exists(name) && n < 1000) name = "$base (${n++}).$ext"
        return name
    }

    /** Nome di file valido ovunque: niente / \ : * ? " < > |, niente punti iniziali, al massimo 60 caratteri. */
    fun safeName(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").replace(Regex("\\s+"), " ").trim().trim('.').take(60).trim()

    /** Testo nascosto al posto del codice lungo nelle chat «Crea mini-app» (la chat resta leggibile). */
    fun collapse(text: String, label: (Block) -> String): String {
        val blocks = extract(text)
        if (blocks.isEmpty()) return text
        val out = StringBuilder()
        var inside = false
        var index = 0
        for (line in text.split('\n')) {
            val fence = FENCE.find(line)
            if (!inside) {
                if (fence != null) {
                    inside = true
                    out.append(label(blocks.getOrElse(index) { Block("", "", false) })).append('\n')
                    index++
                } else {
                    out.append(line).append('\n')
                }
            } else if (fence != null && fence.groupValues[1].isEmpty()) {
                inside = false
            }
        }
        return out.toString().trimEnd('\n')
    }
}
