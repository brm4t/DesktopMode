package it.brm4t.desktopmode.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.brm4t.desktopmode.desktop.DesktopSession
import it.brm4t.desktopmode.desktop.EnergyModel
import it.brm4t.desktopmode.desktop.EnergyModels
import it.brm4t.desktopmode.desktop.EnergyRecorder
import it.brm4t.desktopmode.desktop.EnergyRow
import it.brm4t.desktopmode.desktop.EnergyShare
import it.brm4t.desktopmode.desktop.EnergyStats
import it.brm4t.desktopmode.desktop.EnergySummary
import it.brm4t.desktopmode.desktop.Unrecorded
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private val EMuted = Color(0xFFB0B4BC)
private val EText = Color(0xFFE6E8EC)
private val ECard = it.brm4t.desktopmode.ui.theme.Fdc.Surface

/** Periodi della schermata: oggi, ieri, ultimi 7 e 30 giorni. */
private val PERIODS = listOf("Oggi", "Ieri", "7 giorni", "30 giorni")

/** Righe della tabella "Per funzione"; le altre finiscono sommate in fondo. */
private const val MAX_LINES = 15

/** Sotto tanti minuti a batteria con la funzione attiva il suo consumo in più è segnato "pochi dati". */
private const val FEW_DATA_MIN = 15

/** Etichette tecniche, utili nei conti ma non nella descrizione di una sessione. */
private val QUIET_TAGS = setOf(
    "phone", "phone:trackpad", "phone:other", "phone:dark", "phone:locked", "phone:off", "ai:loaded", "monitor2",
)

/** App che girano in GeckoView: la CPU del browser va a loro. */
private fun isWebApp(appId: String) = appId == APP_FIRE || appId.startsWith(WEBAPP_PREFIX)

/** Quello che vale per tutti i periodi: righe, costi imparati e sessioni recenti (con i loro totali). */
private class EnergyData(
    val rows: List<EnergyRow>,
    val model: EnergyModel,
    val sessions: List<Pair<List<EnergyRow>, EnergySummary>>,
    /** Ripartizione su tutti i dati: quanto usa ogni funzione mentre è attiva, al netto del resto. */
    val overall: Map<String, EnergyShare>,
)

/** I conti del periodo scelto. */
private class EnergyPeriod(
    val index: Int,
    val summary: EnergySummary,
    val shares: Map<String, EnergyShare>,
    val unrecorded: Unrecorded?,
)

private fun startOfDay(daysAgo: Int): Long = Calendar.getInstance().apply {
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    add(Calendar.DAY_OF_YEAR, -daysAgo)
}.timeInMillis

private fun span(sec: Double): String {
    val min = (sec / 60).roundToInt()
    return when {
        min < 1 -> "${sec.roundToInt()} s"
        min < 60 -> "$min min"
        else -> "${min / 60} h ${min % 60} min"
    }
}

/** Percentuale di batteria con due decimali ("3,47%"). */
private fun pct(value: Double): String = String.format(Locale.ITALY, "%.2f%%", value)

private fun cpu(ms: Double): String = if (ms < 60_000) "${(ms / 1000).roundToInt()} s" else "%.1f min".format(ms / 60_000)

