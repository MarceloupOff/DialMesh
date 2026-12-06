#include <jni.h>
#include <opus.h>

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <unordered_map>

namespace {

constexpr int kMaxChannels = 2;
constexpr int kMaxFrameSamplesPerChannel = 5760; // 120 ms at 48 kHz
constexpr int kMaxOpusPacketBytes = 4000;

struct EncoderContext {
    std::mutex mutex;
    OpusEncoder* encoder = nullptr;
    int sampleRateHz = 16000;
    int channels = 1;

    ~EncoderContext() {
        if (encoder != nullptr) {
            opus_encoder_destroy(encoder);
            encoder = nullptr;
        }
    }
};

struct DecoderContext {
    std::mutex mutex;
    OpusDecoder* decoder = nullptr;
    int sampleRateHz = 16000;
    int channels = 1;

    ~DecoderContext() {
        if (decoder != nullptr) {
            opus_decoder_destroy(decoder);
            decoder = nullptr;
        }
    }
};

std::mutex g_registryMutex;
std::atomic<jlong> g_nextHandle{1};
std::unordered_map<jlong, std::shared_ptr<EncoderContext>> g_encoders;
std::unordered_map<jlong, std::shared_ptr<DecoderContext>> g_decoders;

void throwJavaException(JNIEnv* env, const char* className, const char* message) {
    if (env->ExceptionCheck()) {
        return;
    }
    jclass exClass = env->FindClass(className);
    if (exClass != nullptr) {
        env->ThrowNew(exClass, message != nullptr ? message : "Unknown native codec error");
        env->DeleteLocalRef(exClass);
    }
}

void throwIllegalArg(JNIEnv* env, const char* message) {
    throwJavaException(env, "java/lang/IllegalArgumentException", message);
}

void throwIllegalState(JNIEnv* env, const char* message) {
    throwJavaException(env, "java/lang/IllegalStateException", message);
}

bool isValidSampleRate(jint sampleRateHz) {
    return sampleRateHz == 8000 ||
           sampleRateHz == 12000 ||
           sampleRateHz == 16000 ||
           sampleRateHz == 24000 ||
           sampleRateHz == 48000;
}

bool isValidFrameSize(int sampleRateHz, jint frameSamples) {
    // Opus supports 2.5, 5, 10, 20, 40, and 60 ms frame sizes for encoding
    return frameSamples == sampleRateHz / 400 ||
           frameSamples == sampleRateHz / 200 ||
           frameSamples == sampleRateHz / 100 ||
           frameSamples == sampleRateHz / 50 ||
           frameSamples == sampleRateHz / 25 ||
           frameSamples == (sampleRateHz * 3) / 50;
}

bool isValidDecodeFrameSize(int sampleRateHz, jint frameSamples) {
    // Multiple of 2.5 ms up to 120 ms
    const int step = sampleRateHz / 400;
    return step > 0 &&
           frameSamples >= step &&
           frameSamples <= (sampleRateHz * 6) / 50 &&
           (frameSamples % step == 0);
}

std::shared_ptr<EncoderContext> lookupEncoder(jlong handle) {
    if (handle <= 0) {
        return nullptr;
    }
    std::lock_guard<std::mutex> lock(g_registryMutex);
    auto it = g_encoders.find(handle);
    return (it != g_encoders.end()) ? it->second : nullptr;
}

std::shared_ptr<DecoderContext> lookupDecoder(jlong handle) {
    if (handle <= 0) {
        return nullptr;
    }
    std::lock_guard<std::mutex> lock(g_registryMutex);
    auto it = g_decoders.find(handle);
    return (it != g_decoders.end()) ? it->second : nullptr;
}

} // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_dialmesh_codec_OpusNativeBridge_nativeGetVersionString(
    JNIEnv* env,
    jclass /* clazz */
) {
    const char* version = opus_get_version_string();
    return env->NewStringUTF(version != nullptr ? version : "unknown");
}

