package it.brm4t.desktopmode.presentation

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import it.brm4t.desktopmode.ai.AiChats
import it.brm4t.desktopmode.ai.ChatFiles
import it.brm4t.desktopmode.ai.AiDownloader
import it.brm4t.desktopmode.ai.AiEngine
import it.brm4t.desktopmode.ai.AiModel
import it.brm4t.desktopmode.ai.AiSettings
import it.brm4t.desktopmode.ai.ChatTurn
import it.brm4t.desktopmode.ai.AiText
import it.brm4t.desktopmode.ai.AiTools
import it.brm4t.desktopmode.ai.ChatKind
import it.brm4t.desktopmode.ai.CodeBlocks
import it.brm4t.desktopmode.ai.MiniAppPrompt
import android.os.Environment
import kotlinx.coroutines.withContext
import java.io.File
import it.brm4t.desktopmode.ai.DownloadMath
import it.brm4t.desktopmode.desktop.TextTarget
import it.brm4t.desktopmode.ui.FdcIcons
import it.brm4t.desktopmode.ui.formatEditableText
import it.brm4t.desktopmode.ui.hoverClickable
import it.brm4t.desktopmode.ui.theme.Fdc
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * App "Assistente": chat con il modello di linguaggio che gira sul telefono ([AiEngine]).
 * Versione essenziale (passo 1 dell'AI locale): scaricamento del modello, domande e risposte a
 * pezzi, Ferma, Nuova chat, Copia. Impostazioni e rifiniture arrivano col passo 2.
 */
const val APP_ASSISTANT = "assistant"

private const val TAG = "Assistente"
private val AiGradient = Brush.linearGradient(listOf(Color(0xFFC4A1FF), Color(0xFF5B5BF0)))

/** Domande pronte della chat vuota: titolo, dettaglio (insieme = la domanda mandata). */
private val SUGGESTIONS = listOf(
    "Scrivimi una mail" to "per spostare la riunione a lunedì",
    "Spiegami in parole semplici" to "cos'è l'inflazione",
    "Traduci in inglese" to "«Arrivo tra dieci minuti, scusa il ritardo»",
    "Che tempo farà domani" to "a Milano",
)

/** Le idee pronte della chat «Crea mini-app». */
private val MINIAPP_SUGGESTIONS = listOf(
    "Un timer" to "con minuti regolabili, pausa e suono alla fine",
    "Lista della spesa" to "con spunte, salvata",
    "Tris" to "contro il computer",
    "Convertitore" to "di unità di misura (lunghezze, pesi, temperature)",
)

/**
 * Apre l'Assistente su una chat nuova «Crea mini-app» (dall'app Mini-app). Se l'Assistente è
 * già aperto si usa quella finestra: la chat di prima resta nell'elenco «Chat».
 */
fun openMiniAppCreator(controller: PresentationController) {
    val w = controller.windows.lastOrNull { it.appId == APP_ASSISTANT }
    val state = w?.state as? AssistantState
    if (w != null && state != null) {
        state.newMiniAppChat()
        controller.focus(w)
    } else {
        controller.open(APP_ASSISTANT, AssistantState().apply { newMiniAppChat() })
    }
}

/**
 * Stato della finestra: la chat e la riga in scrittura. La chat si salva a ogni risposta e si
 * ritrova riaprendo l'app (il modello la rilegge alla prima domanda).
 */
class AssistantState {
    class Msg(val user: Boolean, text: String = "", tools: List<String> = emptyList()) {
        var text by mutableStateOf(text)
        /** Strumenti internet usati per la risposta ("☁ Meteo · Milano"), mostrati sopra il testo. */
        var tools by mutableStateOf(tools)
        /** Chat «Crea mini-app»: codice mostrato per intero invece della riga riassuntiva. */
        var showCode by mutableStateOf(false)
        /** Risposta finita (anche interrotta): compaiono Copia, In Note, Rigenera e la velocità. */
        var done by mutableStateOf(true)
        var stopped by mutableStateOf(false)
        var failed by mutableStateOf(false)
        var info by mutableStateOf("")
    }

    /** Id della chat aperta (= momento in cui è cominciata). */
    var chatId: Long = AiSettings.currentChat.takeIf { it != 0L } ?: newId()
        private set
    /** Chat normale o «Crea mini-app» (istruzioni da programmatore). */
    var kind by mutableStateOf(ChatKind.CHAT)
        private set

    val messages = mutableStateListOf<Msg>().apply {
        // La chat unica della build 271 diventa la prima chat dell'elenco.
        val legacy = AiSettings.takeLegacyChat()
        if (legacy.isNotEmpty()) AiChats.save(chatId, legacy)
        val saved = AiChats.loadChat(chatId)
        saved?.turns?.forEach { add(Msg(it.user, it.text, it.tools)) }
        kind = saved?.info?.kind ?: ChatKind.CHAT
        AiSettings.currentChat = chatId
    }
    /** Elenco delle chat aperto al posto della chat. */
    var showChats by mutableStateOf(false)
    var input by mutableStateOf("")
    var selection by mutableStateOf<Pair<Int, Int>?>(null)
    var busy by mutableStateOf(false)
        private set
    /** Pannello delle impostazioni aperto al posto della chat. */
    var showSettings by mutableStateOf(false)
    /**
     * «Segnala un difetto» premuto: il prossimo messaggio descrive cosa non va nella mini-app e parte
     * con le istruzioni per correggerla ([MiniAppPrompt.defectRequest]).
     */
    var reportingDefect by mutableStateOf(false)

    // Della finestra, non della composizione: la risposta continua anche a finestra ridotta.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    fun send(textToSend: String = input) {
        val text = textToSend.trim()
        if (text.isEmpty() || busy) return
        input = ""
        selection = null
        val question = if (reportingDefect && kind == ChatKind.MINIAPP) MiniAppPrompt.defectRequest(text) else text
        reportingDefect = false
        val history = turns()
        messages.add(Msg(user = true, text = question))
        ask(question, history)
    }

    /** Rifà l'ultima risposta: stessa domanda, stessa cronologia di prima. */
    fun regenerate() {
        if (busy || messages.size < 2 || messages.last().user) return
        messages.removeAt(messages.lastIndex)
        val question = messages.last().text
        ask(question, turns().dropLast(1))
    }

    private fun turns() = messages.filter { it.text.isNotEmpty() }.map { ChatTurn(it.user, it.text, it.tools) }

    private fun ask(text: String, history: List<ChatTurn>) {
        val reply = Msg(user = false).apply { done = false }
        messages.add(reply)
        busy = true
        showSettings = false
        val id = chatId
        val chatKind = kind
        val t0 = System.currentTimeMillis()
        var first = 0L
        job = scope.launch {
            try {
                AiEngine.chat(text, history, chatKind).collect { piece ->
                    if (first == 0L) first = System.currentTimeMillis()
                    // Gli strumenti si usano prima di scrivere: al primo pezzo ci sono già tutti (o quasi).
                    if (reply.tools.isEmpty()) reply.tools = AiTools.usedNow()
                    reply.text += piece
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Risposta non riuscita", e)
                reply.failed = true
                reply.info = e.message ?: "Errore del modello"
            } finally {
                // Solo se la risposta è partita: una domanda annullata in coda non ha usato niente.
                if (first != 0L || reply.failed) reply.tools = AiTools.usedNow()
                val wps = if (first == 0L) 0.0 else AiText.wordsPerSecond(reply.text, System.currentTimeMillis() - first)
                if (!reply.failed) {
                    reply.info = buildString {
                        if (wps > 0) append(String.format(java.util.Locale.ITALY, "%.0f parole/s", wps))
                        AiEngine.backendName?.let { append(if (isEmpty()) it else " · $it") }
                        if (first > 0) append(String.format(java.util.Locale.ITALY, " · primo pezzo %.1f s", (first - t0) / 1000.0))
                    }
                }
                reply.done = true
                // Cambiando chat a metà risposta questo finally arriva dopo: non va salvato
                // nella chat nuova (né deve sbloccarla).
                if (chatId == id) {
                    busy = false
                    AiChats.save(id, turns(), chatKind)
                }
            }
        }
    }

    fun stop() {
        if (!busy) return
        val reply = messages.lastOrNull()?.takeIf { !it.user }
        reply?.stopped = true
        // Ancora senza testo: forse aspetta in coda dietro a una mini-app, che non va fermata.
        // Si annulla solo questa domanda (se era già partita, l'annullamento ferma anche il modello).
        if (reply?.text.isNullOrEmpty()) job?.cancel() else AiEngine.stop()
    }

    /** Chat nuova: quella di prima resta nell'elenco «Chat» (è già salvata a ogni risposta). */
    fun newChat() = openChat(newId(), emptyList())

    /** Chat nuova «Crea mini-app» (dall'app Mini-app). */
    fun newMiniAppChat() = openChat(newId(), emptyList(), ChatKind.MINIAPP)

    /** Riapre una chat dell'elenco: il modello rilegge la sua cronologia alla prossima domanda. */
    fun openChat(id: Long) {
        val saved = AiChats.loadChat(id)
        openChat(id, saved?.turns.orEmpty(), saved?.info?.kind ?: ChatKind.CHAT)
    }

    private fun openChat(id: Long, turns: List<ChatTurn>, chatKind: ChatKind = ChatKind.CHAT) {
        stop()
        job?.cancel()
        busy = false
        chatId = id
        kind = chatKind
        reportingDefect = false
        AiSettings.currentChat = id
        messages.clear()
        turns.forEach { messages.add(Msg(it.user, it.text, it.tools)) }
        showSettings = false
        showChats = false
        // Conversazione nel modello vuota: la prossima domanda la ricrea con questi messaggi.
        AiEngine.newChat()
    }

    /** Elimina una chat dell'elenco; se è quella aperta se ne comincia una nuova. */
    fun deleteChat(id: Long) {
        AiChats.delete(id)
        if (id == chatId) {
            openChat(newId(), emptyList())
            showChats = true
        }
    }

    fun deleteAllChats() {
        AiChats.deleteAll()
        openChat(newId(), emptyList())
    }

    private fun newId(): Long = System.currentTimeMillis()

    /** Apre la risposta nel Blocco note, come nota nuova da salvare. */
    fun toNotes(controller: PresentationController, m: Msg) {
        controller.open(APP_NOTES, NotesState(null).apply {
            text = m.text
            dirty = true
        })
    }

    // --- File e mini-app dalle risposte ---

    /**
     * Nome del file della mini-app scritta in questa chat: sempre lo stesso, così l'installatore
     * riconosce le versioni corrette e propone «Aggiorna» invece di un'app nuova.
     */
    private fun miniAppFileName() = "mini-app-$chatId.html"

    /** La mini-app di questa chat se è installata (stato: si aggiorna da solo). */
    fun installedApp(): WebApp? = WebApps.list.firstOrNull { it.local && it.source.equals(miniAppFileName(), ignoreCase = true) }

    /** Scrive [code] in un file e apre l'installatore delle mini-app (permessi, Installa/Aggiorna). */
    fun installMiniApp(context: Context, controller: PresentationController, code: String) {
        scope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(context.cacheDir, "ai-miniapp").apply { mkdirs() }
                    File(dir, miniAppFileName()).apply { writeText(code) }
                }.onFailure { Log.w(TAG, "Mini-app non scritta", it) }.getOrNull()
            }
            if (file == null) {
                Toast.makeText(context, "Non riesco a preparare il file", Toast.LENGTH_SHORT).show()
                return@launch
            }
            // Gli errori della versione vecchia non contano più.
            installedApp()?.let { MiniAppErrors.clear(it.id) }
            controller.open(APP_MINIAPP, MiniAppInstallState(file))
        }
    }

    /** Manda al modello gli errori della mini-app installata, chiedendo il file corretto. */
    fun fixErrors(app: WebApp) {
        val errors = MiniAppErrors.of(app.id)
        if (errors.isEmpty() || busy) return
        MiniAppErrors.clear(app.id)
        send(MiniAppPrompt.fixRequest(errors))
    }

    /** Salva [text] in Download col nome [base].[ext] (con " (2)" se c'è già) e lo dice con un avviso. */
    fun saveFile(context: Context, base: String, ext: String, text: String) {
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    @Suppress("DEPRECATION")
                    val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).apply { mkdirs() }
                    val name = CodeBlocks.uniqueName(base, ext) { File(dir, it).exists() }
                    File(dir, name).apply { writeText(text) }
                }.onFailure { Log.w(TAG, "File non salvato", it) }.getOrNull()
            }
            Toast.makeText(
                context,
                if (saved != null) "Salvato in Download/${saved.name}" else "Non riesco a salvare: serve l'accesso ai file (aprilo dal gestore File)",
                Toast.LENGTH_LONG,
            ).show()
        }
    }
}

