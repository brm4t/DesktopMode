package it.brm4t.desktopmode.ai

import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject

/**
 * Impostazioni dell'Assistente (salvate con quelle del desktop) e l'ultima chat, che si ritrova
 * riaprendo l'app. Lette come stato Compose: chi le mostra si aggiorna da solo.
 */
object AiSettings {
    /** Stile delle risposte: temperatura e topK del campionamento. */
    enum class Style(val label: String, val temperature: Double, val topK: Int) {
        PRECISE("Precise", 0.2, 20),
        BALANCED("Equilibrate", 0.7, 40),
        CREATIVE("Fantasiose", 1.0, 64),
    }

    /** Minuti senza domande prima di togliere il modello dalla memoria (0 = mai). */
    val UNLOAD_CHOICES = listOf(1 to "1 minuto", 5 to "5 minuti", 15 to "15 minuti", 0 to "Mai")

    private var prefs: SharedPreferences? = null

    /** true = prova la GPU (se non va usa la CPU); false = sempre CPU. */
    var useGpu by mutableStateOf(true)
        private set
    var unloadMinutes by mutableIntStateOf(5)
        private set
    var style by mutableStateOf(Style.BALANCED)
        private set
    /** Istruzioni dell'utente aggiunte a quelle di base (vuote = nessuna). */
    var instructions by mutableStateOf("")
        private set
    /** true = la chat può usare gli strumenti internet ([AiTools]: meteo, Wikipedia, ricerca, pagine). */
    var internet by mutableStateOf(true)
        private set
    /** Modello usato (ognuno ha il suo file: si possono tenere scaricati tutti e due). */
    var variant by mutableStateOf(AiVariant.E2B)
        private set

    fun init(p: SharedPreferences) {
        if (prefs != null) return
        prefs = p
        useGpu = p.getBoolean(KEY_GPU, true)
        unloadMinutes = p.getInt(KEY_UNLOAD, 5)
        // Per nome: la posizione nell'elenco cambierebbe la scelta aggiungendo o riordinando gli stili. Il
        // numero (fino alla build del 28/12/2026) si legge ancora se il nome non c'è.
        style = Style.entries.firstOrNull { it.name == p.getString(KEY_STYLE_NAME, null) }
            ?: Style.entries.getOrNull(p.getInt(KEY_STYLE, Style.BALANCED.ordinal)) ?: Style.BALANCED
        instructions = p.getString(KEY_INSTRUCTIONS, "").orEmpty()
        internet = p.getBoolean(KEY_INTERNET, true)
        variant = AiVariant.entries.firstOrNull { it.name == p.getString(KEY_VARIANT, null) } ?: AiVariant.E2B
    }

    /** Cambia modello: quello in memoria si toglie, l'altro si carica (o si scarica) alla prossima domanda. */
    fun chooseVariant(value: AiVariant) {
        if (value == variant) return
        AiEngine.unload()
        variant = value
        prefs?.edit()?.putString(KEY_VARIANT, value.name)?.apply()
    }

    fun chooseInternet(value: Boolean) {
        if (value == internet) return
        internet = value
        prefs?.edit()?.putBoolean(KEY_INTERNET, value)?.apply()
        // Gli strumenti si danno alla conversazione quando nasce: si ricrea alla prossima domanda.
        AiEngine.configChanged()
    }

    fun chooseGpu(value: Boolean) {
        if (value == useGpu) return
        useGpu = value
        prefs?.edit()?.putBoolean(KEY_GPU, value)?.apply()
        // Si ricarica sull'altro motore alla domanda successiva.
        AiEngine.unload()
    }

    fun chooseUnload(minutes: Int) {
        unloadMinutes = minutes
        prefs?.edit()?.putInt(KEY_UNLOAD, minutes)?.apply()
        AiEngine.rescheduleUnload()
    }

    fun chooseStyle(value: Style) {
        if (value == style) return
        style = value
        prefs?.edit()?.putString(KEY_STYLE_NAME, value.name)?.remove(KEY_STYLE)?.apply()
        AiEngine.configChanged()
    }

    fun chooseInstructions(text: String) {
        instructions = text.take(MAX_INSTRUCTIONS)
        prefs?.edit()?.putString(KEY_INSTRUCTIONS, instructions)?.apply()
        AiEngine.configChanged()
    }

