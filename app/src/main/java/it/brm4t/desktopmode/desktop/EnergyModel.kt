package it.brm4t.desktopmode.desktop

import kotlin.math.abs
import kotlin.math.max
import kotlin.random.Random

/*
 * "Quanto usa ogni cosa" (logica pura, si prova sul PC: vedi EnergyModelTest).
 *
 * Il contatore della batteria dice solo quanto ha consumato il telefono intero in un minuto. Prima ogni
 * funzione attiva si prendeva tutto il minuto, quindi i totali per funzione non si sommavano. Qui il minuto
 * si DIVIDE: un modello fisico prevede quanto pesa ogni voce (consumo basale, schermo del telefono, CPU
 * dell'app, CPU del browser, rete, collegamento al monitor, AI…), le previsioni si riscalano perché la somma
 * sia proprio il consumo misurato, e le voci "di misura" (CPU e rete) si girano a chi le ha usate.
 *
 * Il modello impara durante l'uso: i costi si ricalcolano da tutti i minuti registrati a ogni apertura di
 * Consumi (30 giorni sono al massimo ~43 000 righe e una ventina di voci: pochi millisecondi). Si parte da
 * valori prudenti ([PRIORS], misurati sul telefono di prova il 27/12/2026), che contano come un quarto d'ora
 * di dati: con pochi minuti la ripartizione è già sensata, con qualche ora d'uso prevalgono i dati veri.
 * I costi non possono essere negativi (prima, con browser e KDE sempre accesi insieme, a KDE usciva −2 %/ora).
 */

/** Costi imparati: mA di ogni voce quando è attiva per intero (per CPU e rete: per unità, vedi [EnergyModels]). */
internal data class EnergyModel(
    val costs: Map<String, Double>,
    /** Minuti a batteria da cui ha imparato. */
    val learnedMinutes: Double,
    /**
     * Per voce: peso dei dati nel calcolo (minuti × valore²), nella stessa unità del peso del valore di
     * partenza: i due si confrontano direttamente, anche per CPU e rete che non valgono 0..1.
     */
    val evidence: Map<String, Double>,
    /** Per voce: tra quali valori può stare il costo (circa al 95%); vuota se i dati sono troppo pochi. */
    val ranges: Map<String, CostRange> = emptyMap(),
) {
    fun cost(key: String): Double = costs[key] ?: EnergyModels.priorOf(key)

    /** I dati pesano almeno quanto il valore di partenza: il costo viene dall'uso vero. */
    fun learned(key: String): Boolean = (evidence[key] ?: 0.0) >= EnergyModels.evidenceNeeded(key)

    /** Imparata, ma il margine è più largo del costo stesso: il numero va preso con le pinze. */
    fun uncertain(key: String): Boolean {
        val r = ranges[key] ?: return true
        return r.high - r.low >= cost(key)
    }
}

/** Margine di un costo (mA). */
internal data class CostRange(val low: Double, val high: Double)

/** Parte di batteria data a una voce in un periodo. */
internal data class EnergyShare(val usedMah: Double, val batterySeconds: Double) {
    /** mA medi della voce mentre era attiva; null se troppo poco tempo. */
    val avgMilliAmps: Double? get() = if (batterySeconds >= 60) usedMah / (batterySeconds / 3600.0) else null
}

internal object EnergyModels {
    /** Voce del consumo basale: telefono acceso con lo schermo spento e l'app ferma. */
    const val BASE = EnergyStats.BASE_TAG
    /** Core della CPU occupati dal processo principale (plancia, app interne, AI su CPU). */
    const val CPU_APP = "x:cpuapp"
    /** Core della CPU occupati dai processi di GeckoView. */
    const val CPU_WEB = "x:cpuweb"
    /** Traffico di rete, in decine di MB al minuto. */
    const val NET = "x:net"
    /**
     * Luminosità dello schermo del telefono (0..1) per la parte del minuto in cui era acceso: si aggiunge al
     * costo fisso di ogni stato del telefono e va a quello stato nella ripartizione.
     */
    const val BRIGHT = "x:bright"
    /** Stati del telefono con lo schermo acceso alla luminosità di sistema. */
    private val LIT_STATES = setOf("phone", "phone:trackpad", "phone:desktop", "phone:other")
    /** CPU di GeckoView senza un'app web in primo piano (es. video in una finestra ridotta). */
    const val BROWSER_BG = "browser:bg"

