package it.brm4t.desktopmode.desktop

import android.app.Activity
import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.net.TrafficStats
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.os.health.ProcessHealthStats
import android.os.health.SystemHealthManager
import android.os.health.UidHealthStats
import android.provider.MediaStore
import android.util.Log
import android.view.Display
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import it.brm4t.desktopmode.presentation.PresentationController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Registra i consumi per funzione (app Attività → Consumi), solo con l'interruttore acceso.
 *
 * Pensato per non pesare: niente wakelock, allarmi o servizi. Ogni [TICK_MS] guarda in memoria quali
 * funzioni sono attive (monitor e tipo di collegamento, app in primo piano, desktop nel browser, KDE, AI…);
 * ogni minuto legge il contatore di carica della batteria (una sola chiamata: sul telefono di prova
 * CURRENT_NOW costa 3–10 ms ed è molto ballerina, il contatore invece è preciso a 1 mAh), la CPU dei nostri
 * processi e i byte di rete, e scrive una riga ([EnergyRow]). Le righe vanno su file ogni 5 minuti.
 * Quando l'app non è in uso (né monitor né app aperta sul telefono) non registra nulla.
 */
object EnergyRecorder {
    private const val TAG = "EnergyRecorder"
    private const val TICK_MS = 10_000L
    private const val MINUTE_MS = 60_000L
    /** Due giri saltati = il telefono si è addormentato: il minuto in corso non vale. */
    private const val MAX_GAP_MS = 3 * TICK_MS
    private const val FLUSH_ROWS = 5
    /** Con "Aggiorna" il minuto in corso si chiude solo se è lungo almeno tanto (righe troppo corte = rumore). */
    private const val MIN_REFRESH_SEC = 15
    const val KEEP_DAYS = 30
    private const val DIR = "energy"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var app: Context? = null
    private var job: Job? = null

    /** Activity nostre in primo piano sul telefono. */
    private var resumed = 0

    /**
     * Touchpad (TrackpadScreen) composto in una nostra schermata: lo tiene aggiornato [trackpadVisible].
     * Serve a separare il touchpad dalle altre nostre schermate (launcher, plancia, impostazioni).
     */
    private var trackpadShown = 0

    /** Da TrackpadScreen: +1 quando compare, -1 quando sparisce. Solo dal thread principale. */
    fun trackpadVisible(visible: Boolean) {
        trackpadShown = (trackpadShown + if (visible) 1 else -1).coerceAtLeast(0)
    }

    /** Cambia quando ci sono righe nuove sul file: la schermata Consumi si rilegge. */
    var revision by mutableIntStateOf(0)
        private set

    // --- Minuto in corso ---
    private var base: Counters? = null
    private var minuteStartWall = 0L
    private var minuteStartElapsed = 0L
    private var lastTick = 0L
    private val tagSec = HashMap<String, Int>()
    /** Luminosità (millesimi) × secondi a schermo acceso nel minuto in corso, e i secondi: per la media. */
    private var brightSum = 0.0
    private var brightCount = 0.0
    /** Etichette dell'ultimo giro, e ultimo collegamento visto nel minuto in corso. */
    private var lastTags: Set<String> = emptySet()
    private var minuteConnection: String? = null
    /** Righe non ancora scritte (le tocca solo il thread principale). */
    private val pending = mutableListOf<EnergyRow>()

    /**
     * Minuto in corso: il giro, "Aggiorna" e "Cancella dati" uno alla volta. [closeMinute] legge [base] e poi
     * si sospende su [readCounters]: se intanto partiva l'altro, chiudevano lo stesso minuto dallo stesso
     * contatore (mAh contati due volte), o una cancellazione veniva seguita dalla riga del minuto a metà.
     */
    private val minuteLock = Mutex()
    /** File: le scritture in coda di [flush] e la cancellazione di [clear] non si accavallano. */
    private val fileLock = Mutex()

