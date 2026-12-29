// SPDX-License-Identifier: GPL-3.0-or-later
package it.brm4t.desktopmode.moonlight

import java.nio.ByteBuffer

/**
 * Ponte con moonlight-common-c (moonlight-jni.c). La libreria ha uno stato globale: una sola
 * connessione per volta. I metodi `dr*`, `ar*`, `cl*` li chiama il C dai suoi thread e passano
 * tutto a [listener] (la sessione in corso); i nomi e le firme devono restare uguali a quelli
 * cercati in JNI_OnLoad (il plugin non passa da R8).
 */
object MoonBridge {
    init {
        System.loadLibrary("moonlight-jni")
    }

    /** Fotogramma più grande accettato (4K molto dettagliato ci sta largo). */
    private const val VIDEO_BUFFER_BYTES = 8 * 1024 * 1024

    /** Dove il C copia ogni fotogramma (SPS/PPS/VPS e immagine) prima di [Listener.submitVideo]. */
    val videoBuffer: ByteBuffer = ByteBuffer.allocateDirect(VIDEO_BUFFER_BYTES).also { nativeSetVideoBuffer(it) }

    interface Listener {
        fun setupVideo(format: Int, width: Int, height: Int, fps: Int): Int
        fun startVideo() {}
        fun stopVideo() {}
        fun cleanupVideo()
        fun submitVideo(configLen: Int, totalLen: Int, frameNumber: Int, frameType: Int, ptsUs: Long): Int

        fun initAudio(sampleRate: Int, channels: Int, streams: Int, coupled: Int, samplesPerFrame: Int): Int
        fun startAudio() {}
        fun stopAudio() {}
        fun cleanupAudio()
        fun playAudio(data: ByteArray, length: Int)

        fun stageStarting(stage: Int) {}
        fun stageFailed(stage: Int, error: Int)
        fun connectionStarted()
        fun connectionTerminated(error: Int)
        fun connectionStatus(poor: Boolean) {}
        /** Vibrazione del controller [controller] (motori 0..65535, 0 e 0 = ferma). */
        fun rumble(controller: Int, lowFreq: Int, highFreq: Int) {}
    }

    @Volatile var listener: Listener? = null

    // Valori di Limelight.h
    const val VIDEO_FORMAT_H264 = 0x0001
    const val VIDEO_FORMAT_H265 = 0x0100
    const val VIDEO_FORMAT_MASK_H265 = 0x0F00
    const val SCM_HEVC = 0x0100
    const val FRAME_TYPE_IDR = 1
    const val DR_OK = 0
    const val DR_NEED_IDR = -1
    const val STREAM_CFG_AUTO = 2
    const val ENCFLG_AUDIO = 0x1
    const val CONTROLLER_TYPE_XBOX: Byte = 0x01
    const val CONTROLLER_CAP_ANALOG_TRIGGERS: Short = 0x01
    const val CONTROLLER_CAP_RUMBLE: Short = 0x02
    /** Tasti di un pad Xbox (A B X Y, croce, Start/Back/Guida, spalle, clic delle levette). */
    const val XBOX_BUTTONS = 0xF7FF
    const val AUDIO_CONFIGURATION_STEREO = (0x3 shl 16) or (2 shl 8) or 0xCA
    /** surroundAudioInfo per /launch e /resume (maschera dei canali << 16 | canali). */
    const val SURROUND_INFO_STEREO = (0x3 shl 16) or 2
    const val BUTTON_ACTION_PRESS: Byte = 0x07
    const val BUTTON_ACTION_RELEASE: Byte = 0x08
    const val KEY_ACTION_DOWN: Byte = 0x03
    const val KEY_ACTION_UP: Byte = 0x04
    const val MODIFIER_SHIFT = 0x01
    const val MODIFIER_CTRL = 0x02
    const val MODIFIER_ALT = 0x04
    const val MODIFIER_META = 0x08
    const val ML_ERROR_GRACEFUL_TERMINATION = 0
    const val ML_ERROR_NO_VIDEO_TRAFFIC = -100

