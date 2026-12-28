package it.brm4t.desktopmode.presentation

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.brm4t.desktopmode.ai.AiEngine
import it.brm4t.desktopmode.desktop.AppMemory
import it.brm4t.desktopmode.desktop.DesktopSession
import it.brm4t.desktopmode.shizuku.PhoneStatus
import it.brm4t.desktopmode.shizuku.RunningApps
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import it.brm4t.desktopmode.shizuku.ShizukuShell
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val Muted = Color(0xFFB0B4BC)
private val Card = it.brm4t.desktopmode.ui.theme.Fdc.Surface

/** Schede dell'app Attività, come in Gestione attività di Windows (lì a lato, qui in alto). */
private val TABS = listOf("Processi", "Prestazioni", "Consumi")

/**
 * App "Attività" (punto 6 del piano Shizuku), in tre schede: Processi (finestre della plancia e,
 * con Shizuku, app Android in esecuzione con la chiusura forzata), Prestazioni (memoria, batteria,
 * temperature) e Consumi. Si adatta anche alla finestra stretta della plancia sul telefono in verticale.
 */
@Composable
fun TasksApp(window: InternalWindow, controller: PresentationController) {
    SideEffect { window.title = "Attività" }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var procs by remember { mutableStateOf<List<RunningApps.Proc>?>(null) }
    /** CPU recente per pacchetto (% di un core), letta insieme all'elenco: null = non ancora o senza Shizuku. */
    var cpu by remember { mutableStateOf<Map<String, Float>?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    val ready = ShizukuShell.ready
    // dumpsys meminfo è pesante (circa 3 s di lavoro): lo rileggiamo ogni 20 s, la memoria ogni 5 s.
    // Solo se la plancia si vede (monitor, browser o telefono): il giro gira anche con la finestra in
    // sottofondo, e col desktop del telefono chiuso continuava a leggere (7 s di CPU al minuto il 27/12).
    // Scheda scelta: resta finché la finestra è aperta.
    var tab by remember { mutableIntStateOf(0) }
    // Ridotta a icona la finestra resta composta (solo spostata fuori schermo): il giro si ferma. L'elenco
    // delle app (dumpsys) si legge solo in Processi, l'unica scheda che lo mostra; cambiando scheda o
    // riaprendo la finestra il giro riparte e rilegge subito.
    LaunchedEffect(ready, tab, window.minimized) {
        if (window.minimized) return@LaunchedEffect
        var n = 0
        while (true) {
            if (DesktopSession.presentationHost != null || DesktopSession.phoneDesktopVisible) {
                if (n % 4 == 0 && tab == 0) {
                    procs = if (ready) RunningApps.list() else null
                    cpu = if (ready) RunningApps.cpu() else null
                }
                n++
                tick++
            }
            delay(5_000)
        }
    }
    PhoneStatus.Poll()
    val memory = remember(tick) { RunningApps.systemMemory(context) }
    // RAM della nostra app divisa per funzione: il processo principale si legge da dentro, quelli del
    // browser da dumpsys (con Shizuku) o, senza, quelli che Android ci lascia vedere.
    var own by remember { mutableStateOf<OwnMemory?>(null) }
    // Il processo principale ogni minuto (o con Aggiorna): Debug.getMemoryInfo legge tutta la mappa della
    // memoria del processo, enorme con GeckoView, e ogni 5 s costava 8–19 s di CPU al minuto (CSV del 27/12).
    var mainMem by remember { mutableStateOf<AppMemory.Main?>(null) }
    var memRefresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(tick / 12, memRefresh, tab) {
        if (tab != 0) return@LaunchedEffect // si vede solo in Processi
        mainMem = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { RunningApps.mainProcess() }
    }
    LaunchedEffect(mainMem, procs, tab) {
        val main = mainMem
        if (tab != 0 || main == null) return@LaunchedEffect
        val listed = procs?.firstOrNull { it.packageName == context.packageName }?.processes
        own = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val others = listed ?: RunningApps.otherProcesses(context)
            OwnMemory(main, AppMemory.split(context.packageName, main.totalKb, AiEngine.memoryKb, others))
        }
    }
    // Tasto Aggiorna di Processi e Prestazioni: rilegge subito invece di aspettare il giro (5-20 s).
    var refreshing by remember { mutableStateOf(false) }
    val refreshNow: () -> Unit = {
        if (!refreshing) scope.launch {
            refreshing = true
            if (tab == 0) {
                if (ready) {
                    procs = RunningApps.list()
                    cpu = RunningApps.cpu()
                }
                memRefresh++
            } else {
                runCatching { PhoneStatus.refresh(context, forceThermal = true) }
            }
            tick++
            refreshing = false
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(it.brm4t.desktopmode.ui.theme.Fdc.Bg)) {
        // Finestra stretta (telefono in verticale, finestra affiancata): margini e tabelle più compatti.
        val compact = maxWidth < 560.dp
        Column(Modifier.fillMaxSize()) {
            TabBar(tab, compact) { tab = it }
            // Ogni scheda ha il suo scorrimento: cambiando scheda si riparte dall'alto.
            key(tab) {
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(if (compact) 10.dp else 20.dp),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 14.dp),
                ) {
                    if (tab != 2) RefreshRow(refreshing, refreshNow, if (tab == 0) memory else null)
                    when (tab) {
                        0 -> ProcessesTab(window, controller, procs, cpu, ready, own) { pkg, name ->
                            scope.launch {
                                val done = RunningApps.forceStop(pkg)
                                message = if (done) "$name chiusa." else "Impossibile chiudere $name."
                                procs = RunningApps.list()
                            }
                        }
                        1 -> {
                            PerformanceTab(ready)
                            OwnLiveSection(window)
                        }
                        else -> EnergyPanel(controller, compact)
                    }
                    if (tab == 0) message?.let { Text(it, color = Color(0xFFE6E8EC), fontSize = 12.sp) }
                }
            }
        }
    }
}

