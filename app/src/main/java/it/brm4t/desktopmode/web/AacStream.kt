package it.brm4t.desktopmode.web

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.util.Log

/**
 * Audio del telefono per il browser: cattura di quello che si sta riproducendo
 * (AudioPlaybackCapture, serve il consenso "registrazione dello schermo") e compressione AAC.
 *
 * Il suono non viene tolto al telefono: la cattura ne fa una copia.
 *
 * Tempi sullo stesso orologio del video (System.nanoTime, quello dei fotogrammi dello schermo
 * virtuale): così il browser può mettere audio e video allo stesso istante. Dentro un tratto di
 * cattura i tempi avanzano coi campioni letti (sempre regolari); l'ancora all'orologio la dà
 * [AudioRecord.getTimestamp] e si sposta solo se lo scarto supera [RESYNC_US] (per esempio
 * quando la cattura si ferma nei silenzi e poi riparte).
 *
 * Oltre all'AAC, se [pcmWanted] lo chiede, ogni pezzo catturato va anche grezzo a [onPcm]
 * (16 bit little-endian, stereo interlacciato): i browser che lo suonano con Web Audio non
 * passano dal lettore audio del browser, che da solo tiene ~250 ms di ritardo.
 */
class AacStream(
    private val projection: MediaProjection,
    private val onConfig: (ByteArray) -> Unit,
    private val onFrame: (ByteArray, Long) -> Unit,
    private val pcmWanted: () -> Boolean = { false },
    private val onPcm: (ByteArray, Long) -> Unit = { _, _ -> },
) {
    @Volatile private var running = true
    @Volatile private var record: AudioRecord? = null
    private val thread = Thread({ loop() }, "fdc-web-audio")

    fun start() = thread.start()

    @SuppressLint("MissingPermission") // RECORD_AUDIO chiesto prima del consenso (WebShareAudioConsent)
    private fun buildRecord(): AudioRecord {
        val capture = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        return AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(min, CHUNK) * 4)
            .setAudioPlaybackCaptureConfig(capture)
            .build()
    }

    private fun loop() {
        var codec: MediaCodec? = null
        try {
            val rec = buildRecord()
            record = rec
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, CHANNELS).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, CHUNK * 2)
                }
                configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }
            rec.startRecording()
            val info = MediaCodec.BufferInfo()
            val stamp = AudioTimestamp()
            var samples = 0L
            // Tempo (µs, orologio di nanoTime) del campione 0; MIN_VALUE = ancora da fissare.
            var anchorUs = Long.MIN_VALUE
            // FDC-Audio (diagnosi temporanea): età dei pezzi PCM quando partono (adesso - cattura).
            var ageSum = 0L; var ageMax = 0L; var ageN = 0; var ageAt = System.nanoTime()
            while (running) {
                val inIdx = codec.dequeueInputBuffer(10_000)
                if (inIdx >= 0) {
                    val buf = codec.getInputBuffer(inIdx) ?: break
                    buf.clear()
                    // Lettura bloccante: arriva quando c'è audio (o silenzio) da mandare. Col PCM
                    // pezzi da ~5 ms: si aspetta meno prima di mandarli (l'AAC li accumula da sé
                    // nei suoi pacchetti da 1024 campioni, accetta pezzi di qualsiasi misura).
                    val want = if (pcmWanted()) PCM_CHUNK else CHUNK
                    val n = rec.read(buf, minOf(want, buf.remaining()))
                    if (n < 0) {
                        Log.w(TAG, "Cattura audio interrotta ($n)")
                        break
                    }
                    val frames = n / (CHANNELS * 2)
                    // Ancora dal sistema audio (quando l'ha misurato il campione [framePosition]);
                    // in mancanza: adesso, meno la durata di quello appena letto.
                    val measured =
                        if (rec.getTimestamp(stamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) {
                            stamp.nanoTime / 1000 - stamp.framePosition * 1_000_000L / RATE
                        } else {
                            System.nanoTime() / 1000 - (samples + frames) * 1_000_000L / RATE
                        }
                    if (anchorUs == Long.MIN_VALUE || kotlin.math.abs(measured - anchorUs) > RESYNC_US) {
                        anchorUs = measured
                    }
                    val pts = anchorUs + samples * 1_000_000L / RATE
                    samples += frames
                    if (n > 0 && pcmWanted()) {
                        // La lettura scrive dall'inizio del buffer senza spostarne la posizione.
                        val pcm = ByteArray(n)
                        buf.duplicate().apply { position(0) }.get(pcm, 0, n)
                        onPcm(pcm, pts)
                        val age = System.nanoTime() / 1000 - pts
                        ageSum += age; ageN++
                        if (age > ageMax) ageMax = age
                        if (System.nanoTime() - ageAt > 5_000_000_000L) {
                            Log.i("FDC-Audio", "pezzi=${frames} campioni, età media=${ageSum / ageN / 1000}ms max=${ageMax / 1000}ms")
                            ageSum = 0; ageMax = 0; ageN = 0; ageAt = System.nanoTime()
                        }
                    }
                    codec.queueInputBuffer(inIdx, 0, n, pts, 0)
                }
                while (true) {
                    val outIdx = codec.dequeueOutputBuffer(info, 0)
                    if (outIdx < 0) break
                    val out = codec.getOutputBuffer(outIdx)
                    if (out != null && info.size > 0) {
                        out.position(info.offset)
                        out.limit(info.offset + info.size)
                        val bytes = ByteArray(info.size).also { out.get(it) }
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) onConfig(bytes)
                        else onFrame(bytes, info.presentationTimeUs)
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                }
            }
        } catch (e: Exception) {
            if (running) Log.w(TAG, "Audio per il browser non disponibile", e)
        } finally {
            runCatching { record?.stop() }
            runCatching { record?.release() }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
        }
    }

    fun release() {
        running = false
        // Sblocca la lettura in corso: il thread esce e rilascia tutto.
        runCatching { record?.stop() }
    }

    companion object {
        private const val TAG = "FDC-Web"
        const val RATE = 48_000
        const val CHANNELS = 2

        /** Scarto dall'orologio oltre il quale l'ancora si sposta (piccole oscillazioni ignorate). */
        private const val RESYNC_US = 30_000L

        /** 256 campioni stereo a 16 bit (~5 ms): lettura per l'audio grezzo. */
        private const val PCM_CHUNK = 256 * CHANNELS * 2

        /** 1024 campioni stereo a 16 bit: un pacchetto AAC. */
        private const val CHUNK = 1024 * CHANNELS * 2
    }
}