JNIEXPORT jstring JNICALL
Java_com_dialmesh_codec_OpusNativeBridge_nativeGetErrorString(
    JNIEnv* env,
    jclass /* clazz */,
    jint errorCode
) {
    const char* err = opus_strerror(static_cast<int>(errorCode));
    return env->NewStringUTF(err != nullptr ? err : "unknown error");
}

JNIEXPORT jlong JNICALL
Java_com_dialmesh_codec_OpusNativeBridge_nativeCreateEncoder(
    JNIEnv* env,
    jclass /* clazz */,
    jint sampleRateHz,
    jint channels,
    jint initialBitrateBps,
    jboolean enableFec,
    jint expectedLossPercent,
    jint complexity,
    jboolean enableVbr,
    jboolean enableDtx
) {
    if (!isValidSampleRate(sampleRateHz)) {
        throwIllegalArg(env, "Unsupported Opus sample rate (must be 8000, 12000, 16000, 24000, or 48000 Hz)");
        return 0;
    }
    if (channels < 1 || channels > kMaxChannels) {
        throwIllegalArg(env, "Unsupported Opus channel count (must be 1 or 2)");
        return 0;
    }
    if (initialBitrateBps < 6000 || initialBitrateBps > 510000) {
        throwIllegalArg(env, "Opus initialBitrateBps out of valid range [6000, 510000]");
        return 0;
    }

    int error = OPUS_OK;
    OpusEncoder* rawEncoder = opus_encoder_create(
        static_cast<opus_int32>(sampleRateHz),
        static_cast<int>(channels),
        OPUS_APPLICATION_VOIP,
        &error
    );
    if (error != OPUS_OK || rawEncoder == nullptr) {
        throwIllegalState(env, opus_strerror(error));
        return 0;
    }

    auto ctx = std::make_shared<EncoderContext>();
    ctx->encoder = rawEncoder;
    ctx->sampleRateHz = static_cast<int>(sampleRateHz);
    ctx->channels = static_cast<int>(channels);

    const int clampedLoss = std::clamp(static_cast<int>(expectedLossPercent), 0, 100);
    const int clampedComplexity = std::clamp(static_cast<int>(complexity), 0, 10);

    int ctlErr = opus_encoder_ctl(rawEncoder, OPUS_SET_SIGNAL(OPUS_SIGNAL_VOICE));
    if (ctlErr == OPUS_OK) {
        ctlErr = opus_encoder_ctl(rawEncoder, OPUS_SET_BITRATE(static_cast<opus_int32>(initialBitrateBps)));
    }
    if (ctlErr == OPUS_OK) {
        ctlErr = opus_encoder_ctl(rawEncoder, OPUS_SET_VBR(enableVbr == JNI_TRUE ? 1 : 0));
    }
    if (ctlErr == OPUS_OK) {
        ctlErr = opus_encoder_ctl(rawEncoder, OPUS_SET_INBAND_FEC(enableFec == JNI_TRUE ? 1 : 0));
    }
    if (ctlErr == OPUS_OK) {
        ctlErr = opus_encoder_ctl(rawEncoder, OPUS_SET_PACKET_LOSS_PERC(clampedLoss));
    }
    if (ctlErr == OPUS_OK) {
        ctlErr = opus_encoder_ctl(rawEncoder, OPUS_SET_COMPLEXITY(clampedComplexity));
    }
    if (ctlErr == OPUS_OK) {
        ctlErr = opus_encoder_ctl(rawEncoder, OPUS_SET_DTX(enableDtx == JNI_TRUE ? 1 : 0));
    }

    if (ctlErr != OPUS_OK) {
        throwIllegalArg(env, opus_strerror(ctlErr));
        return 0;
    }

    const jlong handle = g_nextHandle.fetch_add(1, std::memory_order_relaxed);
    {
        std::lock_guard<std::mutex> lock(g_registryMutex);
        g_encoders.emplace(handle, std::move(ctx));
    }
    return handle;
}