/** La riga in basso: scrittura dal telefono, dalla tastiera PC o da quella fisica; Invio manda. */
internal class AssistantTextTarget(private val state: AssistantState) : TextTarget {
    override val fullEditor: Boolean get() = true
    override val text: String get() = state.input
    override fun setText(text: String): Boolean {
        state.input = text
        return true
    }
    override fun setSelection(start: Int, end: Int) {
        state.selection = start to end
    }
    override fun onKeyboardClosed() {
        state.selection = null
    }
    override fun submit(): Boolean {
        state.send()
        return true
    }
}

@Composable
fun AssistantApp(window: InternalWindow, controller: PresentationController) {
    val state = window.state as? AssistantState ?: return
    SideEffect { window.title = "Assistente" }
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        AiEngine.init(context)
        // Il modello si carica mentre si scrive la domanda: la prima risposta arriva prima.
        if (AiDownloader.isReady(context)) AiEngine.preload()
    }
    val modelReady = AiEngine.status != AiEngine.Status.NO_MODEL
    fun keyboard() = controller.requestKeyboard(AssistantTextTarget(state))

    Column(Modifier.fillMaxSize().background(Fdc.Bg)) {
        AppToolbar {
            StatusPill()
            if (state.kind == ChatKind.MINIAPP) {
                Text("· Crea mini-app", color = Fdc.Text2, fontSize = 12.sp, modifier = Modifier.padding(start = 8.dp))
            }
            Spacer(Modifier.weight(1f))
            if (modelReady) {
                ToolButton(FdcIcons.Plus, "Nuova chat") { state.newChat() }
                ToolButton(FdcIcons.Note, "Chat" + if (AiChats.list.isNotEmpty()) " (${AiChats.list.size})" else "", active = state.showChats) {
                    state.showChats = !state.showChats
                    state.showSettings = false
                }
            }
            ToolButton(FdcIcons.Settings, "Impostazioni", active = state.showSettings) {
                state.showSettings = !state.showSettings
                state.showChats = false
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                state.showSettings -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    AiSettingsPanel(controller, Modifier.widthIn(max = 760.dp))
                }
                state.showChats -> ChatList(state)
                !modelReady -> DownloadPanel(context)
                state.messages.isEmpty() && state.kind == ChatKind.MINIAPP -> Hero(
                    title = "Che mini-app vuoi?",
                    text = "Descrivi cosa deve fare: la scrive il modello sul telefono, poi la installi con un clic. " +
                        "Se dà errori li vede da solo; se fa qualcosa di sbagliato, «Segnala un difetto» e " +
                        "glielo descrivi. Riesce bene con app piccole (timer, liste, convertitori, giochini).",
                ) {
                    Suggestions(MINIAPP_SUGGESTIONS) { state.send(it) }
                }
                state.messages.isEmpty() -> Hero(
                    title = "Cosa ti serve?",
                    text = "Risponde il modello sul telefono, senza internet: quello che scrivi resta qui. " +
                        "Può sbagliare, controlla le cose importanti.",
                ) {
                    Suggestions(SUGGESTIONS) { state.send(it) }
                }
                else -> Messages(state, controller, context)
            }
        }
        AiEngine.notice?.let { text ->
            // Avvisi del motore (memoria finita, app chiusa dal sistema): restano finché non si chiudono.
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Row(
                    Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(horizontal = 22.dp, vertical = 4.dp)
                        .clip(Fdc.R10).background(Fdc.Raised).border(1.dp, Fdc.Warning.copy(alpha = 0.5f), Fdc.R10)
                        .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("⚠ $text", color = Fdc.Warning, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    ToolButton(FdcIcons.Close, description = "Chiudi") { AiEngine.dismissNotice() }
                }
            }
        }
        if (modelReady && !state.showSettings && !state.showChats) Composer(state, onClick = ::keyboard)
    }
}

