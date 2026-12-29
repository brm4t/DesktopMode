// SPDX-License-Identifier: GPL-3.0-or-later
// Ponte fra moonlight-common-c e Kotlin (MoonBridge.kt) per il plugin "Gioco dal PC".
//
// Video: i pezzi di ogni fotogramma (Annex B) si copiano in un ByteBuffer diretto di Kotlin
// (prima SPS/PPS/VPS, poi l'immagine) e Kotlin li dà a MediaCodec: una sola copia, niente
// allocazioni per fotogramma. Audio: pacchetti Opus in un byte[] riusato.
// I thread di moonlight-common-c si agganciano alla JVM la prima volta e si sganciano da soli
// quando finiscono (chiave pthread con distruttore): senza, ART chiude il processo.

#include <jni.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdlib.h>
#include <string.h>
#include <android/log.h>

#include <Limelight.h>

#define TAG "FDC-Moonlight"
#define AUDIO_MAX 32768

static JavaVM* gVm;
static jclass gBridge;
static pthread_key_t gDetachKey;

static jmethodID midDrSetup, midDrStart, midDrStop, midDrCleanup, midDrSubmit;
static jmethodID midArInit, midArStart, midArStop, midArCleanup, midArPlay;
static jmethodID midStageStarting, midStageFailed, midConnStarted, midConnTerminated, midConnStatus, midRumble;

static uint8_t* gVideoBuf;
static jlong gVideoCap;
static jbyteArray gAudioArray;

// Stringhe di SERVER_INFORMATION: devono restare valide per tutta la connessione.
static char* gAddress;
static char* gAppVersion;
static char* gGfeVersion;
static char* gRtspUrl;

static void detachThread(void* unused) {
    (void)unused;
    (*gVm)->DetachCurrentThread(gVm);
}

static JNIEnv* getEnv(void) {
    JNIEnv* env = NULL;
    if ((*gVm)->GetEnv(gVm, (void**)&env, JNI_VERSION_1_6) == JNI_OK) {
        return env;
    }
    if ((*gVm)->AttachCurrentThread(gVm, &env, NULL) != JNI_OK) {
        return NULL;
    }
    // Valore qualsiasi diverso da NULL: fa partire detachThread quando il thread finisce.
    pthread_setspecific(gDetachKey, env);
    return env;
}

static void clearException(JNIEnv* env) {
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionDescribe(env);
        (*env)->ExceptionClear(env);
    }
}

JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void* reserved) {
    (void)reserved;
    gVm = vm;
    JNIEnv* env;
    if ((*vm)->GetEnv(vm, (void**)&env, JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }
    pthread_key_create(&gDetachKey, detachThread);

    jclass cls = (*env)->FindClass(env, "it/brm4t/desktopmode/moonlight/MoonBridge");
    if (cls == NULL) {
        return JNI_ERR;
    }
    gBridge = (jclass)(*env)->NewGlobalRef(env, cls);

    midDrSetup = (*env)->GetStaticMethodID(env, gBridge, "drSetup", "(IIII)I");
    midDrStart = (*env)->GetStaticMethodID(env, gBridge, "drStart", "()V");
    midDrStop = (*env)->GetStaticMethodID(env, gBridge, "drStop", "()V");
    midDrCleanup = (*env)->GetStaticMethodID(env, gBridge, "drCleanup", "()V");
    midDrSubmit = (*env)->GetStaticMethodID(env, gBridge, "drSubmit", "(IIIIJ)I");
    midArInit = (*env)->GetStaticMethodID(env, gBridge, "arInit", "(IIIII)I");
    midArStart = (*env)->GetStaticMethodID(env, gBridge, "arStart", "()V");
    midArStop = (*env)->GetStaticMethodID(env, gBridge, "arStop", "()V");
    midArCleanup = (*env)->GetStaticMethodID(env, gBridge, "arCleanup", "()V");
    midArPlay = (*env)->GetStaticMethodID(env, gBridge, "arPlay", "([BI)V");
    midStageStarting = (*env)->GetStaticMethodID(env, gBridge, "clStageStarting", "(I)V");
    midStageFailed = (*env)->GetStaticMethodID(env, gBridge, "clStageFailed", "(II)V");
    midConnStarted = (*env)->GetStaticMethodID(env, gBridge, "clConnectionStarted", "()V");
    midConnTerminated = (*env)->GetStaticMethodID(env, gBridge, "clConnectionTerminated", "(I)V");
    midConnStatus = (*env)->GetStaticMethodID(env, gBridge, "clConnectionStatus", "(I)V");
    midRumble = (*env)->GetStaticMethodID(env, gBridge, "clRumble", "(III)V");
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        return JNI_ERR;
    }

    jbyteArray audio = (*env)->NewByteArray(env, AUDIO_MAX);
    gAudioArray = (jbyteArray)(*env)->NewGlobalRef(env, audio);
    return JNI_VERSION_1_6;
}