JNIEXPORT jint JNICALL
Java_com_dialmesh_codec_OpusNativeBridge_nativeEncode(
    JNIEnv* env,
    jclass /* clazz */,
    jlong handle,
    jshortArray pcmInput,
    jint pcmOffset,
    jint frameSizeSamplesPerChannel,
    jbyteArray encodedOutput,
    jint outputOffset,
    jint maxOutputBytes
) {
    auto ctx = lookupEncoder(handle);
    if (!ctx) {
        throwIllegalState(env, "Opus encoder handle is invalid or already closed");
        return OPUS_INVALID_STATE;
    }
    if (pcmInput == nullptr || encodedOutput == nullptr) {
        throwIllegalArg(env, "pcmInput and encodedOutput must not be null");
        return OPUS_BAD_ARG;
    }
    if (!isValidFrameSize(ctx->sampleRateHz, frameSizeSamplesPerChannel)) {
        throwIllegalArg(env, "Invalid Opus encode frame size for configured sample rate");
        return OPUS_BAD_ARG;
    }

    const jint totalSamples = frameSizeSamplesPerChannel * ctx->channels;
    const jsize pcmLength = env->GetArrayLength(pcmInput);
    if (pcmOffset < 0 || totalSamples <= 0 || pcmOffset > pcmLength - totalSamples) {
        throwIllegalArg(env, "pcmInput bounds exceeded for requested frame size");
        return OPUS_BAD_ARG;
    }

    const jsize outLength = env->GetArrayLength(encodedOutput);
    if (outputOffset < 0 || maxOutputBytes <= 0 || outputOffset > outLength - maxOutputBytes) {
        throwIllegalArg(env, "encodedOutput bounds exceeded for maxOutputBytes");
        return OPUS_BAD_ARG;
    }

    opus_int16 pcmBuffer[kMaxFrameSamplesPerChannel * kMaxChannels];
    unsigned char encodedBuffer[kMaxOpusPacketBytes];

    env->GetShortArrayRegion(
        pcmInput,
        pcmOffset,
        totalSamples,
        reinterpret_cast<jshort*>(pcmBuffer)
    );
    if (env->ExceptionCheck()) {
        return OPUS_BAD_ARG;
    }

    const opus_int32 cappedMaxBytes = std::min<opus_int32>(
        static_cast<opus_int32>(maxOutputBytes),
        kMaxOpusPacketBytes
    );

    opus_int32 encodedBytes = 0;
    {
        std::lock_guard<std::mutex> lock(ctx->mutex);
        if (ctx->encoder == nullptr) {
            throwIllegalState(env, "Opus encoder has been destroyed");
            return OPUS_INVALID_STATE;
        }
        encodedBytes = opus_encode(
            ctx->encoder,
            pcmBuffer,
            static_cast<int>(frameSizeSamplesPerChannel),
            encodedBuffer,
            cappedMaxBytes
        );
    }

    if (encodedBytes < 0) {
        return static_cast<jint>(encodedBytes);
    }

    env->SetByteArrayRegion(
        encodedOutput,
        outputOffset,
        static_cast<jsize>(encodedBytes),
        reinterpret_cast<const jbyte*>(encodedBuffer)
    );
    if (env->ExceptionCheck()) {
        return OPUS_INTERNAL_ERROR;
    }

    return static_cast<jint>(encodedBytes);
}