/** Elenco delle chat salvate: clic = riapri, cestino = elimina; in fondo «Elimina tutte» con conferma. */
@Composable
private fun ChatList(state: AssistantState) {
    var confirmAll by remember { mutableStateOf(false) }
    val format = remember { java.text.SimpleDateFormat("d MMM, HH:mm", java.util.Locale.ITALY) }
    LazyColumn(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        item { Spacer(Modifier.height(14.dp)) }
        if (AiChats.list.isEmpty()) {
            item { Text("Nessuna chat salvata: si salvano da sole a ogni risposta.", color = Fdc.Text3, fontSize = 13.sp) }
        }
        itemsIndexed(AiChats.list, key = { _, c -> c.id }) { _, c ->
            val current = c.id == state.chatId
            Row(
                Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(horizontal = 22.dp, vertical = 2.dp)
                    .hoverClickable(shape = Fdc.R10, rest = if (current) Fdc.accentSoft else Color.Transparent) { state.openChat(c.id) }
                    .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text((if (c.kind == ChatKind.MINIAPP) "🧩 " else "") + c.title, color = Fdc.Text, fontSize = 14.sp, maxLines = 1)
                    Text(
                        format.format(java.util.Date(c.updated)) + " · ${c.count} messaggi" + if (current) " · aperta" else "",
                        color = Fdc.Text3, fontSize = 12.sp,
                    )
                }
                ToolButton(FdcIcons.Trash, description = "Elimina") { state.deleteChat(c.id) }
            }
        }
        if (AiChats.list.isNotEmpty()) {
            item {
                Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (confirmAll) {
                        Text("Eliminare tutte le ${AiChats.list.size} chat?", color = Fdc.Warning, fontSize = 12.sp)
                        ToolButton(null, "Annulla") { confirmAll = false }
                        ToolButton(FdcIcons.Trash, "Elimina tutte", primary = true) {
                            confirmAll = false
                            state.deleteAllChats()
                        }
                    } else {
                        ToolButton(FdcIcons.Trash, "Elimina tutte") { confirmAll = true }
                    }
                }
            }
        }
        item {
            Text(
                "Si tengono le ultime ${ChatFiles.MAX_CHATS} chat, solo sul telefono.",
                color = Fdc.Text3, fontSize = 11.sp, modifier = Modifier.padding(bottom = 16.dp),
            )
        }
    }
}