// --- Log di moonlight-common-c nel logcat

static void logMessage(const char* format, ...) {
    va_list va;
    va_start(va, format);
    __android_log_vprint(ANDROID_LOG_INFO, TAG, format, va);
    va_end(va);
}

// --- Video

static int drSetup(int videoFormat, int width, int height, int redrawRate, void* context, int drFlags) {
    (void)context;
    (void)drFlags;
    JNIEnv* env = getEnv();
    if (env == NULL) return -1;
    jint r = (*env)->CallStaticIntMethod(env, gBridge, midDrSetup, videoFormat, width, height, redrawRate);
    clearException(env);
    return r;
}

static void drStart(void) {
    JNIEnv* env = getEnv();
    if (env == NULL) return;
    (*env)->CallStaticVoidMethod(env, gBridge, midDrStart);
    clearException(env);
}

static void drStop(void) {
    JNIEnv* env = getEnv();
    if (env == NULL) return;
    (*env)->CallStaticVoidMethod(env, gBridge, midDrStop);
    clearException(env);
}

static void drCleanup(void) {
    JNIEnv* env = getEnv();
    if (env == NULL) return;
    (*env)->CallStaticVoidMethod(env, gBridge, midDrCleanup);
    clearException(env);
}

static int drSubmitDecodeUnit(PDECODE_UNIT du) {
    if (gVideoBuf == NULL) return DR_NEED_IDR;
    jlong off = 0;
    int configLen = 0;
    bool idr = du->frameType == FRAME_TYPE_IDR;
    // Prima SPS/PPS/VPS (solo nei fotogrammi chiave), poi l'immagine.
    if (idr) {
        for (PLENTRY e = du->bufferList; e != NULL; e = e->next) {
            if (e->bufferType == BUFFER_TYPE_PICDATA) continue;
            if (off + e->length > gVideoCap) return DR_NEED_IDR;
            memcpy(gVideoBuf + off, e->data, e->length);
            off += e->length;
        }
        configLen = (int)off;
    }
    for (PLENTRY e = du->bufferList; e != NULL; e = e->next) {
        if (idr && e->bufferType != BUFFER_TYPE_PICDATA) continue;
        if (off + e->length > gVideoCap) return DR_NEED_IDR;
        memcpy(gVideoBuf + off, e->data, e->length);
        off += e->length;
    }
    JNIEnv* env = getEnv();
    if (env == NULL) return DR_NEED_IDR;
    jint r = (*env)->CallStaticIntMethod(env, gBridge, midDrSubmit, configLen, (jint)off,
                                         du->frameNumber, du->frameType, (jlong)du->presentationTimeUs);
    if ((*env)->ExceptionCheck(env)) {
        clearException(env);
        return DR_NEED_IDR;
    }
    return r;
}

// --- Audio

static int arInit(int audioConfiguration, const POPUS_MULTISTREAM_CONFIGURATION cfg, void* context, int arFlags) {
    (void)audioConfiguration;
    (void)context;
    (void)arFlags;
    JNIEnv* env = getEnv();
    if (env == NULL) return -1;
    jint r = (*env)->CallStaticIntMethod(env, gBridge, midArInit, cfg->sampleRate, cfg->channelCount,
                                         cfg->streams, cfg->coupledStreams, cfg->samplesPerFrame);
    clearException(env);
    return r;
}

