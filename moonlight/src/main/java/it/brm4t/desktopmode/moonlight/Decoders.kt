// SPDX-License-Identifier: GPL-3.0-or-later
package it.brm4t.desktopmode.moonlight

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.util.Log
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val TAG = "FDC-Moonlight"

/** Thread che butta le immagini della superficie nascosta (vedi VideoDecoder.detachSurface). */
private val SINK_HANDLER: android.os.Handler by lazy {
    android.os.Handler(android.os.HandlerThread("FDC-VideoSink").apply { start() }.looper)
}

/** Decoder video hardware disponibili: H.265 si chiede a Sunshine solo se c'è. */
object VideoCodecs {
    private fun hardwareDecoder(mime: String): String? =
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { info ->
            !info.isEncoder && info.isHardwareAccelerated && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }?.name

    val hevc: Boolean by lazy { hardwareDecoder(MediaFormat.MIMETYPE_VIDEO_HEVC) != null }

    fun decoderFor(mime: String): String? =
        hardwareDecoder(mime) ?: MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(
            MediaFormat.createVideoFormat(mime, 1920, 1080),
        )
}

/**
 * Video dal PC → MediaCodec → Surface della finestra del desktop (passata via AIDL). Pensato per
 * la latenza: modalità a bassa latenza dove c'è, ogni fotogramma mostrato appena decodificato,
 * nessuna coda. I dati arrivano da [MoonBridge.videoBuffer] (prima SPS/PPS/VPS, poi l'immagine).
 */
class VideoDecoder(@Volatile private var surface: Surface?) {
    /** Creazione del decoder e cambio di Surface arrivano da thread diversi: mai a metà uno dell'altro. */
    private val surfaceLock = Any()

    /**
     * Superficie nascosta per quando la finestra non ha immagine (spostata sull'altro monitor,
     * ridotta a icona): il decoder continua lì e la connessione resta aperta. Le immagini si
     * buttano appena arrivano, così il decoder non si ferma mai ad aspettare.
     */
    private var sink: android.media.ImageReader? = null
    private var videoWidth = 1920
    private var videoHeight = 1080

    private fun sinkSurface(): Surface {
        val r = sink ?: android.media.ImageReader.newInstance(videoWidth, videoHeight, android.graphics.ImageFormat.PRIVATE, 3).also { r ->
            r.setOnImageAvailableListener({ reader -> runCatching { reader.acquireLatestImage()?.close() } }, SINK_HANDLER)
            sink = r
        }
        return r.surface
    }
    @Volatile private var codec: MediaCodec? = null
    private var output: Thread? = null
    @Volatile private var running = false
    private var configSent = false
    @Volatile var framesShown = 0
        private set

    fun setup(format: Int, width: Int, height: Int, fps: Int): Int {
        val mime = if (format and MoonBridge.VIDEO_FORMAT_MASK_H265 != 0) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
        val name = VideoCodecs.decoderFor(mime) ?: return -1
        val mf = MediaFormat.createVideoFormat(mime, width, height).apply {
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, width * height)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            // Chiavi dei produttori per la bassa latenza (ignorate dagli altri decoder).
            setInteger("vendor.qti-ext-dec-low-latency.enable", 1)
            setInteger("vendor.low-latency.enable", 1)
        }
        return runCatching {
            val c = MediaCodec.createByCodecName(name)
            synchronized(surfaceLock) {
                videoWidth = width
                videoHeight = height
                c.configure(mf, surface ?: sinkSurface(), null, 0)
                c.start()
                codec = c
            }
            configSent = false
            running = true
            output = Thread({ drain(c) }, "FDC-VideoOut").apply { start() }
            Log.i(TAG, "Decoder video $name ($mime) ${width}x$height a $fps fps")
            0
        }.getOrElse {
            Log.w(TAG, "Decoder video non avviato", it)
            -1
        }
    }

    /**
     * La finestra ha una Surface nuova (stessa connessione): si continua a decodificare lì.
     * true = il decoder c'era già e serve un fotogramma completo (lo chiede la sessione: solo lei
     * sa se la connessione è avviata; prima, moonlight-common-c va in crash).
     */
    fun changeSurface(s: Surface): Boolean = synchronized(surfaceLock) {
        surface = s
        val c = codec ?: return false
        runCatching { c.setOutputSurface(s) }.onFailure { Log.w(TAG, "setOutputSurface non riuscito", it) }
        true
    }

    /** La finestra ha perso la sua Surface: si decodifica sulla superficie nascosta finché non torna. */
    fun detachSurface() = synchronized(surfaceLock) {
        surface = null
        val c = codec ?: return@synchronized
        runCatching { c.setOutputSurface(sinkSurface()) }.onFailure { Log.w(TAG, "Superficie nascosta non riuscita", it) }
    }

    fun submit(configLen: Int, totalLen: Int, frameType: Int, ptsUs: Long): Int {
        val c = codec ?: return MoonBridge.DR_NEED_IDR
        val idr = frameType == MoonBridge.FRAME_TYPE_IDR
        return runCatching {
            if (idr && configLen > 0 && !configSent) {
                // Il primo fotogramma chiave: parametri del codec a parte, poi l'immagine.
                if (!queue(c, 0, configLen, ptsUs, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)) return MoonBridge.DR_NEED_IDR
                configSent = true
                if (!queue(c, configLen, totalLen - configLen, ptsUs, MediaCodec.BUFFER_FLAG_KEY_FRAME)) return MoonBridge.DR_NEED_IDR
            } else {
                // Dopo: parametri e immagine insieme (Annex B), come li manda il PC.
                if (!queue(c, 0, totalLen, ptsUs, if (idr) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)) return MoonBridge.DR_NEED_IDR
            }
            MoonBridge.DR_OK
        }.getOrElse {
            Log.w(TAG, "Fotogramma non decodificato", it)
            MoonBridge.DR_NEED_IDR
        }
    }

    private fun queue(c: MediaCodec, offset: Int, length: Int, ptsUs: Long, flags: Int): Boolean {
        val index = c.dequeueInputBuffer(100_000)
        if (index < 0) return false
        val input = c.getInputBuffer(index) ?: return false
        input.clear()
        if (length > input.capacity()) {
            c.queueInputBuffer(index, 0, 0, ptsUs, 0)
            return false
        }
        val src = MoonBridge.videoBuffer.duplicate()
        src.limit(offset + length).position(offset)
        input.put(src)
        c.queueInputBuffer(index, 0, length, ptsUs, flags)
        return true
    }

    private fun drain(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (running) {
            val index = runCatching { c.dequeueOutputBuffer(info, 50_000) }.getOrElse { return }
            if (index >= 0) {
                // Sempre l'ultimo: se ne arrivano due insieme, il vecchio non si mostra (latenza).
                runCatching { c.releaseOutputBuffer(index, true) }
                framesShown++
            }
        }
    }

    fun release() {
        running = false
        output?.let { runCatching { it.join(500) } }
        output = null
        val c = synchronized(surfaceLock) { codec.also { codec = null } }
        c?.let {
            runCatching { it.stop() }
            runCatching { it.release() }
        }
        synchronized(surfaceLock) {
            sink?.close()
            sink = null
        }
    }
}