/** Le quattro domande pronte, su due colonne. */
@Composable
private fun Suggestions(items: List<Pair<String, String>>, onPick: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { (title, detail) ->
                    Column(
                        Modifier.weight(1f)
                            .hoverClickable(shape = Fdc.R10, rest = Fdc.Raised) { onPick("$title $detail") }
                            .border(1.dp, Fdc.Line, Fdc.R10)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Text(title, color = Fdc.Text, fontSize = 13.sp)
                        Text(detail, color = Fdc.Text3, fontSize = 12.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusPill() {
    val pill = when (AiEngine.status) {
        AiEngine.Status.NO_MODEL -> if (AiDownloader.phase == AiDownloader.Phase.RUNNING) {
            Fdc.Warning to "Scaricamento ${(AiDownloader.done * 100 / AiModel.SIZE)}%"
        } else {
            Fdc.Text3 to "Modello non scaricato"
        }
        AiEngine.Status.IDLE -> Fdc.Text3 to "${AiModel.NAME} · si carica alla prima domanda"
        AiEngine.Status.LOADING -> Fdc.Warning to "${AiModel.NAME} · caricamento…"
        AiEngine.Status.READY -> Fdc.Success to "${AiModel.NAME} · ${AiEngine.backendName ?: ""} · pronto"
        AiEngine.Status.ERROR -> Fdc.Danger to "Errore: ${AiEngine.lastError ?: "il modello non si carica"}"
    }
    Row(
        Modifier.padding(start = 4.dp).clip(RoundedCornerShape(14.dp)).background(Fdc.Raised).padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(pill.first))
        Spacer(Modifier.size(7.dp))
        Text(pill.second, color = Fdc.Text2, fontSize = 12.sp, maxLines = 1)
    }
}

/** Icona grande dell'AI con titolo e testo, al centro. */
@Composable
private fun Hero(title: String, text: String, content: @Composable () -> Unit = {}) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(20.dp)).background(AiGradient), contentAlignment = Alignment.Center) {
            Icon(FdcIcons.Spark, contentDescription = null, tint = Color.White, modifier = Modifier.size(32.dp))
        }
        Spacer(Modifier.height(14.dp))
        Text(title, color = Fdc.Text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(text, color = Fdc.Text2, fontSize = 13.sp, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 520.dp))
        Spacer(Modifier.height(18.dp))
        Box(Modifier.widthIn(max = 540.dp)) { content() }
    }
}