static void arStart(void) {
    JNIEnv* env = getEnv();
    if (env == NULL) return;
    (*env)->CallStaticVoidMethod(env, gBridge, midArStart);
    clearException(env);
}

static void arStop(void) {
    JNIEnv* env = getEnv();
    if (env == NULL) return;
    (*env)->CallStaticVoidMethod(env, gBridge, midArStop);
    clearException(env);
}

static void arCleanup(void) {
    JNIEnv* env = getEnv();
    if (env == NULL) return;
    (*env)->CallStaticVoidMethod(env, gBridge, midArCleanup);
    clearException(env);
}

static void arDecodeAndPlaySample(char* data, int length) {
    if (length <= 0 || length > AUDIO_MAX) return;
    JNIEnv* env = getEnv();
    if (env == NULL) return;
    (*env)->SetByteArrayRegion(env, gAudioArray, 0, length, (const jbyte*)data);
    (*env)->CallStaticVoidMethod(env, gBridge, midArPlay, gAudioArray, length);
    clearException(env);
}

// --- Stato della connessione

static void clStageStarting(int stage) {
    JNIEnv* env = getEnv();
    if (env == NULL) return;
    (*env)->CallStaticVoidMethod(env, gBridge, midStageStarting, stage);
    clearException(env);
}

static void clStageComplete(int stage) {
    (void)stage;
}

static void clStageFailed(int stage, int errorCode) {
    JNIEnv* env = getEnv();
    if (env == NULL) return;
    (*env)->CallStaticVoidMethod(env, gBridge, midStageFailed, stage, errorCode);
    clearException(env);
}

static void clConnectionStarted(void) {
    JNIEnv* env = getEnv();
    if (env == NULL) return;
    (*env)->CallStaticVoidMethod(env, gBridge, midConnStarted);
    clearException(env);
}

static void clConnectionTerminated(int errorCode) {
    JNIEnv* env = getEnv();
    if (env == NULL) return;
    (*env)->CallStaticVoidMethod(env, gBridge, midConnTerminated, errorCode);
    clearException(env);
}

static void clConnectionStatusUpdate(int status) {
    JNIEnv* env = getEnv();
    if (env == NULL) return;
    (*env)->CallStaticVoidMethod(env, gBridge, midConnStatus, status);
    clearException(env);
}

// Vibrazione chiesta dal gioco sul PC: motore a bassa e ad alta frequenza, 0..65535 (0 = ferma).
static void clRumble(unsigned short controllerNumber, unsigned short lowFreqMotor, unsigned short highFreqMotor) {
    JNIEnv* env = getEnv();
    if (env == NULL) return;
    (*env)->CallStaticVoidMethod(env, gBridge, midRumble, (jint)controllerNumber, (jint)lowFreqMotor, (jint)highFreqMotor);
    clearException(env);
}

// --- Metodi chiamati da Kotlin

static char* dupJString(JNIEnv* env, jstring s) {
    if (s == NULL) return NULL;
    const char* c = (*env)->GetStringUTFChars(env, s, NULL);
    char* copy = strdup(c);
    (*env)->ReleaseStringUTFChars(env, s, c);
    return copy;
}

static void freeStrings(void) {
    free(gAddress);
    free(gAppVersion);
    free(gGfeVersion);
    free(gRtspUrl);
    gAddress = gAppVersion = gGfeVersion = gRtspUrl = NULL;
}

JNIEXPORT void JNICALL
Java_it_brm4t_desktopmode_moonlight_MoonBridge_nativeSetVideoBuffer(JNIEnv* env, jclass cls, jobject buffer) {
    (void)cls;
    gVideoBuf = buffer != NULL ? (uint8_t*)(*env)->GetDirectBufferAddress(env, buffer) : NULL;
    gVideoCap = buffer != NULL ? (*env)->GetDirectBufferCapacity(env, buffer) : 0;
}

