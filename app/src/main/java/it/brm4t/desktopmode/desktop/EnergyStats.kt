package it.brm4t.desktopmode.desktop

import it.brm4t.desktopmode.remote.api.RemoteStreamApi
import kotlin.math.max

/*
 * Logica pura delle statistiche dei consumi (niente classi Android: si prova sul PC, vedi EnergyStatsTest).
 *
 * Android non dice quanta batteria consuma ogni parte di un'app: EnergyRecorder annota ogni minuto quanto
 * scende il contatore di carica del telefono e quali funzioni ("etichette") erano attive e per quanti secondi.
 * Da qui si ricavano i totali per funzione, per giorno e per sessione, e una stima di quanto AGGIUNGE
 * ogni funzione (confrontando i minuti con e senza, a parità del resto).
 */

/** Un minuto registrato (a volte qualche secondo in più o in meno). */
internal data class EnergyRow(
    /** Inizio, in ms dall'epoca (ora del telefono). */
    val startMs: Long,
    val durSec: Int,
    /** µAh scesi nel contatore di carica (negativo = è salito: si stava caricando). */
    val usedUah: Long,
    /** In carica (anche solo all'inizio o alla fine del minuto): il consumo non si può misurare. */
    val charging: Boolean,
    /** Livello della batteria (%) alla fine del minuto. */
    val level: Int,
    /** Temperatura della batteria alla fine, in decimi di °C. */
    val tempTenths: Int,
    /** CPU del processo principale (plancia, app interne, giochi) nel minuto. */
    val cpuAppMs: Long,
    /** CPU dei processi di GeckoView (schede, GPU, video) nel minuto. */
    val cpuWebMs: Long,
    val rxBytes: Long,
    val txBytes: Long,
    /** Etichetta → secondi in cui era attiva nel minuto (al massimo [durSec]). */
    val tags: Map<String, Int>,
    /**
     * Luminosità media dello schermo del telefono mentre era acceso, in millesimi (0..1000); -1 = non si sa
     * (righe di prima del 28/12/2026, o schermo sempre spento). Con le stesse funzioni attive il telefono
     * passava da 1 a 9 mAh/min: senza la luminosità il modello dava la differenza a caso.
     */
    val brightness: Int = -1,
) {
    /** Luminosità 0..1, o null se non si sa. */
    val brightnessFraction: Double? get() = if (brightness < 0) null else brightness / 1000.0

    val endMs: Long get() = startMs + durSec * 1000L

    /** Quota del minuto in cui [tag] era attiva (0..1). */
    fun share(tag: String): Double =
        if (durSec <= 0) 0.0 else ((tags[tag] ?: 0).toDouble() / durSec).coerceIn(0.0, 1.0)

    /** Corrente media del telefono nel minuto (mA); ha senso solo se non era in carica. */
    val milliAmps: Double get() = if (durSec <= 0) 0.0 else usedUah / 1000.0 * 3600.0 / durSec

    /** Una riga del file del giorno: `inizio;durata;µAh;carica;livello;temp;cpuApp;cpuWeb;rx;tx;tag=s|tag=s;luce`. */
    fun encode(): String = buildString {
        append(startMs).append(';').append(durSec).append(';').append(usedUah).append(';')
        append(if (charging) 1 else 0).append(';').append(level).append(';').append(tempTenths).append(';')
        append(cpuAppMs).append(';').append(cpuWebMs).append(';').append(rxBytes).append(';').append(txBytes).append(';')
        tags.entries.joinTo(this, "|") { "${it.key}=${it.value}" }
        append(';').append(brightness)
    }

    companion object {
        /** null se la riga è rovinata (es. scrittura interrotta): si salta. */
        fun decode(line: String): EnergyRow? = runCatching {
            val f = line.split(';')
            if (f.size < 11) return null
            val tags = if (f[10].isEmpty()) emptyMap() else f[10].split('|').associate { kv ->
                val i = kv.lastIndexOf('=')
                kv.substring(0, i) to kv.substring(i + 1).toInt()
            }
            EnergyRow(
                startMs = f[0].toLong(), durSec = f[1].toInt(), usedUah = f[2].toLong(), charging = f[3] == "1",
                level = f[4].toInt(), tempTenths = f[5].toInt(), cpuAppMs = f[6].toLong(), cpuWebMs = f[7].toLong(),
                rxBytes = f[8].toLong(), txBytes = f[9].toLong(), tags = tags,
                // Campo aggiunto il 28/12/2026: le righe vecchie non ce l'hanno.
                brightness = f.getOrNull(11)?.toIntOrNull() ?: -1,
            ).takeIf { it.durSec > 0 }
        }.getOrNull()

        /** I nomi delle etichette finiscono nel file: niente separatori. */
        fun cleanTag(s: String): String = s.replace(';', '_').replace('|', '_').replace('=', '_')
    }
}

