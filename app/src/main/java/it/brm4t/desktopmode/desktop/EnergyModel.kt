package it.brm4t.desktopmode.desktop

import kotlin.math.abs
import kotlin.math.max

/*
 * "Quanto usa ogni cosa" (logica pura, vedi EnergyModelTest).
 *
 * Il contatore della batteria misura solo il telefono intero. Ogni minuto si divide tra le voci: un modello
 * fisico (consumo basale, schermo, CPU, rete, luminosità, collegamento, AI…) prevede quanto pesa ognuna, le
 * previsioni si riscalano sul consumo misurato e CPU, rete e luminosità passano a chi le ha usate.
 *
 * Impara durante l'uso: i costi si ricalcolano da tutti i minuti registrati a ogni apertura di Consumi,
 * partendo da valori prudenti ([PRIORS]) che pesano come un quarto d'ora di dati. Costi sempre ≥ 0.
 */

/** Costi imparati: mA di ogni voce attiva per intero (CPU, rete e luminosità: per unità). */
internal data class EnergyModel(
    val costs: Map<String, Double>,
    /** Minuti a batteria da cui ha imparato. */
    val learnedMinutes: Double,
) {
    fun cost(key: String): Double = costs[key] ?: EnergyModels.priorOf(key)
}

/**
 * Parte di batteria data a una voce in un periodo. [parts] = di cui: [EnergyModels.PART_OWN],
 * [EnergyModels.PART_CPU], [EnergyModels.PART_NET], [EnergyModels.PART_BRIGHT] (mAh).
 */
internal data class EnergyShare(
    val usedMah: Double,
    val batterySeconds: Double,
    val parts: Map<String, Double> = emptyMap(),
) {
    /** mA medi della voce mentre era attiva; null se troppo poco tempo. */
    val avgMilliAmps: Double? get() = if (batterySeconds >= 60) usedMah / (batterySeconds / 3600.0) else null

    /** mA medi di una parte, con la stessa base di [avgMilliAmps]. */
    fun partMilliAmps(part: String): Double? =
        if (batterySeconds >= 60) (parts[part] ?: 0.0) / (batterySeconds / 3600.0) else null
}

internal object EnergyModels {
    const val BASE = EnergyStats.BASE_TAG
    /** Core occupati dal processo principale (plancia, app interne, AI su CPU). */
    const val CPU_APP = "x:cpuapp"
    /** Core occupati dai processi di GeckoView. */
    const val CPU_WEB = "x:cpuweb"
    /** Traffico di rete, in decine di MB al minuto. */
    const val NET = "x:net"
    /** Luminosità del telefono (0..1) per la parte del minuto a schermo acceso. */
    const val BRIGHT = "x:bright"
    /** CPU di GeckoView senza un'app web in primo piano (es. video in una finestra ridotta). */
    const val BROWSER_BG = "browser:bg"

    /** Di cui: costo della sola presenza della voce, CPU (con la grafica), rete, luminosità. */
    const val PART_OWN = "own"
    const val PART_CPU = "cpu"
    const val PART_NET = "net"
    const val PART_BRIGHT = "bright"

    private val LIT_STATES = setOf("phone", "phone:trackpad", "phone:desktop", "phone:other")
    /** Schermo spento = riferimento: il suo costo è nel consumo basale. */
    private const val SCREEN_REFERENCE = "phone:dark"

    /** Peso dei valori di partenza, in minuti di dati (con 30 dopo 15 ore tiravano ancora del 10%). */
    const val PRIOR_MINUTES = 15.0
    /** Le app (e l'AI solo caricata) restano a 0 finché i dati non dicono il contrario. */
    private const val APP_PRIOR_MINUTES = 120.0
    /** Oltre 50 MB/min la radio non consuma di più. */
    private const val NET_CAP = 5.0

