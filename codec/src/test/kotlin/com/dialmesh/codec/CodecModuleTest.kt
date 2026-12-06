package com.dialmesh.codec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

class CodecModuleTest {

    @Test
    fun opusConfigComputesExactFrameDimensionsAndValidatesInputs() {
        val defaultCfg = OpusConfig()
        assertEquals(16_000, defaultCfg.sampleRateHz)
        assertEquals(1, defaultCfg.channels)
        assertEquals(20, defaultCfg.frameDurationMs)
        assertEquals(320, defaultCfg.samplesPerChannel)
        assertEquals(320, defaultCfg.totalSamplesPerFrame)
        assertEquals(640, defaultCfg.pcmBytesPerFrame)
        assertEquals(50, defaultCfg.framesPerSecond)

        val highCfg = OpusConfig.highVoice32k(sampleRateHz = 48_000)
        assertEquals(960, highCfg.samplesPerChannel)
        assertEquals(1920, highCfg.pcmBytesPerFrame)

        assertIllegalArg { OpusConfig(sampleRateHz = 44_100) }
        assertIllegalArg { OpusConfig(channels = 0) }
        assertIllegalArg { OpusConfig(channels = 3) }
        assertIllegalArg { OpusConfig(frameDurationMs = 25) }
        assertIllegalArg { OpusConfig(initialBitrateBps = 2_000) }
        assertIllegalArg { OpusConfig(expectedLossPercent = 105) }
        assertIllegalArg { OpusConfig(complexity = 11) }
    }

    @Test
    fun nativeBridgeHandlesHostJvmGracefullyAndFactoryCreatesFallbackCodec() {
        if (!OpusNativeBridge.isNativeAvailable) {
            assertNotNull(OpusNativeBridge.loadError)
            var linkErrThrown = false
            try {
                VoiceCodecFactory.create(OpusConfig(), allowJvmFallbackForTests = false)
            } catch (_: UnsatisfiedLinkError) {
                linkErrThrown = true
            }
            assertTrue("Expected UnsatisfiedLinkError when native .so is absent", linkErrThrown)
        }

        VoiceCodecFactory.create(OpusConfig(), allowJvmFallbackForTests = true).use { codec ->
            assertFalse(codec.isClosed)
            assertEquals(20_000, codec.currentBitrateBps)
        }
    }

    @Test
    fun voiceCodecEncodesDecodesAdaptsPacketSizeAndPreservesSpeechCorrelation() {
        val config = OpusConfig(sampleRateHz = 16_000, frameDurationMs = 20, initialBitrateBps = 24_000)
        VoiceCodecFactory.createForTesting(config).use { codec ->
            val inputFrame = generateVoiceLikeFrame(config.totalSamplesPerFrame, config.sampleRateHz, phaseOffset = 0.0)
            val packet24k = codec.encode(inputFrame)
            assertTrue("Compressed packet (${packet24k.size}B) must be smaller than raw 640B PCM", packet24k.size < 300)

            val decoded = codec.decode(packet24k)
            assertEquals(config.totalSamplesPerFrame, decoded.size)
            val corr = normalizedCorrelation(inputFrame, decoded)
            assertTrue("Decoded speech correlation ($corr) should exceed 0.85", corr > 0.85)

            codec.setBitrateBps(10_000)
            val packet10k = codec.encode(inputFrame)
            assertTrue(
                "10 kbps packet (${packet10k.size}B) should be smaller than 24 kbps packet (${packet24k.size}B)",
                packet10k.size < packet24k.size,
            )
        }
    }

    @Test
    fun voiceCodecRecoversLostFrameViaFecAndConcealsConsecutiveLossesViaPlc() {
        val config = OpusConfig(enableFec = true)
        VoiceCodecFactory.createForTesting(config).use { sender ->
            VoiceCodecFactory.createForTesting(config).use { receiver ->
                val frame0 = generateVoiceLikeFrame(config.totalSamplesPerFrame, config.sampleRateHz, 0.0)
                val frame1 = generateVoiceLikeFrame(config.totalSamplesPerFrame, config.sampleRateHz, 1.1)
                val frame2 = generateVoiceLikeFrame(config.totalSamplesPerFrame, config.sampleRateHz, 2.2)

                val pkt0 = sender.encode(frame0)
                val pkt1 = sender.encode(frame1) // lost in transit!
                assertTrue(pkt1.isNotEmpty())
                val pkt2 = sender.encode(frame2) // carries LBRR FEC for frame1!

                val dec0 = receiver.decode(pkt0)
                assertEquals(config.totalSamplesPerFrame, dec0.size)

                // Recover lost frame1 from pkt2's embedded FEC, then decode pkt2 normally!
                val recovered1 = receiver.decodeFec(pkt2)
                val dec2 = receiver.decode(pkt2)

                assertTrue("FEC recovered frame must carry real speech energy", rms(recovered1) > 1500.0)
                assertTrue(
                    "FEC recovered frame should correlate with lost frame1",
                    normalizedCorrelation(frame1, recovered1) > 0.70,
                )
                assertTrue(
                    "Subsequent normal decode of pkt2 must correlate with frame2",
                    normalizedCorrelation(frame2, dec2) > 0.75,
                )

                // Trigger consecutive PLC frames -> smooth energy decay without clicks, eventual silence
                val plc1 = receiver.decodePlc()
                val plc4 = run {
                    receiver.decodePlc()
                    receiver.decodePlc()
                    receiver.decodePlc()
                }
                var plc12 = ShortArray(0)
                repeat(8) { plc12 = receiver.decodePlc() }

                val rmsDec2 = rms(dec2)
                val rmsPlc1 = rms(plc1)
                val rmsPlc4 = rms(plc4)
                val rmsPlc12 = rms(plc12)

                assertTrue("First PLC frame should attenuate gently ($rmsPlc1 < $rmsDec2)", rmsPlc1 < rmsDec2 && rmsPlc1 > 100.0)
                assertTrue("Fourth PLC frame should attenuate further ($rmsPlc4 < $rmsPlc1)", rmsPlc4 < rmsPlc1)
                assertEquals("Sustained loss (>10 frames) should decay to silence", 0.0, rmsPlc12, 0.001)
            }
        }
    }

