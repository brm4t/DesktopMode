package it.brm4t.desktopmode.presentation

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.SurfaceTexture
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Bundle
import android.os.IBinder
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.collectLatest
import it.brm4t.desktopmode.desktop.DesktopSession
import it.brm4t.desktopmode.desktop.PointerLockTarget
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import it.brm4t.desktopmode.desktop.TextTarget
import it.brm4t.desktopmode.remote.api.IRemoteStream
import it.brm4t.desktopmode.remote.api.IRemoteStreamCallback
import it.brm4t.desktopmode.remote.api.RemoteStreamApi
import it.brm4t.desktopmode.ui.formatEditableText
import it.brm4t.desktopmode.ui.hoverClickable
import it.brm4t.desktopmode.ui.theme.Fdc
import org.json.JSONArray
import org.json.JSONObject

private const val TAG = "FDC-Remote"

/** Senza plancia che mostri la finestra per questo tempo, Sunflower si scollega dal PC. */
private const val NO_SURFACE_MS = 10_000L

/** Senza plancia per questo tempo il plugin chiude anche l'app sul PC («Scollega»). */
private const val NO_SURFACE_QUIT_MS = 60_000L

/** «Scollega» (chiude anche sul PC): se il plugin non conferma entro questo tempo si torna comunque alla scelta del PC. */
private const val QUIT_TIMEOUT_MS = 25_000L

/**
 * Plugin di streaming (APK separato, es. "Desktop – Moonlight", licenza GPL a parte): qui solo la
 * ricerca del plugin. Il contratto è in :remote-api (IRemoteStream), lo stato in [RemoteStreamState].
 */
object RemoteStream {
    private fun bindIntent() = Intent(RemoteStreamApi.ACTION_BIND).setPackage(RemoteStreamApi.PLUGIN_PACKAGE)

    /** Il plugin è installato (e il suo servizio è raggiungibile: serve `<queries>` nel manifest)? */
    fun isInstalled(context: Context): Boolean =
        runCatching { context.packageManager.queryIntentServices(bindIntent(), 0).isNotEmpty() }.getOrDefault(false)

    internal fun intent(): Intent = bindIntent()

    /**
     * Plugin collegato adesso (l'ultima finestra che l'ha agganciato; il servizio è uno solo per
     * tutte). Lo legge [usage] dal thread dei Consumi, per questo è volatile.
     */
    @Volatile
    private var live: IRemoteStream? = null

    internal fun attached(s: IRemoteStream) { live = s }

    internal fun detached(s: IRemoteStream?) { if (s != null && live === s) live = null }

    /**
     * Contatori del plugin (RemoteStreamApi.USAGE_*) per Attività → Consumi: la rete del video e la CPU
     * stanno sul suo uid, che noi non possiamo leggere. null = nessun plugin collegato (o non risponde).
     * Chiamata sincrona al suo processo: non dal thread principale.
     */
    fun usage(): LongArray? = live?.let { s -> runCatching { s.usage() }.getOrNull()?.takeIf { it.size >= 4 } }
}

/** PC salvato: nome a scelta e indirizzo. Lo stesso PC può esserci più volte (in casa e in VPN). */
data class SavedPc(val name: String, val address: String)

/**
 * PC salvati per Gioco dal PC. Stanno nel desktop e non nel plugin: il plugin riceve solo
 * l'indirizzo scelto. L'associazione col PIN invece è del plugin ed è legata al PC, non
 * all'indirizzo: lo stesso PC da un altro indirizzo non chiede di nuovo il PIN.
 */
object RemotePcs {
    private const val PREFS = "remote_pcs"
    private const val KEY_LIST = "list"
    private const val KEY_LAST = "last"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun list(context: Context): List<SavedPc> = runCatching {
        val a = JSONArray(prefs(context).getString(KEY_LIST, "[]"))
        List(a.length()) { i -> a.getJSONObject(i).let { SavedPc(it.getString("name"), it.getString("address")) } }
    }.getOrDefault(emptyList())

    fun save(context: Context, list: List<SavedPc>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("name", it.name).put("address", it.address)) }
        prefs(context).edit().putString(KEY_LIST, a.toString()).apply()
    }

    /** Ultima scelta: indirizzo, "" = ricerca automatica, null = mai usato. */
    fun last(context: Context): String? = prefs(context).getString(KEY_LAST, null)

    fun setLast(context: Context, address: String?) {
        prefs(context).edit().putString(KEY_LAST, address.orEmpty()).apply()
    }

    /** Ultimo monitor del PC scelto per l'indirizzo [address] (null = automatico), 0 = mai scelto. */
    fun pcMonitor(context: Context, address: String?): Int = prefs(context).getInt("monitor_${address.orEmpty()}", 0)

    fun setPcMonitor(context: Context, address: String?, n: Int) {
        prefs(context).edit().putInt("monitor_${address.orEmpty()}", n).apply()
    }

    /** App del PC scelta per l'indirizzo [address] (titolo, es. "Desktop"), null = mai scelta. */
    fun app(context: Context, address: String?): String? = prefs(context).getString("app_${address.orEmpty()}", null)

    fun setApp(context: Context, address: String?, title: String) {
        prefs(context).edit().putString("app_${address.orEmpty()}", title).apply()
    }

    /** Schermo virtuale chiesto al PC (Apollo) per l'indirizzo [address]. */
    fun virtualDisplay(context: Context, address: String?): Boolean = prefs(context).getBoolean("vd_${address.orEmpty()}", false)

    fun setVirtualDisplay(context: Context, address: String?, on: Boolean) {
        prefs(context).edit().putBoolean("vd_${address.orEmpty()}", on).apply()
    }

    /** Pad del telefono come giocatore a parte (true) o insieme ai controller fisici come giocatore 1. */
    fun phonePadSeparate(context: Context): Boolean = prefs(context).getBoolean("phone_pad_separate", false)

    fun setPhonePadSeparate(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean("phone_pad_separate", on).apply()
    }

    // --- Mouse relativo (giochi in prima persona): mai, solo a schermo intero, sempre

    const val MOUSE_NEVER = 0
    const val MOUSE_FULLSCREEN = 1
    const val MOUSE_ALWAYS = 2

    fun mouseMode(context: Context): Int = prefs(context).getInt("mouse", MOUSE_FULLSCREEN)

    fun setMouseMode(context: Context, mode: Int) {
        prefs(context).edit().putInt("mouse", mode).apply()
    }

    // --- Qualità, uguale per tutti i PC

    /**
     * [height] = 720/1080/1440, 0 = come il monitor; [bitrateKbps] 0 = automatico; [monitorShape] = le
     * altezze fisse col formato del monitor (es. 20:9 del telefono con lo schermo virtuale di Apollo)
     * invece del 16:9: la nativa del telefono (2K) pesa su rete, decodifica e batteria.
     * [portrait] = formato girato in verticale (es. 1080×1920), per un monitor ruotato: quello del
     * PC o lo schermo virtuale di Apollo; il formato del monitor nostro qui non conta.
     */
    data class Quality(
        val height: Int,
        val fps: Int,
        val bitrateKbps: Int,
        val monitorShape: Boolean = false,
        val portrait: Boolean = false,
    )

    fun quality(context: Context): Quality = prefs(context).let {
        Quality(
            it.getInt("q_height", 1080), it.getInt("q_fps", 60), it.getInt("q_bitrate", 0),
            it.getBoolean("q_shape", false), it.getBoolean("q_portrait", false),
        )
    }

    fun setQuality(context: Context, q: Quality) {
        prefs(context).edit().putInt("q_height", q.height).putInt("q_fps", q.fps).putInt("q_bitrate", q.bitrateKbps)
            .putBoolean("q_shape", q.monitorShape).putBoolean("q_portrait", q.portrait).apply()
    }

    /** Il monitor in orizzontale, null se manca o è troppo piccolo per fidarsi. */
    private fun landscape(monitor: android.util.Size?): android.util.Size? =
        monitor?.takeIf { it.width >= 640 && it.height >= 360 }?.let {
            android.util.Size(maxOf(it.width, it.height), minOf(it.width, it.height))
        }

    /** Formato del monitor da mostrare ("20:9", "16:9"), null senza monitor. */
    fun aspectLabel(monitor: android.util.Size?): String? = landscape(monitor)?.let {
        val r = it.width * 9.0 / it.height
        val rounded = Math.round(r * 10) / 10.0
        if (rounded % 1.0 == 0.0) "${rounded.toInt()}:9" else "%.1f:9".format(rounded)
    }

    /**
     * Risoluzione chiesta al PC: quella scelta in 16:9 (o nel formato del monitor con [Quality.monitorShape]),
     * o quella del monitor ([monitor] null = 1080p). Sempre pari: i codec video lavorano a blocchi.
     * Con [Quality.portrait] larghezza e altezza si scambiano.
     */
    fun size(q: Quality, monitor: android.util.Size?): android.util.Size {
        val s = landscapeSize(q, monitor)
        return if (q.portrait) android.util.Size(s.height, s.width) else s
    }

    private fun landscapeSize(q: Quality, monitor: android.util.Size?): android.util.Size {
        val m = landscape(monitor)
        if (q.height == 0) return m?.let { android.util.Size(it.width and -2, it.height and -2) } ?: android.util.Size(1920, 1080)
        val h = if (q.height == 720 || q.height == 1440) q.height else 1080
        if (q.monitorShape && m != null) {
            // Mai più grande della nativa: un 1440 "allargato" su un telefono 1080 sarebbe solo spreco.
            if (h >= m.height) return android.util.Size(m.width and -2, m.height and -2)
            return android.util.Size((Math.round(h.toDouble() * m.width / m.height).toInt()) and -2, h)
        }
        return android.util.Size(h * 16 / 9, h)
    }

    /**
     * Bitrate automatico, come fa Moonlight: 20 Mbit/s per 1080p a 60 fps, in proporzione a pixel e
     * fotogrammi (720p60 ≈ 9, 1440p60 ≈ 36, 4K60 ≈ 80), arrotondato al mezzo Mbit.
     */
    fun autoBitrate(width: Int, height: Int, fps: Int): Int {
        val kbps = 20_000.0 * width * height * fps / (1920.0 * 1080 * 60)
        return ((kbps / 500).toInt() * 500).coerceIn(3_000, 150_000)
    }
}