JNIEXPORT jint JNICALL
Java_com_dialmesh_codec_OpusNativeBridge_nativeSetEncoderBitrate(
    JNIEnv* env,
    jclass /* clazz */,
    jlong handle,
    jint bitrateBps
) {
    auto ctx = lookupEncoder(handle);
    if (!ctx) {
        throwIllegalState(env, "Opus encoder handle is invalid or already closed");
        return OPUS_INVALID_STATE;
    }
    if (bitrateBps < 6000 || bitrateBps > 510000) {
        throwIllegalArg(env, "Opus bitrateBps out of valid range [6000, 510000]");
        return OPUS_BAD_ARG;
    }
    std::lock_guard<std::mutex> lock(ctx->mutex);
    return static_cast<jint>(
        opus_encoder_ctl(ctx->encoder, OPUS_SET_BITRATE(static_cast<opus_int32>(bitrateBps)))
    );
}

JNIEXPORT jint JNICALL
Java_com_dialmesh_codec_OpusNativeBridge_nativeGetEncoderBitrate(
    JNIEnv* env,
    jclass /* clazz */,
    jlong handle
) {
    auto ctx = lookupEncoder(handle);
    if (!ctx) {
        throwIllegalState(env, "Opus encoder handle is invalid or already closed");
        return OPUS_INVALID_STATE;
    }
    opus_int32 bitrate = 0;
    std::lock_guard<std::mutex> lock(ctx->mutex);
    const int err = opus_encoder_ctl(ctx->encoder, OPUS_GET_BITRATE(&bitrate));
    if (err != OPUS_OK) {
        return static_cast<jint>(err);
    }
    return static_cast<jint>(bitrate);
}

JNIEXPORT jint JNICALL
Java_com_dialmesh_codec_OpusNativeBridge_nativeSetEncoderPacketLossPercent(
    JNIEnv* env,
    jclass /* clazz */,
    jlong handle,
    jint lossPercent
) {
    auto ctx = lookupEncoder(handle);
    if (!ctx) {
        throwIllegalState(env, "Opus encoder handle is invalid or already closed");
        return OPUS_INVALID_STATE;
    }
    const int clamped = std::clamp(static_cast<int>(lossPercent), 0, 100);
    std::lock_guard<std::mutex> lock(ctx->mutex);
    return static_cast<jint>(opus_encoder_ctl(ctx->encoder, OPUS_SET_PACKET_LOSS_PERC(clamped)));
}

JNIEXPORT jint JNICALL
Java_com_dialmesh_codec_OpusNativeBridge_nativeSetEncoderFec(
    JNIEnv* env,
    jclass /* clazz */,
    jlong handle,
    jboolean enableFec
) {
    auto ctx = lookupEncoder(handle);
    if (!ctx) {
        throwIllegalState(env, "Opus encoder handle is invalid or already closed");
        return OPUS_INVALID_STATE;
    }
    std::lock_guard<std::mutex> lock(ctx->mutex);
    return static_cast<jint>(
        opus_encoder_ctl(ctx->encoder, OPUS_SET_INBAND_FEC(enableFec == JNI_TRUE ? 1 : 0))
    );
}

JNIEXPORT jint JNICALL
Java_com_dialmesh_codec_OpusNativeBridge_nativeSetEncoderComplexity(
    JNIEnv* env,
    jclass /* clazz */,
    jlong handle,
    jint complexity
) {
    auto ctx = lookupEncoder(handle);
    if (!ctx) {
        throwIllegalState(env, "Opus encoder handle is invalid or already closed");
        return OPUS_INVALID_STATE;
    }
    const int clamped = std::clamp(static_cast<int>(complexity), 0, 10);
    std::lock_guard<std::mutex> lock(ctx->mutex);
    return static_cast<jint>(opus_encoder_ctl(ctx->encoder, OPUS_SET_COMPLEXITY(clamped)));
}

JNIEXPORT jint JNICALL
Java_com_dialmesh_codec_OpusNativeBridge_nativeResetEncoder(
    JNIEnv* env,
    jclass /* clazz */,
    jlong handle
) {
    auto ctx = lookupEncoder(handle);
    if (!ctx) {
        throwIllegalState(env, "Opus encoder handle is invalid or already closed");
        return OPUS_INVALID_STATE;
    }
    std::lock_guard<std::mutex> lock(ctx->mutex);
    return static_cast<jint>(opus_encoder_ctl(ctx->encoder, OPUS_RESET_STATE));
}