    @Test
    fun voiceCodecEnforcesBoundsAndCloseIdempotency() {
        val codec = VoiceCodecFactory.createForTesting(OpusConfig())
        assertIllegalArg { codec.encode(ShortArray(100)) }
        assertIllegalArg { codec.decode(ByteArray(0)) }

        codec.close()
        assertTrue(codec.isClosed)
        // Double close must be a safe no-op
        codec.close()

        var stateThrown = false
        try {
            codec.decodePlc()
        } catch (_: IllegalStateException) {
            stateThrown = true
        }
        assertTrue("Expected IllegalStateException after close()", stateThrown)
    }

    @Test
    fun adaptiveBitrateControllerBacksOffFastHoldsHysteresisAndRespectsHopCeiling() {
        val controller = AdaptiveBitrateController(
            minBitrateBps = 10_000,
            maxBitrateBps = 32_000,
            initialBitrateBps = 24_000,
            upgradeHoldWindowMs = 4_000L,
            downgradeCooldownMs = 800L,
            upgradeStepBps = 2_000,
        )

        // 1. Severe loss + RTT spike -> immediate backoff
        var now = 1_000L
        repeat(3) {
            now += 900L
            controller.evaluate(
                LinkQualityTelemetry(
                    rttMs = 360.0,
                    lossRatio = 0.20,
                    jitterMs = 85.0,
                    hopCount = 1,
                    timestampMs = now,
                )
            )
        }
        assertTrue("Bitrate should drop near floor under heavy loss: ${controller.currentBitrateBps}", controller.currentBitrateBps <= 14_000)
        assertTrue("Expected loss percent should increase: ${controller.currentExpectedLossPercent}", controller.currentExpectedLossPercent >= 10)

        val lowBitrate = controller.currentBitrateBps

        // 2. Link recovers -> bitrate must NOT jump immediately before 4,000 ms hysteresis window elapses
        repeat(8) {
            now += 300L // +2,400 ms total (< 4,000 ms hold window, while allowing EWMA to settle)
            controller.evaluate(
                LinkQualityTelemetry(
                    rttMs = 35.0,
                    lossRatio = 0.0,
                    jitterMs = 5.0,
                    hopCount = 1,
                    timestampMs = now,
                )
            )
        }
        assertEquals("Hysteresis must prevent premature upgrade", lowBitrate, controller.currentBitrateBps)

        // Advance past the 4,000 ms continuous stability window -> smooth +2 kbps step-up!
        now += 4_500L
        val upDecision = controller.evaluate(
            LinkQualityTelemetry(
                rttMs = 30.0,
                lossRatio = 0.0,
                jitterMs = 4.0,
                hopCount = 1,
                timestampMs = now,
            )
        )
        assertEquals(lowBitrate + 2_000, upDecision.targetBitrateBps)

        // 3. Multi-hop RFCOMM route switch -> immediate cap at 16 kbps for 3 hops!
        val highController = AdaptiveBitrateController(initialBitrateBps = 30_000)
        val threeHopDecision = highController.evaluate(
            LinkQualityTelemetry(
                rttMs = 70.0,
                lossRatio = 0.01,
                jitterMs = 10.0,
                hopCount = 3,
                timestampMs = 10_000L,
            )
        )
        assertEquals(16_000, threeHopDecision.targetBitrateBps)
    }

    private fun generateVoiceLikeFrame(samples: Int, sampleRateHz: Int, phaseOffset: Double): ShortArray =
        ShortArray(samples) { i ->
            val t = i.toDouble() / sampleRateHz.toDouble()
            val v = 9_500.0 * sin(2.0 * PI * 320.0 * t + phaseOffset) +
                4_500.0 * sin(2.0 * PI * 640.0 * t + phaseOffset * 0.5)
            v.toInt().toShort()
        }

    private fun rms(pcm: ShortArray): Double {
        var sum = 0.0
        for (s in pcm) sum += s.toDouble() * s.toDouble()
        return sqrt(sum / pcm.size.toDouble())
    }

    private fun normalizedCorrelation(a: ShortArray, b: ShortArray): Double {
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            val x = a[i].toDouble()
            val y = b[i].toDouble()
            dot += x * y
            normA += x * x
            normB += y * y
        }
        val denom = sqrt(normA * normB)
        return if (denom <= 1e-9) 0.0 else dot / denom
    }

    private inline fun assertIllegalArg(block: () -> Unit) {
        var thrown = false
        try {
            block()
        } catch (_: IllegalArgumentException) {
            thrown = true
        }
        assertTrue("Expected IllegalArgumentException", thrown)
    }
}