/**
 * PC con Sunshine nella rete di casa (annuncio mDNS `_nvstream._tcp`, lo stesso che usa
 * Moonlight). Le risoluzioni vanno una alla volta: fino ad Android 13 una seconda in corso fallisce.
 */
private class LanPcFinder(context: Context) {
    private val nsd = context.applicationContext.getSystemService(NsdManager::class.java)
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    val found = mutableStateListOf<SavedPc>()
    var searching by mutableStateOf(false)
        private set
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var listener: NsdManager.DiscoveryListener? = null

    fun start() {
        if (listener != null || nsd == null) return
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) = main.post { searching = true }.let { }
            override fun onDiscoveryStopped(serviceType: String) = main.post { searching = false }.let { }
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) = main.post { searching = false }.let { }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            override fun onServiceFound(info: NsdServiceInfo) = main.post { queue.addLast(info); next() }.let { }
            override fun onServiceLost(info: NsdServiceInfo) = main.post { found.removeAll { it.name == info.serviceName } }.let { }
        }
        listener = l
        runCatching { nsd.discoverServices("_nvstream._tcp", NsdManager.PROTOCOL_DNS_SD, l) }
            .onFailure { listener = null }
        // Dopo 20 s smette di cercare (risparmia batteria); i PC trovati restano in lista.
        main.postDelayed({ stop() }, 20_000)
    }

    @Suppress("DEPRECATION")
    private fun next() {
        if (resolving || listener == null) return
        val info = queue.removeFirstOrNull() ?: return
        resolving = true
        runCatching {
            nsd?.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    main.post { resolving = false; next() }
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    val address = serviceInfo.host?.hostAddress
                    main.post {
                        if (address != null && found.none { it.address == address }) {
                            found.add(SavedPc(serviceInfo.serviceName, address))
                        }
                        resolving = false
                        next()
                    }
                }
            })
        }.onFailure { resolving = false }
    }

    fun stop() {
        main.removeCallbacksAndMessages(null)
        listener?.let { l -> runCatching { nsd?.stopServiceDiscovery(l) } }
        listener = null
        queue.clear()
        resolving = false
        searching = false
    }
}

/**
 * Finestra "Sunflower" (gioco dal PC). Prima la scelta del PC (salvati, trovati in rete, ricerca automatica),
 * poi il collegamento al servizio del plugin, a cui passa la Surface della vista del video: il plugin
 * ci disegna dentro direttamente (decodifica video nel suo processo, niente copie). A schermo intero
 * la vista è una SurfaceView (vedi [StreamVideo]), in finestra una TextureView. Tutto sul
 * thread principale tranne le notizie del plugin, che arrivano su un thread binder.
 */
class RemoteStreamState(context: Context) {
    private val appContext = context.applicationContext
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /** Stato per l'interfaccia (RemoteStreamApi.STATE_*) e messaggio del plugin. */
    var state by mutableIntStateOf(RemoteStreamApi.STATE_IDLE)
        private set
    var message by mutableStateOf("")
        private set

    /** Scelto un PC: la finestra mostra il gioco (false = schermata di scelta). */
    var connected by mutableStateOf(false)
        private set

    /** Nome del PC scelto (per il titolo della finestra). */
    var pcName by mutableStateOf("")
        private set

    /** Schermo intero (F11): parte così; conta solo col PC scelto (la scelta sta in finestra). */
    var fullscreen by mutableStateOf(true)

    val immersive: Boolean get() = connected && fullscreen

    /**
     * Per Attività → Consumi: il video arriva e su quale vista. true = SurfaceView (schermo intero),
     * false = TextureView (finestra), null = niente video (scelta del PC, collegamento, sospeso).
     * Dal thread principale.
     */
    val videoOnSurfaceView: Boolean?
        get() = if (state == RemoteStreamApi.STATE_STREAMING && surface != null) surfaceOwner is SurfaceHolder else null

    /** Cerchio ✕ per uscire dallo schermo intero visibile: sopra l'immagine il nostro cursore torna. */
    var exitCircleShown = false

    /**
     * Cursore della plancia che mostra la finestra: quello dei monitor o, nel desktop sul telefono,
     * quello suo (il modo Mouse dei controller deve muovere quello che si vede). Lo mette la finestra.
     */
    var cursor: it.brm4t.desktopmode.desktop.CursorController = DesktopSession.cursor

    /**
     * Barra in alto chiesta dal desktop sul telefono (tacca in basso a schermo intero, tre dita in
     * su): lì non c'è il cursore da portare sul bordo. Si toglie da sola dopo qualche secondo.
     */
    var phoneBar by mutableStateOf(false)

    /** Monitor del PC dopo/prima di quello attuale (tre dita → / ← sul touchpad del telefono). */
    fun stepPcMonitor(forward: Boolean) {
        val count = if (virtualDisplay) 3 else 2
        val now = pcMonitor.takeIf { it in 1..count } ?: 1
        val next = if (forward) now % count + 1 else (now + count - 2) % count + 1
        selectPcMonitor(next)
        padHint = "Monitor del PC $next"
    }

    // --- Mouse relativo e qualità (scelte salvate, uguali per tutti i PC)

    var mouseMode by mutableIntStateOf(RemotePcs.mouseMode(appContext))
        private set

    fun changeMouseMode(mode: Int) {
        mouseMode = mode
        RemotePcs.setMouseMode(appContext, mode)
    }

    var quality by mutableStateOf(RemotePcs.quality(appContext))
        private set

    fun changeQuality(q: RemotePcs.Quality) {
        quality = q
        RemotePcs.setQuality(appContext, q)
    }

    /** Dimensione del monitor della finestra (per "come il monitor"), la mette la finestra. */
    var monitorSize by mutableStateOf<android.util.Size?>(null)

    /** Risoluzione e fotogrammi del collegamento in corso (proporzioni dell'immagine). */
    var videoWidth by mutableIntStateOf(1920)
        private set
    var videoHeight by mutableIntStateOf(1080)
        private set
    private var videoFps = 60
    private var videoBitrate = 20_000

    /** Alt+M: scelta a mano per questa finestra (null = segue l'impostazione). */
    private var relativeOverride by mutableStateOf<Boolean?>(null)

    /** Il mouse deve essere relativo adesso? (impostazione, schermo intero, scelta a mano) */
    val relativeWanted: Boolean
        get() = relativeOverride ?: when (mouseMode) {
            RemotePcs.MOUSE_ALWAYS -> true
            RemotePcs.MOUSE_FULLSCREEN -> fullscreen
            else -> false
        }

    fun toggleRelative() {
        relativeOverride = !relativeWanted
        relativeSuspended = false
        cancelAltMenu()
    }

    /**
     * Mouse liberato senza volerlo cambiare (Start aperto, cursore sull'altro monitor, finestra in
     * secondo piano): non si riprende da solo, ma col prossimo clic sull'immagine del PC.
     */
    var relativeSuspended by mutableStateOf(false)

    /**
     * Qualità «come il monitor» e finestra ora su un monitor con un'altra risoluzione: quella
     * nuova (per l'avviso «Ricollega»), null = va bene così.
     */
    val betterSize: android.util.Size?
        get() {
            if (!connected || (quality.height != 0 && !quality.monitorShape)) return null
            val s = RemotePcs.size(quality, monitorSize)
            return s.takeIf { it.width != videoWidth || it.height != videoHeight }
        }

    /**
     * Alt l'ha già ricevuto il PC (va tutto a lui) ma il tasto dopo l'abbiamo tenuto noi: un Ctrl
     * premuto e rilasciato in mezzo evita che Windows, al rilascio di Alt, apra il menu della
     * finestra in primo piano.
     */
    private fun cancelAltMenu() {
        if (!started) return
        runCatching {
            service?.key(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON, true)
            service?.key(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON, false)
        }
    }

    // --- Monitor del PC (PC con più schermi): Sunshine cambia quello trasmesso con Ctrl+Alt+Shift+F1, F2…

    /** Monitor del PC scelto in questa finestra (1, 2…), 0 = quello di Sunshine. */
    var pcMonitor by mutableIntStateOf(0)
        private set

    /** Già rimesso il monitor ricordato in questo collegamento? */
    private var monitorRestored = false

    /** Passa al monitor [n] del PC (Alt+1/Alt+2 o i pulsanti in alto) e lo ricorda per questo PC. */
    fun selectPcMonitor(n: Int) {
        if (!started || n !in 1..12) return
        val s = service ?: return
        val ctrl = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
        val alt = KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
        val shift = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
        val f = KeyEvent.KEYCODE_F1 + n - 1
        runCatching {
            s.key(KeyEvent.KEYCODE_CTRL_LEFT, ctrl, true)
            s.key(KeyEvent.KEYCODE_ALT_LEFT, ctrl or alt, true)
            s.key(KeyEvent.KEYCODE_SHIFT_LEFT, ctrl or alt or shift, true)
            s.key(f, ctrl or alt or shift, true)
            s.key(f, ctrl or alt or shift, false)
            s.key(KeyEvent.KEYCODE_SHIFT_LEFT, ctrl or alt, false)
            s.key(KeyEvent.KEYCODE_ALT_LEFT, ctrl, false)
            s.key(KeyEvent.KEYCODE_CTRL_LEFT, 0, false)
        }
        pcMonitor = n
        RemotePcs.setPcMonitor(appContext, host, n)
    }

    /**
     * Al primo video di ogni collegamento: di nuovo il monitor del PC usato l'ultima volta. Non con
     * lo schermo virtuale: Apollo trasmette già quello, e il tasto del monitor ricordato (scelto
     * magari con Sunshine) lo riportava su un monitor vero, come se non l'avesse creato.
     */
    private fun restorePcMonitor() {
        if (monitorRestored) return
        monitorRestored = true
        if (virtualDisplay) return
        val n = RemotePcs.pcMonitor(appContext, host)
        if (n > 0) selectPcMonitor(n)
    }