/** Totali di una funzione in un periodo. */
internal data class EnergyTagStat(
    val tag: String,
    /** Secondi in cui era attiva (anche in carica). */
    val seconds: Double,
    /** Secondi attiva a batteria: solo questi contano per i mA. */
    val batterySeconds: Double,
    /** mAh del telefono nei minuti a batteria in cui era attiva (in proporzione al tempo). */
    val usedMah: Double,
    /** CPU della nostra app (tutti i processi) mentre era attiva, in proporzione. */
    val cpuMs: Double,
) {
    /** Corrente media del telefono mentre era attiva (mA); null se troppo poco tempo a batteria. */
    val avgMilliAmps: Double? get() = if (batterySeconds >= 60) usedMah / (batterySeconds / 3600.0) else null
}

internal data class EnergySummary(
    val seconds: Long,
    val batterySeconds: Long,
    val usedMah: Double,
    val cpuAppMs: Long,
    val cpuWebMs: Long,
    val rxBytes: Long,
    val txBytes: Long,
    /** Temperatura massima della batteria (decimi di °C); null senza righe. */
    val maxTempTenths: Int?,
    /** Funzioni dalla più "costosa" (mAh) alla meno; a parità, la più usata. */
    val tags: List<EnergyTagStat>,
) {
    val avgMilliAmps: Double? get() = if (batterySeconds >= 60) usedMah / (batterySeconds / 3600.0) else null
}

/** Tempo a batteria non registrato e punti (%) di batteria scesi intanto. */
internal data class Unrecorded(val seconds: Long, val percent: Double)

internal object EnergyStats {
    /** Tra due righe più di così = sessioni diverse. */
    const val SESSION_GAP_MS = 3 * 60_000L

    /** Etichetta di riferimento delle app in primo piano: le altre app si confrontano con il desktop vuoto. */
    const val REFERENCE_TAG = "app:desktop"

    /**
     * Sunflower col video in finestra (TextureView) e a schermo intero (SurfaceView), dal 30/12/2026.
     * Senza video (scelta del PC, sospeso), e nelle righe di prima, resta l'etichetta normale dell'app.
     */
    const val SUNFLOWER_WINDOW = "app:" + it.brm4t.desktopmode.presentation.APP_REMOTE_GAME + ":finestra"
    const val SUNFLOWER_FULL = "app:" + it.brm4t.desktopmode.presentation.APP_REMOTE_GAME + ":intero"

    /**
     * CPU (ms), byte ricevuti e inviati dal plugin di Sunflower in un minuto, dai suoi contatori a inizio
     * [b] e fine [c] (RemoteStreamApi.USAGE_*). Se a un capo il plugin non era collegato il minuto non si
     * sa: zero. Processo del plugin ripartito (pid diverso): la sua CPU ricomincia da zero, vale tutta
     * quella di [c]; la rete è dell'uid e non riparte.
     */
    fun pluginDelta(b: LongArray?, c: LongArray?): LongArray {
        if (b == null || c == null) return LongArray(3)
        val sameProcess = b[RemoteStreamApi.USAGE_PID] == c[RemoteStreamApi.USAGE_PID]
        val cpu = if (sameProcess) c[RemoteStreamApi.USAGE_CPU_MS] - b[RemoteStreamApi.USAGE_CPU_MS] else c[RemoteStreamApi.USAGE_CPU_MS]
        return longArrayOf(
            cpu.coerceAtLeast(0),
            (c[RemoteStreamApi.USAGE_RX_BYTES] - b[RemoteStreamApi.USAGE_RX_BYTES]).coerceAtLeast(0),
            (c[RemoteStreamApi.USAGE_TX_BYTES] - b[RemoteStreamApi.USAGE_TX_BYTES]).coerceAtLeast(0),
        )
    }

