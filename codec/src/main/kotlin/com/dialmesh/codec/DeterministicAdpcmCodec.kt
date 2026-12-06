package com.dialmesh.codec

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-Kotlin deterministic IMA-ADPCM + LBRR/FEC speech codec implementing [VoiceCodec]
 * for host JVM unit and integration tests where Android ELF `.so` libraries cannot run.
 *
 * Faithful behavioral properties matching [OpusVoiceCodec]:
 * - Compresses 20 ms 16 kHz frames (640 PCM bytes) into compact VoIP packets (~46..170 bytes
 *   scaled by target bitrate and FEC setting),
 * - Embeds sub-sampled LBRR redundancy of frame `N` inside frame `N + 1` when [isFecEnabled]
 *   is active so [decodeFec] genuinely recovers missing frame `N` from packet `N + 1`,
 * - Generates smooth attenuated waveform continuation on [decodePlc] instead of hard clicks,
 * - Enforces exact frame lengths, bounds checks, thread-safety, and idempotent [close] semantics.
 */
class DeterministicAdpcmCodec(
    override val config: OpusConfig = OpusConfig(),
) : VoiceCodec {

    private val lock = ReentrantLock()
    private val closed = AtomicBoolean(false)

    @Volatile
    private var bitrateBps: Int = config.initialBitrateBps

    @Volatile
    private var expectedLossPercent: Int = config.expectedLossPercent

    @Volatile
    private var fecEnabled: Boolean = config.enableFec

    // Encoder state
    private var encPredictor: Int = 0
    private var encStepIndex: Int = 0
    private var previousEncodedSummary: ByteArray? = null

    // Decoder state
    private var lastDecodedFrame = ShortArray(config.totalSamplesPerFrame)
    private var consecutivePlcCount: Int = 0

    override val codecName: String = "DeterministicAdpcmTestCodec"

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
        val scratch = ByteArray(OpusConfig.MAX_OPUS_PACKET_BYTES)
        val written = encodeInto(pcmFrame, 0, scratch, 0, scratch.size)
        return scratch.copyOfRange(0, written)
    }

    override fun encodeInto(
        pcmFrame: ShortArray,
        pcmOffset: Int,
        output: ByteArray,
        outputOffset: Int,
        maxOutputBytes: Int,
    ): Int = lock.withLock {
        ensureOpen()
        require(pcmOffset >= 0 && pcmOffset + config.totalSamplesPerFrame <= pcmFrame.size) {
            "pcmFrame slice [$pcmOffset, ${pcmOffset + config.totalSamplesPerFrame}) exceeds size ${pcmFrame.size}"
        }
        require(outputOffset >= 0 && maxOutputBytes > 0 && outputOffset + maxOutputBytes <= output.size) {
            "output slice [$outputOffset, ${outputOffset + maxOutputBytes}) exceeds size ${output.size}"
        }

        // Subsample factor adapts packet byte size realistically to target bitrate:
        // >= 24 kbps -> 1x (full 4-bit IMA-ADPCM), 14..23 kbps -> 2x (~84B), < 14 kbps -> 4x (~44B)
        val stride = when {
            bitrateBps >= 24_000 -> 1
            bitrateBps >= 14_000 -> 2
            else -> 4
        }
        val codedSamples = (config.totalSamplesPerFrame + stride - 1) / stride
        val adpcmBytesLen = (codedSamples + 1) / 2

        val includeFec = fecEnabled && previousEncodedSummary != null
        val fecBytes = if (includeFec) previousEncodedSummary!! else EmptyByteArray
        val totalLen = HEADER_BYTES + adpcmBytesLen + (if (includeFec) 2 + fecBytes.size else 0)
        if (totalLen > maxOutputBytes) {
            throw OpusCodecException("Output buffer too small: need $totalLen bytes, max=$maxOutputBytes", errorCode = -2)
        }

        val initPredictor = pcmFrame[pcmOffset].toInt()
        encPredictor = initPredictor
        val initStepIdx = encStepIndex.coerceIn(0, STEP_TABLE.lastIndex)

        var cursor = outputOffset
        output[cursor++] = MAGIC_BYTE
        output[cursor++] = ((stride and 0x07) or (if (includeFec) FLAG_HAS_FEC else 0)).toByte()
        output[cursor++] = (initPredictor shr 8).toByte()
        output[cursor++] = (initPredictor and 0xFF).toByte()
        output[cursor++] = initStepIdx.toByte()
        output[cursor++] = (codedSamples shr 8).toByte()
        output[cursor++] = (codedSamples and 0xFF).toByte()

        var highNibble = true
        var packedByte = 0
        for (i in 0 until codedSamples) {
            val sampleIdx = min(pcmOffset + i * stride, pcmOffset + config.totalSamplesPerFrame - 1)
            val nibble = encodeAdpcmSample(pcmFrame[sampleIdx].toInt())
            if (highNibble) {
                packedByte = (nibble and 0x0F) shl 4
                highNibble = false
            } else {
                packedByte = packedByte or (nibble and 0x0F)
                output[cursor++] = packedByte.toByte()
                highNibble = true
            }
        }
        if (!highNibble) {
            output[cursor++] = packedByte.toByte()
        }

        // Build compact 4x-decimated LBRR summary of THIS frame for the NEXT packet's FEC trailer
        previousEncodedSummary = buildFecSummary(pcmFrame, pcmOffset, config.totalSamplesPerFrame)

        if (includeFec) {
            output[cursor++] = (fecBytes.size shr 8).toByte()
            output[cursor++] = (fecBytes.size and 0xFF).toByte()
            System.arraycopy(fecBytes, 0, output, cursor, fecBytes.size)
            cursor += fecBytes.size
        }

        cursor - outputOffset
    }

    override fun decode(opusPacket: ByteArray): ShortArray {
        require(opusPacket.isNotEmpty()) { "opusPacket must not be empty" }
        val out = ShortArray(config.totalSamplesPerFrame)
        decodeInto(opusPacket, 0, opusPacket.size, out, 0)
        return out
    }

    override fun decodeInto(
        opusPacket: ByteArray,
        inputOffset: Int,
        inputLength: Int,
        pcmOutput: ShortArray,
        pcmOffset: Int,
    ): Int = lock.withLock {
        ensureOpen()
        validateDecodeBounds(opusPacket, inputOffset, inputLength, pcmOutput, pcmOffset)

        val magic = opusPacket[inputOffset]
        if (magic != MAGIC_BYTE || inputLength < HEADER_BYTES) {
            throw OpusCodecException("Corrupted or invalid voice packet", errorCode = -4)
        }

        val flags = opusPacket[inputOffset + 1].toInt() and 0xFF
        val stride = (flags and 0x07).coerceAtLeast(1)
        var predictor = ((opusPacket[inputOffset + 2].toInt() shl 8) or
            (opusPacket[inputOffset + 3].toInt() and 0xFF)).toShort().toInt()
        var stepIdx = (opusPacket[inputOffset + 4].toInt() and 0xFF).coerceIn(0, STEP_TABLE.lastIndex)
        val codedSamples = ((opusPacket[inputOffset + 5].toInt() and 0xFF) shl 8) or
            (opusPacket[inputOffset + 6].toInt() and 0xFF)
        val adpcmBytesLen = (codedSamples + 1) / 2
        if (HEADER_BYTES + adpcmBytesLen > inputLength || codedSamples <= 0) {
            throw OpusCodecException("Truncated voice packet payload", errorCode = -4)
        }

        val decodedKeypoints = ShortArray(codedSamples)
        var byteCursor = inputOffset + HEADER_BYTES
        for (i in 0 until codedSamples) {
            val b = opusPacket[byteCursor + (i / 2)].toInt() and 0xFF
            val nibble = if (i % 2 == 0) (b ushr 4) and 0x0F else b and 0x0F
            val step = STEP_TABLE[stepIdx]
            var diff = step shr 3
            if ((nibble and 4) != 0) diff += step
            if ((nibble and 2) != 0) diff += step shr 1
            if ((nibble and 1) != 0) diff += step shr 2
            if ((nibble and 8) != 0) {
                predictor -= diff
            } else {
                predictor += diff
            }
            predictor = predictor.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            stepIdx = (stepIdx + INDEX_TABLE[nibble]).coerceIn(0, STEP_TABLE.lastIndex)
            decodedKeypoints[i] = predictor.toShort()
        }

        interpolateToOutput(decodedKeypoints, stride, pcmOutput, pcmOffset)
        System.arraycopy(pcmOutput, pcmOffset, lastDecodedFrame, 0, config.totalSamplesPerFrame)
        consecutivePlcCount = 0
        config.samplesPerChannel
    }

    override fun decodeFec(nextOpusPacket: ByteArray): ShortArray {
        require(nextOpusPacket.isNotEmpty()) { "nextOpusPacket must not be empty" }
        val out = ShortArray(config.totalSamplesPerFrame)
        decodeFecInto(nextOpusPacket, 0, nextOpusPacket.size, out, 0)
        return out
    }

    override fun decodeFecInto(
        nextOpusPacket: ByteArray,
        inputOffset: Int,
        inputLength: Int,
        pcmOutput: ShortArray,
        pcmOffset: Int,
    ): Int = lock.withLock {
        ensureOpen()
        validateDecodeBounds(nextOpusPacket, inputOffset, inputLength, pcmOutput, pcmOffset)
        if (inputLength < HEADER_BYTES || nextOpusPacket[inputOffset] != MAGIC_BYTE) {
            throw OpusCodecException("Invalid packet for FEC decode", errorCode = -4)
        }
        val flags = nextOpusPacket[inputOffset + 1].toInt() and 0xFF
        val codedSamples = ((nextOpusPacket[inputOffset + 5].toInt() and 0xFF) shl 8) or
            (nextOpusPacket[inputOffset + 6].toInt() and 0xFF)
        val adpcmBytesLen = (codedSamples + 1) / 2
        val fecHeaderPos = inputOffset + HEADER_BYTES + adpcmBytesLen

        if ((flags and FLAG_HAS_FEC) == 0 || fecHeaderPos + 2 > inputOffset + inputLength) {
            // Matches libopus behavior: if packet carries no LBRR data, fall back to PLC
            return decodePlcInternal(pcmOutput, pcmOffset)
        }

        val fecLen = ((nextOpusPacket[fecHeaderPos].toInt() and 0xFF) shl 8) or
            (nextOpusPacket[fecHeaderPos + 1].toInt() and 0xFF)
        val fecDataStart = fecHeaderPos + 2
        if (fecLen <= 0 || fecDataStart + fecLen > inputOffset + inputLength) {
            return decodePlcInternal(pcmOutput, pcmOffset)
        }

        val keypoints = ShortArray(fecLen)
        for (i in 0 until fecLen) {
            // Reconstruct μ-law-like 8-bit companded FEC sample back to 16-bit PCM
            val q = nextOpusPacket[fecDataStart + i].toInt()
            val sign = if (q < 0) -1 else 1
            val mag = abs(q)
            val expanded = sign * ((mag * mag * 32767) / (127 * 127))
            keypoints[i] = expanded.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        val stride = (config.totalSamplesPerFrame + fecLen - 1) / fecLen
        interpolateToOutput(keypoints, stride.coerceAtLeast(1), pcmOutput, pcmOffset)
        System.arraycopy(pcmOutput, pcmOffset, lastDecodedFrame, 0, config.totalSamplesPerFrame)
        consecutivePlcCount = 0
        config.samplesPerChannel
    }

    override fun decodePlc(): ShortArray {
        val out = ShortArray(config.totalSamplesPerFrame)
        decodePlcInto(out, 0)
        return out
    }

    override fun decodePlcInto(pcmOutput: ShortArray, pcmOffset: Int): Int = lock.withLock {
        ensureOpen()
        require(pcmOffset >= 0 && pcmOffset + config.totalSamplesPerFrame <= pcmOutput.size) {
            "pcmOutput slice exceeds size ${pcmOutput.size}"
        }
        decodePlcInternal(pcmOutput, pcmOffset)
    }

    override fun setBitrateBps(bitrateBps: Int) {
        lock.withLock {
            ensureOpen()
            this.bitrateBps = bitrateBps.coerceIn(OpusConfig.MIN_VOIP_BITRATE_BPS, OpusConfig.MAX_VOIP_BITRATE_BPS)
        }
    }

    override fun setExpectedLossPercent(lossPercent: Int) {
        lock.withLock {
            ensureOpen()
            this.expectedLossPercent = lossPercent.coerceIn(0, 100)
        }
    }

    override fun setFecEnabled(enabled: Boolean) {
        lock.withLock {
            ensureOpen()
            this.fecEnabled = enabled
        }
    }

    override fun reset() {
        lock.withLock {
            ensureOpen()
            encPredictor = 0
            encStepIndex = 0
            previousEncodedSummary = null
            lastDecodedFrame.fill(0)
            consecutivePlcCount = 0
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) {
            return
        }
        lock.withLock {
            previousEncodedSummary = null
            lastDecodedFrame.fill(0)
        }
    }

    private fun decodePlcInternal(pcmOutput: ShortArray, pcmOffset: Int): Int {
        consecutivePlcCount++
        // Smooth exponential attenuation across consecutive lost frames (0.78^k, zero after 10 frames)
        val damping = if (consecutivePlcCount > 10) {
            0.0f
        } else {
            var factor = 1.0f
            repeat(consecutivePlcCount) { factor *= 0.78f }
            factor
        }
        val n = config.totalSamplesPerFrame
        for (i in 0 until n) {
            // Reverse-mirror phase blend avoids boundary discontinuity clicks
            val srcSample = lastDecodedFrame[n - 1 - i].toFloat()
            val concealed = (srcSample * damping).roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
            pcmOutput[pcmOffset + i] = concealed
            lastDecodedFrame[i] = concealed
        }
        return config.samplesPerChannel
    }

    private fun encodeAdpcmSample(sample: Int): Int {
        val step = STEP_TABLE[encStepIndex]
        var diff = sample - encPredictor
        var nibble = 0
        if (diff < 0) {
            nibble = 8
            diff = -diff
        }
        var vpdiff = step shr 3
        if (diff >= step) {
            nibble = nibble or 4
            diff -= step
            vpdiff += step
        }
        if (diff >= (step shr 1)) {
            nibble = nibble or 2
            diff -= step shr 1
            vpdiff += step shr 1
        }
        if (diff >= (step shr 2)) {
            nibble = nibble or 1
            vpdiff += step shr 2
        }
        if ((nibble and 8) != 0) {
            encPredictor -= vpdiff
        } else {
            encPredictor += vpdiff
        }
        encPredictor = encPredictor.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
        encStepIndex = (encStepIndex + INDEX_TABLE[nibble]).coerceIn(0, STEP_TABLE.lastIndex)
        return nibble
    }

    private fun buildFecSummary(pcm: ShortArray, offset: Int, length: Int): ByteArray {
        val fecStride = 8
        val count = (length + fecStride - 1) / fecStride
        val summary = ByteArray(count)
        for (i in 0 until count) {
            val s = pcm[min(offset + i * fecStride, offset + length - 1)].toInt()
            val sign = if (s < 0) -1 else 1
            val norm = kotlin.math.sqrt(abs(s).toDouble() / 32768.0)
            summary[i] = (sign * (norm * 127.0).roundToInt().coerceIn(0, 127)).toByte()
        }
        return summary
    }

    private fun interpolateToOutput(
        keypoints: ShortArray,
        stride: Int,
        pcmOutput: ShortArray,
        pcmOffset: Int,
    ) {
        val total = config.totalSamplesPerFrame
        if (stride <= 1) {
            val count = min(total, keypoints.size)
            System.arraycopy(keypoints, 0, pcmOutput, pcmOffset, count)
            for (i in count until total) {
                pcmOutput[pcmOffset + i] = keypoints.lastOrNull() ?: 0
            }
            return
        }
        for (i in 0 until total) {
            val baseIdx = (i / stride).coerceAtMost(keypoints.lastIndex)
            val nextIdx = (baseIdx + 1).coerceAtMost(keypoints.lastIndex)
            val frac = (i % stride).toFloat() / stride.toFloat()
            val a = keypoints[baseIdx].toFloat()
            val b = keypoints[nextIdx].toFloat()
            pcmOutput[pcmOffset + i] = (a + (b - a) * frac).roundToInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
    }

    private fun validateDecodeBounds(
        packet: ByteArray,
        inputOffset: Int,
        inputLength: Int,
        pcmOutput: ShortArray,
        pcmOffset: Int,
    ) {
        require(inputOffset >= 0 && inputLength > 0 && inputOffset + inputLength <= packet.size) {
            "Packet slice [$inputOffset, ${inputOffset + inputLength}) out of bounds for size ${packet.size}"
        }
        require(pcmOffset >= 0 && pcmOffset + config.totalSamplesPerFrame <= pcmOutput.size) {
            "pcmOutput slice [$pcmOffset, ${pcmOffset + config.totalSamplesPerFrame}) exceeds ${pcmOutput.size}"
        }
    }

    private fun ensureOpen() {
        if (closed.get()) {
            throw IllegalStateException("VoiceCodec has already been closed")
        }
    }

    companion object {
        private const val MAGIC_BYTE: Byte = 0x4F // 'O'
        private const val HEADER_BYTES: Int = 7
        private const val FLAG_HAS_FEC: Int = 0x80
        private val EmptyByteArray = ByteArray(0)

        private val INDEX_TABLE = intArrayOf(
            -1, -1, -1, -1, 2, 4, 6, 8,
            -1, -1, -1, -1, 2, 4, 6, 8,
        )

        private val STEP_TABLE = intArrayOf(
            7, 8, 9, 10, 11, 12, 13, 14, 16, 17,
            19, 21, 23, 25, 28, 31, 34, 37, 41, 45,
            50, 55, 60, 66, 73, 80, 88, 97, 107, 118,
            130, 143, 157, 173, 190, 209, 230, 253, 279, 307,
            337, 371, 408, 449, 494, 544, 598, 658, 724, 796,
            876, 963, 1060, 1166, 1282, 1411, 1552, 1707, 1878, 2066,
            2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358,
            5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487, 12635, 13899,
            15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
        )
    }
}