    /**
     * Modello in caricamento o in memoria adesso (nome di [AiVariant]), null se nessuno. Salvato
     * subito (commit): se il sistema chiude l'app per mancanza di memoria, alla ripartenza si sa
     * che il modello c'era e non lo si ricarica da solo (altrimenti chiusura e ricarica in ciclo).
     */
    var engineActive: String?
        get() = prefs?.getString(KEY_ENGINE_ACTIVE, null)
        set(value) { prefs?.edit()?.putString(KEY_ENGINE_ACTIVE, value)?.commit() }

    // --- La chat aperta (le chat stanno in AiChats) ---

    /** Id della chat aperta nell'Assistente (0 = nessuna, se ne comincia una nuova). */
    var currentChat: Long
        get() = prefs?.getLong(KEY_CURRENT, 0L) ?: 0L
        set(value) { prefs?.edit()?.putLong(KEY_CURRENT, value)?.apply() }

    /**
     * La chat unica della build 271 (salvata nelle preferenze), da spostare fra le chat: la
     * restituisce una volta sola e la toglie dalle preferenze.
     */
    fun takeLegacyChat(): List<ChatTurn> {
        val p = prefs ?: return emptyList()
        val json = p.getString(KEY_CHAT, null) ?: return emptyList()
        p.edit().remove(KEY_CHAT).apply()
        return ChatTurns.decode(json)
    }

    private const val KEY_GPU = "ai_gpu"
    private const val KEY_UNLOAD = "ai_unload_minutes"
    private const val KEY_STYLE = "ai_style"
    private const val KEY_STYLE_NAME = "ai_style_name"
    private const val KEY_INSTRUCTIONS = "ai_instructions"
    private const val KEY_INTERNET = "ai_internet"
    private const val KEY_VARIANT = "ai_variant"
    const val KEY_ENGINE_ACTIVE = "ai_engine_active"
    private const val KEY_CHAT = "ai_chat"
    const val KEY_CURRENT = "ai_chat_current"
    const val MAX_INSTRUCTIONS = 600
}

/**
 * Un messaggio della chat: dell'utente o del modello. [tools] = strumenti usati per la risposta
 * ("☁ Meteo · Milano"), solo da mostrare: al modello non si ridanno.
 */
data class ChatTurn(val user: Boolean, val text: String, val tools: List<String> = emptyList())

/** Chat ↔ JSON e taglio della cronologia per il modello (logica pura, testata sul PC). */
internal object ChatTurns {
    /** Messaggi salvati al massimo (i più vecchi si perdono). */
    const val MAX_SAVED = 60

    /**
     * Caratteri di cronologia ridati al modello quando la conversazione va ricreata (riavvio,
     * Rigenera, impostazioni cambiate), se non si dice altro: quelli di E2B
     * ([AiVariant.historyChars]); il motore usa quelli del modello scelto.
     */
    const val MAX_CONTEXT_CHARS = 24_000

    fun encode(turns: List<ChatTurn>): String = JSONArray().apply {
        turns.takeLast(MAX_SAVED).forEach { t ->
            put(JSONObject().put("u", t.user).put("t", t.text).apply { if (t.tools.isNotEmpty()) put("s", JSONArray(t.tools)) })
        }
    }.toString()

    fun decode(json: String?): List<ChatTurn> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val a = JSONArray(json)
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                val t = o.optString("t")
                val tools = o.optJSONArray("s")?.let { s -> (0 until s.length()).map { s.optString(it) }.filter { it.isNotEmpty() } }.orEmpty()
                if (t.isEmpty()) null else ChatTurn(o.optBoolean("u"), t, tools)
            }
        }.getOrDefault(emptyList())
    }

    /**
     * Gli ultimi messaggi che stanno in [maxChars], cominciando sempre da una domanda
     * dell'utente (il modello si confonde se la cronologia parte da una sua risposta).
     */
    fun forContext(turns: List<ChatTurn>, maxChars: Int = MAX_CONTEXT_CHARS): List<ChatTurn> {
        var used = 0
        var start = turns.size
        for (i in turns.indices.reversed()) {
            used += turns[i].text.length
            if (used > maxChars) break
            start = i
        }
        while (start < turns.size && !turns[start].user) start++
        return turns.subList(start, turns.size)
    }
}