    /** Etichetta di WeYou (anche con la finestra dietro un'altra, mentre una partita è aperta). */
    const val WEYOU_TAG = "app:" + it.brm4t.desktopmode.presentation.APP_WEYOU

    /**
     * Dal 1/1/2027 la CPU di Cemu (processo del plugin WeYou, altro uid) è sommata a cpu_app. Nelle righe di
     * WeYou di prima mancava: minuti da ~2 A con pochi secondi di CPU, che insegnavano al modello un costo
     * enorme per il lucchetto del telefono (sempre acceso insieme al gioco).
     */
    const val WEYOU_CPU_SINCE_MS = 1_798_758_000_000L // 1/1/2027 00:00 ora italiana

    /** Etichetta di FunCenter2 (come [WEYOU_TAG]: anche con la finestra dietro un'altra, a partita aperta). */
    const val FUNCENTER2_TAG = "app:" + it.brm4t.desktopmode.presentation.APP_FUNCENTER2

    /**
     * Come [WEYOU_CPU_SINCE_MS] per FunCenter2: la CPU di ARMSX2 (processo del plugin) è in cpu_app solo da
     * questa build; le righe di FunCenter2 di prima (provato dalla sera del 1/1/2027) non servono a imparare.
     */
    const val FUNCENTER2_CPU_SINCE_MS = 1_798_840_800_000L // 1/1/2027 23:00 ora italiana

    /**
     * CPU (ms) del plugin di un emulatore (WeYou, FunCenter2) in un minuto, dai suoi [pid, ms] a inizio [b]
     * e fine [c]; come [pluginDelta].
     */
    fun emuCpuDelta(b: LongArray?, c: LongArray?): Long {
        if (b == null || c == null || b.size < 2 || c.size < 2) return 0
        val cpu = if (b[0] == c[0]) c[1] - b[1] else c[1]
        return cpu.coerceAtLeast(0)
    }

    /** Voce del consumo basale nella ripartizione ([EnergyModels]): non è un'etichetta registrata. */
    const val BASE_TAG = "base"

    /**
     * La riga ha lo stato del telefono. Dal 27/12/2026 ogni minuto ne ha uno (anche "phone:other" e
     * "phone:dark"); le righe di prima senza nessuno sono ambigue (col monitor il telefono poteva essere
     * spento o su un'altra app) e non servono a imparare i costi.
     */
    fun hasPhoneState(row: EnergyRow): Boolean = row.tags.keys.any { it == "phone" || it.startsWith("phone:") }

    /**
     * Sotto questo livello (%) i minuti restano fuori dalla stima dei costi: con la batteria quasi
     * scarica il telefono di prova arriva a consumare 2–3 volte tanto per lo stesso lavoro (tensione bassa,
     * caldo), e la funzione attiva in quei minuti si prenderebbe un costo che non è suo.
     */
    const val LOW_BATTERY_LEVEL = 20

    /**
     * Corregge le righe registrate prima del 27/12/2026: lo schermo virtuale del desktop nel browser finiva
     * anche in "cast:altro" (Schermo esterno), contato due volte. Il browser si ferma quando si collega un
     * monitor, quindi "web" e "cast:altro" nello stesso minuto erano sempre lo stesso schermo.
     */
    fun fixLegacyTags(row: EnergyRow): EnergyRow =
        if ("web" in row.tags && "cast:altro" in row.tags) row.copy(tags = row.tags - "cast:altro") else row

    /** Periodi non registrati più lunghi di così non si contano: nel frattempo il telefono può aver fatto di tutto. */
    private const val MAX_UNRECORDED_MS = 12 * 3600_000L

