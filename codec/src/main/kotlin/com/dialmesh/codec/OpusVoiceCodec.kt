package com.dialmesh.codec

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Production Android implementation of [VoiceCodec] backed by official Xiph `libopus 1.5.2`
 * via [OpusNativeBridge].
 *
 * Thread-safe, idempotent on [close], and free of per-frame native heap allocations.
 */
class OpusVoiceCodec(
    override val config: OpusConfig = OpusConfig(),
) : VoiceCodec {

    private val encoderLock = ReentrantLock()
    private val decoderLock = ReentrantLock()
    private val closed = AtomicBoolean(false)

    private var encoderHandle: Long = 0L
    private var decoderHandle: Long = 0L

    @Volatile
    private var bitrateBps: Int = config.initialBitrateBps

    @Volatile
    private var expectedLossPercent: Int = config.expectedLossPercent

    @Volatile
    private var fecEnabled: Boolean = config.enableFec

    // Guarded by encoderLock for convenient single-allocation encode(ShortArray)
    private val encodeScratch = ByteArray(OpusConfig.MAX_OPUS_PACKET_BYTES)

    init {
        OpusNativeBridge.ensureLoaded()
        var createdEnc = 0L
        var createdDec = 0L
        try {
            createdEnc = OpusNativeBridge.nativeCreateEncoder(
                sampleRateHz = config.sampleRateHz,
                channels = config.channels,
                initialBitrateBps = config.initialBitrateBps,
                enableFec = config.enableFec,
                expectedLossPercent = config.expectedLossPercent,
                complexity = config.complexity,
                enableVbr = config.enableVbr,
                enableDtx = config.enableDtx,
            )
            if (createdEnc <= 0L) {
                throw OpusCodecException("Failed to create native Opus encoder")
            }
            createdDec = OpusNativeBridge.nativeCreateDecoder(
                sampleRateHz = config.sampleRateHz,
                channels = config.channels,
            )
            if (createdDec <= 0L) {
                throw OpusCodecException("Failed to create native Opus decoder")
            }
            encoderHandle = createdEnc
            decoderHandle = createdDec
        } catch (t: Throwable) {
            if (createdEnc > 0L) OpusNativeBridge.nativeDestroyEncoder(createdEnc)
            if (createdDec > 0L) OpusNativeBridge.nativeDestroyDecoder(createdDec)
            throw t
        }
    }

    override val codecName: String
        get() = "Opus (${OpusNativeBridge.nativeGetVersionString()})"

    override val currentBitrateBps: Int
        get() = bitrateBps

    override val currentExpectedLossPercent: Int
        get() = expectedLossPercent

    override val isFecEnabled: Boolean
        get() = fecEnabled

    override val isClosed: Boolean
        get() = closed.get()

    override fun encode(pcmFrame: ShortArray): ByteArray {
        require(pcmFrame.size == config.totalSamplesPerFrame) {
            "Expected ${config.totalSamplesPerFrame} PCM samples, got ${pcmFrame.size}"
        }
        return encoderLock.withLock {
            ensureOpenLocked(encoderHandle)
            val bytesWritten = OpusNativeBridge.nativeEncode(
                handle = encoderHandle,
                pcmInput = pcmFrame,
                pcmOffset = 0,
                frameSizeSamplesPerChannel = config.samplesPerChannel,
                encodedOutput = encodeScratch,
                outputOffset = 0,
                maxOutputBytes = encodeScratch.size,
            )
            checkOpusResult(bytesWritten, "opus_encode")
            encodeScratch.copyOfRange(0, bytesWritten)
        }
    }

    override fun encodeInto(
        pcmFrame: ShortArray,
        pcmOffset: Int,
        output: ByteArray,
        outputOffset: Int,
        maxOutputBytes: Int,
    ): Int {
        require(pcmOffset >= 0 && pcmOffset + config.totalSamplesPerFrame <= pcmFrame.size) {
            "pcmFrame slice [$pcmOffset, ${pcmOffset + config.totalSamplesPerFrame}) exceeds length ${pcmFrame.size}"
        }
        require(outputOffset >= 0 && maxOutputBytes > 0 && outputOffset + maxOutputBytes <= output.size) {
            "output slice [$outputOffset, ${outputOffset + maxOutputBytes}) exceeds length ${output.size}"
        }
        return encoderLock.withLock {
            ensureOpenLocked(encoderHandle)
            val bytesWritten = OpusNativeBridge.nativeEncode(
                handle = encoderHandle,
                pcmInput = pcmFrame,
                pcmOffset = pcmOffset,
                frameSizeSamplesPerChannel = config.samplesPerChannel,
                encodedOutput = output,
                outputOffset = outputOffset,
                maxOutputBytes = maxOutputBytes,
            )
            checkOpusResult(bytesWritten, "opus_encode")
            bytesWritten
        }
    }

    override fun decode(opusPacket: ByteArray): ShortArray {
        require(opusPacket.isNotEmpty()) { "opusPacket must not be empty for normal decode (use decodePlc for lost frames)" }
        val output = ShortArray(config.totalSamplesPerFrame)
        decodeInto(
            opusPacket = opusPacket,
            inputOffset = 0,
            inputLength = opusPacket.size,
            pcmOutput = output,
            pcmOffset = 0,
        )
        return output
    }

    override fun decodeInto(
        opusPacket: ByteArray,
        inputOffset: Int,
        inputLength: Int,
        pcmOutput: ShortArray,
        pcmOffset: Int,
    ): Int {
        require(inputOffset >= 0 && inputLength > 0 && inputOffset + inputLength <= opusPacket.size) {
            "Invalid opusPacket slice [$inputOffset, ${inputOffset + inputLength}) for size ${opusPacket.size}"
        }
        require(pcmOffset >= 0 && pcmOffset + config.totalSamplesPerFrame <= pcmOutput.size) {
            "pcmOutput slice exceeds size ${pcmOutput.size}"
        }
        return decoderLock.withLock {
            ensureOpenLocked(decoderHandle)
            val samplesDecoded = OpusNativeBridge.nativeDecode(
                handle = decoderHandle,
                opusInput = opusPacket,
                inputOffset = inputOffset,
                inputLength = inputLength,
                pcmOutput = pcmOutput,
                pcmOffset = pcmOffset,
                frameSizeSamplesPerChannel = config.samplesPerChannel,
                decodeFec = false,
            )
            checkOpusResult(samplesDecoded, "opus_decode")
            samplesDecoded
        }
    }

    override fun decodeFec(nextOpusPacket: ByteArray): ShortArray {
        require(nextOpusPacket.isNotEmpty()) { "nextOpusPacket must not be empty for FEC recovery" }
        val output = ShortArray(config.totalSamplesPerFrame)
        decodeFecInto(
            nextOpusPacket = nextOpusPacket,
            inputOffset = 0,
            inputLength = nextOpusPacket.size,
            pcmOutput = output,
            pcmOffset = 0,
        )
        return output
    }

    override fun decodeFecInto(
        nextOpusPacket: ByteArray,
        inputOffset: Int,
        inputLength: Int,
        pcmOutput: ShortArray,
        pcmOffset: Int,
    ): Int {
        require(inputOffset >= 0 && inputLength > 0 && inputOffset + inputLength <= nextOpusPacket.size) {
            "Invalid nextOpusPacket slice [$inputOffset, ${inputOffset + inputLength}) for size ${nextOpusPacket.size}"
        }
        require(pcmOffset >= 0 && pcmOffset + config.totalSamplesPerFrame <= pcmOutput.size) {
            "pcmOutput slice exceeds size ${pcmOutput.size}"
        }
        return decoderLock.withLock {
            ensureOpenLocked(decoderHandle)
            val samplesDecoded = OpusNativeBridge.nativeDecode(
                handle = decoderHandle,
                opusInput = nextOpusPacket,
                inputOffset = inputOffset,
                inputLength = inputLength,
                pcmOutput = pcmOutput,
                pcmOffset = pcmOffset,
                frameSizeSamplesPerChannel = config.samplesPerChannel,
                decodeFec = true,
            )
            checkOpusResult(samplesDecoded, "opus_decode(fec)")
            samplesDecoded
        }
    }

    override fun decodePlc(): ShortArray {
        val output = ShortArray(config.totalSamplesPerFrame)
        decodePlcInto(output, 0)
        return output
    }

    override fun decodePlcInto(pcmOutput: ShortArray, pcmOffset: Int): Int {
        require(pcmOffset >= 0 && pcmOffset + config.totalSamplesPerFrame <= pcmOutput.size) {
            "pcmOutput slice exceeds size ${pcmOutput.size}"
        }
        return decoderLock.withLock {
            ensureOpenLocked(decoderHandle)
            val samplesDecoded = OpusNativeBridge.nativeDecode(
                handle = decoderHandle,
                opusInput = null,
                inputOffset = 0,
                inputLength = 0,
                pcmOutput = pcmOutput,
                pcmOffset = pcmOffset,
                frameSizeSamplesPerChannel = config.samplesPerChannel,
                decodeFec = false,
            )
            checkOpusResult(samplesDecoded, "opus_decode(plc)")
            samplesDecoded
        }
    }

    override fun setBitrateBps(bitrateBps: Int) {
        val clamped = bitrateBps.coerceIn(OpusConfig.MIN_VOIP_BITRATE_BPS, OpusConfig.MAX_VOIP_BITRATE_BPS)
        encoderLock.withLock {
            ensureOpenLocked(encoderHandle)
            val err = OpusNativeBridge.nativeSetEncoderBitrate(encoderHandle, clamped)
            checkOpusResult(err, "OPUS_SET_BITRATE")
            this.bitrateBps = clamped
        }
    }

    override fun setExpectedLossPercent(lossPercent: Int) {
        val clamped = lossPercent.coerceIn(0, 100)
        encoderLock.withLock {
            ensureOpenLocked(encoderHandle)
            val err = OpusNativeBridge.nativeSetEncoderPacketLossPercent(encoderHandle, clamped)
            checkOpusResult(err, "OPUS_SET_PACKET_LOSS_PERC")
            this.expectedLossPercent = clamped
        }
    }

    override fun setFecEnabled(enabled: Boolean) {
        encoderLock.withLock {
            ensureOpenLocked(encoderHandle)
            val err = OpusNativeBridge.nativeSetEncoderFec(encoderHandle, enabled)
            checkOpusResult(err, "OPUS_SET_INBAND_FEC")
            this.fecEnabled = enabled
        }
    }

    override fun reset() {
        encoderLock.withLock {
            ensureOpenLocked(encoderHandle)
            val err = OpusNativeBridge.nativeResetEncoder(encoderHandle)
            checkOpusResult(err, "OPUS_RESET_STATE(encoder)")
        }
        decoderLock.withLock {
            ensureOpenLocked(decoderHandle)
            val err = OpusNativeBridge.nativeResetDecoder(decoderHandle)
            checkOpusResult(err, "OPUS_RESET_STATE(decoder)")
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        encoderLock.withLock {
            val h = encoderHandle
            encoderHandle = 0L
            if (h > 0L) {
                OpusNativeBridge.nativeDestroyEncoder(h)
            }
        }
        decoderLock.withLock {
            val h = decoderHandle
            decoderHandle = 0L
            if (h > 0L) {
                OpusNativeBridge.nativeDestroyDecoder(h)
            }
        }
    }

    private fun ensureOpenLocked(handle: Long) {
        if (closed.get() || handle <= 0L) {
            throw IllegalStateException("OpusVoiceCodec has already been closed")
        }
    }

    private fun checkOpusResult(result: Int, operation: String) {
        if (result < 0) {
            val reason = OpusNativeBridge.nativeGetErrorString(result)
            throw OpusCodecException("$operation failed ($result): $reason", errorCode = result)
        }
    }
}