    /** Avviso "mouse catturato" appena si cattura (per qualche secondo). */
    var lockHint by mutableStateOf(false)

    /**
     * Mouse catturato: spostamenti, tasti e rotella vanno al PC come da un mouse collegato a lui
     * (lo stesso meccanismo dei giochi nel browser: il nostro cursore resta fermo e nascosto).
     */
    private inner class StreamLock : PointerLockTarget {
        private var restX = 0f
        private var restY = 0f

        override fun move(dx: Float, dy: Float) {
            restX += dx
            restY += dy
            val ix = restX.toInt()
            val iy = restY.toInt()
            if (ix == 0 && iy == 0) return
            restX -= ix
            restY -= iy
            if (started) runCatching { service?.pointerMoveRelative(ix, iy) }
        }

        // 0 sinistro, 1 centrale, 2 destro (come in JavaScript).
        override fun button(button: Int, down: Boolean) {
            val b = when (button) {
                0 -> RemoteStreamApi.BUTTON_LEFT
                1 -> RemoteStreamApi.BUTTON_MIDDLE
                2 -> RemoteStreamApi.BUTTON_RIGHT
                else -> return
            }
            this@RemoteStreamState.button(b, down)
        }

        override fun click() {
            button(0, true)
            button(0, false)
        }

        override fun rightClick() {
            button(2, true)
            button(2, false)
        }

        override fun press() = button(0, true)
        override fun release() = button(0, false)

        // Qui dy < 0 = in basso e dx < 0 = a destra, in pixel (60 per scatto); al plugin in scatti, positivo = in alto / a destra.
        override fun scroll(dx: Float, dy: Float) = this@RemoteStreamState.scroll(-dx / 60f, dy / 60f)
    }

    private val streamLock = StreamLock()

    /** Mouse catturato adesso (il nostro cursore è fermo e nascosto). */
    val relativeActive: Boolean get() = DesktopSession.cursor.pointerLock === streamLock

    /** Cattura o libera il mouse (lo decide la finestra: in primo piano, collegata, niente menu sopra). */
    fun setRelativeActive(on: Boolean) {
        val cursor = DesktopSession.cursor
        if (on) {
            if (cursor.pointerLock !== streamLock) {
                PagePointerLock.releaseCurrent()
                cursor.pointerLock = streamLock
                lockHint = true
            }
        } else if (cursor.pointerLock === streamLock) {
            cursor.pointerLock = null
            lockHint = false
        }
    }

    /** Tasto centrale col mouse assoluto: arriva qui dal mouse vero se il cursore è sopra l'immagine. */
    fun middleButton(down: Boolean) = button(RemoteStreamApi.BUTTON_MIDDLE, down)

    /**
     * Dove sta l'immagine del PC (pixel della plancia): sopra di lei il nostro cursore si nasconde,
     * perché il PC disegna già il suo dentro il video.
     */
    var imageBounds: androidx.compose.ui.geometry.Rect? = null

    // --- Scelta del PC

    val saved = mutableStateListOf<SavedPc>().apply { addAll(RemotePcs.list(appContext)) }
    private val finder = LanPcFinder(appContext)
    val found: List<SavedPc> get() = finder.found
    val searching: Boolean get() = finder.searching
    val lastChoice: String? = RemotePcs.last(appContext)

    /** Modulo "Aggiungi PC" aperto, con i due campi e il campo in scrittura (selezione/cursore). */
    var adding by mutableStateOf(false)
    var newName by mutableStateOf("")
    var newAddress by mutableStateOf("")
    var nameSel by mutableStateOf<Pair<Int, Int>?>(null)
    var addressSel by mutableStateOf<Pair<Int, Int>?>(null)

    init {
        finder.start()
    }

    fun searchAgain() {
        finder.stop()
        finder.start()
    }

    fun addPc(): Boolean {
        val address = newAddress.trim()
        if (address.isEmpty()) return false
        val name = newName.trim().ifEmpty { address }
        saved.removeAll { it.address == address }
        saved.add(SavedPc(name, address))
        RemotePcs.save(appContext, saved.toList())
        adding = false
        newName = ""
        newAddress = ""
        nameSel = null
        addressSel = null
        return true
    }

    fun removePc(pc: SavedPc) {
        saved.remove(pc)
        RemotePcs.save(appContext, saved.toList())
    }

    /** Salva un PC trovato in rete (per ritrovarlo anche quando la ricerca non lo vede, es. in VPN). */
    fun keep(pc: SavedPc) {
        if (saved.any { it.address == pc.address }) return
        saved.add(pc)
        RemotePcs.save(appContext, saved.toList())
    }

    // --- App del PC (Desktop, Steam Big Picture…) e schermo virtuale di Apollo

    /** App da avviare in questo collegamento, null = si mostra la scelta (elenco dal plugin). */
    var appTitle by mutableStateOf<String?>(null)
        private set

    /** App che il PC sa avviare (null = non ancora arrivate) e quella già aperta sul PC ("" = nessuna). */
    var apps by mutableStateOf<List<String>?>(null)
        private set
    var runningApp by mutableStateOf("")
        private set

    /** Schermo virtuale chiesto al PC per questo PC (solo Apollo lo crea). */
    var virtualDisplay by mutableStateOf(false)
        private set

    /** Cosa fare se sul PC è aperta un'altra app (RemoteStreamApi.CONFLICT_*). */
    private var conflictMode = RemoteStreamApi.CONFLICT_ASK

    /** App scelte per indirizzo (per le etichette nella scelta del PC). */
    private val savedApps = androidx.compose.runtime.mutableStateMapOf<String, String>()

    fun savedApp(address: String?): String? =
        savedApps[address.orEmpty()] ?: RemotePcs.app(appContext, address)?.also { savedApps[address.orEmpty()] = it }

    fun toggleVirtualDisplay() {
        virtualDisplay = !virtualDisplay
        RemotePcs.setVirtualDisplay(appContext, host, virtualDisplay)
    }

    /** App segnata nell'elenco (non ancora salvata né avviata): all'inizio quella ricordata. */
    var pickedApp by mutableStateOf<String?>(null)

    /** «Salva»: ricorda l'app segnata per questo PC e torna alla scelta del PC. */
    fun savePickedApp() {
        val title = pickedApp ?: return
        rememberApp(title)
        backToChooser()
    }

    /** «Avvia»: ricorda l'app segnata per questo PC e la avvia. */
    fun launchPickedApp() {
        val title = pickedApp ?: return
        rememberApp(title)
        restart(title, RemoteStreamApi.CONFLICT_ASK)
    }

    private fun rememberApp(title: String) {
        RemotePcs.setApp(appContext, host, title)
        savedApps[host.orEmpty()] = title
    }

    /** Sul PC è aperta un'altra app: [quit] = chiuderla e avviare la nostra, altrimenti riprenderla. */
    fun resolveConflict(quit: Boolean) =
        restart(appTitle, if (quit) RemoteStreamApi.CONFLICT_QUIT else RemoteStreamApi.CONFLICT_RESUME)

    private fun restart(app: String?, conflict: Int) {
        val address = host
        val name = pcName
        disconnect(keepSurface = true)
        start(address, name, app, conflict)
    }

    /**
     * Chiude la sessione anche sul PC (l'app e, con Apollo, lo schermo virtuale), poi torna alla
     * scelta del PC. Se il plugin non risponde entro [QUIT_TIMEOUT_MS] si torna lo stesso.
     */
    fun quitOnPc() {
        if (!started) {
            backToChooser()
            return
        }
        setRelativeActive(false)
        padGone()
        state = RemoteStreamApi.STATE_CONNECTING
        message = "Chiudo la sessione sul PC…"
        runCatching { service?.quitApp() }.onFailure { backToChooser(); return }
        main.removeCallbacks(quitTimeout)
        main.postDelayed(quitTimeout, QUIT_TIMEOUT_MS)
    }

    private val quitTimeout = Runnable { if (connected) backToChooser() }

    /**
     * Collega al PC [address] (null = il plugin lo cerca da solo, o usa l'indirizzo scritto nel plugin)
     * con l'app ricordata per lui; [pickApp] o nessuna app ricordata = prima la scelta dell'app.
     */
    fun connect(address: String?, name: String, pickApp: Boolean = false) =
        start(address, name, if (pickApp) null else RemotePcs.app(appContext, address), RemoteStreamApi.CONFLICT_ASK)

    private fun start(address: String?, name: String, app: String?, conflict: Int) {
        main.removeCallbacks(quitTimeout)
        RemotePcs.setLast(appContext, address)
        finder.stop()
        host = address
        pcName = name
        connected = true
        fullscreen = true
        relativeOverride = null
        monitorRestored = false
        pcMonitor = RemotePcs.pcMonitor(appContext, address)
        val q = quality
        val size = RemotePcs.size(q, monitorSize)
        videoWidth = size.width
        videoHeight = size.height
        videoFps = q.fps
        videoBitrate = if (q.bitrateKbps > 0) q.bitrateKbps else RemotePcs.autoBitrate(size.width, size.height, q.fps)
        appTitle = app
        pickedApp = RemotePcs.app(appContext, address)
        conflictMode = conflict
        virtualDisplay = RemotePcs.virtualDisplay(appContext, address)
        apps = null
        runningApp = ""
        state = RemoteStreamApi.STATE_IDLE
        message = "Collegamento al plugin…"
        bind()
    }

    /** Torna alla scelta del PC (dall'errore). */
    fun backToChooser() {
        main.removeCallbacks(quitTimeout)
        disconnect()
        connected = false
        state = RemoteStreamApi.STATE_IDLE
        message = ""
        finder.start()
    }

    /**
     * Stesso PC, da capo. La Surface resta: la TextureView non cambia e non ne darebbe un'altra
     * (prima la si buttava e il plugin, ricollegato, restava fermo su «Plugin collegato»).
     */
    fun retry() = restart(appTitle, RemoteStreamApi.CONFLICT_ASK)

    // --- Collegamento al plugin