    /** Da MainActivity.onCreate: avvia (o no) secondo l'interruttore. Si può chiamare più volte. */
    fun start(context: Context) {
        if (app == null) {
            val a = context.applicationContext as Application
            app = a
            a.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                override fun onActivityResumed(activity: Activity) { resumed++ }
                override fun onActivityPaused(activity: Activity) { resumed = (resumed - 1).coerceAtLeast(0) }
                // L'app esce dal primo piano: quello che c'è va su file (il processo potrebbe essere chiuso).
                override fun onActivityStopped(activity: Activity) = flush()
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityStarted(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            })
            // Chiamata da onCreate: la onResume di MainActivity arriva subito dopo e viene contata.
        }
        sync()
    }

    /** Interruttore della schermata Consumi. */
    fun setEnabled(on: Boolean) {
        DesktopSession.saveEnergyLog(on)
        sync()
    }

    private fun sync() {
        val on = DesktopSession.loadEnergyLog()
        if (on && job == null) {
            job = scope.launch { loop() }
        } else if (!on && job != null) {
            job?.cancel()
            job = null
            resetMinute()
            flush()
        }
    }

    private suspend fun loop() {
        val ctx = app ?: return
        withContext(Dispatchers.IO) { cleanup(ctx) }
        lastTick = SystemClock.elapsedRealtime()
        while (true) {
            delay(TICK_MS)
            minuteLock.withLock { tick(ctx) }
        }
    }

    private suspend fun tick(ctx: Context) {
        val now = SystemClock.elapsedRealtime()
        val gap = now - lastTick
        lastTick = now
        val tags = if (inUse(ctx)) currentTags(ctx) else null
        if (tags == null || gap > MAX_GAP_MS) {
            // Appena usciti dall'app: il minuto a metà si salva se è abbastanza lungo, altrimenti una prova
            // breve (es. desktop simulato per mezzo minuto) non lascerebbe traccia.
            if (gap <= MAX_GAP_MS && base != null && now - minuteStartElapsed >= MIN_REFRESH_SEC * 1000L) {
                addTime(lastTags, gap)
                sampleBrightness(ctx, lastTags, gap)
                closeMinute(ctx, now)
                flush()
            }
            // Fermi, o il telefono ha dormito: il resto non si sa a chi darlo.
            resetMinute()
            if (tags == null) return
        }
        if (base == null) {
            base = withContext(Dispatchers.IO) { readCounters(ctx) }
            minuteStartWall = System.currentTimeMillis()
            minuteStartElapsed = now
            lastTags = tags
            minuteConnection = connectionOf(tags)
            return
        }
        record(ctx, now, gap, tags, MINUTE_MS)
    }

    private fun connectionOf(tags: Set<String>): String? = EnergyStats.connection(tags.associateWith { 1 })

    private fun addTime(tags: Set<String>, gapMs: Long) {
        val sec = (gapMs / 1000).toInt()
        tags.forEach { tagSec[it] = (tagSec[it] ?: 0) + sec }
    }

    /**
     * Aggiunge il tratto dall'ultimo giro al minuto in corso e lo chiude se dura almeno [minMs].
     * Il tratto va alle funzioni attive adesso (si sbaglia al massimo di 10 s). Se però il desktop è passato
     * su un altro schermo il minuto si chiude lì, col tratto alle funzioni di prima: una riga metà telefono
     * e metà monitor contava per il più lungo dei due, e la sessione nuova non cominciava.
     */
    private suspend fun record(ctx: Context, now: Long, gap: Long, tags: Set<String>, minMs: Long) {
        val conn = connectionOf(tags)
        val moved = conn != null && minuteConnection != null && conn != minuteConnection
        val split = moved && now - minuteStartElapsed >= MIN_REFRESH_SEC * 1000L
        addTime(if (split) lastTags else tags, gap)
        sampleBrightness(ctx, if (split) lastTags else tags, gap)
        lastTags = tags
        if (conn != null) minuteConnection = conn
        if (split || now - minuteStartElapsed >= minMs) closeMinute(ctx, now)
    }

    private suspend fun closeMinute(ctx: Context, now: Long) {
        val b = base ?: return
        val c = withContext(Dispatchers.IO) { readCounters(ctx) }
        val dur = ((now - minuteStartElapsed) / 1000).toInt()
        val plug = EnergyStats.pluginDelta(b.plugin, c.plugin)
        val row = EnergyRow(
            startMs = minuteStartWall,
            durSec = dur,
            usedUah = if (b.chargeUah > 0 && c.chargeUah > 0) b.chargeUah - c.chargeUah else 0,
            // Senza contatore il consumo non si sa: la riga vale come "in carica" (conta solo il tempo).
            charging = b.charging || c.charging || b.chargeUah <= 0 || c.chargeUah <= 0,
            level = c.level,
            tempTenths = c.tempTenths,
            // Col plugin di Sunflower anche la sua CPU e la sua rete (dal 30/12/2026): sono consumi nostri
            // anche se stanno su un altro uid, e prima la rete del video risultava zero.
            // E dal 1/1/2027 la CPU di Cemu (plugin WeYou) e di ARMSX2 (plugin FunCenter2), per lo stesso motivo.
            cpuAppMs = (c.cpuAppMs - b.cpuAppMs).coerceAtLeast(0) + plug[0] +
                EnergyStats.emuCpuDelta(b.weyou, c.weyou) + EnergyStats.emuCpuDelta(b.funCenter2, c.funCenter2),
            cpuWebMs = c.web.entries.sumOf { (name, ms) ->
                // Un processo di Gecko ripartito ricomincia da zero.
                val d = ms - (b.web[name] ?: 0)
                if (d < 0) ms else d
            },
            rxBytes = (c.rx - b.rx).coerceAtLeast(0) + plug[1],
            txBytes = (c.tx - b.tx).coerceAtLeast(0) + plug[2],
            // Senza le etichette a 0 s (tratti di meno di un secondo alla chiusura anticipata del minuto).
            tags = tagSec.filterValues { it > 0 }.mapValues { it.value.coerceAtMost(dur) },
            brightness = if (brightCount > 0) (brightSum / brightCount).toInt() else -1,
        )
        pending += row
        base = c
        minuteStartWall = System.currentTimeMillis()
        minuteStartElapsed = now
        tagSec.clear()
        brightSum = 0.0
        brightCount = 0.0
        if (pending.size >= FLUSH_ROWS) flush()
    }

    private fun resetMinute() {
        base = null
        tagSec.clear()
        brightSum = 0.0
        brightCount = 0.0
    }

    /** Stati del telefono con lo schermo acceso alla luminosità scelta (nel lucchetto la decidiamo noi). */
    private val litPhoneStates = setOf("phone", "phone:trackpad", "phone:desktop", "phone:other")

    /** Aggiunge la luminosità di adesso alla media del minuto, se lo schermo del telefono è acceso. */
    private fun sampleBrightness(ctx: Context, tags: Set<String>, gapMs: Long) {
        if (tags.none { it in litPhoneStates }) return
        val b = readBrightness(ctx)
        if (b < 0) return
        val sec = gapMs / 1000.0
        brightSum += b * sec
        brightCount += sec
    }

    /**
     * Luminosità del telefono in millesimi, dall'impostazione di sistema (anche con quella automatica è
     * aggiornata al valore attuale). La scala va da 0 al massimo del sistema (di solito 255).
     */
    @android.annotation.SuppressLint("DiscouragedApi") // risorsa di sistema: non c'è un R da usare
    private fun readBrightness(ctx: Context): Int = runCatching {
        val v = android.provider.Settings.System.getInt(ctx.contentResolver, android.provider.Settings.System.SCREEN_BRIGHTNESS, -1)
        if (v < 0) return -1
        val res = android.content.res.Resources.getSystem()
        val id = res.getIdentifier("config_screenBrightnessSettingMaximum", "integer", "android")
        val max = (if (id != 0) res.getInteger(id) else 255).takeIf { it > 0 } ?: 255
        (v * 1000 / max).coerceIn(0, 1000)
    }.getOrDefault(-1)

    /**
     * Tasto "Aggiorna" dei Consumi: chiude subito il minuto in corso (se è lungo almeno [MIN_REFRESH_SEC])
     * così la schermata mostra i dati fino a adesso, e la fa rileggere. Il minuto successivo riparte dallo
     * stesso contatore, quindi nessun mAh va perso o contato due volte.
     */
    fun refreshNow() {
        val ctx = app ?: return
        scope.launch {
            minuteLock.withLock {
                if (job != null && base != null) {
                    val now = SystemClock.elapsedRealtime()
                    val gap = now - lastTick
                    val tags = if (gap <= MAX_GAP_MS && inUse(ctx)) currentTags(ctx) else null
                    if (tags != null) {
                        lastTick = now
                        record(ctx, now, gap, tags, MIN_REFRESH_SEC * 1000L)
                    }
                }
            }
            revision++
        }
    }

    /**
     * Capacità della batteria in mAh, per mostrare i consumi in percentuale: contatore di carica diviso il
     * livello. Il livello è intero, quindi la stima si salva solo sopra il 50% (errore sotto il 2%); più in
     * basso si usa l'ultima salvata. 0 = non si sa.
     */
    suspend fun batteryCapacityMah(context: Context): Double = withContext(Dispatchers.IO) {
        val c = readBattery(context.applicationContext)
        if (c.first > 0 && c.second >= 50) {
            val mah = c.first / 1000.0 / (c.second / 100.0)
            DesktopSession.saveBatteryCapacityMah(mah.toFloat())
            mah
        } else {
            DesktopSession.loadBatteryCapacityMah().toDouble()
        }
    }

    /** Contatore di carica (µAh) e livello (%) adesso. */
    private fun readBattery(ctx: Context): Pair<Long, Int> {
        val bm = ctx.getSystemService(BatteryManager::class.java)
        val sticky = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return normalizeCharge(bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) ?: 0) to levelOf(sticky)
    }

    // µAh; alcuni telefoni danno mAh (stessa regola di PhoneStatus).
    private fun normalizeCharge(raw: Int): Long = when {
        raw <= 0 -> 0L
        raw > 100_000 -> raw.toLong()
        else -> raw * 1000L
    }

    private fun levelOf(sticky: Intent?): Int = sticky?.let {
        val l = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val s = it.getIntExtra(BatteryManager.EXTRA_SCALE, 100).takeIf { v -> v > 0 } ?: 100
        if (l >= 0) l * 100 / s else -1
    } ?: -1

    // ------------------------------------------------------------------ Cosa è attivo

    /**
     * Plancia che si vede adesso. [DesktopSession.presentationHost] c'è solo con un monitor (o il browser):
     * col desktop aperto sul telefono si usa quella salvata, altrimenti le sue app non si registravano.
     */
    private fun controller(): PresentationController? = DesktopSession.activeController

    /** L'app è in uso: un monitor (o l'auto, o il browser web) oppure una nostra schermata accesa sul telefono. */
    private fun inUse(ctx: Context): Boolean {
        val pc = controller()
        return pc?.screens?.isNotEmpty() == true || it.brm4t.desktopmode.car.CarDisplay.active ||
            it.brm4t.desktopmode.web.WebShare.active || partyActive() ||
            (resumed > 0 && phoneScreenOn(ctx))
    }

    private fun partyActive() = it.brm4t.desktopmode.web.Party.active || it.brm4t.desktopmode.festa.PhoneParty.active

    private fun phoneScreenOn(ctx: Context) = ctx.getSystemService(PowerManager::class.java)?.isInteractive == true

    /** Fasi di un emulatore (WeYou, FunCenter2) al lavoro. */
    private val emuBusy = setOf(
        it.brm4t.desktopmode.presentation.emu.EmuState.Phase.LOADING,
        it.brm4t.desktopmode.presentation.emu.EmuState.Phase.RUNNING,
    )

    private fun currentTags(ctx: Context): Set<String> {
        val tags = HashSet<String>()
        val pc = controller()
        val dm = ctx.getSystemService(DisplayManager::class.java)
        val screens = pc?.screens?.toList().orEmpty()
        screens.forEach { s -> dm?.getDisplay(s.displayId)?.let { d -> castTag(d)?.let(tags::add) } }
        if (screens.size >= 2) tags += "monitor2"
        val web = it.brm4t.desktopmode.web.WebShare.active
        if (web) tags += "web"
        if (pc != null) {
            // App in primo piano su ogni monitor (con due monitor contano tutte e due); senza monitor
            // solo se la plancia si vede da qualche parte (browser web o plancia sul telefono).
            val keys: List<String?> = screens.map { it.key }.ifEmpty { if (web || resumed > 0) listOf(null) else emptyList() }
            keys.forEach { k ->
                val w = pc.topWindowOn(k)
                // Sunflower col video: finestra (TextureView, ricomposta a ogni fotogramma) e schermo intero
                // (SurfaceView) consumano molto diverso, quindi due voci. Senza video resta "Sunflower".
                val stream = (w?.state as? it.brm4t.desktopmode.presentation.RemoteStreamState)?.videoOnSurfaceView
                tags += when (stream) {
                    true -> EnergyStats.SUNFLOWER_FULL
                    false -> EnergyStats.SUNFLOWER_WINDOW
                    null -> "app:" + EnergyRow.cleanTag(w?.appId ?: "desktop")
                }
            }
            // Sunflower col video anche dietro un'altra finestra: continua a ricevere (decine di MB al minuto)
            // e a usare CPU, che altrimenti finivano sull'app davanti (30/12/2026: Attività con 64 MB/min).
            if (keys.isNotEmpty()) pc.windows.forEach { w ->
                when ((w.state as? it.brm4t.desktopmode.presentation.RemoteStreamState)?.videoOnSurfaceView) {
                    true -> tags += EnergyStats.SUNFLOWER_FULL
                    false -> tags += EnergyStats.SUNFLOWER_WINDOW
                    null -> Unit
                }
            }
            // Partita di WeYou o FunCenter2 anche dietro un'altra finestra: l'emulatore continua a girare (CPU
            // e GPU al massimo) e quel consumo non deve finire sull'app davanti.
            if (keys.isNotEmpty()) pc.windows.forEach { w ->
                val s = w.state as? it.brm4t.desktopmode.presentation.emu.EmuState<*> ?: return@forEach
                if (s.phase !in emuBusy) return@forEach
                when (s) {
                    is it.brm4t.desktopmode.presentation.WeYouState -> tags += EnergyStats.WEYOU_TAG
                    is it.brm4t.desktopmode.presentation.FunCenter2State -> tags += EnergyStats.FUNCENTER2_TAG
                }
            }
        }
        // Stato del telefono: SEMPRE un'etichetta per minuto (dal 27/12/2026). Prima, con un monitor e il
        // telefono su un'altra app, non ce n'era nessuna e quel consumo (anche 15–20 mAh/min) finiva sul
        // monitor e sull'app della plancia; e le righe senza etichetta del telefono ora sono riconoscibili
        // come vecchie ([EnergyStats.hasPhoneState]).
        tags += when {
            !phoneScreenOn(ctx) -> "phone:dark"
            resumed == 0 -> "phone:other"
            else -> {
                // Pannello spento dal sensore di prossimità (telefono girato: il sistema resta sveglio ma
                // lo schermo è OFF), lucchetto nero, touchpad, altre nostre schermate.
                val panelOff = dm?.getDisplay(Display.DEFAULT_DISPLAY)?.state == Display.STATE_OFF
                when {
                    PhoneScreenLock.locked && panelOff -> "phone:off"
                    PhoneScreenLock.locked -> "phone:locked"
                    // Prima del touchpad: MainActivity sotto la plancia può averlo ancora composto.
                    DesktopSession.phoneDesktopVisible -> "phone:desktop"
                    trackpadShown > 0 -> "phone:trackpad"
                    else -> "phone"
                }
            }
        }
        if (it.brm4t.desktopmode.kde.KdeConnect.connected != null) tags += "kde"
        val ai = it.brm4t.desktopmode.ai.AiEngine
        if (ai.busy) tags += "ai:busy" else if (ai.loaded) tags += "ai:loaded"
        if (partyActive()) tags += "party"
        return tags
    }

    /**
     * Tipo di collegamento del monitor. Prima si provava solo con uniqueId e Display.toString (API nascoste):
     * sul telefono di prova, nella release, non danno nulla e ogni schermo finiva in "cast:altro", anche
     * quello del browser. Ora: lo schermo del browser si riconosce da noi; un monitor fisico ha i dati
     * EDID (deviceProductInfo, API pubblica dal 31: gli schermi virtuali e Miracast non li hanno); i virtuali
     * di altre app sono FLAG_PRIVATE; lo schermo simulato delle opzioni sviluppatore si riconosce dal nome
     * ([isOverlayDisplay]); quello che resta (pubblico, senza EDID) è Miracast.
     */
    /** true = lo schermo [d] è una TV/monitor in Miracast (usato anche dalla finestra audio). */
    fun isMiracast(d: Display): Boolean = castTag(d) == "cast:miracast"

    private fun castTag(d: Display): String? {
        if (it.brm4t.desktopmode.web.WebShare.isWebDisplay(d)) return null // c'è già l'etichetta "web"
        if (it.brm4t.desktopmode.car.CarDisplay.isCarDisplay(d)) return "cast:auto"
        if (CastViewport.isGoogleCast(d)) return "cast:googlecast"
        val id = ScreenLayout.uniqueId(d).orEmpty()
        when {
            id.startsWith("wifi:") -> return "cast:miracast"
            id.startsWith("local:") -> return "cast:cavo"
            id.startsWith("virtual:") -> return "cast:altro"
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return "cast:altro"
        return when {
            d.deviceProductInfo != null -> "cast:cavo"
            d.flags and Display.FLAG_PRIVATE != 0 -> "cast:altro"
            isOverlayDisplay(d) -> "cast:altro"
            else -> "cast:miracast"
        }
    }

    /**
     * Schermo simulato delle opzioni sviluppatore: ha le stesse caratteristiche pubbliche di Miracast
     * (presentazione, senza EDID, non privato). Il tipo vero (OVERLAY / WIFI) Android non lo dà alle app,
     * e MediaRouter sul telefono di prova non elenca la TV in Miracast; resta il nome, che il sistema
     * compone dalla sua stringa "Overlay #%1\$d" (tradotta: si legge dalle risorse di Android).
     */
    @delegate:android.annotation.SuppressLint("DiscouragedApi") // risorsa di sistema: non c'è un R da usare
    private val overlayName: Regex by lazy {
        val res = android.content.res.Resources.getSystem()
        val fmt = runCatching {
            res.getString(res.getIdentifier("display_manager_overlay_display_name", "string", "android"))
        }.getOrNull()
        val parts = fmt?.split("%1\$d")?.takeIf { it.size == 2 }
        if (parts != null) Regex(Regex.escape(parts[0]) + "\\d+" + Regex.escape(parts[1]) + ".*")
        else Regex("Overlay.*")
    }

    private fun isOverlayDisplay(d: Display): Boolean = overlayName.matches(d.name.orEmpty())

    // ------------------------------------------------------------------ Contatori

    private class Counters(
        val chargeUah: Long,
        val charging: Boolean,
        val level: Int,
        val tempTenths: Int,
        val cpuAppMs: Long,
        /** CPU (user + system) dei processi di GeckoView per nome. */
        val web: Map<String, Long>,
        val rx: Long,
        val tx: Long,
        /** Contatori del plugin di Sunflower (RemoteStreamApi.USAGE_*), se collegato. */
        val plugin: LongArray?,
        /** [pid, ms di CPU] del plugin WeYou (Cemu), se collegato. */
        val weyou: LongArray?,
        /** [pid, ms di CPU] del plugin FunCenter2 (ARMSX2), se collegato. */
        val funCenter2: LongArray?,
    )

    private fun readCounters(ctx: Context): Counters {
        val bm = ctx.getSystemService(BatteryManager::class.java)
        val charge = normalizeCharge(bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) ?: 0)
        val sticky = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = sticky?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val plugged = sticky?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val level = levelOf(sticky)
        val uid = Process.myUid()
        return Counters(
            chargeUah = charge,
            charging = plugged != 0 || status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL,
            level = level,
            tempTenths = sticky?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1,
            // Il processo principale si legge esatto e gratis; quelli di Gecko (isolati, invisibili in /proc)
            // solo dalle statistiche del sistema.
            cpuAppMs = Process.getElapsedCpuTime(),
            web = geckoCpu(ctx),
            rx = TrafficStats.getUidRxBytes(uid).coerceAtLeast(0),
            tx = TrafficStats.getUidTxBytes(uid).coerceAtLeast(0),
            plugin = it.brm4t.desktopmode.presentation.RemoteStream.usage(),
            weyou = it.brm4t.desktopmode.presentation.WeYou.usage(),
            funCenter2 = it.brm4t.desktopmode.presentation.FunCenter2.usage(),
        )
    }

    /** Processi `<pacchetto>:qualcosa` di GeckoView (schede, gpu, media, utility). Anche per Attività → Prestazioni. */
    internal fun geckoCpu(ctx: Context): Map<String, Long> = runCatching {
        val shm = ctx.getSystemService(SystemHealthManager::class.java) ?: return emptyMap()
        val s = shm.takeMyUidSnapshot()
        if (!s.hasStats(UidHealthStats.STATS_PROCESSES)) return emptyMap()
        val main = ctx.packageName
        s.getStats(UidHealthStats.STATS_PROCESSES)
            .filterKeys { it != main && it != "$main:restart" }
            .mapValues { (_, p) ->
                fun m(k: Int) = if (p.hasMeasurement(k)) p.getMeasurement(k) else 0L
                m(ProcessHealthStats.MEASUREMENT_USER_TIME_MS) + m(ProcessHealthStats.MEASUREMENT_SYSTEM_TIME_MS)
            }
    }.getOrElse { emptyMap() }

    // ------------------------------------------------------------------ File

    private fun dir(ctx: Context) = File(ctx.filesDir, DIR)

    private fun dayName(ms: Long) = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(ms)) + ".csv"

    /** Scrive le righe in sospeso (un file per giorno, in coda). */
    private fun flush() {
        val ctx = app ?: return
        if (pending.isEmpty()) return
        val rows = pending.toList()
        pending.clear()
        // Main.immediate: la coroutine chiede subito fileLock, quindi una [clear] successiva aspetta questa
        // scrittura e poi cancella (prima poteva arrivare dopo e ricreare il file).
        scope.launch {
            fileLock.withLock {
                withContext(Dispatchers.IO) {
                    runCatching {
                        val d = dir(ctx).apply { mkdirs() }
                        rows.groupBy { dayName(it.startMs) }.forEach { (name, list) ->
                            File(d, name).appendText(list.joinToString("") { it.encode() + "\n" })
                        }
                    }.onFailure { Log.w(TAG, "Scrittura non riuscita", it) }
                }
            }
            revision++
        }
    }

    /** Toglie i giorni più vecchi di [KEEP_DAYS]. */
    private fun cleanup(ctx: Context) {
        val oldest = dayName(System.currentTimeMillis() - KEEP_DAYS * 24L * 3600_000L)
        dir(ctx).listFiles()?.filter { it.name < oldest }?.forEach { it.delete() }
    }

    /** Tutte le righe salvate (ultimi [KEEP_DAYS] giorni) più quelle ancora in memoria. */
    internal suspend fun load(context: Context): List<EnergyRow> {
        val inMemory = withContext(Dispatchers.Main) { pending.toList() }
        return withContext(Dispatchers.IO) {
            // Anche qui e non solo all'avvio: col processo vivo per giorni i file vecchi entravano nei conti.
            cleanup(context.applicationContext)
            val files = dir(context.applicationContext).listFiles()?.sortedBy { it.name }.orEmpty()
            val saved = synchronized(fileCache) {
                fileCache.keys.retainAll(files.map { it.name }.toSet())
                files.flatMap { f -> cachedRows(f) }
            }
            (saved + inMemory).map(EnergyStats::fixLegacyTags).sortedBy { it.startMs }
        }
    }

    /**
     * Righe già lette per file (nome → dimensione, data, righe). Consumi si rilegge a ogni scrittura (circa
     * ogni 5 minuti) e a ogni Aggiorna: prima rileggeva tutti i 30 file, ma quelli dei giorni passati non
     * cambiano più; ora si rilegge solo il file cambiato (di solito quello di oggi).
     */
    private class CachedFile(val length: Long, val modified: Long, val rows: List<EnergyRow>)
    private val fileCache = HashMap<String, CachedFile>()

    private fun cachedRows(f: File): List<EnergyRow> {
        val length = f.length()
        val modified = f.lastModified()
        fileCache[f.name]?.let { if (it.length == length && it.modified == modified) return it.rows }
        val rows = runCatching { f.readLines().mapNotNull(EnergyRow::decode) }.getOrDefault(emptyList())
        fileCache[f.name] = CachedFile(length, modified, rows)
        return rows
    }

    /** Cancella tutto (anche il minuto in corso). */
    suspend fun clear(context: Context) {
        withContext(Dispatchers.Main) {
            minuteLock.withLock {
                pending.clear()
                resetMinute()
            }
        }
        fileLock.withLock {
            withContext(Dispatchers.IO) { dir(context.applicationContext).deleteRecursively() }
            synchronized(fileCache) { fileCache.clear() }
        }
        revision++
    }

    /** Esporta tutte le righe in Download come CSV (MediaStore: nessun permesso). Ritorna il nome del file. */
    suspend fun exportCsv(context: Context, label: (String) -> String): Result<String> {
        val rows = load(context)
        return withContext(Dispatchers.IO) {
            runCatching {
                if (rows.isEmpty()) error("Nessun dato da esportare")
                val time = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.ITALY)
                val csv = EnergyStats.toCsv(rows, { time.format(Date(it)) }, label)
                val name = "consumi-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(Date()) + ".csv"
                val resolver = context.applicationContext.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: error("File non creato in Download")
                try {
                    // BOM: così Excel apre bene le lettere accentate.
                    resolver.openOutputStream(uri)?.use {
                        it.write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
                        it.write(csv.toByteArray())
                    } ?: error("File non scrivibile")
                    resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
                } catch (e: Throwable) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw e
                }
                name
            }.onFailure { Log.w(TAG, "Esportazione non riuscita", it) }
        }
    }
}