    /**
     * Batteria scesa mentre non si registrava (DesktopMode non in uso), tra le righe che finiscono in
     * [from]..[to]: livello prima e dopo il buco, tolto quello che ha usato la riga dopo (il livello di una
     * riga è quello alla fine). Solo buchi a batteria: se in mezzo il telefono è stato caricato il livello
     * non dice niente. È una stima (il livello è intero); null senza capacità o senza buchi.
     */
    fun unrecorded(rows: List<EnergyRow>, from: Long, to: Long, capacityMah: Double): Unrecorded? {
        if (capacityMah <= 0) return null
        var seconds = 0L
        var percent = 0.0
        for ((a, b) in rows.sortedBy { it.startMs }.zipWithNext()) {
            val gap = b.startMs - a.endMs
            if (b.startMs < from || b.startMs >= to || gap < 30_000 || gap > MAX_UNRECORDED_MS) continue
            if (a.charging || b.charging || a.level < 0 || b.level < 0) continue
            val drop = a.level - b.level - b.usedUah / 1000.0 / capacityMah * 100
            // Salito di più dell'errore d'arrotondamento: caricato nel frattempo.
            if (drop < -2) continue
            seconds += gap / 1000
            percent += drop
        }
        return if (seconds > 0) Unrecorded(seconds, percent.coerceAtLeast(0.0)) else null
    }

    fun summarize(rows: List<EnergyRow>): EnergySummary {
        var seconds = 0L
        var batterySeconds = 0L
        var usedMah = 0.0
        var cpuApp = 0L
        var cpuWeb = 0L
        var rx = 0L
        var tx = 0L
        var maxTemp: Int? = null
        class Acc { var s = 0.0; var bs = 0.0; var mah = 0.0; var cpu = 0.0 }
        val acc = HashMap<String, Acc>()
        for (r in rows) {
            seconds += r.durSec
            cpuApp += r.cpuAppMs
            cpuWeb += r.cpuWebMs
            rx += r.rxBytes
            tx += r.txBytes
            maxTemp = max(maxTemp ?: Int.MIN_VALUE, r.tempTenths)
            if (!r.charging) {
                batterySeconds += r.durSec
                usedMah += r.usedUah / 1000.0
            }
            for ((tag, sec) in r.tags) {
                val share = r.share(tag)
                val a = acc.getOrPut(tag) { Acc() }
                a.s += sec.coerceAtMost(r.durSec)
                a.cpu += share * (r.cpuAppMs + r.cpuWebMs)
                if (!r.charging) {
                    a.bs += share * r.durSec
                    a.mah += share * r.usedUah / 1000.0
                }
            }
        }
        val tags = acc.map { (t, a) -> EnergyTagStat(t, a.s, a.bs, a.mah, a.cpu) }
            .sortedWith(compareByDescending<EnergyTagStat> { it.usedMah }.thenByDescending { it.seconds })
        return EnergySummary(seconds, batterySeconds, usedMah, cpuApp, cpuWeb, rx, tx, maxTemp, tags)
    }

    /**
     * Dove si vedeva il desktop in un minuto: l'etichetta "cast:…", "web" o "phone:desktop" (aperto sul
     * telefono) attiva più a lungo; null se non era su nessuno schermo (launcher, altre app).
     */
    internal fun connection(row: EnergyRow): String? = connection(row.tags)

    /** Come sopra da etichetta → secondi. A parità vince lo schermo esterno, poi l'ordine alfabetico. */
    internal fun connection(tags: Map<String, Int>): String? =
        tags.entries.filter { it.key.startsWith("cast:") || it.key == "web" || it.key == "phone:desktop" }
            .maxWithOrNull(compareBy({ it.value }, { it.key != "phone:desktop" }, { it.key }))?.key