    private var host: String? = null
    private var service: IRemoteStream? = null
    private var bound = false
    private var surface: Surface? = null

    /**
     * Chi ha dato [surface]: la SurfaceTexture della TextureView (la Surface l'abbiamo creata noi e
     * va rilasciata) o l'holder della SurfaceView (la Surface è sua). Serve anche a ignorare la
     * sparizione di una vista già sostituita, al passaggio tra schermo intero e finestra.
     */
    private var surfaceOwner: Any? = null
    private var surfaceW = 0
    private var surfaceH = 0
    private var started = false

    private val callback = object : IRemoteStreamCallback.Stub() {
        override fun onState(state: Int, message: String?) {
            main.post {
                if (!connected) return@post
                if (state == RemoteStreamApi.STATE_CLOSED) {
                    // Sessione chiusa sul PC: alla scelta del PC (se non è riuscita, si dice perché).
                    if (message.isNullOrEmpty()) {
                        backToChooser()
                    } else {
                        main.removeCallbacks(quitTimeout)
                        this@RemoteStreamState.state = RemoteStreamApi.STATE_ERROR
                        this@RemoteStreamState.message = message
                    }
                    return@post
                }
                this@RemoteStreamState.state = state
                this@RemoteStreamState.message = message.orEmpty()
                if (state == RemoteStreamApi.STATE_STREAMING) restorePcMonitor()
            }
        }

        override fun onRumble(controller: Int, lowFreq: Int, highFreq: Int) {
            main.post { if (connected) pads.rumble(controller, lowFreq, highFreq) }
        }

        override fun onApps(titles: Array<String>?, running: String?) {
            main.post {
                if (!connected) return@post
                apps = titles?.toList().orEmpty()
                runningApp = running.orEmpty()
            }
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val s = IRemoteStream.Stub.asInterface(binder)
            val version = runCatching { s.apiVersion() }.getOrDefault(-1)
            if (version != RemoteStreamApi.VERSION) {
                fail("Plugin di una versione diversa ($version): aggiorna app e plugin insieme")
                return
            }
            service = s
            RemoteStream.attached(s)
            message = "Plugin collegato"
            startIfReady()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            // Il processo del plugin è morto (chiuso dal sistema o crashato): Android lo riavvia da solo
            // finché siamo collegati, e onServiceConnected ricomincia.
            Log.w(TAG, "Plugin disconnesso")
            RemoteStream.detached(service)
            service = null
            started = false
            state = RemoteStreamApi.STATE_ERROR
            message = "Il plugin si è chiuso: riavvio…"
        }

        override fun onBindingDied(name: ComponentName?) {
            Log.w(TAG, "Collegamento al plugin perso")
            fail("Collegamento al plugin perso: chiudi e riapri la finestra")
        }

        override fun onNullBinding(name: ComponentName?) = fail("Il plugin non ha accettato il collegamento")
    }

    private fun bind() {
        if (bound) return
        bound = runCatching {
            // BIND_IMPORTANT: il plugin ha la stessa priorità del desktop (in primo piano), così il
            // sistema non lo chiude mentre si gioca. BIND_INCLUDE_CAPABILITIES: può usare la rete
            // come un'app in primo piano.
            appContext.bindService(
                RemoteStream.intent(),
                connection,
                Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT or Context.BIND_INCLUDE_CAPABILITIES,
            )
        }.onFailure { Log.w(TAG, "bindService non riuscito", it) }.getOrDefault(false)
        if (!bound) fail("Plugin non trovato o bloccato dal sistema (su HyperOS: consenti l'avvio automatico del plugin)")
    }

    private fun fail(text: String) {
        state = RemoteStreamApi.STATE_ERROR
        message = text
    }

    private fun startIfReady() {
        val s = service ?: return
        val surf = surface ?: return
        runCatching {
            if (started) {
                s.surfaceChanged(surf, surfaceW, surfaceH)
            } else {
                val options = Bundle().apply {
                    host?.let { putString(RemoteStreamApi.OPT_HOST, it) }
                    putInt(RemoteStreamApi.OPT_WIDTH, videoWidth)
                    putInt(RemoteStreamApi.OPT_HEIGHT, videoHeight)
                    putInt(RemoteStreamApi.OPT_FPS, videoFps)
                    putInt(RemoteStreamApi.OPT_BITRATE_KBPS, videoBitrate)
                    appTitle?.let { putString(RemoteStreamApi.OPT_APP, it) }
                    putBoolean(RemoteStreamApi.OPT_VIRTUAL_DISPLAY, virtualDisplay)
                    putInt(RemoteStreamApi.OPT_ON_CONFLICT, conflictMode)
                }
                s.start(options, surf, surfaceW, surfaceH, callback)
                started = true
            }
        }.onFailure {
            Log.w(TAG, "Chiamata al plugin non riuscita", it)
            fail("Il plugin non risponde")
        }
    }

    fun surfaceReady(s: Surface, width: Int, height: Int, owner: Any) {
        main.removeCallbacks(noSurfaceTimeout)
        // La vista nuova può arrivare prima che la vecchia dica di essersene andata: si passa
        // direttamente alla nuova (il plugin cambia Surface senza ricollegarsi).
        if (surfaceOwner != null && surfaceOwner !== owner) releaseSurface()
        surface = s
        surfaceOwner = owner
        surfaceW = width
        surfaceH = height
        startIfReady()
    }

    fun surfaceResized(width: Int, height: Int, owner: Any) {
        if (owner !== surfaceOwner) return
        surfaceW = width
        surfaceH = height
        if (started) startIfReady()
    }

    /**
     * La TextureView se ne va (finestra spostata sull'altro monitor, ridotta a icona): il
     * collegamento resta aperto (audio compreso) e il video riparte sulla Surface nuova, senza
     * ricollegarsi al PC. Se però la Surface non torna entro [NO_SURFACE_MS] (monitor scollegati
     * e nessuna plancia che mostri la finestra) si sospende (come «Sospendi») e, se entro un
     * minuto dalla sparizione non ci si ricollega, il plugin chiude anche l'app sul PC («Scollega»).
     */
    fun surfaceGone(owner: Any) {
        // Vista già sostituita da un'altra (schermo intero ↔ finestra): il video è già sulla nuova.
        if (owner !== surfaceOwner) return
        setRelativeActive(false)
        if (started) runCatching { service?.surfaceDetached() }
        padGone()
        releaseSurface()
        main.removeCallbacks(noSurfaceTimeout)
        if (connected) main.postDelayed(noSurfaceTimeout, NO_SURFACE_MS)
    }

    private fun releaseSurface() {
        if (surfaceOwner is SurfaceTexture) surface?.release()
        surface = null
        surfaceOwner = null
    }

    private val noSurfaceTimeout = Runnable {
        if (connected && surface == null) {
            Log.i(TAG, "Nessuna plancia da ${NO_SURFACE_MS / 1000} s: sospendo")
            if (started) runCatching { service?.pause(NO_SURFACE_QUIT_MS - NO_SURFACE_MS) }
            // Già fermato dal pause(): il disconnect di backToChooser non deve chiamare stop().
            started = false
            backToChooser()
        }
    }

    private fun disconnect(keepSurface: Boolean = false) {
        main.removeCallbacks(noSurfaceTimeout)
        setRelativeActive(false)
        padGone()
        if (started) runCatching { service?.stop() }
        started = false
        if (!keepSurface) releaseSurface()
        if (bound) runCatching { appContext.unbindService(connection) }
        bound = false
        RemoteStream.detached(service)
        service = null
    }

    fun close() {
        disconnect()
        pads.dispose()
        finder.stop()
    }

    // --- Mouse e tastiera: chiamate oneway, non aspettano il plugin ---

    fun pointer(x: Float, y: Float) {
        if (started) runCatching { service?.pointerMove(x, y) }
    }

    /** Puntatore nel punto [p] di un'immagine grande [w] × [h] pixel (col mouse catturato non conta). */
    fun pointerAt(p: androidx.compose.ui.geometry.Offset, w: Float, h: Float) {
        if (relativeActive) return
        pointer((p.x / w.coerceAtLeast(1f)).coerceIn(0f, 1f), (p.y / h.coerceAtLeast(1f)).coerceIn(0f, 1f))
    }

    fun button(button: Int, down: Boolean) {
        if (started) runCatching { service?.pointerButton(button, down) }
    }

    fun scroll(dx: Float, dy: Float) {
        if (started) runCatching { service?.scroll(dx, dy) }
    }

    /** Tasti premuti mandati al PC e non ancora rilasciati. */
    private val heldKeys = HashSet<Int>()

    /** Tasto della tastiera fisica: true = mandato al plugin. */
    fun key(event: KeyEvent): Boolean {
        if (!started) return false
        val down = when (event.action) {
            KeyEvent.ACTION_DOWN -> true
            KeyEvent.ACTION_UP -> false
            else -> return false
        }
        if (down) heldKeys.add(event.keyCode) else heldKeys.remove(event.keyCode)
        runCatching { service?.key(event.keyCode, event.metaState, down) }
        return true
    }