    /** Lo schermo del telefono spento è il riferimento: il suo costo è dentro il consumo basale. */
    private const val SCREEN_REFERENCE = "phone:dark"

    /**
     * Peso dei valori di partenza, in minuti di dati. Con 30 dopo 15 ore d'uso il valore di partenza tirava
     * ancora del 10%; con 15 basta a tenere sensate le voci viste pochi minuti.
     */
    const val PRIOR_MINUTES = 15.0
    /** Le app (e l'AI solo caricata) partono da 0 e ci restano finché i dati non dicono il contrario. */
    private const val APP_PRIOR_MINUTES = 120.0
    /** Blocchi per il margine d'errore: almeno 10 righe l'uno, al massimo 60 in tutto (il conto resta leggero). */
    private const val MIN_BLOCK_ROWS = 10
    private const val MAX_BLOCKS = 60
    private const val MIN_BLOCKS = 6
    private const val RESAMPLES = 80
    /** Oltre 50 MB/min (es. scaricare il modello dell'AI) la radio non consuma di più: non si allunga la retta. */
    private const val NET_CAP = 5.0

    /** Valori di partenza (mA), dai minuti del CSV del 26–27/12/2026 sopra il 20% di batteria. */
    private val PRIORS = mapOf(
        BASE to 100.0,
        "phone" to 200.0,
        "phone:trackpad" to 200.0,
        "phone:desktop" to 200.0,
        "phone:other" to 300.0,
        "phone:locked" to 60.0,
        "phone:off" to 20.0,
        CPU_APP to 250.0,
        CPU_WEB to 250.0,
        NET to 40.0,
        BRIGHT to 300.0,
        "cast:cavo" to 80.0,
        "cast:miracast" to 200.0,
        "cast:googlecast" to 200.0,
        "cast:auto" to 100.0,
        "cast:altro" to 100.0,
        "web" to 100.0,
        "monitor2" to 50.0,
        "kde" to 15.0,
        "party" to 50.0,
        "ai:busy" to 800.0,
    )

    fun priorOf(key: String): Double = PRIORS[key] ?: 0.0

    /**
     * Peso del valore di partenza di una voce. Il richiamo vale "[PRIOR_MINUTES] minuti a un valore tipico":
     * le etichette valgono 0..1, mentre CPU e rete di solito stanno intorno a 0,3 (core, decine di MB/min);
     * con lo stesso peso la CPU resterebbe incollata al valore di partenza e il resto finirebbe nel basale.
     */
    private fun priorWeight(key: String): Double = when {
        key == BASE -> 10.0
        key == CPU_APP || key == CPU_WEB || key == NET || key == BRIGHT -> PRIOR_MINUTES * 0.1
        key in PRIORS -> PRIOR_MINUTES
        else -> APP_PRIOR_MINUTES
    }

    /**
     * Dati che servono perché una voce risulti imparata: quanto pesa il suo valore di partenza (per le app
     * al massimo [PRIOR_MINUTES]: il loro peso alto serve solo a tenerle a zero). Contare i minuti non
     * bastava: la CPU del browser, passata da 250 a 31 mA, restava segnata "di partenza".
     */
    internal fun evidenceNeeded(key: String): Double = priorWeight(key).coerceAtMost(PRIOR_MINUTES)

    /** Righe buone per imparare: a batteria, non troppo corte, sopra il 20%, con lo stato del telefono. */
    internal fun usableForFit(r: EnergyRow): Boolean =
        !r.charging && r.durSec >= 30 && (r.level < 0 || r.level >= EnergyStats.LOW_BATTERY_LEVEL) &&
            EnergyStats.hasPhoneState(r)

