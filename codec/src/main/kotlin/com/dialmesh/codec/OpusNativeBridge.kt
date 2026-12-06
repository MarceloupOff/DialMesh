package com.dialmesh.codec

/**
 * Low-level JNI bridge to official Xiph `libopus 1.5.2` (`libdialmesh_opus.so`).
 *
 * Safely handles class loading in host JVM unit-test environments where Android ELF `.so`
 * binaries cannot be loaded, exposing [isNativeAvailable] and [loadError].
 */
object OpusNativeBridge {
    private val loadThrowable: Throwable? = try {
        System.loadLibrary("dialmesh_opus")
        null
    } catch (err: UnsatisfiedLinkError) {
        err
    } catch (err: SecurityException) {
        err
    }

    val isNativeAvailable: Boolean
        get() = loadThrowable == null

    val loadError: Throwable?
        get() = loadThrowable

    fun ensureLoaded() {
        loadThrowable?.let { cause ->
            throw UnsatisfiedLinkError(
                "libdialmesh_opus.so is not loaded in this runtime (${cause.message})"
            ).apply { initCause(cause) }
        }
    }

    @JvmStatic
    external fun nativeGetVersionString(): String

    @JvmStatic
    external fun nativeGetErrorString(errorCode: Int): String

    @JvmStatic
    external fun nativeCreateEncoder(
        sampleRateHz: Int,
        channels: Int,
        initialBitrateBps: Int,
        enableFec: Boolean,
        expectedLossPercent: Int,
        complexity: Int,
        enableVbr: Boolean,
        enableDtx: Boolean,
    ): Long

    @JvmStatic
    external fun nativeEncode(
        handle: Long,
        pcmInput: ShortArray,
        pcmOffset: Int,
        frameSizeSamplesPerChannel: Int,
        encodedOutput: ByteArray,
        outputOffset: Int,
        maxOutputBytes: Int,
    ): Int

    @JvmStatic
    external fun nativeSetEncoderBitrate(handle: Long, bitrateBps: Int): Int

    @JvmStatic
    external fun nativeGetEncoderBitrate(handle: Long): Int

    @JvmStatic
    external fun nativeSetEncoderPacketLossPercent(handle: Long, lossPercent: Int): Int

    @JvmStatic
    external fun nativeSetEncoderFec(handle: Long, enableFec: Boolean): Int

    @JvmStatic
    external fun nativeSetEncoderComplexity(handle: Long, complexity: Int): Int

    @JvmStatic
    external fun nativeResetEncoder(handle: Long): Int

    @JvmStatic
    external fun nativeDestroyEncoder(handle: Long)

    @JvmStatic
    external fun nativeCreateDecoder(sampleRateHz: Int, channels: Int): Long

    @JvmStatic
    external fun nativeDecode(
        handle: Long,
        opusInput: ByteArray?,
        inputOffset: Int,
        inputLength: Int,
        pcmOutput: ShortArray,
        pcmOffset: Int,
        frameSizeSamplesPerChannel: Int,
        decodeFec: Boolean,
    ): Int

    @JvmStatic
    external fun nativeResetDecoder(handle: Long): Int

    @JvmStatic
    external fun nativeDestroyDecoder(handle: Long)
}
