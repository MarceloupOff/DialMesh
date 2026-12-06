package com.dialmesh.codec

import java.io.Closeable

/**
 * Stateful bi-directional voice codec contract for DialMesh VoIP sessions.
 *
 * Production Android sessions use [OpusVoiceCodec] backed by native Xiph `libopus 1.5.2`.
 * Host JVM tests (where Android ELF `.so` libraries cannot run) can use
 * [DeterministicAdpcmCodec] via [VoiceCodecFactory].
 */
interface VoiceCodec : Closeable {
    val config: OpusConfig
    val codecName: String
    val currentBitrateBps: Int
    val currentExpectedLossPercent: Int
    val isFecEnabled: Boolean
    val isClosed: Boolean

    /**
     * Encodes exactly one frame ([OpusConfig.totalSamplesPerFrame] 16-bit PCM samples)
     * into a compressed Opus packet.
     */
    fun encode(pcmFrame: ShortArray): ByteArray

    /**
     * Zero-allocation variant of [encode] writing into [output] starting at [outputOffset].
     * @return Number of encoded bytes written into [output].
     */
    fun encodeInto(
        pcmFrame: ShortArray,
        pcmOffset: Int = 0,
        output: ByteArray,
        outputOffset: Int = 0,
        maxOutputBytes: Int = output.size - outputOffset,
    ): Int

    /**
     * Decodes a received compressed voice packet into [OpusConfig.totalSamplesPerFrame] 16-bit PCM samples.
     */
    fun decode(opusPacket: ByteArray): ShortArray

    /**
     * Zero-allocation variant of [decode] writing decoded PCM samples into [pcmOutput].
     * @return Number of decoded samples per channel.
     */
    fun decodeInto(
        opusPacket: ByteArray,
        inputOffset: Int = 0,
        inputLength: Int = opusPacket.size - inputOffset,
        pcmOutput: ShortArray,
        pcmOffset: Int = 0,
    ): Int

    /**
     * Reconstructs a single lost frame `N` using in-band Forward Error Correction (LBRR/FEC)
     * embedded inside packet `N + 1`. Packet `N + 1` itself remains available to be decoded
     * normally on the next frame interval.
     */
    fun decodeFec(nextOpusPacket: ByteArray): ShortArray

    /**
     * Zero-allocation variant of [decodeFec].
     * @return Number of reconstructed samples per channel.
     */
    fun decodeFecInto(
        nextOpusPacket: ByteArray,
        inputOffset: Int = 0,
        inputLength: Int = nextOpusPacket.size - inputOffset,
        pcmOutput: ShortArray,
        pcmOffset: Int = 0,
    ): Int

    /**
     * Synthesizes one frame of Packet Loss Concealment (PLC) audio when a packet is missing
     * and no subsequent FEC packet is available.
     */
    fun decodePlc(): ShortArray

    /**
     * Zero-allocation variant of [decodePlc].
     * @return Number of concealed samples per channel.
     */
    fun decodePlcInto(
        pcmOutput: ShortArray,
        pcmOffset: Int = 0,
    ): Int

    /** Updates target encoder bitrate dynamically during an active call. */
    fun setBitrateBps(bitrateBps: Int)

    /** Updates expected packet loss percentage (`0..100`) to tune encoder FEC redundancy. */
    fun setExpectedLossPercent(lossPercent: Int)

    /** Enables or disables in-band FEC dynamically. */
    fun setFecEnabled(enabled: Boolean)

    /** Atomically applies both bitrate and expected packet loss targets. */
    fun updateNetworkTarget(bitrateBps: Int, expectedLossPercent: Int) {
        setBitrateBps(bitrateBps)
        setExpectedLossPercent(expectedLossPercent)
    }

    /** Resets internal encoder and decoder states (e.g. across stream discontinuity). */
    fun reset()

    /** Releases native/codec resources idempotently. */
    override fun close()
}

object VoiceCodecFactory {
    /**
     * Creates a [VoiceCodec] instance.
     *
     * On Android devices (where `libdialmesh_opus.so` is loaded), always returns [OpusVoiceCodec].
     * When [allowJvmFallbackForTests] is `true` and native `libdialmesh_opus.so` is unavailable
     * (e.g. Windows/macOS/Linux host unit tests), returns [DeterministicAdpcmCodec].
     */
    fun create(
        config: OpusConfig = OpusConfig(),
        allowJvmFallbackForTests: Boolean = false,
    ): VoiceCodec {
        return if (OpusNativeBridge.isNativeAvailable) {
            OpusVoiceCodec(config)
        } else if (allowJvmFallbackForTests) {
            DeterministicAdpcmCodec(config)
        } else {
            OpusNativeBridge.ensureLoaded()
            error("Unreachable")
        }
    }

    fun createForTesting(config: OpusConfig = OpusConfig()): VoiceCodec =
        DeterministicAdpcmCodec(config)
}
