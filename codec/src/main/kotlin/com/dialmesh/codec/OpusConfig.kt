package com.dialmesh.codec

/**
 * Validated configuration for real-time VoIP Opus encoding and decoding.
 *
 * Defaults to 16 kHz wideband mono, 20 ms framing (320 samples / 640 PCM bytes per frame,
 * 50 frames/sec), 20 kbps VBR with in-band FEC enabled for Bluetooth RFCOMM resilience.
 */
data class OpusConfig(
    val sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ,
    val channels: Int = DEFAULT_CHANNELS,
    val frameDurationMs: Int = DEFAULT_FRAME_DURATION_MS,
    val initialBitrateBps: Int = DEFAULT_BITRATE_BPS,
    val enableFec: Boolean = true,
    val expectedLossPercent: Int = DEFAULT_EXPECTED_LOSS_PERCENT,
    val complexity: Int = DEFAULT_COMPLEXITY,
    val enableVbr: Boolean = true,
    val enableDtx: Boolean = false,
) {
    init {
        require(sampleRateHz in SUPPORTED_SAMPLE_RATES_HZ) {
            "Unsupported Opus sampleRateHz=$sampleRateHz; must be one of $SUPPORTED_SAMPLE_RATES_HZ"
        }
        require(channels in 1..2) {
            "Unsupported Opus channels=$channels; must be 1 (mono) or 2 (stereo)"
        }
        require(frameDurationMs in SUPPORTED_FRAME_DURATIONS_MS) {
            "Unsupported VoIP frameDurationMs=$frameDurationMs; must be one of $SUPPORTED_FRAME_DURATIONS_MS"
        }
        require(initialBitrateBps in MIN_VOIP_BITRATE_BPS..MAX_VOIP_BITRATE_BPS) {
            "initialBitrateBps=$initialBitrateBps out of range [$MIN_VOIP_BITRATE_BPS, $MAX_VOIP_BITRATE_BPS]"
        }
        require(expectedLossPercent in 0..100) {
            "expectedLossPercent=$expectedLossPercent must be in 0..100"
        }
        require(complexity in 0..10) {
            "complexity=$complexity must be in 0..10"
        }
    }

    /** Number of PCM samples per channel per frame (e.g., 320 at 16 kHz / 20 ms). */
    val samplesPerChannel: Int = (sampleRateHz * frameDurationMs) / 1000

    /** Total interleaved 16-bit PCM samples per frame across all channels. */
    val totalSamplesPerFrame: Int = samplesPerChannel * channels

    /** Raw 16-bit PCM byte count per frame (e.g., 640 bytes at 16 kHz mono / 20 ms). */
    val pcmBytesPerFrame: Int = totalSamplesPerFrame * Short.SIZE_BYTES

    /** Number of audio frames emitted per second (e.g., 50 fps at 20 ms). */
    val framesPerSecond: Int = 1000 / frameDurationMs

    companion object {
        const val DEFAULT_SAMPLE_RATE_HZ: Int = 16_000
        const val DEFAULT_CHANNELS: Int = 1
        const val DEFAULT_FRAME_DURATION_MS: Int = 20
        const val DEFAULT_BITRATE_BPS: Int = 20_000
        const val DEFAULT_EXPECTED_LOSS_PERCENT: Int = 5
        const val DEFAULT_COMPLEXITY: Int = 6

        const val MIN_VOIP_BITRATE_BPS: Int = 6_000
        const val MAX_VOIP_BITRATE_BPS: Int = 128_000
        const val MAX_OPUS_PACKET_BYTES: Int = 1276

        val SUPPORTED_SAMPLE_RATES_HZ: Set<Int> = setOf(8_000, 12_000, 16_000, 24_000, 48_000)
        val SUPPORTED_FRAME_DURATIONS_MS: Set<Int> = setOf(10, 20, 40, 60)

        fun lowBandwidth12k(): OpusConfig = OpusConfig(
            sampleRateHz = 16_000,
            initialBitrateBps = 12_000,
            expectedLossPercent = 10,
        )

        fun balanced20k(): OpusConfig = OpusConfig(
            sampleRateHz = 16_000,
            initialBitrateBps = 20_000,
            expectedLossPercent = 5,
        )

        fun highVoice32k(sampleRateHz: Int = 24_000): OpusConfig = OpusConfig(
            sampleRateHz = sampleRateHz,
            initialBitrateBps = 32_000,
            expectedLossPercent = 3,
        )
    }
}

class OpusCodecException(
    message: String,
    val errorCode: Int? = null,
    cause: Throwable? = null,
) : RuntimeException(message, cause)
