package it.brm4t.desktopmode.desktop

/*
 * RAM della nostra app divisa per funzione (logica pura, si prova sul PC: vedi AppMemoryTest).
 *
 * Android misura la RAM per PROCESSO, non per finestra. Il browser ha processi suoi (pagine, grafica, video):
 * quelli si leggono esatti. Tutto il resto (plancia, Blocco note, File, giochi…) vive nel processo principale
 * con la stessa memoria: da fuori si vede solo il totale, quindi le app interne stanno in una voce sola.
 * Il modello dell'Assistente è lì dentro anche lui, ma pesa GB e si misura quando si carica.
 */
internal object AppMemory {

    enum class Part { MAIN, AI, WEB_PAGES, WEB_GPU, WEB_MEDIA, WEB_OTHER, SHELL }

    /** Processo principale: totale e com'è diviso secondo Android (KB). */
    data class Main(val totalKb: Long, val javaKb: Long, val nativeKb: Long, val graphicsKb: Long)

    /**
     * Voci in KB dalla più pesante. [aiKb] = quanto è cresciuto il processo principale caricando il modello
     * (0 = non caricato); [others] = nome del processo → KB degli altri processi del pacchetto [pkg].
     */
    fun split(pkg: String, mainKb: Long, aiKb: Long, others: Map<String, Long>): List<Pair<Part, Long>> {
        val out = HashMap<Part, Long>()
        // Il sistema può aver tolto dalla RAM una parte del modello: mai più di quello che c'è.
        val ai = aiKb.coerceIn(0, mainKb.coerceAtLeast(0))
        out[Part.AI] = ai
        out[Part.MAIN] = mainKb - ai
        for ((name, kb) in others) partOf(pkg, name)?.let { out[it] = (out[it] ?: 0L) + kb }
        return out.entries.filter { it.value > 0 }.map { it.key to it.value }.sortedByDescending { it.second }
    }

    /** A cosa serve un processo, dal nome (`pacchetto:tab3`, `pacchetto:gpu`…). null = il principale o non nostro. */
    fun partOf(pkg: String, process: String): Part? {
        if (!process.startsWith("$pkg:")) return null
        val kind = process.removePrefix("$pkg:").substringBefore(':').lowercase()
        return when {
            kind == "shell" -> Part.SHELL
            "tab" in kind -> Part.WEB_PAGES
            kind.startsWith("gpu") -> Part.WEB_GPU
            kind.startsWith("media") || kind.startsWith("rdd") || kind.startsWith("utility") || kind.startsWith("gmplugin") -> Part.WEB_MEDIA
            else -> Part.WEB_OTHER
        }
    }
}