    /** Valori delle voci in un minuto (oltre al consumo basale, che vale sempre 1). */
    internal fun features(r: EnergyRow): Map<String, Double> {
        val out = HashMap<String, Double>()
        val ms = r.durSec * 1000.0
        if (ms <= 0) return out
        out[CPU_APP] = r.cpuAppMs / ms
        out[CPU_WEB] = r.cpuWebMs / ms
        out[NET] = ((r.rxBytes + r.txBytes) / 1e7 / (r.durSec / 60.0)).coerceAtMost(NET_CAP)
        r.brightnessFraction?.let { b ->
            out[BRIGHT] = b * LIT_STATES.sumOf { r.share(it) }.coerceAtMost(1.0)
        }
        for (t in r.tags.keys) {
            if (t == SCREEN_REFERENCE || t == EnergyStats.REFERENCE_TAG) continue
            out[t] = r.share(t)
        }
        return out
    }

    /**
     * Impara i costi da [rows]: minimi quadrati pesati sui minuti, tirati verso i valori di partenza
     * (peso [PRIOR_MINUTES]) e con i costi ≥ 0. Si risolve a coordinate (una variabile alla volta, tagliata
     * a zero): converge sempre perché il richiamo ai valori di partenza rende il problema strettamente convesso.
     */
    fun fit(rows: List<EnergyRow>): EnergyModel {
        val usable = spreadWebCpu(rows).filter(::usableForFit)
        val keys = (listOf(BASE) + usable.flatMap { features(it).keys }.distinct().sorted()).distinct()
        val idx = keys.withIndex().associate { (i, k) -> k to i }
        val n = keys.size
        // Le somme si tengono a blocchi di minuti di fila: servono al margine d'errore (vedi [ranges]).
        val blockRows = max(MIN_BLOCK_ROWS, (usable.size + MAX_BLOCKS - 1) / MAX_BLOCKS)
        val blocks = usable.sortedBy { it.startMs }.chunked(blockRows).map { part ->
            val s = Sums(n)
            val x = DoubleArray(n)
            for (r in part) {
                x.fill(0.0)
                x[0] = 1.0
                for ((k, v) in features(r)) x[idx.getValue(k)] = v
                s.addRow(x, r.durSec / 60.0, r.milliAmps)
            }
            s
        }
        val all = Sums(n).also { t -> blocks.forEach(t::add) }
        val costs = solve(all, keys, DoubleArray(n) { priorOf(keys[it]) })
        return EnergyModel(
            costs = keys.withIndex().associate { (i, k) -> k to costs[i] },
            learnedMinutes = usable.sumOf { it.durSec } / 60.0,
            evidence = keys.withIndex().associate { (i, k) -> k to all.a[i][i] },
            ranges = ranges(blocks, keys, n),
        )
    }

    /** Somme dei minimi quadrati (XᵀWX e XᵀWy). */
    private class Sums(val n: Int) {
        val a = Array(n) { DoubleArray(n) }
        val y = DoubleArray(n)

        fun addRow(x: DoubleArray, w: Double, ma: Double) {
            for (i in 0 until n) {
                if (x[i] == 0.0) continue
                y[i] += w * x[i] * ma
                for (j in 0 until n) if (x[j] != 0.0) a[i][j] += w * x[i] * x[j]
            }
        }

        fun add(o: Sums) {
            for (i in 0 until n) {
                y[i] += o.y[i]
                for (j in 0 until n) a[i][j] += o.a[i][j]
            }
        }
    }

    /**
     * Margine dei costi: si rifà il conto [RESAMPLES] volte pescando a caso i blocchi di minuti (bootstrap)
     * e si guarda quanto ballano i risultati. A blocchi e non a minuti sparsi perché i minuti di fila si
     * somigliano (stessa luminosità, stesso contenuto). Ogni volta cambiano a caso anche i valori di partenza
     * (da 0 al doppio): se due voci sono sempre accese insieme a dividerle sono solo loro, i dati da soli
     * ballerebbero poco e il margine sembrerebbe stretto. Seme fisso: riaprendo Consumi i margini non cambiano.
     */
    private fun ranges(blocks: List<Sums>, keys: List<String>, n: Int): Map<String, CostRange> {
        if (blocks.size < MIN_BLOCKS) return emptyMap()
        val rnd = Random(1)
        val runs = List(RESAMPLES) {
            val s = Sums(n)
            repeat(blocks.size) { s.add(blocks[rnd.nextInt(blocks.size)]) }
            solve(s, keys, DoubleArray(n) { priorOf(keys[it]) * rnd.nextDouble(0.0, 2.0) })
        }
        return keys.withIndex().associate { (i, k) ->
            val v = runs.map { it[i] }.sorted()
            val cut = (RESAMPLES * 0.025).toInt()
            k to CostRange(v[cut], v[v.size - 1 - cut])
        }
    }