JNIEXPORT jint JNICALL
Java_it_brm4t_desktopmode_moonlight_MoonBridge_nativeStartConnection(
        JNIEnv* env, jclass cls,
        jstring address, jstring appVersion, jstring gfeVersion, jstring rtspSessionUrl, jint serverCodecModeSupport,
        jint width, jint height, jint fps, jint bitrate, jint packetSize, jint streamingRemotely,
        jint audioConfiguration, jint supportedVideoFormats, jint clientRefreshRateX100, jint encryptionFlags,
        jbyteArray riAesKey, jbyteArray riAesIv, jint videoCapabilities) {
    (void)cls;
    freeStrings();
    gAddress = dupJString(env, address);
    gAppVersion = dupJString(env, appVersion);
    gGfeVersion = dupJString(env, gfeVersion);
    gRtspUrl = dupJString(env, rtspSessionUrl);

    SERVER_INFORMATION serverInfo;
    LiInitializeServerInformation(&serverInfo);
    serverInfo.address = gAddress;
    serverInfo.serverInfoAppVersion = gAppVersion;
    serverInfo.serverInfoGfeVersion = gGfeVersion;
    serverInfo.rtspSessionUrl = gRtspUrl;
    serverInfo.serverCodecModeSupport = serverCodecModeSupport;

    STREAM_CONFIGURATION config;
    LiInitializeStreamConfiguration(&config);
    config.width = width;
    config.height = height;
    config.fps = fps;
    config.bitrate = bitrate;
    config.packetSize = packetSize;
    config.streamingRemotely = streamingRemotely;
    config.audioConfiguration = audioConfiguration;
    config.supportedVideoFormats = supportedVideoFormats;
    config.clientRefreshRateX100 = clientRefreshRateX100;
    config.encryptionFlags = encryptionFlags;
    config.colorSpace = COLORSPACE_REC_709;
    config.colorRange = COLOR_RANGE_LIMITED;
    (*env)->GetByteArrayRegion(env, riAesKey, 0, 16, (jbyte*)config.remoteInputAesKey);
    (*env)->GetByteArrayRegion(env, riAesIv, 0, 16, (jbyte*)config.remoteInputAesIv);

    CONNECTION_LISTENER_CALLBACKS cl;
    LiInitializeConnectionCallbacks(&cl);
    cl.stageStarting = clStageStarting;
    cl.stageComplete = clStageComplete;
    cl.stageFailed = clStageFailed;
    cl.connectionStarted = clConnectionStarted;
    cl.connectionTerminated = clConnectionTerminated;
    cl.connectionStatusUpdate = clConnectionStatusUpdate;
    cl.rumble = clRumble;

    DECODER_RENDERER_CALLBACKS dr;
    LiInitializeVideoCallbacks(&dr);
    dr.setup = drSetup;
    dr.start = drStart;
    dr.stop = drStop;
    dr.cleanup = drCleanup;
    dr.submitDecodeUnit = drSubmitDecodeUnit;
    dr.capabilities = videoCapabilities;

    AUDIO_RENDERER_CALLBACKS ar;
    LiInitializeAudioCallbacks(&ar);
    ar.init = arInit;
    ar.start = arStart;
    ar.stop = arStop;
    ar.cleanup = arCleanup;
    ar.decodeAndPlaySample = arDecodeAndPlaySample;
    ar.capabilities = CAPABILITY_SUPPORTS_ARBITRARY_AUDIO_DURATION;

    LiSetLoggingCallback(logMessage);
    return LiStartConnection(&serverInfo, &config, &cl, &dr, &ar, NULL, 0, NULL, 0);
}

JNIEXPORT void JNICALL
Java_it_brm4t_desktopmode_moonlight_MoonBridge_nativeStopConnection(JNIEnv* env, jclass cls) {
    (void)env;
    (void)cls;
    LiStopConnection();
}