JNIEXPORT void JNICALL
Java_com_dialmesh_codec_OpusNativeBridge_nativeDestroyEncoder(
    JNIEnv* /* env */,
    jclass /* clazz */,
    jlong handle
) {
    if (handle <= 0) {
        return;
    }
    std::shared_ptr<EncoderContext> removed;
    {
        std::lock_guard<std::mutex> lock(g_registryMutex);
        auto it = g_encoders.find(handle);
        if (it != g_encoders.end()) {
            removed = std::move(it->second);
            g_encoders.erase(it);
        }
    }
    // `removed` drops out of scope outside g_registryMutex, destroying OpusEncoder safely.
}

JNIEXPORT jlong JNICALL
Java_com_dialmesh_codec_OpusNativeBridge_nativeCreateDecoder(
    JNIEnv* env,
    jclass /* clazz */,
    jint sampleRateHz,
    jint channels
) {
    if (!isValidSampleRate(sampleRateHz)) {
        throwIllegalArg(env, "Unsupported Opus sample rate (must be 8000, 12000, 16000, 24000, or 48000 Hz)");
        return 0;
    }
    if (channels < 1 || channels > kMaxChannels) {
        throwIllegalArg(env, "Unsupported Opus channel count (must be 1 or 2)");
        return 0;
    }

    int error = OPUS_OK;
    OpusDecoder* rawDecoder = opus_decoder_create(
        static_cast<opus_int32>(sampleRateHz),
        static_cast<int>(channels),
        &error
    );
    if (error != OPUS_OK || rawDecoder == nullptr) {
        throwIllegalState(env, opus_strerror(error));
        return 0;
    }

    auto ctx = std::make_shared<DecoderContext>();
    ctx->decoder = rawDecoder;
    ctx->sampleRateHz = static_cast<int>(sampleRateHz);
    ctx->channels = static_cast<int>(channels);

    const jlong handle = g_nextHandle.fetch_add(1, std::memory_order_relaxed);
    {
        std::lock_guard<std::mutex> lock(g_registryMutex);
        g_decoders.emplace(handle, std::move(ctx));
    }
    return handle;
}

