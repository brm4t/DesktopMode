package it.brm4t.desktopmode.ai

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.os.StatFs
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.job
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Scaricamento del modello (2,5–3,5 GB) in `noBackupFilesDir` (fuori dal backup automatico di Google).
 * Scrive in un file ".part" e lo rinomina solo quando è lungo esattamente [AiVariant.size]; se si
 * interrompe (rete, app chiusa) riparte da dove era arrivato con una richiesta Range.
 * Ogni modello ha il suo file; senza argomento le funzioni valgono per quello scelto adesso.
 *
 * Gira nell'oggetto e non nella finestra: chiudere l'Assistente non lo ferma. Durante lo
 * scaricamento tiene acceso il Wi‑Fi (WifiLock) e il processore (WakeLock parziale), come la
 * condivisione nel browser, così continua anche a schermo spento.
 */
object AiDownloader {
    private const val TAG = "Assistente"
    private const val BUFFER = 1 shl 20

    enum class Phase { IDLE, RUNNING, FAILED }

    var phase by mutableStateOf(Phase.IDLE)
        private set
    var done by mutableStateOf(0L)
        private set
    /** Byte al secondo (media mobile), 0 = non ancora nota. */
    var speed by mutableStateOf(0.0)
        private set
    /** Messaggio dell'ultimo errore, da mostrare. */
    var error by mutableStateOf<String?>(null)
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    /** Modello che si sta scaricando (null = nessuno): finché c'è, il modello non si cambia. */
    var downloading by mutableStateOf<AiVariant?>(null)
        private set

    fun modelFile(context: Context, v: AiVariant = AiModel.variant): File = File(dir(context), v.file)
    private fun partFile(context: Context, v: AiVariant = AiModel.variant): File = File(dir(context), v.file + ".part")
    private fun dir(context: Context): File = File(context.applicationContext.noBackupFilesDir, "ai").apply { mkdirs() }

    /** Cambia quando un modello arriva o si elimina: chi mostra [isReady] si aggiorna. */
    private var filesVersion by mutableIntStateOf(0)

    /** true se il modello è scaricato e completo. */
    fun isReady(context: Context, v: AiVariant = AiModel.variant): Boolean {
        filesVersion
        return modelFile(context, v).let { it.isFile && it.length() == v.size }
    }

    /** Byte già scaricati di uno scaricamento interrotto (per mostrare "Riprendi"). */
    fun partial(context: Context): Long = partFile(context).length()

    fun start(context: Context) {
        // Si guarda [downloading] e non job.isActive: dopo un annullamento il job vecchio (o la sua
        // pulizia) può essere ancora attivo per un attimo, e il nuovo lo aspetta qui sotto.
        if (downloading != null) return
        val app = context.applicationContext
        val v = AiModel.variant
        phase = Phase.RUNNING
        downloading = v
        error = null
        speed = 0.0
        // Uno scaricamento appena annullato può essere ancora dentro una lettura: il nuovo aspetta che
        // finisca, altrimenti due scriverebbero insieme sullo stesso ".part" rovinandolo.
        val previous = job
        job = scope.launch {
            previous?.join()
            // Il finally di quello vecchio ha appena azzerato lo stato: lo rimettiamo.
            phase = Phase.RUNNING
            downloading = v
            val locks = Locks(app)
            try {
                locks.acquire()
                download(app, v, coroutineContext.job)
                phase = Phase.IDLE
                AiEngine.modelChanged()
            } catch (e: kotlinx.coroutines.CancellationException) {
                Log.i(TAG, "Scaricamento annullato a ${done / 1_000_000} MB")
                phase = Phase.IDLE
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Scaricamento non riuscito a ${done / 1_000_000} MB", e)
                error = when (e) {
                    is java.net.UnknownHostException -> "Niente internet"
                    is java.net.SocketTimeoutException -> "La rete non risponde"
                    else -> e.message ?: "Errore di rete"
                }
                phase = Phase.FAILED
            } finally {
                locks.release()
                downloading = null
            }
        }
    }

    /** Ferma lo scaricamento; con [discard] butta anche il pezzo già scaricato. */
    fun cancel(context: Context, discard: Boolean) {
        // Il job resta in [job] (annullato): start() e delete() aspettano che esca davvero.
        val running = job
        running?.cancel()
        phase = Phase.IDLE
        val v = downloading ?: AiModel.variant
        downloading = null
        if (discard) {
            // In [job], così un nuovo start() aspetta anche la cancellazione del pezzo.
            job = scope.launch {
                running?.join()
                partFile(context, v).delete()
                done = 0
            }
        }
    }