    /**
     * Rilascio di un tasto che il PC ha visto premere, arrivato quando i tasti non vanno più al PC
     * (es. Ctrl+Esc: Ctrl giù al PC, poi si apre Start e il rilascio restava a noi, e sul PC Ctrl
     * rimaneva premuto). Lo mandiamo lo stesso. true = era premuto ed è stato rilasciato.
     */
    fun releaseIfHeld(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_UP || event.keyCode !in heldKeys) return false
        heldKeys.remove(event.keyCode)
        if (started) runCatching { service?.key(event.keyCode, event.metaState, false) }
        return true
    }

    // --- Controller (fisici e pad del telefono, più giocatori, modo Mouse, vibrazione): RemotePads ---

    internal val pads = RemotePads(appContext, object : PadSink {
        override fun sendPad(controller: Int, activeMask: Int, s: PadState) {
            if (started) runCatching { service?.gamepad(controller, activeMask, s.buttons, s.lt, s.rt, s.lsx, s.lsy, s.rsx, s.rsy) }
        }

        override fun removePad(controller: Int, activeMask: Int) {
            if (started) runCatching { service?.gamepadRemoved(controller, activeMask) }
        }

        override fun mouseButton(button: Int, down: Boolean) = padMouseButton(button, down)
        override fun mouseMove(d: androidx.compose.ui.geometry.Offset) = cursor.moveBy(d)
        override fun nextPcMonitor() = stepPcMonitor(forward = true)
        override fun toggleFullscreen() {
            fullscreen = !fullscreen
            padHint = if (fullscreen) "Schermo intero" else "In finestra · Start sul controller per lo schermo intero"
        }
        override fun mouseScroll(dx: Float, dy: Float) = this@RemoteStreamState.scroll(dx, dy)

        override fun pcKey(code: Int, down: Boolean) {
            if (started) runCatching { service?.key(code, 0, down) }
        }

        override fun hint(text: String) {
            padHint = text
        }

        override fun startMenu() = openStartMenu()
    })

    /** Apre/chiude il menu Start della plancia che mostra la finestra. Lo mette la finestra. */
    var openStartMenu: () -> Unit = {}

    /** Tasti del modo Mouse premuti col nostro cursore (fuori dall'immagine): il rilascio va lì. */
    private val localPadButtons = HashSet<Int>()

    /**
     * Tasto del controller in modo Mouse. Al PC solo col cursore sopra l'immagine (o col mouse
     * catturato); fuori (✕ della finestra, barra delle app, barra in alto aperta) clicca il nostro
     * cursore, come il mouse vero: prima il clic andava sempre al PC e la finestra non si chiudeva.
     */
    private fun padMouseButton(b: Int, down: Boolean) {
        if (!down) {
            if (!localPadButtons.remove(b)) button(b, false)
            else when (b) {
                RemoteStreamApi.BUTTON_LEFT -> cursor.endDrag()
                RemoteStreamApi.BUTTON_RIGHT -> cursor.secondaryClick()
            }
            return
        }
        val p = cursor.position
        val img = imageBounds
        val toPc = relativeActive ||
            (!exitCircleShown && img != null && img.contains(androidx.compose.ui.geometry.Offset(p.x, p.y)))
        if (toPc) {
            button(b, true)
            return
        }
        localPadButtons.add(b)
        if (b == RemoteStreamApi.BUTTON_LEFT) cursor.beginDrag()
    }

    /** Avviso dei controller (modo Gioco/Mouse, giocatore del pad del telefono), per qualche secondo. */
    var padHint by mutableStateOf<String?>(null)

    /** Tasto del controller fisico: true = usato (va al PC). */
    fun padKey(e: KeyEvent): Boolean = pads.key(e)

    /** Levette, grilletti analogici e croce "a cappello" del controller fisico. */
    fun padMotion(e: MotionEvent) = pads.motion(e)

    /** I controller non vanno più al PC (finestra in secondo piano, Start aperto): il PC rilascia tutto. */
    fun padGone() = pads.allGone()
}

/** Campo "Nome" / "Indirizzo" del modulo Aggiungi PC, scritto dal telefono o dalla tastiera fisica. */
private class PcFieldTarget(private val s: RemoteStreamState, private val address: Boolean) : TextTarget {
    override val fullEditor: Boolean get() = true
    override val wordSuggestions: Boolean get() = false
    override val text: String get() = if (address) s.newAddress else s.newName
    override fun setText(text: String): Boolean {
        if (address) s.newAddress = text.take(80) else s.newName = text.take(40)
        return true
    }
    override fun setSelection(start: Int, end: Int) {
        if (address) {
            s.addressSel = start to end
            s.nameSel = null
        } else {
            s.nameSel = start to end
            s.addressSel = null
        }
    }
    override fun onKeyboardClosed() {
        if (address) s.addressSel = null else s.nameSel = null
    }
    override fun submit(): Boolean = if (address) s.addPc() else true
    override val closeOnSubmit: Boolean get() = true
}