@Composable
private fun DownloadPanel(context: Context) {
    val running = AiDownloader.phase == AiDownloader.Phase.RUNNING
    val partial = if (running) AiDownloader.done else AiDownloader.partial(context)
    Hero(
        title = if (running) "Scarico il modello…" else "Un assistente che vive nel telefono",
        text = if (running) {
            "Puoi chiudere la finestra e usare il desktop: lo scaricamento continua. " +
                "Se si interrompe, riparte da dove era arrivato."
        } else {
            "Risponde senza internet e senza mandare nulla fuori: il modello gira sul processore del telefono. " +
                "Serve scaricarlo una volta sola."
        },
    ) {
        Column(
            Modifier.fillMaxWidth().clip(Fdc.R10).background(Fdc.Surface).border(1.dp, Fdc.Line, Fdc.R10).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(AiModel.NAME, color = Fdc.Text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Text("di Google · ${String.format(java.util.Locale.ITALY, "%.1f", AiModel.SIZE / 1e9)} GB · licenza Apache 2.0", color = Fdc.Text3, fontSize = 12.sp)
                }
                if (running) {
                    ToolButton(null, "Pausa") { AiDownloader.cancel(context, discard = false) }
                    ToolButton(null, "Annulla") { AiDownloader.cancel(context, discard = true) }
                } else {
                    ToolButton(FdcIcons.Download, if (partial > 0) "Riprendi" else "Scarica", primary = true) {
                        AiDownloader.start(context)
                    }
                }
            }
            if (running || partial > 0) {
                LinearProgressIndicator(
                    progress = { (partial.toFloat() / AiModel.SIZE).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
                    color = Fdc.accent,
                    trackColor = Fdc.Raised,
                )
                Row {
                    Text(DownloadMath.progressText(partial, AiModel.SIZE), color = Fdc.Text3, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    if (running && AiDownloader.speed > 0) {
                        val eta = DownloadMath.etaText(AiModel.SIZE - partial, AiDownloader.speed)
                        Text(DownloadMath.speedText(AiDownloader.speed) + if (eta.isNotEmpty()) " · $eta" else "", color = Fdc.Text3, fontSize = 12.sp)
                    }
                }
            }
            AiDownloader.error?.takeIf { AiDownloader.phase == AiDownloader.Phase.FAILED }?.let {
                Text("Scaricamento interrotto: $it", color = Fdc.Danger, fontSize = 12.sp)
            }
            if (!running) {
                Text(
                    String.format(java.util.Locale.ITALY, "Meglio col Wi‑Fi: sono circa %.1f GB. L'altro modello si sceglie dalle impostazioni (⚙).", AiModel.SIZE / 1e9),
                    color = Fdc.Warning, fontSize = 12.sp,
                )
            }
        }
    }
}

@Composable
private fun Messages(state: AssistantState, controller: PresentationController, context: Context) {
    val list = rememberLazyListState()
    val last = state.messages.lastOrNull()
    // Sempre in fondo mentre la risposta cresce.
    LaunchedEffect(state.messages.size, last?.text?.length) {
        if (state.messages.isNotEmpty()) list.scrollToItem(state.messages.lastIndex, Int.MAX_VALUE / 2)
    }
    LazyColumn(state = list, modifier = Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        item { Spacer(Modifier.height(16.dp)) }
        itemsIndexed(state.messages) { i, m ->
            Box(Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(horizontal = 22.dp)) {
                if (m.user) {
                    UserBubble(m)
                } else {
                    // Rigenera solo sull'ultima risposta: le altre hanno già un seguito.
                    val canRegenerate = i == state.messages.lastIndex && !state.busy
                    AiReply(
                        m, state, controller, context,
                        last = i == state.messages.lastIndex,
                        onRegenerate = if (canRegenerate) state::regenerate else null,
                    )
                }
            }
        }
        item { Spacer(Modifier.height(8.dp)) }
    }
}

@Composable
private fun UserBubble(m: AssistantState.Msg) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.End) {
        Text(
            m.text,
            color = Fdc.Text,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            modifier = Modifier
                .widthIn(max = 560.dp)
                .clip(RoundedCornerShape(14.dp, 14.dp, 4.dp, 14.dp))
                .background(Fdc.accentSoft)
                .border(1.dp, Fdc.accent.copy(alpha = 0.3f), RoundedCornerShape(14.dp, 14.dp, 4.dp, 14.dp))
                .padding(horizontal = 13.dp, vertical = 9.dp),
        )
    }
}