/**
 * Riga in cima a Processi e Prestazioni con il tasto Aggiorna a destra. In Processi, a sinistra, la RAM
 * occupata: basta una scritta (prima era una scheda con la barra in Prestazioni, ma serve dove si chiudono le app).
 */
@Composable
private fun RefreshRow(busy: Boolean, onClick: () -> Unit, memory: RunningApps.Memory? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (memory != null) {
            val used = (memory.totalMb - memory.availableMb).coerceAtLeast(0)
            Text(
                "RAM occupata: ${"%.1f".format(used / 1024f)} GB di ${"%.1f".format(memory.totalMb / 1024f)} GB" +
                    if (memory.low) " — memoria quasi esaurita" else "",
                color = if (memory.low) Color(0xFFFF8A80) else Color(0xFFE6E8EC),
                fontSize = 13.sp,
            )
        }
        Spacer(Modifier.weight(1f))
        SmallButton(if (busy) "Aggiorno…" else "Aggiorna", onClick = onClick)
    }
}

/** Barra delle schede in alto: la scelta ha la sottolineatura nel colore d'accento (anche in Impostazioni). */
@Composable
internal fun TabBar(selected: Int, compact: Boolean, tabs: List<String> = TABS, onSelect: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().background(Card)) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = if (compact) 4.dp else 12.dp),
        ) {
            tabs.forEachIndexed { i, name ->
                val on = i == selected
                Column(
                    Modifier.clickable { onSelect(i) }.padding(horizontal = if (compact) 12.dp else 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        name,
                        color = if (on) Color.White else Muted,
                        fontSize = 13.sp,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                        modifier = Modifier.padding(top = 10.dp, bottom = 8.dp),
                    )
                    Box(
                        Modifier.width(28.dp).height(3.dp).clip(RoundedCornerShape(2.dp))
                            .background(if (on) it.brm4t.desktopmode.ui.theme.Fdc.accent else Color.Transparent),
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF2E3138)))
    }
}