    /** Valori di partenza (mA), dal CSV del 26–27/12/2026 sopra il 20% di batteria. */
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
        // La GPU di Cemu non si misura: senza un valore di partenza il suo consumo (31/12/2026: WeYou sul
        // telefono +9 mAh/min sul desktop vuoto, sul monitor fino a ~34 mAh/min in tutto) restava senza
        // padrone e finiva sulle voci accese insieme, come il lucchetto. La CPU di Cemu è a parte (cpu_app).
        EnergyStats.WEYOU_TAG to 500.0,
        // Stesso motivo per FunCenter2 (GPU di ARMSX2). Stima senza dati: la PS2 pesa meno della Wii U, i
        // minuti veri la correggono.
        EnergyStats.FUNCENTER2_TAG to 300.0,
    )

    fun priorOf(key: String): Double = PRIORS[key] ?: 0.0

    /**
     * Peso del valore di partenza: "[PRIOR_MINUTES] minuti a un valore tipico". CPU, rete e luminosità di solito
     * valgono ~0,3 e non 1: con lo stesso peso resterebbero incollate al valore di partenza.
     */
    private fun priorWeight(key: String): Double = when {
        key == BASE -> 10.0
        key == CPU_APP || key == CPU_WEB || key == NET || key == BRIGHT -> PRIOR_MINUTES * 0.1
        key in PRIORS -> PRIOR_MINUTES
        else -> APP_PRIOR_MINUTES
    }

    /** Righe buone per imparare: a batteria, non troppo corte, sopra il 20%, con lo stato del telefono. */
    internal fun usableForFit(r: EnergyRow): Boolean =
        !r.charging && r.durSec >= 30 && (r.level < 0 || r.level >= EnergyStats.LOW_BATTERY_LEVEL) &&
            EnergyStats.hasPhoneState(r) &&
            // WeYou senza la CPU di Cemu: insegnerebbe costi sbagliati (vedi WEYOU_CPU_SINCE_MS).
            !(EnergyStats.WEYOU_TAG in r.tags && r.startMs < EnergyStats.WEYOU_CPU_SINCE_MS) &&
            !(EnergyStats.FUNCENTER2_TAG in r.tags && r.startMs < EnergyStats.FUNCENTER2_CPU_SINCE_MS)

    /** Valori delle voci in un minuto (il consumo basale vale sempre 1). */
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
     * Impara i costi: minimi quadrati pesati sui minuti, tirati verso i valori di partenza, costi ≥ 0.
     * Si risolve a coordinate (una variabile alla volta, tagliata a zero): il richiamo ai valori di partenza
     * rende il problema strettamente convesso, quindi converge sempre.
     */
    fun fit(rows: List<EnergyRow>): EnergyModel {
        val usable = spreadWebCpu(rows).filter(::usableForFit)
        val keys = (listOf(BASE) + usable.flatMap { features(it).keys }.distinct().sorted()).distinct()
        val idx = keys.withIndex().associate { (i, k) -> k to i }
        val n = keys.size
        val a = Array(n) { DoubleArray(n) }
        val y = DoubleArray(n)
        val x = DoubleArray(n)
        for (r in usable) {
            x.fill(0.0)
            x[0] = 1.0
            for ((k, v) in features(r)) x[idx.getValue(k)] = v
            val w = r.durSec / 60.0
            for (i in 0 until n) {
                if (x[i] == 0.0) continue
                y[i] += w * x[i] * r.milliAmps
                for (j in 0 until n) if (x[j] != 0.0) a[i][j] += w * x[i] * x[j]
            }
        }
        val b = DoubleArray(n) { priorOf(keys[it]) }
        for (i in 0 until n) {
            val lam = priorWeight(keys[i])
            a[i][i] += lam
            y[i] += lam * b[i]
        }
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
        return EnergyModel(keys.withIndex().associate { (i, k) -> k to b[i] }, usable.sumOf { it.durSec } / 60.0)
    }

    /**
     * Divide i mAh di [rows] tra le voci: previsione di ogni voce riscalata sul consumo misurato del minuto,
     * poi CPU, rete e luminosità a chi era attivo ([isWebApp] = app in GeckoView). Le parti sommano alla
     * batteria usata; ogni voce ricorda di cui (vedi [EnergyShare.parts]). I minuti in carica non contano.
     */
    fun attribute(rows: List<EnergyRow>, model: EnergyModel, isWebApp: (String) -> Boolean): Map<String, EnergyShare> {
        val mah = HashMap<String, HashMap<String, Double>>()
        val sec = HashMap<String, Double>()
        fun give(key: String, v: Double, part: String) {
            val p = mah.getOrPut(key) { HashMap() }
            p[part] = (p[part] ?: 0.0) + v
        }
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
                give(BASE, used, PART_OWN)
                continue
            }
            val scale = used / predicted
            for ((k, ma) in parts) {
                val v = ma * scale
                when (k) {
                    CPU_APP -> split(v, cpuAppUsers(r), PART_CPU, ::give)
                    CPU_WEB -> {
                        val users = r.tags.keys.filter { it.startsWith("app:") && isWebApp(it.removePrefix("app:")) }
                            .associateWith { r.share(it) }
                        if (users.values.sum() > 0) split(v, users, PART_CPU, ::give) else {
                            give(BROWSER_BG, v, PART_CPU)
                            sec[BROWSER_BG] = (sec[BROWSER_BG] ?: 0.0) + r.durSec
                        }
                    }
                    NET -> split(v, netUsers(r, isWebApp), PART_NET, ::give)
                    BRIGHT -> split(v, LIT_STATES.associateWith { r.share(it) }, PART_BRIGHT, ::give)
                    else -> give(k, v, PART_OWN)
                }
            }
        }
        return mah.mapValues { (k, p) -> EnergyShare(p.values.sum(), sec[k] ?: 0.0, p) }
    }

    /** Righe al massimo su cui si spalma un blocco di CPU del browser. */
    private const val MAX_SPREAD_ROWS = 10

    /**
     * La CPU di GeckoView arriva a blocchi (Android aggiorna le statistiche per processo ogni tanto: 0, 0, 40 s,
     * 0, 0, 135 s). Ogni blocco si divide sui minuti di fila dal precedente con un'app web aperta (al massimo
     * [MAX_SPREAD_ROWS], non oltre una pausa tra sessioni); senza minuti col browser resta dov'è. Il totale non
     * cambia. Solo per il modello: il CSV esportato resta com'è.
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
                // L'ultimo prende il resto: la somma resta esatta.
                val part = if (n == targets.lastIndex) ms - given else (ms * sorted[j].durSec / totalSec).toLong()
                given += part
                out[j] = out[j].copy(cpuWebMs = out[j].cpuWebMs + part)
            }
        }
        return out
    }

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
                // Il video dal PC (decine di Mbit/s, contato dal plugin dal 30/12/2026).
                t == EnergyStats.SUNFLOWER_WINDOW || t == EnergyStats.SUNFLOWER_FULL -> 3.0
                t.startsWith("app:") && isWebApp(t.removePrefix("app:")) -> 2.0
                t == "kde" || t == "party" -> 1.0
                t.startsWith("app:") -> 0.5
                else -> 0.0
            }
            if (w > 0) put(t, w * r.share(t))
        }
    }

    /** Divide [v] secondo i pesi; senza nessuno a cui darlo va al consumo basale. */
    private inline fun split(v: Double, weights: Map<String, Double>, part: String, give: (String, Double, String) -> Unit) {
        val tot = weights.values.sum()
        if (tot <= 0) give(BASE, v, part) else weights.forEach { (k, w) -> give(k, v * w / tot, part) }
    }
}