/** Finestra "Sunflower": scelta del PC, poi l'immagine del plugin con sopra lo stato. */
@Composable
fun RemoteStreamApp(window: InternalWindow, controller: PresentationController, cursor: it.brm4t.desktopmode.desktop.CursorController) {
    val state = window.state as RemoteStreamState
    // Il cursore di questa plancia (sul telefono non è quello dei monitor): lo muove il modo Mouse dei controller.
    SideEffect { state.cursor = cursor }
    // View del controller: il menu Start sullo schermo della finestra (come sulla plancia).
    SideEffect { state.openStartMenu = { controller.toggleWindows(controller.screenOf(window)) } }
    SideEffect { window.title = if (state.connected && state.pcName.isNotEmpty()) "Sunflower – ${state.pcName}" else "Sunflower" }
    // Monitor della finestra (per la qualità "come il monitor"): dimensione vera, non quella in dp.
    val view = androidx.compose.ui.platform.LocalView.current
    LaunchedEffect(view) {
        view.display?.mode?.let { state.monitorSize = android.util.Size(it.physicalWidth, it.physicalHeight) }
    }
    // Mouse catturato (relativo) solo con la finestra in primo piano, collegata, senza menu sopra e
    // col cursore sul suo monitor. Se si libera per uno di questi motivi (Start, altra finestra,
    // cursore sull'altro monitor) non si riprende da solo: col prossimo clic sull'immagine.
    // Nel desktop sul telefono mai: il suo cursore non cattura (le dita in Tocco, il touchpad e il
    // modo Mouse dei controller vanno al PC come mouse assoluto, il nostro cursore si nasconde sopra l'immagine).
    val windowDisplay = controller.screens.firstOrNull { it.key == controller.screenOf(window) }?.displayId
    val onPhone = cursor !== DesktopSession.cursor
    LaunchedEffect(state, windowDisplay, onPhone) {
        val cursor = DesktopSession.cursor
        snapshotFlow {
            val want = !onPhone && state.connected && state.relativeWanted && !state.relativeSuspended
            val ok = controller.remotePadTarget() === state && (windowDisplay == null || cursor.displayId == windowDisplay)
            want to ok
        }.collect { (want, ok) ->
            if (want && ok) {
                state.setRelativeActive(true)
            } else {
                if (want && state.relativeActive) state.relativeSuspended = true
                state.setRelativeActive(false)
            }
        }
    }
    // Tasto centrale del mouse vero col mouse assoluto: va al PC se il cursore è sopra l'immagine.
    DisposableEffect(state, cursor) {
        val handler: (Boolean) -> Boolean = handler@{ down ->
            val b = state.imageBounds ?: return@handler false
            val p = cursor.position
            if (controller.remotePadTarget() !== state || !b.contains(androidx.compose.ui.geometry.Offset(p.x, p.y))) return@handler false
            state.middleButton(down)
            true
        }
        cursor.middleButtonHandler = handler
        // Tasto destro e rotella del nostro cursore (due dita sul touchpad, mouse vero col mouse assoluto):
        // sopra l'immagine vanno al PC come tali. Prima il destro arrivava come pressione lunga del
        // sinistro e lo scorrimento come trascinamento col sinistro.
        val buttons = object : it.brm4t.desktopmode.desktop.MouseButtonsTarget {
            override fun accepts(p: androidx.compose.ui.geometry.Offset): Boolean {
                val b = state.imageBounds ?: return false
                return state.state == RemoteStreamApi.STATE_STREAMING && !state.exitCircleShown &&
                    controller.remotePadTarget() === state &&
                    (windowDisplay == null || onPhone || cursor.displayId == windowDisplay) && b.contains(p)
            }

            override fun rightClick() {
                state.imageBounds?.let { b -> state.pointerAt(cursor.position - b.topLeft, b.width, b.height) }
                state.button(RemoteStreamApi.BUTTON_RIGHT, true)
                state.button(RemoteStreamApi.BUTTON_RIGHT, false)
            }

            override fun wheel(dx: Float, dy: Float) = state.scroll(dx, dy)
        }
        cursor.mouseTargets += buttons
        onDispose {
            if (cursor.middleButtonHandler === handler) cursor.middleButtonHandler = null
            cursor.mouseTargets -= buttons
            state.setRelativeActive(false)
        }
    }
    if (state.connected) {
        Box(Modifier.fillMaxSize()) {
            // Nel desktop sul telefono in modo Tocco le dita toccano l'immagine: due dita = destro e rotella.
            StreamView(state, fingers = onPhone && !controller.phoneTouchpad)
            // Cursore sul bordo alto dell'immagine: monitor del PC e, a schermo intero, ✕ per uscire.
            // Sul telefono anche dalla tacca in basso (schermo intero) e sempre in finestra.
            if (state.state == RemoteStreamApi.STATE_STREAMING) {
                val displayId = if (onPhone) null else windowDisplay
                StreamTopBar(
                    state,
                    cursor,
                    displayId,
                    phone = onPhone,
                    hoverReveal = !onPhone || controller.phoneTouchpad,
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            }
        }
    } else {
        PcChooser(state, controller)
    }
}

/**
 * Barra che scende portando il cursore sul bordo alto dell'immagine (come il cerchio ✕ dei video):
 * monitor del PC (Alt+1, Alt+2 da tastiera) e, a schermo intero, ✕ per tornare in finestra.
 * Col mouse al PC il nostro cursore è fermo: restano le scorciatoie.
 *
 * Nel desktop sul telefono ([phone]): in modo Tocco, a schermo intero compare con la tacca in basso
 * (insieme alla barra delle app) o con tre dita in su, e resta qualche secondo; in finestra c'è sempre.
 * In modo Touchpad come sui monitor: col cursore sul bordo alto (o tre dita in su).
 * In finestra la barra ha «⛶ Schermo intero» anche sui monitor: per tornarci senza tastiera.
 * [hoverReveal] = compare anche col cursore sul bordo (monitor, e touchpad del telefono).
 */
@Composable
private fun StreamTopBar(
    state: RemoteStreamState,
    cursor: it.brm4t.desktopmode.desktop.CursorController,
    displayId: Int?,
    phone: Boolean,
    hoverReveal: Boolean,
    modifier: Modifier,
) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val edgePx = with(density) { 6.dp.toPx() }
    // Fin dove la barra resta: poco sotto di lei (è alta circa 66 dp col margine).
    val keepPx = with(density) { 80.dp.toPx() }
    val marginPx = with(density) { 24.dp.toPx() }
    var hoverShown by androidx.compose.runtime.remember { mutableStateOf(false) }
    // Dove sta davvero la barra (pixel della plancia) e se il cursore ci è sopra.
    var barBounds by androidx.compose.runtime.remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    var cursorOnBar by androidx.compose.runtime.remember { mutableStateOf(false) }
    // Cursore sopra la barra secondo Compose (i passaggi del nostro cursore arrivano come hover):
    // stesse coordinate dei clic, mentre il confronto coi bordi può sbagliare di qualche pixel (sul
    // display simulato la ✕ in fondo cadeva fuori e la barra spariva appena ci si arrivava).
    var hoverOnBar by androidx.compose.runtime.remember { mutableStateOf(false) }
    // Sul telefono in finestra resta sempre solo col modo Tocco: col touchpad (hoverReveal) c'è il
    // cursore, e come sui monitor la barra compare portandolo sul bordo alto.
    val pinned = phone && !hoverReveal && !state.fullscreen
    val shown = hoverShown || (phone && state.phoneBar) || pinned
    fun hide() {
        hoverShown = false
        state.phoneBar = false
    }
    // Chiesta dal telefono: si toglie da sola (con le dita non c'è un "cursore che esce"), ma non
    // finché il cursore del touchpad o del controller ci sta sopra.
    LaunchedEffect(state.phoneBar, cursorOnBar) {
        if (state.phoneBar && !cursorOnBar) {
            kotlinx.coroutines.delay(5_000)
            state.phoneBar = false
        }
    }
    LaunchedEffect(displayId, edgePx, keepPx, hoverReveal, cursor, phone) {
        if (!hoverReveal) {
            hoverShown = false
            cursorOnBar = false
            return@LaunchedEffect
        }
        // Zona del cursore: 0 = sul bordo alto al centro (fa comparire), 1 = sulla barra (la tiene),
        // 2 = altrove (la toglie subito). Meno sensibile del cerchio dei video: nei giochi e sul
        // desktop del PC il bordo alto si tocca spesso senza volerlo.
        snapshotFlow {
            val b = state.imageBounds
            val here = displayId == null || cursor.displayId == displayId
            if (!here || state.relativeActive || b == null) return@snapshotFlow 2
            val p = cursor.position
            val y = p.y - b.top
            val fromCenter = kotlin.math.abs(p.x - b.center.x)
            // Sulla barra aperta (col suo margine) resta: sul telefono è più larga della metà
            // centrale dell'immagine e passando sulla ✕ in fondo spariva.
            val open = hoverShown || (phone && state.phoneBar)
            val bar = barBounds?.takeIf { open }
            val onBar = bar != null && (
                hoverOnBar || p.y >= b.top && p.y <= bar.bottom + marginPx &&
                    p.x >= bar.left - marginPx && p.x <= bar.right + marginPx
                )
            when {
                onBar -> 1
                y <= edgePx && fromCenter <= b.width / 6f -> 0 // terzo centrale
                y <= keepPx && fromCenter <= b.width / 4f -> 1 // metà centrale
                else -> 2
            }
        }.collectLatest { zone ->
            cursorOnBar = zone != 2
            when (zone) {
                // Comparsa solo restando sul bordo per più di un secondo (se il cursore esce, si ricomincia).
                0 -> if (!hoverShown) {
                    kotlinx.coroutines.delay(1_100)
                    hoverShown = true
                }
                2 -> hoverShown = false
                else -> Unit
            }
        }
    }
    // Sopra l'immagine il nostro cursore è nascosto: con la barra fuori deve vedersi.
    LaunchedEffect(shown) {
        state.exitCircleShown = shown
        // Barra tolta mentre il cursore c'era sopra: l'uscita non arriva.
        if (!shown) hoverOnBar = false
    }
    // Chiesta dal telefono (tacca, tre dita): toccando (o cliccando) fuori se ne va subito, senza
    // aspettare i 5 secondi. Quel tocco chiude la barra e basta, non arriva al PC.
    if (phone && state.phoneBar && !pinned) {
        Box(
            Modifier.fillMaxSize().pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false).consume()
                    hide()
                }
            },
        )
    }
    androidx.compose.animation.AnimatedVisibility(
        visible = shown,
        modifier = modifier.padding(top = 14.dp),
        enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.slideInVertically { -it },
        exit = androidx.compose.animation.fadeOut() + androidx.compose.animation.slideOutVertically { -it },
    ) {
        Row(
            Modifier
                .onGloballyPositioned { barBounds = it.boundsInRoot() }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            // Initial: lo si vede anche sopra chip e ✕, che consumano gli eventi.
                            when (awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial).type) {
                                PointerEventType.Enter -> hoverOnBar = true
                                PointerEventType.Exit -> hoverOnBar = false
                                else -> Unit
                            }
                        }
                    }
                }
                .clip(RoundedCornerShape(26.dp))
                .background(Color(0xCC202228))
                .border(1.dp, Color(0x66FFFFFF), RoundedCornerShape(26.dp))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Con lo schermo virtuale di Apollo i monitor sono uno in più (il virtuale è di solito l'ultimo).
            for (n in 1..(if (state.virtualDisplay) 3 else 2)) Chip("🖥 $n", state.pcMonitor == n) { state.selectPcMonitor(n) }
            state.betterSize?.let { s ->
                Chip("↻ Ricollega a ${s.width}×${s.height}", selected = true) {
                    hide()
                    state.retry()
                }
            }
            // Sospendi: chiude lo streaming ma lascia l'app aperta sul PC (si riprende ricollegandosi).
            // Solo icone: così la barra sta anche sul telefono in verticale.
            IconChip(it.brm4t.desktopmode.ui.FdcIcons.Pause, "Sospendi") {
                hide()
                state.backToChooser()
            }
            // Scollega: chiude anche l'app sul PC (con Apollo sparisce anche lo schermo virtuale).
            IconChip(it.brm4t.desktopmode.ui.FdcIcons.Power, "Scollega") {
                hide()
                state.quitOnPc()
            }
            // In finestra: per tornare a schermo intero senza tastiera (sul telefono è l'unico modo).
            if (!state.fullscreen) {
                IconChip(it.brm4t.desktopmode.ui.FdcIcons.Fullscreen, "Schermo intero") {
                    hide()
                    state.fullscreen = true
                }
            }
            if (state.fullscreen) {
                val shape = androidx.compose.foundation.shape.CircleShape
                Box(
                    Modifier
                        .padding(start = 6.dp)
                        .size(36.dp)
                        .clip(shape)
                        .background(Color(0xFF2F333C))
                        .hoverClickable(shape = shape) {
                            hide()
                            state.fullscreen = false
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("✕", color = Color.White, fontSize = 16.sp)
                }
            }
        }
    }
}

private val Panel = Color(0xFF17191E)
private val Row1 = Color(0xFF22252C)
private val Muted = Color(0xFF9AA0AA)

@Composable
private fun PcChooser(state: RemoteStreamState, controller: PresentationController) {
    Box(Modifier.fillMaxSize().background(Panel), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("A quale PC ti colleghi?", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "Il PC deve avere Sunshine o Apollo acceso. La prima volta chiede un PIN da scrivere nella sua pagina web. " +
                    "Il pulsante ▸ accanto al PC sceglie cosa avviare (Desktop, Steam…). " +
                    "Durante il gioco F11 o Ctrl+Alt+Invio entrano ed escono dallo schermo intero (o il cerchio ✕ in alto).",
                color = Muted, fontSize = 12.sp,
            )

            Section("PC salvati")
            if (state.saved.isEmpty()) Text("Nessuno: aggiungine uno qui sotto o salva uno di quelli trovati.", color = Muted, fontSize = 12.sp)
            state.saved.forEach { pc ->
                PcRow(pc.name, pc.address, last = state.lastChoice == pc.address, onClick = { state.connect(pc.address, pc.name) }) {
                    AppButton(state, pc.address, pc.name)
                    SmallButton("✕") { state.removePc(pc) }
                }
            }

            Section(if (state.searching) "In rete (cerco…)" else "In rete")
            val newOnes = state.found.filter { f -> state.saved.none { it.address == f.address } }
            if (newOnes.isEmpty()) {
                Text(
                    if (state.searching) "Cerco i PC con Sunshine o Apollo…" else "Nessun altro PC trovato. In VPN la ricerca non funziona: aggiungi l'indirizzo a mano.",
                    color = Muted, fontSize = 12.sp,
                )
            }
            newOnes.forEach { pc ->
                PcRow(pc.name, pc.address, last = state.lastChoice == pc.address, onClick = { state.connect(pc.address, pc.name) }) {
                    AppButton(state, pc.address, pc.name)
                    SmallButton("Salva") { state.keep(pc) }
                }
            }
            PcRow(
                "Automatico",
                "Indirizzo scritto nel plugin, altrimenti il primo PC trovato",
                last = state.lastChoice == "",
                onClick = { state.connect(null, "") },
            ) {
                AppButton(state, null, "")
                if (!state.searching) SmallButton("Cerca di nuovo") { state.searchAgain() }
            }

            Section("Aggiungi un PC")
            if (!state.adding) {
                SmallButton("+ Aggiungi (es. indirizzo VPN)") { state.adding = true }
            } else {
                Field("Nome (es. PC di casa – VPN)", state.newName, state.nameSel) {
                    controller.requestKeyboard(PcFieldTarget(state, address = false))
                }
                Field("Indirizzo IP o nome (es. 100.64.1.2)", state.newAddress, state.addressSel) {
                    controller.requestKeyboard(PcFieldTarget(state, address = true))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SmallButton("Salva", accent = true) { state.addPc() }
                    SmallButton("Annulla") {
                        state.adding = false
                        state.nameSel = null
                        state.addressSel = null
                    }
                }
            }

            Section("Impostazioni (per tutti i PC)")
            SettingsRows(state)
        }
    }
}

