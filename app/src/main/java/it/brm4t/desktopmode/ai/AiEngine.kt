package it.brm4t.desktopmode.ai

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import it.brm4t.desktopmode.shizuku.ShizukuShell
import kotlinx.coroutines.Dispatchers
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/**
 * Il modello di linguaggio sul telefono (LiteRT-LM), condiviso da tutto il desktop.
 *
 * Un solo thread possiede motore e conversazione: caricamento, risposte, interruzioni e chiusura
 * passano tutti di lì (la libreria non è pensata per chiamate da più thread). Il thread da solo
 * però non basta a mettere in fila: mentre una risposta arriva la coroutine è sospesa e il thread
 * è libero, quindi una domanda di una mini-app, «Nuova chat» o lo scarico per inattività potevano
 * chiudere la conversazione a metà risposta. Per questo ogni operazione sul modello tiene [lock]
 * dall'inizio alla fine; solo [stop] ne resta fuori (deve poter interrompere chi lo tiene).
 * Si prova la GPU e, se non va (anche se l'errore arriva solo alla prima risposta), si ricarica
 * sulla CPU.
 *
 * La conversazione "vera" sta nella memoria del modello. Chi chiede ([chat]) passa anche la
 * cronologia che mostra: se non corrisponde (riavvio dell'app, Rigenera, impostazioni cambiate)
 * la conversazione si ricrea con quei messaggi, tagliati a [ChatTurns.MAX_CONTEXT_CHARS].
 *
 * Il modello occupa memoria: dopo [AiSettings.unloadMinutes] senza domande si toglie, e si
 * ricarica (3–4 s, la prima volta ~11) alla domanda successiva.
 */
object AiEngine {
    private const val TAG = "Assistente"

    enum class Status { NO_MODEL, IDLE, LOADING, READY, ERROR }

    var status by mutableStateOf(Status.NO_MODEL)
        private set
    /** "GPU" o "CPU" (motore caricato), null se non caricato. */
    var backendName by mutableStateOf<String?>(null)
        private set
    var lastError by mutableStateOf<String?>(null)
        private set