JNIEXPORT void JNICALL
Java_it_brm4t_desktopmode_moonlight_MoonBridge_nativeInterruptConnection(JNIEnv* env, jclass cls) {
    (void)env;
    (void)cls;
    LiInterruptConnection();
}

JNIEXPORT jstring JNICALL
Java_it_brm4t_desktopmode_moonlight_MoonBridge_nativeStageName(JNIEnv* env, jclass cls, jint stage) {
    (void)cls;
    return (*env)->NewStringUTF(env, LiGetStageName(stage));
}

JNIEXPORT jstring JNICALL
Java_it_brm4t_desktopmode_moonlight_MoonBridge_nativeLaunchQueryParameters(JNIEnv* env, jclass cls) {
    (void)cls;
    return (*env)->NewStringUTF(env, LiGetLaunchUrlQueryParameters());
}

JNIEXPORT void JNICALL
Java_it_brm4t_desktopmode_moonlight_MoonBridge_nativeMousePosition(JNIEnv* env, jclass cls,
        jshort x, jshort y, jshort refWidth, jshort refHeight) {
    (void)env;
    (void)cls;
    LiSendMousePositionEvent(x, y, refWidth, refHeight);
}

JNIEXPORT void JNICALL
Java_it_brm4t_desktopmode_moonlight_MoonBridge_nativeMouseMove(JNIEnv* env, jclass cls, jshort dx, jshort dy) {
    (void)env;
    (void)cls;
    LiSendMouseMoveEvent(dx, dy);
}

JNIEXPORT void JNICALL
Java_it_brm4t_desktopmode_moonlight_MoonBridge_nativeMouseButton(JNIEnv* env, jclass cls, jbyte action, jint button) {
    (void)env;
    (void)cls;
    LiSendMouseButtonEvent((char)action, button);
}

JNIEXPORT void JNICALL
Java_it_brm4t_desktopmode_moonlight_MoonBridge_nativeScroll(JNIEnv* env, jclass cls, jshort amount) {
    (void)env;
    (void)cls;
    LiSendHighResScrollEvent(amount);
}

JNIEXPORT void JNICALL
Java_it_brm4t_desktopmode_moonlight_MoonBridge_nativeHScroll(JNIEnv* env, jclass cls, jshort amount) {
    (void)env;
    (void)cls;
    LiSendHighResHScrollEvent(amount);
}

JNIEXPORT void JNICALL
Java_it_brm4t_desktopmode_moonlight_MoonBridge_nativeKeyboard(JNIEnv* env, jclass cls,
        jshort keyCode, jbyte action, jbyte modifiers) {
    (void)env;
    (void)cls;
    LiSendKeyboardEvent(keyCode, (char)action, (char)modifiers);
}

JNIEXPORT void JNICALL
Java_it_brm4t_desktopmode_moonlight_MoonBridge_nativeControllerArrival(JNIEnv* env, jclass cls,
        jbyte controllerNumber, jshort activeMask, jbyte type, jint supportedButtons, jshort capabilities) {
    (void)env;
    (void)cls;
    LiSendControllerArrivalEvent((uint8_t)controllerNumber, (uint16_t)activeMask, (uint8_t)type,
                                 (uint32_t)supportedButtons, (uint16_t)capabilities);
}

JNIEXPORT void JNICALL
Java_it_brm4t_desktopmode_moonlight_MoonBridge_nativeController(JNIEnv* env, jclass cls,
        jbyte controllerNumber, jshort activeMask, jint buttons, jbyte leftTrigger, jbyte rightTrigger,
        jshort lsX, jshort lsY, jshort rsX, jshort rsY) {
    (void)env;
    (void)cls;
    LiSendMultiControllerEvent((uint8_t)controllerNumber, (uint16_t)activeMask, buttons,
                               (unsigned char)leftTrigger, (unsigned char)rightTrigger, lsX, lsY, rsX, rsY);
}

JNIEXPORT void JNICALL
Java_it_brm4t_desktopmode_moonlight_MoonBridge_nativeRequestIdr(JNIEnv* env, jclass cls) {
    (void)env;
    (void)cls;
    LiRequestIdrFrame();
}