/** App ricordata per il PC [address] (▸ Desktop): apre la scelta dell'app. */
@Composable
private fun AppButton(state: RemoteStreamState, address: String?, name: String) {
    SmallButton("▸ ${state.savedApp(address) ?: "Scegli app"}") { state.connect(address, name, pickApp = true) }
}

/**
 * Scelta dell'app del PC (elenco arrivato dal plugin) e dello schermo virtuale di Apollo. Il clic
 * segna l'app; sotto «Salva» la ricorda per questo PC (le volte dopo parte diretta) e «Avvia»
 * la ricorda e la apre subito. Tutto allineato a sinistra, sotto la lista.
 */
@Composable
private fun AppPicker(state: RemoteStreamState, apps: List<String>) {
    Column(Modifier.widthIn(min = 260.dp, max = 380.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Cosa avvio su ${state.pcName.ifEmpty { "il PC" }}?", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Column(
            Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            apps.forEach { title ->
                val label = if (title == state.runningApp) "$title · aperta sul PC" else title
                SmallButton(label, accent = title == state.pickedApp) { state.pickedApp = title }
            }
        }
        // Un po' staccato dalla lista: è un'impostazione del PC, non un'app.
        SmallCheck("Forza display virtuale (Apollo)", state.virtualDisplay, Modifier.padding(top = 10.dp)) { state.toggleVirtualDisplay() }
        Text(
            "Apollo crea un monitor della risoluzione scelta e trasmette quello. Sunshine lo ignora.",
            color = Muted, fontSize = 10.sp,
        )
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallButton("Annulla") { state.backToChooser() }
            if (state.pickedApp != null) {
                SmallButton("Salva") { state.savePickedApp() }
                SmallButton("Avvia", accent = true) { state.launchPickedApp() }
            }
        }
    }
}

/** Casella piccola con testo (impostazione sì/no). */
@Composable
private fun SmallCheck(label: String, checked: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(6.dp)
    Row(
        modifier.clip(shape).hoverClickable(shape = shape, onClick = onClick).padding(vertical = 4.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .size(14.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(if (checked) Fdc.accentFill else Color.Transparent)
                .border(1.dp, if (checked) Fdc.accent else Muted, RoundedCornerShape(3.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) Text("✓", color = Color.White, fontSize = 10.sp)
        }
        Text(label, color = Color(0xFFE6E8EC), fontSize = 12.sp)
    }
}

/** Qualità (risoluzione, fotogrammi, bitrate) e mouse relativo: salvate, valgono dal prossimo collegamento. */
@Composable
private fun SettingsRows(state: RemoteStreamState) {
    val q = state.quality
    val monitor = state.monitorSize
    ChoiceRow(
        "Risoluzione",
        listOf(
            "720p" to 720,
            "1080p" to 1080,
            "1440p" to 1440,
            (monitor?.let { "Monitor (${maxOf(it.width, it.height)}×${minOf(it.width, it.height)})" } ?: "Monitor") to 0,
        ),
        q.height,
    ) { state.changeQuality(q.copy(height = it)) }
    // Le altezze fisse anche nel formato del monitor (es. 1080 di altezza a 20:9 sul telefono).
    val aspect = RemotePcs.aspectLabel(monitor)
    if (q.height != 0 && aspect != null && aspect != "16:9") {
        ChoiceRow("Formato", listOf("16:9" to 0, "Come il monitor ($aspect)" to 1), if (q.monitorShape) 1 else 0) {
            state.changeQuality(q.copy(monitorShape = it == 1))
        }
    }
    // Monitor girato in verticale (del PC, o il nostro ruotato): il formato al contrario, es. 1080×1920.
    val vertical = RemotePcs.size(q.copy(portrait = true), monitor)
    SmallCheck("Verticale (${vertical.width}×${vertical.height})", q.portrait, Modifier.padding(start = 104.dp)) {
        state.changeQuality(q.copy(portrait = !q.portrait))
    }
    ChoiceRow("Fotogrammi", listOf("30" to 30, "60" to 60, "120" to 120), q.fps) { state.changeQuality(q.copy(fps = it)) }

    // Bitrate: automatico (in base a risoluzione e fotogrammi) o scelto a passi di 5 Mbit/s.
    val size = RemotePcs.size(q, monitor)
    val auto = RemotePcs.autoBitrate(size.width, size.height, q.fps)
    val current = if (q.bitrateKbps > 0) q.bitrateKbps else auto
    fun mbps(kbps: Int) = if (kbps % 1000 == 0) "${kbps / 1000}" else "%.1f".format(kbps / 1000f)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Bitrate", color = Muted, fontSize = 12.sp, modifier = Modifier.widthIn(min = 96.dp))
        Chip("Auto (${mbps(auto)} Mbit/s)", q.bitrateKbps == 0) { state.changeQuality(q.copy(bitrateKbps = 0)) }
        SmallButton("−") { state.changeQuality(q.copy(bitrateKbps = ((current - 5_000) / 5_000 * 5_000).coerceAtLeast(5_000))) }
        Text("${mbps(current)} Mbit/s", color = Color.White, fontSize = 13.sp)
        SmallButton("+") { state.changeQuality(q.copy(bitrateKbps = ((current + 5_000) / 5_000 * 5_000).coerceAtMost(150_000))) }
    }
    Text(
        "Più alto = immagine più bella ma serve una rete più veloce. In VPN fuori casa conviene abbassarlo.",
        color = Muted, fontSize = 11.sp,
    )

    ChoiceRow(
        "Mouse al PC",
        listOf(
            "Mai" to RemotePcs.MOUSE_NEVER,
            "A schermo intero" to RemotePcs.MOUSE_FULLSCREEN,
            "Sempre" to RemotePcs.MOUSE_ALWAYS,
        ),
        state.mouseMode,
    ) { state.changeMouseMode(it) }
    Text(
        "Mouse al PC (relativo) = come un mouse collegato a lui, per i giochi in prima persona: il nostro " +
            "cursore resta fermo. Con un PC a due monitor il suo cursore può finire su quello che non vedi: " +
            "per il desktop meglio il mouse normale. Durante il gioco Alt+M lo attiva o lo toglie, " +
            "Alt+1 e Alt+2 cambiano il monitor del PC.",
        color = Muted, fontSize = 11.sp,
    )
}

@Composable
private fun ChoiceRow(label: String, options: List<Pair<String, Int>>, selected: Int, onSelect: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, color = Muted, fontSize = 12.sp, modifier = Modifier.widthIn(min = 96.dp))
        options.forEach { (text, value) -> Chip(text, value == selected) { onSelect(value) } }
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(13.dp)
    Box(
        Modifier
            .clip(shape)
            .background(if (selected) Fdc.accentFill else Color(0xFF2F333C))
            .hoverClickable(shape = shape, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(label, color = Color.White, fontSize = 12.sp, maxLines = 1)
    }
}

@Composable
private fun IconChip(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, onClick: () -> Unit) {
    val shape = RoundedCornerShape(13.dp)
    Box(
        Modifier
            .clip(shape)
            .background(Color(0xFF2F333C))
            .hoverClickable(shape = shape, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        androidx.compose.material3.Icon(icon, contentDescription = description, tint = Color.White, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun Section(title: String) {
    Text(title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp))
}

@Composable
private fun PcRow(name: String, detail: String, last: Boolean, onClick: () -> Unit, extra: @Composable () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Row1)
            .then(if (last) Modifier.border(1.dp, Fdc.accent, shape) else Modifier)
            .hoverClickable(shape = shape, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, color = Color.White, fontSize = 14.sp, maxLines = 1)
            Text(if (last) "$detail · ultimo usato" else detail, color = Muted, fontSize = 11.sp, maxLines = 1)
        }
        extra()
    }
}

@Composable
private fun SmallButton(label: String, accent: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(13.dp)
    Box(
        Modifier
            .clip(shape)
            .background(if (accent) Fdc.accentFill else Color(0xFF2F333C))
            .hoverClickable(shape = shape, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(label, color = Color.White, fontSize = 12.sp, maxLines = 1)
    }
}

@Composable
private fun Field(hint: String, text: String, selection: Pair<Int, Int>?, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color(0xFF2B2E38))
            .then(if (selection != null) Modifier.border(1.dp, Fdc.accent, shape) else Modifier)
            .hoverClickable(shape = shape, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        if (text.isEmpty() && selection == null) {
            Text(hint, color = Color(0xFF8A8F99), fontSize = 14.sp)
        } else {
            Text(formatEditableText(text, selection), color = Color.White, fontSize = 14.sp, maxLines = 1)
        }
    }
}

/**
 * Dove il plugin disegna il video.
 *
 * A schermo intero una SurfaceView: è un livello a parte che lo schermo sovrappone da solo (con
 * l'hardware, quando può), e la nostra finestra non va ridisegnata a ogni fotogramma. Consuma
 * molto meno. Sta sotto la finestra, nel suo "buco": barra, tacca, cursore e menu, disegnati da noi,
 * restano sopra. Non segue però trasparenze, angoli arrotondati e animazioni della finestra, per
 * questo in finestra resta la TextureView, che si comporta come una vista qualsiasi.
 */
@Composable
private fun StreamVideo(state: RemoteStreamState, surfaceView: Boolean) {
    AndroidView(
        factory = { ctx ->
            if (surfaceView) {
                SurfaceView(ctx).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(h: SurfaceHolder) {
                            val frame = h.surfaceFrame
                            state.surfaceReady(h.surface, frame.width(), frame.height(), h)
                        }

                        override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) {
                            state.surfaceResized(width, height, h)
                        }

                        // surfaceDetached() del plugin è sincrona: al ritorno il decoder non usa più
                        // questa Surface, che il sistema sta per distruggere.
                        override fun surfaceDestroyed(h: SurfaceHolder) = state.surfaceGone(h)
                    })
                }
            } else {
                TextureView(ctx).apply {
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                            state.surfaceReady(Surface(st), width, height, st)
                        }

                        override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                            state.surfaceResized(width, height, st)
                        }

                        override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                            state.surfaceGone(st)
                            return true
                        }

                        override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                    }
                }
            }
        },
        modifier = Modifier.fillMaxSize(),
    )
}