JNIEXPORT jint JNICALL
Java_com_dialmesh_codec_OpusNativeBridge_nativeDecode(
    JNIEnv* env,
    jclass /* clazz */,
    jlong handle,
    jbyteArray opusInput,
    jint inputOffset,
    jint inputLength,
    jshortArray pcmOutput,
    jint pcmOffset,
    jint frameSizeSamplesPerChannel,
    jboolean decodeFec
) {
    auto ctx = lookupDecoder(handle);
    if (!ctx) {
        throwIllegalState(env, "Opus decoder handle is invalid or already closed");
        return OPUS_INVALID_STATE;
    }
    if (pcmOutput == nullptr) {
        throwIllegalArg(env, "pcmOutput must not be null");
        return OPUS_BAD_ARG;
    }
    if (!isValidDecodeFrameSize(ctx->sampleRateHz, frameSizeSamplesPerChannel) ||
        frameSizeSamplesPerChannel > kMaxFrameSamplesPerChannel) {
        throwIllegalArg(env, "Invalid Opus decode frame size for configured sample rate");
        return OPUS_BAD_ARG;
    }

    const jint totalOutputSamples = frameSizeSamplesPerChannel * ctx->channels;
    const jsize pcmArrayLen = env->GetArrayLength(pcmOutput);
    if (pcmOffset < 0 || totalOutputSamples <= 0 || pcmOffset > pcmArrayLen - totalOutputSamples) {
        throwIllegalArg(env, "pcmOutput bounds exceeded for requested frame size");
        return OPUS_BAD_ARG;
    }

    unsigned char inputBuffer[kMaxOpusPacketBytes];
    const unsigned char* inputPtr = nullptr;
    opus_int32 packetLen = 0;

    if (opusInput != nullptr && inputLength > 0) {
        if (inputOffset < 0 || inputLength > kMaxOpusPacketBytes) {
            throwIllegalArg(env, "opusInput offset/length out of valid bounds");
            return OPUS_BAD_ARG;
        }
        const jsize inArrayLen = env->GetArrayLength(opusInput);
        if (inputOffset > inArrayLen - inputLength) {
            throwIllegalArg(env, "opusInput bounds exceeded");
            return OPUS_BAD_ARG;
        }
        env->GetByteArrayRegion(
            opusInput,
            inputOffset,
            inputLength,
            reinterpret_cast<jbyte*>(inputBuffer)
        );
        if (env->ExceptionCheck()) {
            return OPUS_BAD_ARG;
        }
        inputPtr = inputBuffer;
        packetLen = static_cast<opus_int32>(inputLength);
    } else if (inputLength < 0) {
        throwIllegalArg(env, "inputLength must not be negative");
        return OPUS_BAD_ARG;
    }

    opus_int16 pcmBuffer[kMaxFrameSamplesPerChannel * kMaxChannels];
    int decodedSamplesPerChannel = 0;
    {
        std::lock_guard<std::mutex> lock(ctx->mutex);
        if (ctx->decoder == nullptr) {
            throwIllegalState(env, "Opus decoder has been destroyed");
            return OPUS_INVALID_STATE;
        }
        // When inputPtr == nullptr, libopus executes Packet Loss Concealment (PLC).
        // When decodeFec == 1 and inputPtr != nullptr, libopus decodes LBRR/in-band FEC from packet N+1.
        const int fecFlag = (inputPtr != nullptr && decodeFec == JNI_TRUE) ? 1 : 0;
        decodedSamplesPerChannel = opus_decode(
            ctx->decoder,
            inputPtr,
            packetLen,
            pcmBuffer,
            static_cast<int>(frameSizeSamplesPerChannel),
            fecFlag
        );
    }

    if (decodedSamplesPerChannel < 0) {
        return static_cast<jint>(decodedSamplesPerChannel);
    }

    const jsize samplesToWrite = static_cast<jsize>(decodedSamplesPerChannel * ctx->channels);
    env->SetShortArrayRegion(
        pcmOutput,
        pcmOffset,
        samplesToWrite,
        reinterpret_cast<const jshort*>(pcmBuffer)
    );
    if (env->ExceptionCheck()) {
        return OPUS_INTERNAL_ERROR;
    }

    return static_cast<jint>(decodedSamplesPerChannel);
}

JNIEXPORT jint JNICALL
Java_com_dialmesh_codec_OpusNativeBridge_nativeResetDecoder(
    JNIEnv* env,
    jclass /* clazz */,
    jlong handle
) {
    auto ctx = lookupDecoder(handle);
    if (!ctx) {
        throwIllegalState(env, "Opus decoder handle is invalid or already closed");
        return OPUS_INVALID_STATE;
    }
    std::lock_guard<std::mutex> lock(ctx->mutex);
    return static_cast<jint>(opus_decoder_ctl(ctx->decoder, OPUS_RESET_STATE));
}

JNIEXPORT void JNICALL
Java_com_dialmesh_codec_OpusNativeBridge_nativeDestroyDecoder(
    JNIEnv* /* env */,
    jclass /* clazz */,
    jlong handle
) {
    if (handle <= 0) {
        return;
    }
    std::shared_ptr<DecoderContext> removed;
    {
        std::lock_guard<std::mutex> lock(g_registryMutex);
        auto it = g_decoders.find(handle);
        if (it != g_decoders.end()) {
            removed = std::move(it->second);
            g_decoders.erase(it);
        }
    }
}

} // extern "C"