    // --- Chiamati dal C

    @JvmStatic fun drSetup(format: Int, width: Int, height: Int, fps: Int): Int =
        listener?.setupVideo(format, width, height, fps) ?: -1

    @JvmStatic fun drStart() { listener?.startVideo() }
    @JvmStatic fun drStop() { listener?.stopVideo() }
    @JvmStatic fun drCleanup() { listener?.cleanupVideo() }

    @JvmStatic fun drSubmit(configLen: Int, totalLen: Int, frameNumber: Int, frameType: Int, ptsUs: Long): Int =
        listener?.submitVideo(configLen, totalLen, frameNumber, frameType, ptsUs) ?: DR_NEED_IDR

    @JvmStatic fun arInit(sampleRate: Int, channels: Int, streams: Int, coupled: Int, samplesPerFrame: Int): Int =
        listener?.initAudio(sampleRate, channels, streams, coupled, samplesPerFrame) ?: -1

    @JvmStatic fun arStart() { listener?.startAudio() }
    @JvmStatic fun arStop() { listener?.stopAudio() }
    @JvmStatic fun arCleanup() { listener?.cleanupAudio() }
    @JvmStatic fun arPlay(data: ByteArray, length: Int) { listener?.playAudio(data, length) }

    @JvmStatic fun clStageStarting(stage: Int) { listener?.stageStarting(stage) }
    @JvmStatic fun clStageFailed(stage: Int, error: Int) { listener?.stageFailed(stage, error) }
    @JvmStatic fun clConnectionStarted() { listener?.connectionStarted() }
    @JvmStatic fun clConnectionTerminated(error: Int) { listener?.connectionTerminated(error) }
    @JvmStatic fun clConnectionStatus(status: Int) { listener?.connectionStatus(status != 0) }
    @JvmStatic fun clRumble(controller: Int, lowFreq: Int, highFreq: Int) { listener?.rumble(controller, lowFreq, highFreq) }

    // --- Verso il C

    @JvmStatic private external fun nativeSetVideoBuffer(buffer: ByteBuffer?)

    @JvmStatic external fun nativeStartConnection(
        address: String, appVersion: String, gfeVersion: String?, rtspSessionUrl: String?, serverCodecModeSupport: Int,
        width: Int, height: Int, fps: Int, bitrate: Int, packetSize: Int, streamingRemotely: Int,
        audioConfiguration: Int, supportedVideoFormats: Int, clientRefreshRateX100: Int, encryptionFlags: Int,
        riAesKey: ByteArray, riAesIv: ByteArray, videoCapabilities: Int,
    ): Int

    @JvmStatic external fun nativeStopConnection()
    @JvmStatic external fun nativeInterruptConnection()
    @JvmStatic external fun nativeStageName(stage: Int): String
    @JvmStatic external fun nativeLaunchQueryParameters(): String
    @JvmStatic external fun nativeMousePosition(x: Short, y: Short, refWidth: Short, refHeight: Short)
    @JvmStatic external fun nativeMouseMove(dx: Short, dy: Short)
    @JvmStatic external fun nativeMouseButton(action: Byte, button: Int)
    @JvmStatic external fun nativeScroll(amount: Short)
    @JvmStatic external fun nativeHScroll(amount: Short)
    @JvmStatic external fun nativeKeyboard(keyCode: Short, action: Byte, modifiers: Byte)
    @JvmStatic external fun nativeRequestIdr()
    @JvmStatic external fun nativeControllerArrival(controllerNumber: Byte, activeMask: Short, type: Byte, supportedButtons: Int, capabilities: Short)
    @JvmStatic external fun nativeController(
        controllerNumber: Byte, activeMask: Short, buttons: Int, leftTrigger: Byte, rightTrigger: Byte,
        lsX: Short, lsY: Short, rsX: Short, rsY: Short,
    )
}