@Composable
private fun AiReply(
    m: AssistantState.Msg,
    state: AssistantState,
    controller: PresentationController,
    context: Context,
    last: Boolean,
    onRegenerate: (() -> Unit)?,
) {
    val miniApp = state.kind == ChatKind.MINIAPP
    val blocks = remember(m.text, m.done) { if (m.done) CodeBlocks.extract(m.text).filter { it.closed } else emptyList() }
    // Nelle chat «Crea mini-app» il codice (centinaia di righe) sta chiuso: si apre con «Mostra codice».
    val shown = remember(m.text, m.showCode, miniApp) {
        if (!miniApp || m.showCode) {
            m.text
        } else {
            CodeBlocks.collapse(m.text) { b -> "‹/› Codice ${b.lang.uppercase().ifEmpty { "" }} · ${b.lines} righe" + if (b.closed) "" else " (in scrittura…)" }
        }
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Box(Modifier.size(28.dp).clip(RoundedCornerShape(9.dp)).background(AiGradient), contentAlignment = Alignment.Center) {
            Icon(FdcIcons.Spark, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
        }
        Spacer(Modifier.size(12.dp))
        Column(Modifier.weight(1f)) {
            if (m.tools.isNotEmpty()) {
                Text(m.tools.joinToString("   "), color = Fdc.Text3, fontSize = 12.sp, modifier = Modifier.padding(bottom = 4.dp))
            }
            when {
                m.text.isEmpty() && !m.done -> Text(
                    when {
                        AiEngine.status == AiEngine.Status.LOADING -> "Carico il modello…"
                        else -> AiTools.activity ?: "Penso…"
                    },
                    color = Fdc.Text3, fontSize = 14.sp,
                )
                m.text.isNotEmpty() -> Text(markdownLite(shown + if (m.done) "" else " ▍"), color = Fdc.Text, fontSize = 14.sp, lineHeight = 22.sp)
            }
            if (m.done) {
                if (m.stopped) Text("— fermata", color = Fdc.Text3, fontSize = 12.sp)
                if (m.failed) Text("Non è riuscito a rispondere: ${m.info}", color = Fdc.Danger, fontSize = 12.sp)
                // Un blocco di codice = un file: si salva in Download; le pagine HTML si installano come mini-app.
                blocks.forEach { b -> CodeBlockActions(b, state, controller, context) }
                if (miniApp && last && blocks.any { it.isHtml }) MiniAppStatus(state, controller)
                Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (m.text.isNotEmpty()) {
                        ReplyAction(FdcIcons.Copy, "Copia") {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("Risposta dell'Assistente", m.text))
                            Toast.makeText(context, "Risposta copiata", Toast.LENGTH_SHORT).show()
                        }
                        ReplyAction(FdcIcons.Note, "In Note") { state.toNotes(controller, m) }
                        if (blocks.isEmpty()) {
                            ReplyAction(FdcIcons.Download, "Salva come file") {
                                state.saveFile(context, "Assistente_" + fileStamp(), "txt", m.text)
                            }
                        }
                        if (miniApp && blocks.isNotEmpty()) {
                            ReplyAction(FdcIcons.Doc, if (m.showCode) "Nascondi codice" else "Mostra codice") { m.showCode = !m.showCode }
                        }
                    }
                    onRegenerate?.let { ReplyAction(FdcIcons.Reload, "Rigenera", it) }
                    if (!m.failed && m.info.isNotEmpty()) Text(m.info, color = Fdc.Text3, fontSize = 11.sp, modifier = Modifier.padding(start = 6.dp))
                }
            }
        }
    }
}