    /** Elimina il modello [v] scaricato (libera 2,5–3,5 GB). */
    fun delete(context: Context, v: AiVariant = AiModel.variant) {
        // Uno scaricamento in corso riscriverebbe il ".part" appena cancellato.
        val running = if (downloading == v) job else null
        if (running != null) {
            running.cancel()
            phase = Phase.IDLE
            downloading = null
        }
        if (v == AiModel.variant) AiEngine.unload()
        modelFile(context, v).delete()
        partFile(context, v).delete()
        filesVersion++
        if (v == AiModel.variant) done = 0
        // Lo scaricamento annullato può scrivere ancora un pezzo prima di uscire: poi si ricancella.
        if (running != null) {
            job = scope.launch {
                running.join()
                partFile(context, v).delete()
                if (v == AiModel.variant) done = 0
            }
        }
    }

    private fun download(context: Context, v: AiVariant, self: Job) {
        val part = partFile(context, v)
        val target = modelFile(context, v)
        var have = part.length()
        if (have > v.size) {
            part.delete()
            have = 0
        }
        val free = StatFs(part.parentFile!!.path).availableBytes
        if (!DownloadMath.enoughSpace(free, have, v.size)) {
            throw IllegalStateException(
                "Spazio insufficiente: servono ${(v.size - have + AiModel.SPACE_MARGIN) / 1_000_000_000} GB liberi",
            )
        }
        done = have
        Log.i(TAG, "Scaricamento di ${v.label} da ${have / 1_000_000} MB, liberi ${free / 1_000_000} MB")
        val conn = (URL(v.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            DownloadMath.rangeHeader(have)?.let { setRequestProperty("Range", it) }
        }
        try {
            val code = conn.responseCode
            val append = when (DownloadMath.resume(code, have, v.size)) {
                DownloadMath.Resume.APPEND -> true
                DownloadMath.Resume.RESTART -> {
                    have = 0
                    done = 0
                    false
                }
                DownloadMath.Resume.COMPLETE -> {
                    finish(part, target, v)
                    return
                }
                DownloadMath.Resume.FAIL -> throw IllegalStateException("Il server ha risposto $code")
            }
            val started = System.nanoTime()
            var lastUi = 0L
            var windowStart = started
            var windowBytes = 0L
            conn.inputStream.use { input ->
                FileOutputStream(part, append).use { out ->
                    val buf = ByteArray(BUFFER)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        have += n
                        windowBytes += n
                        val now = System.nanoTime()
                        if (now - lastUi > 250_000_000L) {
                            // La coroutine annullata esce qui (la lettura bloccante non lo sente). Si guarda
                            // la coroutine stessa e non il campo [job], che può già indicare un'altra.
                            self.ensureActive()
                            done = have
                            val secs = (now - windowStart) / 1e9
                            if (secs >= 1.0) {
                                val s = windowBytes / secs
                                speed = if (speed == 0.0) s else speed * 0.7 + s * 0.3
                                windowStart = now
                                windowBytes = 0
                            }
                            lastUi = now
                        }
                    }
                }
            }
            done = have
            val secs = (System.nanoTime() - started) / 1e9
            Log.i(TAG, "Scaricato fino a ${have / 1_000_000} MB in ${secs.toInt()} s")
            if (have != v.size) throw IllegalStateException("File incompleto (${have / 1_000_000} MB): riprova")
            finish(part, target, v)
        } finally {
            conn.disconnect()
        }
    }

    private fun finish(part: File, target: File, v: AiVariant) {
        if (part.length() != v.size) throw IllegalStateException("File di dimensione sbagliata: riprova")
        target.delete()
        if (!part.renameTo(target)) throw IllegalStateException("Non riesco a salvare il modello")
        done = v.size
        filesVersion++
        Log.i(TAG, "Modello pronto: ${target.path}")
    }

    /** Wi‑Fi e processore accesi finché si scarica (rilasciati sempre in finally). */
    private class Locks(context: Context) {
        // HIGH_PERF è deprecato ma è l'unico che vale anche a schermo spento (LOW_LATENCY no).
        @Suppress("DEPRECATION")
        private val wifi = (context.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
            ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "fdc:ai-download")
            ?.apply { setReferenceCounted(false) }
        private val cpu = (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "fdc:ai-download")
            ?.apply { setReferenceCounted(false) }

        @SuppressLint("WakelockTimeout")
        fun acquire() {
            runCatching { wifi?.acquire() }
            // Al massimo un'ora: anche con una rete lenta basta, e non resta acceso per sbaglio.
            runCatching { cpu?.acquire(60 * 60 * 1000L) }
        }

        fun release() {
            runCatching { if (wifi?.isHeld == true) wifi.release() }
            runCatching { if (cpu?.isHeld == true) cpu.release() }
        }
    }
}