    /** Costi ≥ 0 dalle somme dei dati più il richiamo ai valori di partenza. */
    private fun solve(sums: Sums, keys: List<String>, prior: DoubleArray): DoubleArray {
        val n = sums.n
        val a = Array(n) { sums.a[it].copyOf() }
        val y = sums.y.copyOf()
        for (i in 0 until n) {
            val lam = priorWeight(keys[i])
            a[i][i] += lam
            y[i] += lam * prior[i]
        }
        val b = prior.copyOf()
        for (sweep in 0 until 2000) {
            var change = 0.0
            for (j in 0 until n) {
                var s = y[j]
                for (k in 0 until n) if (k != j) s -= a[j][k] * b[k]
                val v = max(0.0, s / a[j][j])
                change = max(change, abs(v - b[j]))
                b[j] = v
            }
            if (change < 1e-7) break
        }
        return b
    }

    /**
     * Divide i mAh di [rows] tra le voci. Ogni minuto a batteria: previsione di ogni voce con [model],
     * riscalata perché la somma sia il consumo misurato; poi CPU e rete passano a chi era attivo
     * ([isWebApp] dice quali app girano in GeckoView). La somma delle parti è la batteria usata.
     * I minuti in carica non contano (il consumo non si misura).
     */
    fun attribute(rows: List<EnergyRow>, model: EnergyModel, isWebApp: (String) -> Boolean): Map<String, EnergyShare> {
        val mah = HashMap<String, Double>()
        val sec = HashMap<String, Double>()
        fun give(key: String, v: Double) { mah[key] = (mah[key] ?: 0.0) + v }
        for (r in spreadWebCpu(rows)) {
            if (r.charging || r.durSec <= 0) continue
            val used = r.usedUah / 1000.0
            sec[BASE] = (sec[BASE] ?: 0.0) + r.durSec
            for (t in r.tags.keys) sec[t] = (sec[t] ?: 0.0) + r.share(t) * r.durSec
            val parts = HashMap<String, Double>()
            parts[BASE] = model.cost(BASE)
            for ((k, v) in features(r)) if (v > 0) parts[k] = model.cost(k) * v
            val predicted = parts.values.sum()
            // Contatore fermo (passi di 1 mAh) o salito: il minuto va tutto al consumo basale.
            if (used <= 0 || predicted <= 0) {
                give(BASE, used)
                continue
            }
            val scale = used / predicted
            for ((k, ma) in parts) {
                val v = ma * scale
                when (k) {
                    CPU_APP -> split(v, cpuAppUsers(r), ::give)
                    CPU_WEB -> {
                        val users = r.tags.keys.filter { it.startsWith("app:") && isWebApp(it.removePrefix("app:")) }
                            .associateWith { r.share(it) }
                        if (users.values.sum() > 0) split(v, users, ::give) else {
                            give(BROWSER_BG, v)
                            sec[BROWSER_BG] = (sec[BROWSER_BG] ?: 0.0) + r.durSec
                        }
                    }
                    NET -> split(v, netUsers(r, isWebApp), ::give)
                    BRIGHT -> split(v, LIT_STATES.associateWith { r.share(it) }, ::give)
                    else -> give(k, v)
                }
            }
        }
        return mah.mapValues { (k, v) -> EnergyShare(v, sec[k] ?: 0.0) }
    }

    /** Righe al massimo su cui si spalma un blocco di CPU del browser. */
    private const val MAX_SPREAD_ROWS = 10