/** Riga di un blocco di codice: tipo, righe, «Salva in Download» e (per l'HTML) «Installa come mini-app». */
@Composable
private fun CodeBlockActions(b: CodeBlocks.Block, state: AssistantState, controller: PresentationController, context: Context) {
    val ext = CodeBlocks.extension(b)
    Row(
        Modifier.padding(top = 6.dp).clip(Fdc.R10).background(Fdc.Raised).border(1.dp, Fdc.Line, Fdc.R10)
            .padding(start = 10.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(FdcIcons.File, contentDescription = null, tint = Fdc.Text3, modifier = Modifier.size(14.dp))
        Spacer(Modifier.size(6.dp))
        Text("File .$ext · ${b.lines} righe", color = Fdc.Text2, fontSize = 12.sp)
        Spacer(Modifier.size(6.dp))
        ReplyAction(FdcIcons.Download, "Salva in Download") {
            state.saveFile(context, CodeBlocks.baseName(b, "Assistente_" + fileStamp()), ext, b.code)
        }
        if (b.isHtml) {
            ReplyAction(FdcIcons.Widget, if (state.installedApp() != null) "Aggiorna la mini-app" else "Installa come mini-app") {
                state.installMiniApp(context, controller, b.code)
            }
        }
    }
}

/**
 * Sotto l'ultima mini-app scritta: «Apri» se è installata e, se aperta ha dato errori JavaScript,
 * quali sono e «Fai correggere» (il modello riceve gli errori e riscrive il file). «Segnala un
 * difetto» serve quando gira ma fa la cosa sbagliata: lo si descrive nella riga in basso.
 */
@Composable
private fun MiniAppStatus(state: AssistantState, controller: PresentationController) {
    val app = state.installedApp() ?: return
    val errors = MiniAppErrors.of(app.id)
    Column(Modifier.padding(top = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            ReplyAction(FdcIcons.Play, "Apri «${app.name}»") { controller.openWebApp(app) }
            ReplyAction(FdcIcons.Edit, if (state.reportingDefect) "Annulla segnalazione" else "Segnala un difetto") {
                state.reportingDefect = !state.reportingDefect
                if (state.reportingDefect) controller.requestKeyboard(AssistantTextTarget(state))
            }
            if (errors.isEmpty()) Text("nessun errore finora", color = Fdc.Text3, fontSize = 11.sp)
        }
        if (errors.isNotEmpty()) {
            Text(
                "⚠ Aperta ha dato ${if (errors.size == 1) "un errore" else "${errors.size} errori"}: " + errors.first(),
                color = Fdc.Warning, fontSize = 12.sp, maxLines = 2,
                modifier = Modifier.padding(start = 8.dp, top = 2.dp),
            )
            Row {
                ReplyAction(FdcIcons.Edit, "Fai correggere") { state.fixErrors(app) }
                ReplyAction(FdcIcons.Close, "Ignora") { MiniAppErrors.clear(app.id) }
            }
        }
    }
}

/** "20261227_1123" per i nomi dei file salvati. */
private fun fileStamp(): String = java.text.SimpleDateFormat("yyyyMMdd_HHmm", java.util.Locale.ITALY).format(java.util.Date())

/** Pulsantino sotto una risposta: icona + scritta grigie, velo al passaggio del mouse. */
@Composable
private fun ReplyAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Row(
        Modifier.hoverClickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = Fdc.Text3, modifier = Modifier.size(13.dp))
        Spacer(Modifier.size(5.dp))
        Text(label, color = Fdc.Text3, fontSize = 12.sp)
    }
}