    /**
     * Righe consecutive (pause fino a [SESSION_GAP_MS]) = una sessione. In ordine di tempo.
     * Se cambia il collegamento (es. da Miracast al cavo, o dal telefono a un monitor) comincia una sessione nuova, così i consumi di
     * collegamenti diversi non si mescolano; i minuti col solo telefono restano nella sessione in corso.
     */
    fun sessions(rows: List<EnergyRow>): List<List<EnergyRow>> {
        val out = mutableListOf<MutableList<EnergyRow>>()
        var current: String? = null
        for (r in rows.sortedBy { it.startMs }) {
            val last = out.lastOrNull()?.last()
            val conn = connection(r)
            val changed = conn != null && current != null && conn != current
            if (last == null || r.startMs - last.endMs > SESSION_GAP_MS || changed) {
                out += mutableListOf(r)
                current = conn
            } else {
                out.last() += r
                if (conn != null) current = conn
            }
        }
        return out
    }

    /** Nome leggibile di un'etichetta; [appLabel] traduce gli id delle app interne. */
    fun label(tag: String, appLabel: (String) -> String): String = when {
        // Collegamenti: tutti finiscono in "Cast", così nella tabella si riconoscono a colpo d'occhio.
        tag == "cast:cavo" -> "HubCast"
        tag == "cast:miracast" -> "Miracast"
        tag == "cast:googlecast" -> "GoogleCast"
        tag == "cast:auto" -> "AutoCast"
        tag == "cast:altro" -> "Cast"
        tag == "web" -> "BrowserCast"
        tag == "monitor2" -> "Due monitor"
        // Nomi brevi scelti dall'utente (28/12/2026), come i collegamenti.
        tag == "phone" -> "Altre Schermate"
        tag == "phone:trackpad" -> "Touchpad"
        tag == "phone:desktop" -> "DesktopMobile"
        tag == "phone:other" -> "Telefono su altre app"
        tag == "phone:dark" -> "Schermo del telefono spento"
        tag == BASE_TAG -> "Consumo basale"
        tag == EnergyModels.BROWSER_BG -> "Browser in sottofondo"
        tag == EnergyModels.CPU_APP -> "CPU dell'app (per core)"
        tag == EnergyModels.CPU_WEB -> "CPU del browser (per core)"
        tag == EnergyModels.NET -> "Rete (ogni 10 MB/min)"
        tag == EnergyModels.BRIGHT -> "Luminosità del telefono (al massimo)"
        tag == "phone:locked" -> "Telefono col lucchetto (nero)"
        tag == "phone:off" -> "Telefono girato (schermo spento)"
        tag == "kde" -> "KDE Connect collegato"
        tag == "ai:busy" -> "AI locale al lavoro"
        tag == "ai:loaded" -> "AI locale in memoria"
        tag == "party" -> "Gioco di gruppo (Festa)"
        tag == REFERENCE_TAG -> "Desktop senza finestre"
        tag == SUNFLOWER_WINDOW -> "Sunflower in finestra"
        tag == SUNFLOWER_FULL -> "Sunflower a schermo intero"
        tag.startsWith("app:") -> appLabel(tag.removePrefix("app:"))
        else -> tag
    }

    /** CSV per l'esportazione (separatore ";" come vuole Excel in italiano). [time] formatta l'ora. */
    fun toCsv(rows: List<EnergyRow>, time: (Long) -> String, label: (String) -> String): String = buildString {
        appendLine("inizio;durata_s;mAh;in_carica;batteria_%;temperatura_C;cpu_app_ms;cpu_browser_ms;ricevuti_byte;inviati_byte;funzioni;luminosita_%")
        for (r in rows.sortedBy { it.startMs }) {
            append(time(r.startMs)).append(';').append(r.durSec).append(';')
            append("%.3f".format(java.util.Locale.ITALY, r.usedUah / 1000.0)).append(';')
            append(if (r.charging) "sì" else "no").append(';').append(r.level).append(';')
            append("%.1f".format(java.util.Locale.ITALY, r.tempTenths / 10.0)).append(';')
            append(r.cpuAppMs).append(';').append(r.cpuWebMs).append(';').append(r.rxBytes).append(';').append(r.txBytes).append(';')
            r.tags.entries.sortedByDescending { it.value }.joinTo(this, ", ") { "${label(it.key).replace(';', ',')} ${it.value}s" }
            append(';')
            if (r.brightness >= 0) append("%.1f".format(java.util.Locale.ITALY, r.brightness / 10.0))
            appendLine()
        }
    }
}