/**
 * Audio dal PC: pacchetti Opus → decoder Opus di Android (MediaCodec) → AudioTrack a bassa latenza.
 * Solo stereo (lo chiediamo così a Sunshine). Se l'audio rimane indietro si perde qualche
 * pacchetto invece di accumulare ritardo.
 */
class AudioPlayer {
    private var decoder: MediaCodec? = null
    private var track: AudioTrack? = null
    private val info = MediaCodec.BufferInfo()

    fun init(sampleRate: Int, channels: Int, samplesPerFrame: Int): Int {
        if (channels != 2) {
            Log.w(TAG, "Audio a $channels canali non gestito")
            return -1
        }
        return runCatching {
            val mf = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, sampleRate, channels).apply {
                setByteBuffer("csd-0", opusHead(sampleRate, channels))
                setByteBuffer("csd-1", le64(0))
                setByteBuffer("csd-2", le64(80_000_000))
            }
            val d = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
            d.configure(mf, null, null, 0)
            d.start()
            decoder = d
            val min = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            val t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(maxOf(min, samplesPerFrame * channels * 2 * 8))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
            t.play()
            track = t
            Log.i(TAG, "Audio Opus $sampleRate Hz, $channels canali, $samplesPerFrame campioni per pacchetto")
            0
        }.getOrElse {
            Log.w(TAG, "Audio non avviato", it)
            cleanup()
            -1
        }
    }

    fun play(data: ByteArray, length: Int) {
        val d = decoder ?: return
        val t = track ?: return
        runCatching {
            val index = d.dequeueInputBuffer(5_000)
            if (index >= 0) {
                val input = d.getInputBuffer(index) ?: return
                input.clear()
                input.put(data, 0, length)
                d.queueInputBuffer(index, 0, length, 0, 0)
            }
            while (true) {
                val out = d.dequeueOutputBuffer(info, 0)
                if (out < 0) break
                val pcm = d.getOutputBuffer(out)
                if (pcm != null && info.size > 0) {
                    pcm.position(info.offset).limit(info.offset + info.size)
                    t.write(pcm, info.size, AudioTrack.WRITE_NON_BLOCKING)
                }
                d.releaseOutputBuffer(out, false)
            }
        }
    }

    fun cleanup() {
        track?.let { t ->
            runCatching { t.pause() }
            runCatching { t.flush() }
            runCatching { t.release() }
        }
        track = null
        decoder?.let { d ->
            runCatching { d.stop() }
            runCatching { d.release() }
        }
        decoder = null
    }

    private companion object {
        /** Intestazione "OpusHead" (RFC 7845) per il decoder di Android: famiglia 0 = mono/stereo. */
        fun opusHead(sampleRate: Int, channels: Int): ByteBuffer =
            ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("OpusHead".toByteArray(Charsets.US_ASCII))
                put(1)
                put(channels.toByte())
                putShort(0)
                putInt(sampleRate)
                putShort(0)
                put(0)
                flip()
            }

        fun le64(v: Long): ByteBuffer = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).apply {
            putLong(v)
            flip()
        }
    }
}