/** Due dita entro questo tempo dal primo = gesto a due dita: il sinistro del primo dito aspetta tanto. */
private const val SECOND_FINGER_MS = 80L

/** Due dita appoggiate e alzate entro questo tempo, quasi ferme = tasto destro. */
private const val TWO_FINGER_TAP_MS = 400L

/**
 * Dita sull'immagine (modo Tocco del desktop sul telefono). Un dito = mouse sinistro nel punto toccato,
 * come prima, ma premuto dopo [SECOND_FINGER_MS] (o al primo movimento, o all'alzata): se nel frattempo
 * arriva il secondo dito è un gesto a due dita e al PC non va nessun clic sinistro. Due dita ferme =
 * tasto destro dove si è appoggiato il primo; due dita che scorrono = rotella, come sul touchpad.
 */
private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.fingerLoop(state: RemoteStreamState) {
    val slop = viewConfiguration.touchSlop
    // Uno scatto di rotella ogni 40 dp di dito (tre righe circa, come uno scatto vero).
    val notch = 40.dp.toPx()
    awaitEachGesture {
        val w = size.width.toFloat()
        val h = size.height.toFloat()
        // Senza dita: il nostro cursore mosso dal modo Mouse dei controller passa sopra l'immagine
        // (eventi di passaggio), e il puntatore del PC lo segue come prima.
        var hover = awaitPointerEvent()
        while (hover.changes.none { it.pressed }) {
            hover.changes.firstOrNull()?.let { state.pointerAt(it.position, w, h) }
            hover = awaitPointerEvent()
        }
        val first = hover.changes.first { it.pressed }
        state.pointerAt(first.position, w, h)
        hover.changes.forEach { it.consume() }
        val start = first.uptimeMillis
        var twoFingers = hover.changes.count { it.pressed } >= 2
        var pending = !twoFingers
        var left = false
        var scrolling = false
        var travelled = 0f
        var end = start
        fun pressLeft() {
            pending = false
            left = true
            state.relativeSuspended = false
            state.button(RemoteStreamApi.BUTTON_LEFT, true)
        }
        while (true) {
            // Tempo che manca dall'ultimo evento visto (gli eventi hanno l'ora dell'appoggio).
            val wait = (start + SECOND_FINGER_MS - end).coerceAtLeast(1L)
            val e = if (pending) withTimeoutOrNull(wait) { awaitPointerEvent() } else awaitPointerEvent()
            if (e == null) {
                // Tempo scaduto con un dito solo: è un clic (o una pressione tenuta) col sinistro.
                if (pending) pressLeft()
                continue
            }
            val pressed = e.changes.filter { it.pressed }
            e.changes.firstOrNull()?.let { end = it.uptimeMillis }
            if (pressed.size >= 2 && pending) {
                pending = false
                twoFingers = true
            }
            val moving = pressed.filter { it.previousPressed }
            if (moving.isNotEmpty()) {
                var sum = androidx.compose.ui.geometry.Offset.Zero
                moving.forEach { sum += it.position - it.previousPosition }
                val d = sum / moving.size.toFloat()
                travelled += kotlin.math.abs(d.x) + kotlin.math.abs(d.y)
                if (twoFingers) {
                    if (!scrolling && travelled > slop) scrolling = true
                    // Dita in su = il contenuto sale (rotella in giù), come trascinando la pagina.
                    if (scrolling) state.scroll(d.x / notch, d.y / notch)
                } else if (pressed.size == 1) {
                    if (pending && travelled > slop) pressLeft()
                    if (!pending) state.pointerAt(pressed[0].position, w, h)
                }
            }
            e.changes.forEach { it.consume() }
            if (pressed.isEmpty()) break
        }
        when {
            // Tocco rapido col dito solo: clic sinistro adesso.
            pending -> {
                state.button(RemoteStreamApi.BUTTON_LEFT, true)
                state.button(RemoteStreamApi.BUTTON_LEFT, false)
            }
            left -> state.button(RemoteStreamApi.BUTTON_LEFT, false)
            twoFingers && !scrolling && end - start < TWO_FINGER_TAP_MS -> {
                state.button(RemoteStreamApi.BUTTON_RIGHT, true)
                state.button(RemoteStreamApi.BUTTON_RIGHT, false)
            }
        }
    }
}

@Composable
private fun StreamView(state: RemoteStreamState, fingers: Boolean = false) {
    DisposableEffect(state) { onDispose { state.padGone() } }
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
      // L'immagine sta in un riquadro con le proporzioni della risoluzione chiesta (bande nere ai
      // lati), così non si deforma e le coordinate del mouse corrispondono a quelle del PC.
      Box(
          Modifier
              .aspectRatio(state.videoWidth.toFloat() / state.videoHeight.coerceAtLeast(1))
              .onGloballyPositioned { state.imageBounds = it.boundsInRoot() },
      ) {
        // Vista nuova a ogni passaggio schermo intero ↔ finestra: il plugin cambia Surface al volo.
        key(state.immersive) { StreamVideo(state, surfaceView = state.immersive) }
        // Mouse sopra l'immagine: posizione in 0..1 e tasti, al plugin. Sopra la TextureView perché
        // gli eventi del nostro cursore arrivano come tocchi e passaggi del mouse sulla plancia.
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(state, fingers) {
                    if (fingers) {
                        fingerLoop(state)
                        return@pointerInput
                    }
                    var primary = false
                    var secondary = false
                    awaitPointerEventScope {
                        while (true) {
                            val e = awaitPointerEvent()
                            val c = e.changes.firstOrNull() ?: continue
                            val w = size.width.toFloat().coerceAtLeast(1f)
                            val h = size.height.toFloat().coerceAtLeast(1f)
                            // Col mouse catturato la posizione non conta (vanno gli spostamenti).
                            if (!state.relativeActive) {
                                state.pointer((c.position.x / w).coerceIn(0f, 1f), (c.position.y / h).coerceIn(0f, 1f))
                            }
                            when (e.type) {
                                PointerEventType.Scroll -> state.scroll(-c.scrollDelta.x, -c.scrollDelta.y)
                                PointerEventType.Press, PointerEventType.Release, PointerEventType.Move -> {
                                    // Clic sull'immagine: il mouse al PC liberato si riprende.
                                    if (e.type == PointerEventType.Press) state.relativeSuspended = false
                                    // I nostri clic arrivano come tocchi (niente tasti del mouse): tocco = sinistro.
                                    val p = if (e.buttons.isPrimaryPressed || e.buttons.isSecondaryPressed) {
                                        e.buttons.isPrimaryPressed
                                    } else {
                                        c.pressed
                                    }
                                    val s = e.buttons.isSecondaryPressed
                                    if (p != primary) state.button(RemoteStreamApi.BUTTON_LEFT, p)
                                    if (s != secondary) state.button(RemoteStreamApi.BUTTON_RIGHT, s)
                                    primary = p
                                    secondary = s
                                }
                                else -> Unit
                            }
                            e.changes.forEach { it.consume() }
                        }
                    }
                },
        )
      }
        // Qualità «come il monitor» e finestra su un monitor diverso: dove ricollegarsi (il pulsante
        // sta nella barra in alto, dove il nostro cursore si vede).
        val better = state.betterSize
        LaunchedEffect(better) {
            if (better != null) state.padHint = "Monitor con un'altra risoluzione: «Ricollega a ${better.width}×${better.height}» nella barra in alto"
        }
        // Avviso dei controller (modo Gioco/Mouse, giocatore del pad del telefono).
        state.padHint?.let { hint ->
            LaunchedEffect(hint) {
                kotlinx.coroutines.delay(3_500)
                if (state.padHint == hint) state.padHint = null
            }
            Text(
                hint,
                color = Color(0xFFE6E8EC),
                fontSize = 13.sp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 24.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xCC202228))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }
        // Mouse appena catturato: per qualche secondo, come si libera.
        if (state.lockHint && state.state == RemoteStreamApi.STATE_STREAMING) {
            LaunchedEffect(Unit) {
                kotlinx.coroutines.delay(3_500)
                state.lockHint = false
            }
            Text(
                "Mouse al PC · Alt+M per liberarlo · Alt+1/Alt+2 monitor del PC · Ctrl+Alt+Invio esce dallo schermo intero",
                color = Color(0xFFE6E8EC),
                fontSize = 13.sp,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 18.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xCC202228))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            )
        }
        if (state.state != RemoteStreamApi.STATE_STREAMING) {
            Column(
                Modifier
                    .align(Alignment.Center)
                    .padding(24.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xCC202228))
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val apps = state.apps
                if (state.appTitle == null && apps != null && state.state == RemoteStreamApi.STATE_IDLE) {
                    AppPicker(state, apps)
                    return@Column
                }
                Text(state.message.ifBlank { "In attesa del plugin…" }, color = Color(0xFFE6E8EC), fontSize = 15.sp)
                if (state.state == RemoteStreamApi.STATE_CONFLICT) {
                    // Sul PC è aperta un'altra app: chiuderla (e avviare la nostra) o riprenderla.
                    val running = state.runningApp.ifEmpty { "l'app aperta" }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmallButton("Chiudi «$running» e avvia «${state.appTitle}»", accent = true) { state.resolveConflict(quit = true) }
                        SmallButton("Riprendi «$running»") { state.resolveConflict(quit = false) }
                        SmallButton("Annulla") { state.backToChooser() }
                    }
                } else if (state.state == RemoteStreamApi.STATE_ERROR) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmallButton("Riprova", accent = true) { state.retry() }
                        SmallButton("Scegli un altro PC") { state.backToChooser() }
                    }
                } else {
                    // Collegamento che non arriva: una via d'uscita anche a schermo intero (la barra
                    // in alto c'è solo col video).
                    SmallButton("Annulla") { state.backToChooser() }
                }
            }
        }
    }
}