/** Scheda Prestazioni: stato del telefono (temperature, batteria). */
@Composable
private fun PerformanceTab(ready: Boolean) {
        // La RAM occupata ora è una scritta in cima a Processi.
        // Stato del telefono (punto 10): temperature e consumi.
        Section("Telefono") {
            val s = PhoneStatus.snapshot
            val temps = buildList {
                s.skinTemp?.let { add("Scocca ${it.roundToInt()} °C") }
                s.batteryTemp?.let { add("Batteria ${it.roundToInt()} °C") }
                s.cpuTemp?.let { add("CPU ${it.roundToInt()} °C") }
                s.gpuTemp?.let { add("GPU ${it.roundToInt()} °C") }
            }
            if (temps.isNotEmpty()) Text(temps.joinToString("  ·  "), color = Color(0xFFE6E8EC), fontSize = 13.sp)
            // Batteria: lo stato viene da Android (il segno della corrente cambia da telefono a telefono).
            val head = buildList {
                s.level?.let { add("$it%") }
                add(s.statusLabel)
            }
            Text(head.joinToString("  ·  "), color = Color(0xFFE6E8EC), fontSize = 13.sp)
            val power = buildList {
                s.powerW?.let { w ->
                    add((if (s.isCharging) "Si carica a " else "Usa ") + "%.1f W".format(w))
                }
                s.currentMa?.let { add("${kotlin.math.abs(it)} mA") }
                s.voltageMv?.let { add("%.2f V".format(it / 1000f)) }
            }
            if (power.isNotEmpty()) Text(power.joinToString("  ·  "), color = Color(0xFFE6E8EC), fontSize = 13.sp)
            fun duration(ms: Long): String {
                val min = ms / 60_000
                return if (min >= 60) "${min / 60} h ${min % 60} min" else "$min min"
            }
            val more = buildList {
                if (s.isCharging) s.chargerMaxW?.let { add("Caricatore fino a %.0f W".format(it)) }
                if (s.isCharging) s.toFullMs?.let { add("Piena tra ${duration(it)}") }
                s.toEmptyMs?.let { add("Autonomia circa ${duration(it)}") }
                s.chargeMah?.let { add("$it mAh rimasti") }
            }
            if (more.isNotEmpty()) Text(more.joinToString("  ·  "), color = Muted, fontSize = 12.sp)
            val health = buildList {
                s.healthLabel?.let { add("Salute $it") }
                s.cycles?.let { add("$it cicli di carica") }
            }
            if (health.isNotEmpty()) Text(health.joinToString("  ·  "), color = Muted, fontSize = 12.sp)
            Text(
                "Stato termico: ${s.thermalLabel}",
                color = if (s.thermalStatus >= android.os.PowerManager.THERMAL_STATUS_MODERATE) Color(0xFFFFB74D) else Muted,
                fontSize = 12.sp,
            )
            if (!ready) Text("Con Shizuku anche le temperature di scocca, CPU e GPU.", color = Muted, fontSize = 11.sp)
        }
}

/**
 * CPU e rete di questa app adesso (media degli ultimi 5 s), in Prestazioni. Letti solo mentre la scheda si
 * vede e la finestra non è ridotta: processo principale da [android.os.Process.getElapsedCpuTime] (gratis),
 * processi del browser dalle statistiche del sistema (come i Consumi), rete da TrafficStats.
 */
@Composable
private fun OwnLiveSection(window: InternalWindow) {
    val context = LocalContext.current
    var live by remember { mutableStateOf<OwnLive?>(null) }
    LaunchedEffect(window.minimized) {
        if (window.minimized) return@LaunchedEffect
        val uid = android.os.Process.myUid()
        suspend fun sample() = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            OwnSample(
                android.os.SystemClock.elapsedRealtime(),
                android.os.Process.getElapsedCpuTime(),
                it.brm4t.desktopmode.desktop.EnergyRecorder.geckoCpu(context).values.sum(),
                android.net.TrafficStats.getUidRxBytes(uid).coerceAtLeast(0),
                android.net.TrafficStats.getUidTxBytes(uid).coerceAtLeast(0),
            )
        }
        var prev = sample()
        while (true) {
            delay(5_000)
            val cur = sample()
            val sec = ((cur.at - prev.at) / 1000.0).coerceAtLeast(0.5)
            live = OwnLive(
                appPct = (cur.cpuApp - prev.cpuApp).coerceAtLeast(0) / 10.0 / sec,
                // Un processo del browser ripartito ricomincia da zero: quel giro non si conta.
                webPct = (cur.cpuWeb - prev.cpuWeb).coerceAtLeast(0) / 10.0 / sec,
                rxKbs = (cur.rx - prev.rx).coerceAtLeast(0) / 1024.0 / sec,
                txKbs = (cur.tx - prev.tx).coerceAtLeast(0) / 1024.0 / sec,
            )
            prev = cur
        }
    }
    Section("Questa app adesso") {
        val l = live
        if (l == null) {
            Text("Misura in corso…", color = Muted, fontSize = 12.sp)
        } else {
            // % di un core; tra parentesi i secondi di CPU al minuto, la stessa unità dei Consumi.
            fun cpuText(pct: Double) = "${pct.roundToInt()}% (${"%.1f".format(pct * 0.6)} s/min)"
            Text(
                "CPU: desktop e app interne ${cpuText(l.appPct)}  ·  browser ${cpuText(l.webPct)}",
                color = Color(0xFFE6E8EC), fontSize = 13.sp,
            )
            fun rate(kbs: Double) = if (kbs >= 1024) "%.1f MB/s".format(kbs / 1024) else "${kbs.roundToInt()} KB/s"
            Text("Rete: ↓ ${rate(l.rxKbs)}  ·  ↑ ${rate(l.txKbs)}", color = Color(0xFFE6E8EC), fontSize = 13.sp)
            Text("Media degli ultimi 5 secondi; la CPU è in percentuale di un core.", color = Muted, fontSize = 11.sp)
        }
    }
}