@Composable
private fun Composer(state: AssistantState, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 14.dp), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(horizontal = 22.dp)) {
            Row(
                Modifier.fillMaxWidth().clip(Fdc.R14).background(Fdc.Bar)
                    .border(1.dp, if (state.selection != null) Fdc.accent.copy(alpha = 0.55f) else Fdc.Line, Fdc.R14)
                    .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f).heightIn(min = 34.dp).hoverClickable(rest = Color.Transparent, hover = Color.Transparent, onClick = onClick), contentAlignment = Alignment.CenterStart) {
                    if (state.input.isEmpty() && state.selection == null) {
                        Text(
                            if (state.reportingDefect) "Descrivi cosa non va nella mini-app… (Invio manda)" else "Scrivi un messaggio… (Invio manda)",
                            color = if (state.reportingDefect) Fdc.Warning else Fdc.Text3, fontSize = 14.sp,
                        )
                    } else {
                        Text(formatEditableText(state.input, state.selection), color = Fdc.Text, fontSize = 14.sp, lineHeight = 20.sp)
                    }
                }
                Spacer(Modifier.size(8.dp))
                val canSend = state.input.isNotBlank() && !state.busy
                Box(
                    Modifier.size(34.dp).hoverClickable(
                        shape = RoundedCornerShape(10.dp),
                        rest = when {
                            state.busy -> Fdc.Pressed
                            canSend -> Fdc.accentFill
                            else -> Fdc.Raised
                        },
                        enabled = state.busy || canSend,
                    ) { if (state.busy) state.stop() else state.send() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        if (state.busy) FdcIcons.Stop else FdcIcons.Up,
                        contentDescription = if (state.busy) "Ferma" else "Manda",
                        tint = if (state.busy || canSend) Color.White else Fdc.Text3,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Text(
                "Si scrive dalla tastiera del telefono o da quella fisica · Esc ferma la risposta",
                color = Fdc.Text3, fontSize = 11.sp, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            )
        }
    }
}

/**
 * Markdown minimo delle risposte: **grassetto** e punti elenco ("* " / "- " a inizio riga → "• ").
 * Il resto resta testo semplice.
 */
private fun markdownLite(src: String): AnnotatedString = buildAnnotatedString {
    val lines = src.split('\n')
    lines.forEachIndexed { i, raw ->
        var line = raw
        val trimmed = line.trimStart()
        if (trimmed.startsWith("* ") || trimmed.startsWith("- ")) line = line.take(line.length - trimmed.length) + "• " + trimmed.drop(2)
        if (trimmed.startsWith("#")) line = trimmed.trimStart('#').trimStart()
        val heading = trimmed.startsWith("#")
        var pos = 0
        var bold = heading
        while (pos < line.length) {
            val next = line.indexOf("**", pos)
            val end = if (next < 0) line.length else next
            if (end > pos) {
                if (bold) pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = Color.White))
                append(line, pos, end)
                if (bold) pop()
            }
            if (next < 0) break
            bold = !bold
            pos = next + 2
        }
        if (i < lines.lastIndex) append('\n')
    }
}
