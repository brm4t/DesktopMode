// SPDX-License-Identifier: GPL-3.0-or-later
package it.brm4t.desktopmode.moonlight

import android.content.Context
import android.util.Base64
import android.util.Log
import android.view.Surface
import it.brm4t.desktopmode.remote.api.RemoteStreamApi
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.Executors

private const val TAG = "FDC-Moonlight"

/**
 * Una sessione di gioco dal PC: trova il PC (indirizzo scritto a mano, ricerca in rete o
 * l'ultimo usato), lo associa col PIN se serve, avvia (o riprende) l'app scelta su Sunshine o
 * Apollo e collega moonlight-common-c al decoder video e all'audio. [report] = stato per il desktop.
 * Senza [appTitle] si ferma dopo aver mandato l'elenco delle app ([onApps]): il desktop lo mostra.
 *
 * Tutto il lavoro lungo va su un unico thread condiviso da tutte le sessioni: moonlight-common-c
 * ha uno stato globale, quindi la chiusura di una sessione finisce sempre prima che parta la
 * successiva (es. finestra spostata su un altro monitor).
 */
class MoonlightSession(
    private val context: Context,
    surface: Surface,
    private val hostOption: String?,
    /** Qualità scelta nel desktop: risoluzione, fotogrammi al secondo, bitrate (kbit/s). */
    private val width: Int,
    private val height: Int,
    private val fps: Int,
    private val bitrateKbps: Int,
    /** App del PC da avviare (titolo), null = solo l'elenco delle app. */
    private val appTitle: String?,
    /** Schermo virtuale chiesto ad Apollo. */
    private val virtualDisplay: Boolean,
    /** Altra app già aperta sul PC: RemoteStreamApi.CONFLICT_*. */
    private val onConflict: Int,
    /** Elenco delle app del PC e quella aperta (titolo, vuoto = nessuna). */
    private val onApps: (titles: Array<String>, running: String) -> Unit,
    /** Vibrazione chiesta dal PC per un controller (al desktop, che sa quale pad fisico far vibrare). */
    private val onRumble: (controller: Int, lowFreq: Int, highFreq: Int) -> Unit,
    private val report: (state: Int, message: String) -> Unit,
) : MoonBridge.Listener {
    @Volatile private var stopped = false
    @Volatile private var connecting = false
    @Volatile private var started = false
    @Volatile private var streaming = false
    @Volatile private var http: NvHttp? = null
    @Volatile private var lastError: String? = null
    private val video = VideoDecoder(surface)
    private val audio = AudioPlayer()

    fun start() {
        WORKER.execute {
            try {
                connect()
            } catch (e: Exception) {
                Log.w(TAG, "Collegamento non riuscito", e)
                if (!stopped) report(RemoteStreamApi.STATE_ERROR, (e as? StreamError)?.message ?: "Collegamento non riuscito: ${e.message}")
            } finally {
                connecting = false
            }
        }
    }

    private fun connect() {
        report(RemoteStreamApi.STATE_CONNECTING, "Preparo il collegamento…")
        val identity = ClientIdentity.get(context)
        val prefs = Hosts.prefs(context)
        val host = hostOption?.takeIf { it.isNotBlank() }
            ?: Hosts.manual(context)
            ?: run {
                report(RemoteStreamApi.STATE_CONNECTING, "Cerco il PC con Sunshine o Apollo in rete…")
                Discovery.findFirst(context)
            }
            ?: prefs.getString(Hosts.LAST, null)
            ?: throw StreamError(
                "Nessun PC con Sunshine o Apollo trovato in rete. Aggiungilo con «+ Aggiungi» nella scelta del PC, o scrivilo nell'app «Sunflower» sul telefono.",
            )
        if (stopped) return
        Log.i(TAG, "PC: $host")
        val nv = NvHttp(host, identity, null)
        http = nv

        report(RemoteStreamApi.STATE_CONNECTING, "Collegamento a $host…")
        // Prima in http per sapere chi è (uniqueid di Sunshine): il certificato salvato è legato a
        // lui e non all'indirizzo, che può cambiare. Poi in https, che dice se siamo associati.
        val first = nv.serverInfo()
        val pcId = first.uniqueId.ifEmpty { host }
        nv.serverCert = Hosts.serverCert(context, pcId)
        // Senza certificato salvato non siamo associati, qualunque cosa dica la risposta in http.
        var info = if (nv.serverCert != null) nv.serverInfo() else first.copy(paired = false)
        if (!info.paired) {
            val pin = NvHttp.newPin()
            report(
                RemoteStreamApi.STATE_CONNECTING,
                "Associa il telefono: sul PC apri Sunshine o Apollo (https://localhost:47990) → PIN, scrivi  $pin  e un nome",
            )
            val cert = nv.pair(pin)
            Hosts.saveServerCert(context, pcId, cert)
            if (stopped) return
            report(RemoteStreamApi.STATE_CONNECTING, "Associato a ${info.hostname}")
            info = nv.serverInfo()
        }
        prefs.edit().putString(Hosts.LAST, host).apply()
        if (stopped) return

        val apps = nv.appList()
        if (apps.isEmpty()) throw StreamError("Il PC non ha app da avviare: aggiungi «Desktop» nella pagina Applications di Sunshine o Apollo")
        val running = apps.firstOrNull { it.id == info.currentGame }
        onApps(apps.map { it.title }.toTypedArray(), running?.title.orEmpty())
        if (appTitle == null) {
            // Solo l'elenco: la scelta la fa il desktop, che poi ricollega con l'app.
            report(RemoteStreamApi.STATE_IDLE, "")
            return
        }
        // L'app scelta (se sul PC è stata rinominata o tolta: Desktop, poi la prima).
        val app = apps.firstOrNull { it.title == appTitle }
            ?: apps.firstOrNull { it.title.equals("Desktop", ignoreCase = true) }
            ?: apps.first()
        var resume = info.currentGame != 0
        if (resume && info.currentGame != app.id) {
            when (onConflict) {
                RemoteStreamApi.CONFLICT_RESUME -> Unit // riprende quella aperta
                RemoteStreamApi.CONFLICT_QUIT -> {
                    report(RemoteStreamApi.STATE_CONNECTING, "Chiudo «${running?.title ?: "l'app aperta"}» sul PC…")
                    nv.quitApp()
                    resume = false
                }
                else -> {
                    report(RemoteStreamApi.STATE_CONFLICT, "Sul PC è aperto «${running?.title ?: "un'altra app"}»")
                    return
                }
            }
        }
        if (stopped) return
        val riKey = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val riKeyId = SecureRandom().nextInt()
        report(
            RemoteStreamApi.STATE_CONNECTING,
            if (resume) "Riprendo «${running?.title ?: "la sessione"}» su ${info.hostname}…" else "Avvio «${app.title}» su ${info.hostname}…",
        )
        Log.i(TAG, "App «${app.title}», ripresa=$resume, schermo virtuale=$virtualDisplay")
        val rtsp = nv.launchOrResume(
            appId = app.id, resume = resume, width = width, height = height, fps = fps,
            riKey = riKey, riKeyId = riKeyId, surroundInfo = MoonBridge.SURROUND_INFO_STEREO,
            extraQuery = MoonBridge.nativeLaunchQueryParameters(), virtualDisplay = virtualDisplay,
        )
        if (stopped) return

        val hevc = VideoCodecs.hevc && (info.codecModeSupport and MoonBridge.SCM_HEVC) != 0
        val formats = MoonBridge.VIDEO_FORMAT_H264 or (if (hevc) MoonBridge.VIDEO_FORMAT_H265 else 0)
        val iv = ByteBuffer.allocate(16).putInt(riKeyId).array()
        Log.i(TAG, "Avvio streaming ${width}x$height a $fps fps, $bitrateKbps kbit/s, H.265=${hevc}")
        MoonBridge.listener = this
        connecting = true
        lastError = null
        val result = MoonBridge.nativeStartConnection(
            host, info.appVersion, info.gfeVersion, rtsp, info.codecModeSupport,
            width, height, fps, bitrateKbps, PACKET_SIZE, MoonBridge.STREAM_CFG_AUTO,
            MoonBridge.AUDIO_CONFIGURATION_STEREO, formats, fps * 100, MoonBridge.ENCFLG_AUDIO,
            riKey, iv, 0,
        )
        connecting = false
        if (result != 0) {
            if (!stopped) report(RemoteStreamApi.STATE_ERROR, lastError ?: "Collegamento allo stream non riuscito ($result)")
            return
        }
        started = true
        if (stopped) stopConnection()
    }

    /** Chiude la connessione (sul thread condiviso, dopo un eventuale avvio in corso). */
    fun stop() {
        stopped = true
        http?.cancel()
        if (connecting) runCatching { MoonBridge.nativeInterruptConnection() }
        WORKER.execute { stopConnection() }
    }

    /**
     * Chiude lo streaming e l'app sul PC (/cancel), poi STATE_CLOSED. La richiesta usa la [NvHttp]
     * di questa sessione, tolta da [http]: lo stop() che arriva subito dopo dal desktop non la
     * deve interrompere.
     */
    fun quitOnPc(onDone: () -> Unit = {}) {
        stopped = true
        val nv = http
        http = null
        if (connecting) runCatching { MoonBridge.nativeInterruptConnection() }
        WORKER.execute {
            stopConnection()
            val error = when {
                nv?.serverCert == null -> "Non collegato al PC: niente da chiudere"
                else -> runCatching { nv.quitApp() }.exceptionOrNull()?.let {
                    Log.w(TAG, "Chiusura sul PC non riuscita", it)
                    "Chiusura sul PC non riuscita: ${it.message}"
                }
            }
            report(RemoteStreamApi.STATE_CLOSED, error.orEmpty())
            onDone()
        }
    }

    /**
     * Lo streaming è partito (quindi l'app sul PC l'abbiamo avviata o ripresa noi): solo allora
     * ha senso chiuderla sul PC da soli. Nella scelta dell'app o nella domanda «Chiudi e avvia» no:
     * si chiuderebbe un gioco aperto sul PC che non abbiamo mai toccato.
     */
    val launched: Boolean get() = started && !stopped

    private fun stopConnection() {
        if (started) {
            started = false
            streaming = false
            Log.i(TAG, "Chiudo lo streaming")
            runCatching { MoonBridge.nativeStopConnection() }
        }
        if (MoonBridge.listener === this) MoonBridge.listener = null
    }

    /**
     * Nuova Surface (finestra ridimensionata, schermo intero). Il fotogramma completo si chiede sul
     * thread della connessione e solo a streaming avviato: durante l'avvio o la chiusura
     * LiRequestIdrFrame trova i mutex distrutti e il plugin va in crash (succedeva passando a
     * schermo intero mentre si collegava: "Plugin collegato" e poi niente).
     */
    fun changeSurface(surface: Surface) {
        if (!video.changeSurface(surface)) return
        WORKER.execute { if (streaming && !stopped) runCatching { MoonBridge.nativeRequestIdr() } }
    }

    /** La finestra non ha più immagine: la connessione (e l'audio) resta, il video va nella superficie nascosta. */
    fun detachSurface() = video.detachSurface()

    // --- Input dal desktop

    fun pointer(x: Float, y: Float) {
        if (!streaming) return
        MoonBridge.nativeMousePosition((x * width).toInt().toShort(), (y * height).toInt().toShort(), width.toShort(), height.toShort())
    }

    /** Mouse relativo (giochi in prima persona): spostamento in conteggi del mouse. */
    fun mouseMove(dx: Int, dy: Int) {
        if (!streaming) return
        MoonBridge.nativeMouseMove(dx.coerceIn(-32768, 32767).toShort(), dy.coerceIn(-32768, 32767).toShort())
    }

    fun button(button: Int, down: Boolean) {
        if (!streaming) return
        MoonBridge.nativeMouseButton(if (down) MoonBridge.BUTTON_ACTION_PRESS else MoonBridge.BUTTON_ACTION_RELEASE, button)
    }

    fun scroll(dx: Float, dy: Float) {
        if (!streaming) return
        // 120 = uno scatto di rotellina (come su Windows).
        if (dy != 0f) MoonBridge.nativeScroll((dy * 120).toInt().coerceIn(-32000, 32000).toShort())
        if (dx != 0f) MoonBridge.nativeHScroll((dx * 120).toInt().coerceIn(-32000, 32000).toShort())
    }

    fun key(keyCode: Int, metaState: Int, down: Boolean) {
        if (!streaming) return
        val vk = KeyMap.vk(keyCode) ?: return
        MoonBridge.nativeKeyboard(
            (0x8000 or vk).toShort(),
            if (down) MoonBridge.KEY_ACTION_DOWN else MoonBridge.KEY_ACTION_UP,
            KeyMap.modifiers(metaState).toByte(),
        )
    }

    /** Controller già annunciati al PC in questa sessione (bit 0 = giocatore 1). */
    @Volatile private var padsAnnounced = 0

    /**
     * Controller [controller] come un pad Xbox: il primo stato lo annuncia al PC (che crea il suo
     * pad virtuale, con la vibrazione). [activeMask] = tutti i controller presenti.
     */
    fun gamepad(controller: Int, activeMask: Int, buttons: Int, leftTrigger: Int, rightTrigger: Int, lsX: Int, lsY: Int, rsX: Int, rsY: Int) {
        if (!streaming || controller !in 0 until RemoteStreamApi.MAX_PADS) return
        val bit = 1 shl controller
        val mask = (activeMask or bit) and 0xF
        synchronized(this) {
            if (padsAnnounced and bit == 0) {
                MoonBridge.nativeControllerArrival(
                    controller.toByte(), mask.toShort(), MoonBridge.CONTROLLER_TYPE_XBOX, MoonBridge.XBOX_BUTTONS,
                    (MoonBridge.CONTROLLER_CAP_ANALOG_TRIGGERS.toInt() or MoonBridge.CONTROLLER_CAP_RUMBLE.toInt()).toShort(),
                )
                padsAnnounced = padsAnnounced or bit
            }
        }
        MoonBridge.nativeController(
            controller.toByte(), mask.toShort(), buttons, leftTrigger.coerceIn(0, 255).toByte(), rightTrigger.coerceIn(0, 255).toByte(),
            lsX.toStick(), lsY.toStick(), rsX.toStick(), rsY.toStick(),
        )
    }

    /** Controller tolto: evento vuoto col suo bit spento nella maschera = il PC lo toglie e rilascia i tasti. */
    fun gamepadRemoved(controller: Int, activeMask: Int) {
        if (!streaming || controller !in 0 until RemoteStreamApi.MAX_PADS) return
        val bit = 1 shl controller
        synchronized(this) {
            if (padsAnnounced and bit == 0) return
            padsAnnounced = padsAnnounced and bit.inv()
        }
        MoonBridge.nativeController(controller.toByte(), (activeMask and bit.inv() and 0xF).toShort(), 0, 0, 0, 0, 0, 0, 0)
    }

    override fun rumble(controller: Int, lowFreq: Int, highFreq: Int) = onRumble(controller, lowFreq, highFreq)

    private fun Int.toStick(): Short = coerceIn(-32768, 32767).toShort()

    // --- Da moonlight-common-c

    override fun setupVideo(format: Int, width: Int, height: Int, fps: Int): Int = video.setup(format, width, height, fps)
    override fun cleanupVideo() = video.release()
    override fun submitVideo(configLen: Int, totalLen: Int, frameNumber: Int, frameType: Int, ptsUs: Long): Int =
        video.submit(configLen, totalLen, frameType, ptsUs)

    override fun initAudio(sampleRate: Int, channels: Int, streams: Int, coupled: Int, samplesPerFrame: Int): Int =
        audio.init(sampleRate, channels, samplesPerFrame)
    override fun cleanupAudio() = audio.cleanup()
    override fun playAudio(data: ByteArray, length: Int) = audio.play(data, length)

    override fun stageStarting(stage: Int) {
        if (!stopped) report(RemoteStreamApi.STATE_CONNECTING, "Collegamento: ${MoonBridge.nativeStageName(stage)}…")
    }

    override fun stageFailed(stage: Int, error: Int) {
        val name = MoonBridge.nativeStageName(stage)
        Log.w(TAG, "Fase $name non riuscita: $error")
        lastError = "Collegamento non riuscito nella fase «$name» (errore $error). " +
            "Controlla che il firewall del PC lasci passare Sunshine o Apollo (TCP 47984-48010, UDP 47998-48010)."
    }

    override fun connectionStarted() {
        Log.i(TAG, "Streaming avviato")
        streaming = true
        report(RemoteStreamApi.STATE_STREAMING, "")
    }

    override fun connectionTerminated(error: Int) {
        Log.w(TAG, "Streaming finito: $error")
        streaming = false
        if (!stopped) {
            report(
                RemoteStreamApi.STATE_ERROR,
                when (error) {
                    MoonBridge.ML_ERROR_GRACEFUL_TERMINATION -> "Sessione chiusa dal PC"
                    MoonBridge.ML_ERROR_NO_VIDEO_TRAFFIC ->
                        "Nessun video dal PC: controlla il firewall del PC (UDP 47998-48010)"
                    else -> "Collegamento col PC perso (errore $error)"
                },
            )
        }
        WORKER.execute { stopConnection() }
    }

    override fun connectionStatus(poor: Boolean) {
        Log.i(TAG, if (poor) "Connessione scarsa" else "Connessione buona")
    }

    private companion object {
        const val PACKET_SIZE = 1392

        val WORKER = Executors.newSingleThreadExecutor { r -> Thread(r, "FDC-MoonSession") }
    }
}

/** PC conosciuti: indirizzo scritto a mano, ultimo usato e certificato salvato all'associazione. */
object Hosts {
    const val LAST = "last"
    private const val MANUAL = "manual"

    fun prefs(context: Context) = context.getSharedPreferences("hosts", Context.MODE_PRIVATE)

    fun manual(context: Context): String? = prefs(context).getString(MANUAL, null)?.trim()?.takeIf { it.isNotEmpty() }

    fun setManual(context: Context, host: String) {
        prefs(context).edit().putString(MANUAL, host.trim()).apply()
    }

    fun serverCert(context: Context, host: String): X509Certificate? =
        prefs(context).getString("cert_$host", null)?.let { b64 ->
            runCatching {
                CertificateFactory.getInstance("X.509")
                    .generateCertificate(Base64.decode(b64, Base64.DEFAULT).inputStream()) as X509Certificate
            }.getOrNull()
        }

    fun saveServerCert(context: Context, host: String, cert: X509Certificate) {
        prefs(context).edit().putString("cert_$host", Base64.encodeToString(cert.encoded, Base64.NO_WRAP)).apply()
    }

    /** Dimentica le associazioni (es. per rifarle da capo). */
    fun forgetPairings(context: Context) {
        val p = prefs(context)
        p.edit().apply { p.all.keys.filter { it.startsWith("cert_") }.forEach { remove(it) } }.apply()
    }
}