private class OwnSample(val at: Long, val cpuApp: Long, val cpuWeb: Long, val rx: Long, val tx: Long)
private class OwnLive(val appPct: Double, val webPct: Double, val rxKbs: Double, val txKbs: Double)

/** RAM della nostra app: il processo principale nel dettaglio e le voci per funzione (KB). */
private class OwnMemory(val main: AppMemory.Main, val parts: List<Pair<AppMemory.Part, Long>>) {
    val totalKb: Long get() = parts.sumOf { it.second }
}

private fun mb(kb: Long) = "${kb / 1024} MB"

/** Sotto la riga della nostra app: quanta RAM usa ogni funzione, con le finestre che ci stanno dentro. */
@Composable
private fun OwnMemoryRows(own: OwnMemory, controller: PresentationController, ready: Boolean) {
    // Finestre del browser (FireBrowser e app web) e le altre app interne, che stanno nel processo principale.
    val web = controller.windows.filter { it.state is FireState }
    val webNames = web.map { controller.appLabel(it.appId) }.distinct()
    val tabs = web.sumOf { w -> (w.state as FireState).tabs.count { !it.unloaded } }
    val inner = controller.windows.filter { it.state !is FireState }.map { controller.appLabel(it.appId) }.distinct()
    Column(Modifier.padding(start = 32.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        own.parts.forEach { (part, kb) ->
            val (name, detail) = when (part) {
                AppMemory.Part.MAIN -> "Desktop e app interne" to inner.joinToString(", ")
                AppMemory.Part.AI -> "Assistente (modello AI)" to "misurata al caricamento"
                AppMemory.Part.WEB_PAGES -> "Pagine web" to
                    (webNames + if (tabs == 1) "1 scheda" else "$tabs schede").joinToString(", ")
                AppMemory.Part.WEB_GPU -> "Browser: grafica" to ""
                AppMemory.Part.WEB_MEDIA -> "Browser: audio e video" to ""
                AppMemory.Part.WEB_OTHER -> "Browser: altro" to ""
                AppMemory.Part.SHELL -> "Servizio Shizuku" to ""
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(name, color = Color(0xFFE6E8EC), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (detail.isNotEmpty()) Text(detail, color = Muted, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Text((if (part == AppMemory.Part.AI) "≈ " else "") + mb(kb), color = Muted, fontSize = 12.sp)
            }
        }
        val m = own.main
        Text(
            "Le app interne usano la stessa memoria: Android ne dà solo il totale" +
                (if (own.parts.any { it.first == AppMemory.Part.AI }) " (Assistente compreso: " else " (") +
                "dati ${mb(m.javaKb)}, librerie ${mb(m.nativeKb)}, grafica ${mb(m.graphicsKb)}).",
            color = Muted, fontSize = 11.sp,
        )
        if (!ready && tabs > 0 && own.parts.none { it.first == AppMemory.Part.WEB_PAGES }) {
            Text("La RAM delle pagine web si vede solo con Shizuku: il totale qui sopra non la comprende.", color = Muted, fontSize = 11.sp)
        }
    }
}

/**
 * Scheda Processi: finestre della plancia e app Android in esecuzione.
 * [onForceStop] riceve (pacchetto, nome) dell'app da chiudere.
 */
@Composable
private fun ProcessesTab(
    window: InternalWindow,
    controller: PresentationController,
    procs: List<RunningApps.Proc>?,
    cpu: Map<String, Float>?,
    ready: Boolean,
    own: OwnMemory?,
    onForceStop: (String, String) -> Unit,
) {
        val context = LocalContext.current
        // CPU recente accanto alla RAM (solo con Shizuku): "" se non si sa.
        fun cpuOf(pkg: String): String = cpu?.let { m -> "${(m[pkg] ?: 0f).roundToInt()}% CPU  ·  " }.orEmpty()
        // Chiusura forzata a due tocchi: la prima volta il tasto chiede conferma (si perde il lavoro non salvato).
        var confirmStop by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(confirmStop) {
            if (confirmStop != null) {
                delay(4_000)
                confirmStop = null
            }
        }
        // Finestre della plancia (sempre disponibili).
        Section("Finestre aperte sulla plancia") {
            val open = controller.windows.filter { it !== window }
            if (open.isEmpty()) Text("Nessun'altra finestra aperta.", color = Muted, fontSize = 12.sp)
            open.forEach { w ->
                val app = controller.taskbarApps.firstOrNull { it.packageName == INTERNAL_PREFIX + w.appId }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    app?.let { Image(it.icon, contentDescription = null, modifier = Modifier.size(22.dp)) }
                    Text(
                        w.title.ifBlank { app?.label ?: w.appId } + if (w.minimized) " (ridotta)" else "",
                        color = Color(0xFFE6E8EC),
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    SmallButton("Mostra") { controller.focus(w) }
                    SmallButton("Chiudi") { controller.close(w) }
                }
            }
        }

        // App Android in esecuzione (Shizuku).
        Section("App Android in esecuzione") {
            val list = procs
            // Prima la nostra app: si vede quanta RAM usa, ma non si può chiudere da qui.
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val icon = remember {
                    runCatching {
                        context.packageManager.getApplicationIcon(context.packageName)
                            .toBitmap(48, 48).asImageBitmap()
                    }.getOrNull()
                }
                icon?.let { Image(it, contentDescription = null, modifier = Modifier.size(22.dp)) }
                Text(
                    "Forced Desktop Caster (questa app)",
                    color = Color(0xFFE6E8EC),
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(cpuOf(context.packageName) + (own?.let { mb(it.totalKb) } ?: "…"), color = Muted, fontSize = 12.sp)
            }
            own?.let { OwnMemoryRows(it, controller, ready) }
            if (!ready) {
                Text(
                    "App in esecuzione: richiede Shizuku",
                    color = Muted,
                    fontSize = 12.sp,
                )
            } else if (list == null) {
                Text("Lettura in corso…", color = Muted, fontSize = 12.sp)
            } else {
                // Solo app con icona (quelle che si aprono dal menu); niente servizi di sistema.
                val apps = DesktopSession.apps.associateBy { it.packageName }
                val shown = list.filter { it.packageName in apps && it.packageName != context.packageName }
                if (shown.isEmpty()) Text("Nessuna app aperta.", color = Muted, fontSize = 12.sp)
                shown.forEach { p ->
                    val app = apps[p.packageName]
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        app?.let { Image(it.icon, contentDescription = null, modifier = Modifier.size(22.dp)) }
                        Text(
                            app?.label ?: p.packageName,
                            color = Color(0xFFE6E8EC),
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(cpuOf(p.packageName) + "${p.memoryKb / 1024} MB", color = Muted, fontSize = 12.sp)
                        val confirming = confirmStop == p.packageName
                        SmallButton(if (confirming) "Conferma" else "Chiudi", danger = confirming) {
                            if (confirming) {
                                confirmStop = null
                                onForceStop(p.packageName, app?.label ?: p.packageName)
                            } else {
                                confirmStop = p.packageName
                            }
                        }
                    }
                }
            }
        }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Card).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        content()
    }
}

@Composable
private fun SmallButton(label: String, danger: Boolean = false, onClick: () -> Unit) {
    Text(
        label,
        color = Color.White,
        fontSize = 12.sp,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (danger) Color(0xFFB3261E) else Color(0xFF2E3138))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    )
}