    /**
     * La CPU dei processi di GeckoView arriva a blocchi: Android aggiorna le statistiche per processo solo ogni
     * tanto, e nel CSV del 28/12/2026 FireBrowser aveva 0, 0, 40 s, 0, 0, 135 s. Così il modello non la legava
     * al consumo (costo 0). Ogni blocco si divide, in proporzione alla durata, sui minuti di fila dal blocco
     * precedente con un'app web aperta (al massimo [MAX_SPREAD_ROWS], senza passare sopra a una pausa tra
     * sessioni): è lì che è stata usata. I minuti senza browser restano a zero, così i dati già giusti minuto
     * per minuto non si rovinano; senza nessun minuto col browser il blocco resta dov'è. Il totale non cambia.
     * Solo per il modello: il CSV esportato resta com'è stato letto.
     */
    internal fun spreadWebCpu(rows: List<EnergyRow>): List<EnergyRow> {
        val sorted = rows.sortedBy { it.startMs }
        val out = sorted.toMutableList()
        var runStart = 0
        for (i in sorted.indices) {
            if (i > 0 && sorted[i].startMs - sorted[i - 1].endMs > EnergyStats.SESSION_GAP_MS) runStart = i
            val ms = sorted[i].cpuWebMs
            if (ms <= 0) continue
            val targets = (max(runStart, i - MAX_SPREAD_ROWS + 1)..i).filter { hasWebApp(sorted[it]) }
            runStart = i + 1
            if (targets.isEmpty() || targets == listOf(i)) continue
            val totalSec = targets.sumOf { sorted[it].durSec }.toDouble()
            var given = 0L
            out[i] = out[i].copy(cpuWebMs = 0)
            targets.forEachIndexed { n, j ->
                // L'ultimo prende il resto: la somma resta esatta nonostante gli arrotondamenti.
                val part = if (n == targets.lastIndex) ms - given else (ms * sorted[j].durSec / totalSec).toLong()
                given += part
                out[j] = out[j].copy(cpuWebMs = out[j].cpuWebMs + part)
            }
        }
        return out
    }

    /** Nel minuto c'era un'app che gira in GeckoView (il browser o una web app). */
    private fun hasWebApp(r: EnergyRow): Boolean = r.tags.keys.any { t ->
        t == "app:" + it.brm4t.desktopmode.presentation.APP_FIRE ||
            t.startsWith("app:" + it.brm4t.desktopmode.presentation.WEBAPP_PREFIX)
    }

    /** Chi usa la CPU del processo principale, con un peso: l'AI ne usa molta, il touchpad poca. */
    private fun cpuAppUsers(r: EnergyRow): Map<String, Double> = buildMap {
        for (t in r.tags.keys) {
            val w = when {
                t.startsWith("app:") -> 1.0
                t == "ai:busy" -> 4.0
                t == "web" -> 2.0 // codifica del video per il browser
                t == "party" -> 1.0
                t == "phone" || t == "phone:trackpad" || t == "phone:desktop" -> 0.5
                t == "kde" -> 0.3
                else -> 0.0
            }
            if (w > 0) put(t, w * r.share(t))
        }
    }

    /** Chi usa la rete: il desktop nel browser e le app web soprattutto. */
    private fun netUsers(r: EnergyRow, isWebApp: (String) -> Boolean): Map<String, Double> = buildMap {
        for (t in r.tags.keys) {
            val w = when {
                t == "web" -> 3.0
                t.startsWith("app:") && isWebApp(t.removePrefix("app:")) -> 2.0
                t == "kde" || t == "party" -> 1.0
                t.startsWith("app:") -> 0.5
                else -> 0.0
            }
            if (w > 0) put(t, w * r.share(t))
        }
    }

    /** Divide [v] secondo i pesi; senza nessuno a cui darlo va al consumo basale. */
    private inline fun split(v: Double, weights: Map<String, Double>, give: (String, Double) -> Unit) {
        val tot = weights.values.sum()
        if (tot <= 0) give(BASE, v) else weights.forEach { (k, w) -> give(k, v * w / tot) }
    }
}