/**
 * Sezione "Consumi" dell'app Attività: interruttore, totali del periodo, consumo per funzione,
 * costo aggiuntivo stimato, sessioni recenti, esporta/cancella. Dati da [EnergyRecorder].
 * [compact] = finestra stretta (telefono in verticale): pulsanti a capo e tabella con meno colonne.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EnergyPanel(controller: PresentationController, compact: Boolean = false) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    remember { DesktopSession.loadEnergyLog() }
    val on = DesktopSession.energyLog
    var data by remember { mutableStateOf<EnergyData?>(null) }
    var period by remember { mutableIntStateOf(0) }
    var allSessions by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val revision = EnergyRecorder.revision
    var updatedAt by remember { mutableStateOf(0L) }
    /** Capacità della batteria (mAh): 0 = non si sa, si mostrano solo i mAh. */
    var capacity by remember { mutableStateOf(0.0) }
    LaunchedEffect(revision, on) {
        capacity = EnergyRecorder.batteryCapacityMah(context)
        val rows = EnergyRecorder.load(context)
        // I conti fuori dal thread della schermata: con 30 giorni di righe la bloccherebbero.
        data = withContext(Dispatchers.Default) {
            // Il modello impara da tutti i dati (più ce ne sono meglio è); la tabella è del periodo scelto.
            val model = EnergyModels.fit(rows)
            EnergyData(
                rows,
                model,
                EnergyStats.sessions(rows).takeLast(30).reversed().map { it to EnergyStats.summarize(it) },
                EnergyModels.attribute(rows, model, ::isWebApp),
            )
        }
        updatedAt = System.currentTimeMillis()
    }
    val label: (String) -> String = { EnergyStats.label(it, controller::appLabel) }
    // Batteria usata in % (con i mAh accanto) e consumo in % all'ora; senza capacità solo mAh e mA.
    val used: (Double) -> String = { mah ->
        if (capacity > 0) "${pct(mah / capacity * 100)} (${mah.roundToInt()} mAh)" else "${mah.roundToInt()} mAh"
    }
    val perHour: (Double) -> String = { ma ->
        if (capacity > 0) "${pct(ma / capacity * 100)}/ora (${ma.roundToInt()} mA)" else "${ma.roundToInt()} mA"
    }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(ECard).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val updated: @Composable () -> Unit = {
            if (on && updatedAt > 0) {
                Text(
                    "aggiornato alle " + SimpleDateFormat("HH:mm:ss", Locale.ITALY).format(Date(updatedAt)),
                    color = EMuted, fontSize = 11.sp, modifier = Modifier.padding(end = 8.dp),
                )
            }
        }
        val chips: @Composable () -> Unit = {
            // Dati fino a adesso (altrimenti arrivano ogni 5 minuti).
            if (on) EnergyChip("Aggiorna", selected = false) { EnergyRecorder.refreshNow() }
            EnergyChip(if (on) "Registrazione accesa" else "Registrazione spenta", selected = on) {
                EnergyRecorder.setEnabled(!on)
            }
        }
        if (compact) {
            // Stretta: titolo e ora sopra, pulsanti sotto (in riga non ci stanno).
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Consumi", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                updated()
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { chips() }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Consumi", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                updated()
                chips()
            }
        }
        if (!on) {
            Text(
                "Accesa, ogni minuto l'app annota quanto scende la batteria e cosa è attivo (monitor e tipo di " +
                    "collegamento, app in primo piano, desktop nel browser, KDE, AI). Pesa pochissimo e i dati " +
                    "restano sul telefono per ${EnergyRecorder.KEEP_DAYS} giorni.",
                color = EMuted, fontSize = 12.sp,
            )
        }
        val all = data
        if (all == null) {
            Text("Lettura…", color = EMuted, fontSize = 12.sp)
            return@Column
        }
        if (all.rows.isEmpty()) {
            if (on) Text("Ancora nessun dato: si comincia a vedere qualcosa dopo pochi minuti d'uso.", color = EMuted, fontSize = 12.sp)
            return@Column
        }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PERIODS.forEachIndexed { i, name -> EnergyChip(name, selected = period == i) { period = i } }
        }
        val model = all.model
        val shown by produceState<EnergyPeriod?>(null, all, period, capacity) {
            val index = period
            val cap = capacity
            value = withContext(Dispatchers.Default) {
                val (from, to) = when (index) {
                    0 -> startOfDay(0) to Long.MAX_VALUE
                    1 -> startOfDay(1) to startOfDay(0)
                    2 -> startOfDay(6) to Long.MAX_VALUE
                    else -> startOfDay(29) to Long.MAX_VALUE
                }
                val inPeriod = all.rows.filter { it.startMs in from until to }
                EnergyPeriod(
                    index,
                    EnergyStats.summarize(inPeriod),
                    EnergyModels.attribute(inPeriod, model, ::isWebApp),
                    EnergyStats.unrecorded(all.rows, from, to, cap),
                )
            }
        }
        // Appena cambiato periodo i conti sono ancora di quello di prima: meglio non mostrarli.
        val current = shown?.takeIf { it.index == period }
        if (current == null) {
            Text("Calcolo…", color = EMuted, fontSize = 12.sp)
        } else if (current.summary.seconds == 0L) {
            Text("Nessun dato in questo periodo.", color = EMuted, fontSize = 12.sp)
        } else {
            val summary = current.summary
            val shares = current.shares
            val head = buildList {
                add("Registrato ${span(summary.seconds.toDouble())}")
                if (summary.batterySeconds < summary.seconds) add("a batteria ${span(summary.batterySeconds.toDouble())}")
            }
            Text(head.joinToString("  ·  "), color = EText, fontSize = 13.sp)
            val power = buildList {
                if (summary.batterySeconds >= 60) add("batteria usata ${used(summary.usedMah)}")
                summary.avgMilliAmps?.let { add("media ${perHour(it)}") }
                summary.maxTempTenths?.takeIf { it > 0 }?.let { add("batteria fino a ${it / 10} °C") }
            }
            if (power.isNotEmpty()) Text(power.joinToString("  ·  "), color = EText, fontSize = 13.sp)
            // Perché il livello della batteria scende più del totale: il resto è fuori da DesktopMode.
            current.unrecorded?.takeIf { it.seconds >= 60 }?.let { u ->
                Text(
                    "Non registrato (DesktopMode non in uso): ${span(u.seconds.toDouble())} a batteria, " +
                        "circa ${u.percent.roundToInt()}%",
                    color = EMuted, fontSize = 12.sp,
                )
            }
            Text(
                "CPU: app ${cpu(summary.cpuAppMs.toDouble())}, browser ${cpu(summary.cpuWebMs.toDouble())}  ·  " +
                    "rete ${(summary.rxBytes + summary.txBytes) / 1_048_576} MB",
                color = EMuted, fontSize = 12.sp,
            )

            // Consumo basale a sé: è del telefono acceso, non di una funzione.
            val pcts = capacity > 0
            shares[EnergyStats.BASE_TAG]?.takeIf { it.batterySeconds >= 60 }?.let { b ->
                Text(
                    "${label(EnergyStats.BASE_TAG)}: ${used(b.usedMah)}" + (b.avgMilliAmps?.let { "  ·  ${perHour(it)}" } ?: ""),
                    color = EText, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp),
                )
            }

            // Per funzione: la parte di batteria di ognuna (le righe, col consumo basale, fanno il totale).
            Text("Per funzione", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
            EnergyTableRow("Funzione", "Tempo", if (pcts) "% usata" else "mAh", if (pcts) "% all'ora" else "–", "mA medi", "CPU", header = true, compact = compact)
            val byTag = summary.tags.associateBy { it.tag }
            val lines = shares.entries.filter { it.key != EnergyStats.BASE_TAG && it.value.usedMah >= 0.05 }
                .sortedByDescending { it.value.usedMah }
            lines.take(MAX_LINES).forEach { (tag, s) ->
                    val t = byTag[tag]
                    EnergyTableRow(
                        label(tag),
                        span(t?.seconds ?: s.batterySeconds),
                        if (pcts) pct(s.usedMah / capacity * 100) else s.usedMah.roundToInt().toString(),
                        s.avgMilliAmps?.takeIf { pcts }?.let { pct(it / capacity * 100) } ?: "–",
                        s.avgMilliAmps?.roundToInt()?.toString() ?: "–",
                        t?.let { cpu(it.cpuMs) } ?: "–",
                        compact = compact,
                    )
                }
            // Le voci più piccole in una riga sola: così la somma torna anche quando sono tante.
            val rest = lines.drop(MAX_LINES).sumOf { it.value.usedMah }
            if (rest > 0) {
                EnergyTableRow(
                    "Altre ${lines.size - MAX_LINES} voci", "–",
                    if (pcts) pct(rest / capacity * 100) else rest.roundToInt().toString(),
                    "–", "–", "–", compact = compact,
                )
            }
            if (pcts) {
                Text(
                    "Percentuali su una batteria di circa ${capacity.roundToInt()} mAh (stimata dal telefono). " +
                        // In finestra stretta la colonna "% all'ora" (e la CPU) non c'è: la si vede allargandola.
                        if (compact) "Allargando la finestra compaiono anche % all'ora e CPU."
                        else "\"% all'ora\" = quanto scenderebbe la batteria in un'ora con quella funzione attiva.",
                    color = EMuted, fontSize = 11.sp,
                )
            }
            Text(
                "Ogni minuto il consumo misurato si divide tra le funzioni attive con un modello che impara dai " +
                    "tuoi dati (schermo, CPU, rete, collegamento): consumo basale e righe sommano alla batteria " +
                    "usata. \"mA medi\" = quanto usa la funzione da sola mentre è attiva. Contano solo i minuti a " +
                    "batteria: in carica (es. hub alimentato) il consumo non si può misurare.",
                color = EMuted, fontSize = 11.sp,
            )
        }

        // Quanto si consuma in più usando ogni funzione (su tutti i dati). Prima c'erano i costi interni del
        // modello (CPU per core, rete, luminosità): numeri che non dicevano niente, perché quei consumi sono
        // già dentro le app e gli schermi che li usano. Qui restano solo funzioni che si possono usare o no.
        Text("Quanto consuma in più ogni funzione", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
        val extraText: (Double) -> String = { ma ->
            if (capacity > 0 && !compact) "+${pct(ma / capacity * 100)}/ora (${ma.roundToInt()} mA)" else "+${ma.roundToInt()} mA"
        }
        all.overall[EnergyStats.BASE_TAG]?.avgMilliAmps?.let { base ->
            Text(
                "${label(EnergyStats.BASE_TAG)} (telefono acceso con lo schermo spento e niente in uso): " +
                    if (capacity > 0) "${pct(base / capacity * 100)}/ora (${base.roundToInt()} mA)" else "${base.roundToInt()} mA",
                color = EText, fontSize = 12.sp,
            )
        }
        // Dalla più cara; quelle viste poco (meno di [FEW_DATA_MIN] minuti a batteria) in grigio e in fondo.
        val extras = all.overall.entries
            .filter { (k, s) -> k != EnergyStats.BASE_TAG && s.avgMilliAmps != null }
            .sortedWith(
                compareBy<Map.Entry<String, EnergyShare>> { it.value.batterySeconds < FEW_DATA_MIN * 60 }
                    .thenByDescending { it.value.avgMilliAmps },
            )
        if (extras.isEmpty()) {
            Text("Servono almeno qualche minuto a batteria con la funzione attiva.", color = EMuted, fontSize = 12.sp)
        }
        extras.forEach { (key, s) ->
            val few = s.batterySeconds < FEW_DATA_MIN * 60
            Row {
                Text(label(key), color = if (few) EMuted else EText, fontSize = 12.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    extraText(s.avgMilliAmps!!) + if (few) "  ·  pochi dati" else "  ·  ${span(s.batterySeconds)}",
                    color = if (few) EMuted else EText, fontSize = 12.sp,
                )
            }
        }
        Text(
            "Quanto scende in più la batteria mentre la funzione è attiva, rispetto a non usarla (CPU, rete, " +
                "schermo e collegamento che usa sono già dentro). Accanto, il tempo a batteria da cui è stimato: " +
                "più è lungo, più il numero è affidabile. " +
                (if (model.learnedMinutes < 1) "Ancora nessun minuto a batteria: per ora sono stime di partenza."
                else "Calcolato su ${span(model.learnedMinutes * 60)} a batteria degli ultimi ${EnergyRecorder.KEEP_DAYS} giorni."),
            color = EMuted, fontSize = 11.sp,
        )

        // Sessioni recenti.
        val sessions = all.sessions
        Text("Sessioni recenti", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
        val day = remember { SimpleDateFormat("dd/MM HH:mm", Locale.ITALY) }
        val hour = remember { SimpleDateFormat("HH:mm", Locale.ITALY) }
        (if (allSessions) sessions else sessions.take(6)).forEach { (s, sum) ->
            // Prima dove si vedeva il desktop (è quello che distingue le sessioni), poi le funzioni più usate.
            val where = s.firstNotNullOfOrNull { EnergyStats.connection(it) }
            val used3 = sum.tags.filter { it.tag !in QUIET_TAGS && it.tag != where }.sortedByDescending { it.seconds }
                .take(3).map { it.tag }
            val what = (listOfNotNull(where) + used3).joinToString(", ") { label(it) }.ifEmpty { "Telefono" }
            val use = when {
                sum.avgMilliAmps != null -> "${used(sum.usedMah)}, ${perHour(sum.avgMilliAmps!!)}"
                else -> "in carica"
            }
            val temp = sum.maxTempTenths?.takeIf { it > 0 }?.let { "  ·  max ${it / 10} °C" }.orEmpty()
            // Livello all'inizio e alla fine: si vede subito se la sessione era a batteria quasi scarica
            // (sotto il 20% il telefono consuma molto di più per lo stesso lavoro). Il livello di una riga
            // è quello alla fine del suo minuto: per l'inizio basta la prima.
            val levels = s.first().level.let { a -> s.last().level.let { b -> if (a >= 0 && b >= 0) "  ·  batteria $a% → $b%" else "" } }
            Column {
                Text(
                    "${day.format(Date(s.first().startMs))}–${hour.format(Date(s.last().endMs))}$levels  ·  ${span(sum.seconds.toDouble())}  ·  $use$temp",
                    color = EText, fontSize = 12.sp,
                )
                Text(what, color = EMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (sessions.size > 6) {
            EnergyChip(if (allSessions) "Mostra meno" else "Mostra tutte (${sessions.size})", selected = false) { allSessions = !allSessions }
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(top = 4.dp),
        ) {
            EnergyChip("Esporta CSV", selected = false) {
                scope.launch {
                    message = EnergyRecorder.exportCsv(context, label).fold(
                        { "Salvato in Download: $it" },
                        { "Esportazione non riuscita: ${it.message}" },
                    )
                }
            }
            EnergyChip(if (confirmClear) "Conferma: cancella tutto" else "Cancella dati", selected = confirmClear) {
                if (!confirmClear) {
                    confirmClear = true
                } else {
                    confirmClear = false
                    scope.launch {
                        EnergyRecorder.clear(context)
                        message = "Dati dei consumi cancellati."
                    }
                }
            }
        }
        message?.let { Text(it, color = EText, fontSize = 12.sp) }
    }
}

/** Riga della tabella "Per funzione"; [compact] tiene solo nome, tempo, % usata e mA (ci stanno in 360 dp). */
@Composable
private fun EnergyTableRow(
    name: String, time: String, used: String, hour: String, ma: String, cpu: String,
    header: Boolean = false, compact: Boolean = false,
) {
    val color = if (header) EMuted else EText
    val size = if (header) 11.sp else 12.sp
    if (compact) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, color = color, fontSize = size, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(time, color = color, fontSize = size, textAlign = TextAlign.End, maxLines = 1, modifier = Modifier.width(72.dp))
            Text(used, color = color, fontSize = size, textAlign = TextAlign.End, maxLines = 1, modifier = Modifier.width(60.dp))
            Text(ma, color = color, fontSize = size, textAlign = TextAlign.End, maxLines = 1, modifier = Modifier.width(56.dp))
        }
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(name, color = color, fontSize = size, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Text(time, color = color, fontSize = size, textAlign = TextAlign.End, modifier = Modifier.width(84.dp))
        Text(used, color = color, fontSize = size, textAlign = TextAlign.End, modifier = Modifier.width(70.dp))
        Text(hour, color = color, fontSize = size, textAlign = TextAlign.End, modifier = Modifier.width(76.dp))
        Text(ma, color = color, fontSize = size, textAlign = TextAlign.End, modifier = Modifier.width(64.dp))
        Text(cpu, color = color, fontSize = size, textAlign = TextAlign.End, modifier = Modifier.width(64.dp))
    }
}

@Composable
private fun EnergyChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        color = Color.White,
        fontSize = 12.sp,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) it.brm4t.desktopmode.ui.theme.Fdc.accentFill else Color(0xFF2E3138))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}