    // Misure mostrate nelle impostazioni (0 = non ancora).
    var lastLoadMs by mutableLongStateOf(0L)
        private set
    var lastFirstMs by mutableLongStateOf(0L)
        private set
    var lastWordsPerSecond by mutableDoubleStateOf(0.0)
        private set

    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "fdc-ai").apply { isDaemon = true } }
    private val dispatcher = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    /** Una sola operazione sul modello alla volta, dall'inizio alla fine (le altre fanno la coda). */
    private val lock = Mutex()

    private lateinit var app: Context
    private var engine: Engine? = null
    private var conversation: Conversation? = null
    /** Messaggi che la conversazione nel modello contiene (per capire se è ancora quella mostrata). */
    private var knownTurns = 0
    /** Stile o istruzioni cambiati: la conversazione va ricreata alla prossima domanda. */
    @Volatile private var configDirty = false
    /** Tipo della chat per cui è fatta la conversazione nel modello (istruzioni e strumenti diversi). */
    private var convKind = ChatKind.CHAT
    /** La GPU ha già fallito una volta in questa sessione: si va diretti sulla CPU. */
    private var gpuBroken = false
    @Volatile private var generating = false
    /** Conversazione che sta scrivendo adesso (chat o richiesta di una mini-app), per [stop]. */
    @Volatile private var active: Conversation? = null
    private var idleJob: Job? = null

    /**
     * Avviso da mostrare nell'Assistente (es. "il telefono ha finito la memoria"), null = nessuno.
     * Lo toglie l'utente con [dismissNotice].
     */
    var notice by mutableStateOf<String?>(null)
        private set

    /**
     * Il processo precedente è finito col modello in memoria: niente caricamento in anticipo
     * ([preload]) finché l'utente non fa una domanda. Se a chiudere l'app è stato il sistema per
     * mancanza di memoria, ricaricare da soli alla riapertura delle finestre la richiudeva subito,
     * in ciclo (27/12, Gemma 4 E4B).
     */
    private var preloadBlocked = false
    private var memoryWatch: Job? = null

    /** Da chiamare all'apertura dell'Assistente: aggiorna lo stato (modello presente o no). */
    fun init(context: Context) {
        if (!::app.isInitialized) {
            app = context.applicationContext
            checkPreviousExit()
        }
        modelChanged()
    }

    fun dismissNotice() {
        notice = null
    }

    private fun checkPreviousExit() {
        val was = AiSettings.engineActive ?: return
        AiSettings.engineActive = null
        preloadBlocked = true
        val label = AiVariant.entries.firstOrNull { it.name == was }?.label ?: was
        if (lastExitWasLowMemory()) {
            Log.w(TAG, "L'app è stata chiusa dal sistema per mancanza di memoria con $label caricato")
            notice = "Il telefono ha finito la memoria con $label caricato e il sistema ha chiuso l'app. " +
                "Il modello si ricarica solo alla prossima domanda: chiudi le app che non usi" +
                if (was == AiVariant.E4B.name) " o scegli il modello Veloce (⚙)." else "."
        }
    }

    /** Il processo di prima è stato chiuso dal sistema per mancanza di memoria (Android 11+). */
    private fun lastExitWasLowMemory(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return true
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val last = runCatching { am.getHistoricalProcessExitReasons(app.packageName, 0, 1).firstOrNull() }.getOrNull()
            ?: return false
        return last.reason == ApplicationExitInfo.REASON_LOW_MEMORY ||
            // Il lowmemorykiller di HyperOS a volte risulta come "segnale" (SIGKILL) con descrizione lmk.
            (last.reason == ApplicationExitInfo.REASON_SIGNALED && last.description.orEmpty().contains("lmk", ignoreCase = true))
    }

    /** RAM che il sistema può dare adesso (libera + cache recuperabile) e se è già "poca". */
    private fun memory(): ActivityManager.MemoryInfo =
        ActivityManager.MemoryInfo().also { (app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(it) }

    /**
     * Col modello in memoria controlla la RAM ogni 2 s: se sta finendo toglie il modello (fermando
     * anche la risposta) prima che il sistema chiuda tutta l'app, desktop compreso.
     */
    private fun watchMemory() {
        memoryWatch?.cancel()
        memoryWatch = CoroutineScope(Dispatchers.Default).launch {
            while (engine != null) {
                delay(2_000)
                val m = memory()
                if (engine != null && (m.lowMemory || m.availMem < LOW_RAM)) {
                    Log.w(TAG, "RAM quasi finita (${m.availMem / 1_000_000} MB liberi): tolgo ${AiModel.NAME} dalla memoria")
                    notice = "La memoria del telefono stava finendo: ho tolto ${AiModel.NAME} dalla memoria per non far chiudere " +
                        "il desktop. Chiudi qualche app (o scegli il modello Veloce) e riprova."
                    unload()
                    break
                }
            }
        }
    }

    /** Il file del modello è arrivato (o è stato tolto). */
    fun modelChanged() {
        if (!::app.isInitialized) return
        if (status == Status.NO_MODEL || status == Status.IDLE || status == Status.ERROR) {
            status = if (AiDownloader.isReady(app)) Status.IDLE else Status.NO_MODEL
        }
    }

    /** Carica il modello adesso (prima della domanda), così la prima risposta arriva prima. */
    fun preload() {
        if (preloadBlocked) return
        scope.launch { lock.withLock { runCatching { ensureLoaded() } } }
    }

    /** Ricomincia la chat da capo (il modello resta caricato). */
    fun newChat() {
        scope.launch {
            lock.withLock {
                runCatching { conversation?.close() }
                conversation = null
                knownTurns = 0
                engine?.let { conversation = it.createConversation(conversationConfig(emptyList()).also { convKind = ChatKind.CHAT }) }
            }
        }
    }

    /** Stile o istruzioni cambiati: valgono dalla prossima domanda (la chat resta). */
    fun configChanged() {
        configDirty = true
    }

    /**
     * Manda [text] dopo i messaggi [history] (quelli mostrati, senza [text]) e restituisce la
     * risposta a pezzi, raccolti sul thread di chi ascolta.
     */
    fun chat(text: String, history: List<ChatTurn>, kind: ChatKind = ChatKind.CHAT): Flow<String> = flow { lock.withLock {
        // Domanda vera: da qui il modello si può di nuovo caricare in anticipo.
        preloadBlocked = false
        ensureLoaded()
        idleJob?.cancel()
        AiTools.begin()
        // Mini-app: si riparte sempre dalla cronologia tagliata, così codice vecchio + errori +
        // file nuovo stanno nel contesto (in una conversazione lunga le versioni si accumulano).
        if (configDirty || knownTurns != history.size || convKind != kind || kind == ChatKind.MINIAPP) rebuild(history, kind)
        val t0 = System.nanoTime()
        var first = 0L
        val sb = StringBuilder()
        generating = true
        var ok = false
        try {
            try {
                stream(text, sb) { if (first == 0L) first = System.nanoTime(); emit(it) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Chi ascoltava se n'è andato (finestra chiusa, Ferma): il modello smette di scrivere.
                conversation?.let { cancelGeneration(it) }
                throw e
            } catch (e: Exception) {
                // La GPU può "caricarsi" bene e rompersi alla prima risposta (OpenCL mancante):
                // si ricarica sulla CPU e si riprova, ma solo se non era ancora uscito niente.
                if (backendName != "GPU" || sb.isNotEmpty()) throw e
                Log.w(TAG, "GPU fallita alla prima risposta, passo alla CPU", e)
                gpuBroken = true
                unloadNow()
                ensureLoaded()
                rebuild(history, kind)
                stream(text, sb) { if (first == 0L) first = System.nanoTime(); emit(it) }
            }
            ok = true
        } finally {
            generating = false
            // Anche una risposta fermata a metà resta nella conversazione: domanda + pezzo scritto.
            knownTurns = if (ok || sb.isNotEmpty()) history.size + 2 else -1
            if (first != 0L) {
                lastFirstMs = (first - t0) / 1_000_000
                lastWordsPerSecond = AiText.wordsPerSecond(sb.toString(), (System.nanoTime() - first) / 1_000_000)
            }
            scheduleIdleUnload()
        }
    } }.flowOn(dispatcher)

    /**
     * Richiesta singola (mini-app, `fdc.ai`): una conversazione a parte, senza cronologia, chiusa
     * alla fine. La libreria ne regge una alla volta: la chat viene chiusa e si ricrea dalla sua
     * cronologia alla domanda dopo. Le richieste fanno la coda con la chat sul thread del modello.
     */
    fun ask(prompt: String, system: String?, temperature: Double?, maxTokens: Int?): Flow<String> = flow { lock.withLock {
        ensureLoaded()
        idleJob?.cancel()
        val e = engine ?: error("Modello non pronto")
        runCatching { conversation?.close() }
        conversation = null
        knownTurns = -1
        val style = AiSettings.style
        val conv = e.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(system?.takeIf { it.isNotBlank() } ?: DEFAULT_SYSTEM),
                samplerConfig = SamplerConfig(
                    topK = style.topK,
                    topP = 0.95,
                    temperature = temperature?.coerceIn(0.0, 1.5) ?: style.temperature,
                ),
                maxOutputToken = maxTokens?.coerceIn(16, 4096),
            ),
        )
        active = conv
        generating = true
        try {
            conv.sendMessageStream(prompt).collect { msg ->
                val piece = msg.toString()
                if (piece.isNotEmpty()) emit(piece)
            }
        } catch (c: kotlinx.coroutines.CancellationException) {
            runCatching { conv.cancelProcess() }
            throw c
        } finally {
            generating = false
            active = null
            runCatching { conv.close() }
            scheduleIdleUnload()
        }
    } }.flowOn(dispatcher)

    /** Interrompe la risposta in corso (si può chiamare da qualunque thread). */
    fun stop() {
        // Gli strumenti chiamati dopo non vanno più in rete (rispondono subito "fermata").
        AiTools.aborted = true
        // cancelProcess è fatto per essere chiamato mentre il thread del modello è occupato.
        if (generating) runCatching { active?.cancelProcess() }
    }

    /**
     * Ferma la risposta di [conv] anche se in quel momento uno strumento (meteo, pagina web…) sta
     * aspettando la rete: finito lo strumento la libreria fa ripartire il modello da sola, quindi
     * si aspetta che finisca (le chiamate hanno un timeout) e lo si ferma di nuovo. Così la
     * conversazione è davvero libera quando la prossima domanda prende [lock].
     */
    private suspend fun cancelGeneration(conv: Conversation) = withContext(NonCancellable) {
        AiTools.aborted = true
        runCatching { conv.cancelProcess() }
        var waited = 0L
        while (AiTools.running && waited < 30_000) {
            delay(50)
            waited += 50
        }
        if (waited > 0) {
            delay(150)
            runCatching { conv.cancelProcess() }
        }
    }

    /** true mentre il modello sta scrivendo (chat o mini-app). */
    val busy: Boolean get() = generating

    /** Toglie il modello dalla memoria (es. prima di eliminarlo, o per cambiare GPU/CPU). */
    fun unload() {
        stop()
        scope.launch {
            // Aspetta che la risposta interrotta si chiuda: chiudere il motore sotto una
            // generazione ancora aperta può far cadere la libreria nativa.
            lock.withLock { unloadNow() }
            // Se il file è stato eliminato lo stato torna "da scaricare", non "si carica alla prima domanda".
            modelChanged()
        }
    }

    /** Il tempo prima di togliere il modello è cambiato. */
    fun rescheduleUnload() {
        scope.launch { lock.withLock { if (engine != null) scheduleIdleUnload() } }
    }

    /** true se il modello è in memoria adesso. */
    val loaded: Boolean get() = status == Status.READY

    private suspend fun stream(text: String, sb: StringBuilder, emit: suspend (String) -> Unit) {
        val conv = conversation ?: error("Conversazione non pronta")
        active = conv
        try {
            conv.sendMessageStream(text).collect { msg ->
                val piece = msg.toString()
                if (piece.isNotEmpty()) {
                    sb.append(piece)
                    emit(piece)
                }
            }
        } finally {
            active = null
        }
    }

    /** Ricrea la conversazione con la cronologia [history] e le impostazioni di adesso. */
    private fun rebuild(history: List<ChatTurn>, kind: ChatKind) {
        val e = engine ?: return
        runCatching { conversation?.close() }
        val kept = ChatTurns.forContext(history, AiModel.variant.historyChars)
        conversation = e.createConversation(conversationConfig(kept, kind))
        convKind = kind
        // La conversazione ora ha i messaggi tenuti; per chi chiede conta la cronologia intera.
        knownTurns = history.size
        configDirty = false
    }

    private suspend fun ensureLoaded() = withContext(dispatcher) {
        engine?.let { e ->
            // Motore già in memoria; la conversazione della chat può mancare (chiusa da una mini-app).
            if (conversation == null) {
                conversation = e.createConversation(conversationConfig(emptyList()).also { convKind = ChatKind.CHAT })
                knownTurns = 0
            }
            return@withContext
        }
        check(::app.isInitialized) { "AiEngine.init non chiamato" }
        if (!AiDownloader.isReady(app)) {
            status = Status.NO_MODEL
            error("Modello non scaricato")
        }
        // Con poca RAM libera il caricamento farebbe chiudere l'app dal sistema: meglio dirlo.
        val variant = AiModel.variant
        var free = memory().availMem
        var cleaned = false
        if (free < variant.minFreeRam && ShizukuShell.ready) {
            // Le app in background (Facebook & c.) tengono RAM che il sistema libera solo quando è già
            // tardi: con Shizuku si chiudono prima, come «pulisci» nelle app recenti. Le app in primo
            // piano, i servizi e il desktop restano.
            val before = free
            ShizukuShell.exec("am kill-all", 10_000)
            delay(1_500)
            free = memory().availMem
            cleaned = true
            Log.i(TAG, "App in background chiuse per ${variant.label}: liberi da ${before / 1_000_000} a ${free / 1_000_000} MB")
        }
        if (free < variant.minFreeRam) {
            Log.w(TAG, "${variant.label} non caricato: ${free / 1_000_000} MB liberi, ne servono ${variant.minFreeRam / 1_000_000}")
            error(
                String.format(
                    java.util.Locale.ITALY,
                    "Memoria libera insufficiente per %s: servono circa %.1f GB, liberi %.1f GB%s. %s%s.",
                    variant.label, variant.minFreeRam / 1e9, free / 1e9,
                    if (cleaned) " anche dopo aver chiuso le app in background" else "",
                    if (cleaned) "Chiudi le finestre che non usi (browser, giochi)" else if (ShizukuShell.ready) "Chiudi qualche app" else "Chiudi qualche app (con Shizuku attivo lo faccio io)",
                    if (variant == AiVariant.E4B) " o scegli il modello Veloce (⚙)" else "",
                ),
            )
        }
        status = Status.LOADING
        lastError = null
        notice = if (cleaned) "Ho chiuso le app in background per fare spazio a ${variant.label}." else null
        val path = AiDownloader.modelFile(app).path
        // Segnato prima di caricare: se il sistema chiude l'app adesso, alla ripartenza lo si sa.
        AiSettings.engineActive = variant.name
        val cache = app.cacheDir.resolve("ai").apply { mkdirs() }.path
        val tries = if (gpuBroken || !AiSettings.useGpu) listOf<Backend>(Backend.CPU()) else listOf(Backend.GPU(), Backend.CPU())
        var last: Throwable? = null
        for (backend in tries) {
            val name = if (backend is Backend.GPU) "GPU" else "CPU"
            val t0 = System.nanoTime()
            try {
                val e = Engine(EngineConfig(modelPath = path, backend = backend, maxNumTokens = variant.maxTokens, cacheDir = cache))
                e.initialize()
                // Salvato solo dopo initialize: chiudere un motore non inizializzato lancia un'eccezione.
                engine = e
                conversation = e.createConversation(conversationConfig(emptyList()).also { convKind = ChatKind.CHAT })
                // Conversazione nuova e vuota: chat() la riallinea alla cronologia mostrata.
                knownTurns = 0
                configDirty = false
                backendName = name
                status = Status.READY
                lastLoadMs = (System.nanoTime() - t0) / 1_000_000
                Log.i(TAG, "${variant.label} caricato su $name in $lastLoadMs ms (contesto ${variant.maxTokens} token, liberi ${memory().availMem / 1_000_000} MB)")
                scheduleIdleUnload()
                watchMemory()
                return@withContext
            } catch (t: Throwable) {
                Log.w(TAG, "Caricamento su $name non riuscito", t)
                last = t
                if (backend is Backend.GPU) gpuBroken = true
                unloadNow()
            }
        }
        status = Status.ERROR
        lastError = last?.message ?: "Il modello non si carica"
        throw IllegalStateException(lastError, last)
    }

    /**
     * La conversazione della chat. Con internet attivo ha gli strumenti di [AiTools], eseguiti
     * dalla libreria stessa (il risultato torna al modello e la risposta continua nello stream).
     * Le richieste delle mini-app ([ask]) restano senza strumenti.
     */
    private fun conversationConfig(history: List<ChatTurn>, kind: ChatKind = ChatKind.CHAT): ConversationConfig {
        val style = AiSettings.style
        val extra = AiSettings.instructions.trim()
        val miniApp = kind == ChatKind.MINIAPP
        // Per scrivere mini-app niente strumenti internet: il contesto serve tutto al codice.
        val internet = AiSettings.internet && !miniApp
        val system = buildString {
            if (miniApp) {
                append(MiniAppPrompt.SYSTEM)
            } else {
                append(DEFAULT_SYSTEM).append(' ').append(AiText.today())
                if (internet) append("\n\n").append(AiTools.SYSTEM_HINT)
                if (extra.isNotEmpty()) append("\n\nIstruzioni dell'utente: ").append(extra)
            }
        }
        return ConversationConfig(
            systemInstruction = Contents.of(system),
            initialMessages = history.map { if (it.user) Message.user(it.text) else Message.model(it.text) },
            tools = if (internet) AiTools.providers() else emptyList(),
            // Il codice vuole poca fantasia: con lo stile «Fantasiose» sbaglia nomi e parentesi.
            samplerConfig = if (miniApp) {
                SamplerConfig(topK = 20, topP = 0.95, temperature = minOf(style.temperature, 0.3))
            } else {
                SamplerConfig(topK = style.topK, topP = 0.95, temperature = style.temperature)
            },
            automaticToolCalling = true,
        )
    }

    private fun unloadNow() {
        runCatching { conversation?.close() }
        conversation = null
        runCatching { engine?.close() }
        engine = null
        memoryWatch?.cancel()
        if (::app.isInitialized) AiSettings.engineActive = null
        backendName = null
        knownTurns = -1
        if (status == Status.READY || status == Status.LOADING) status = Status.IDLE
    }

    private fun scheduleIdleUnload() {
        idleJob?.cancel()
        val minutes = AiSettings.unloadMinutes
        if (minutes <= 0) return
        idleJob = scope.launch {
            delay(minutes * 60_000L)
            lock.withLock {
                if (engine != null) {
                    Log.i(TAG, "Nessuna domanda da $minutes min: tolgo il modello dalla memoria")
                    unloadNow()
                }
            }
        }
    }

    /** Sotto questa RAM libera, col modello caricato, lo si toglie (il sistema comincia a chiudere app). */
    private const val LOW_RAM = 700_000_000L

    private const val DEFAULT_SYSTEM =
        "Sei l'assistente di un desktop che gira su un telefono Android collegato a un monitor. " +
            "Rispondi in italiano, salvo richiesta diversa, in modo chiaro e conciso. " +
            "Se non sai qualcosa dillo, senza inventare."
}
