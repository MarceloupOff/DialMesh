package com.dialmesh.codec

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.PI
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class OpusNativeInstrumentedTest {

    @Test
    fun nativeLibOpusLoadsAndEncodesDecodesWithFecAndPlc() {
        assertTrue(OpusNativeBridge.isNativeAvailable)
        val version = OpusNativeBridge.nativeGetVersionString()
        assertTrue("Unexpected version: $version", version.contains("1.5"))

        val config = OpusConfig(
            sampleRateHz = 16_000,
            channels = 1,
            frameDurationMs = 20,
            initialBitrateBps = 20_000,
            enableFec = true,
            expectedLossPercent = 10,
        )

        OpusVoiceCodec(config).use { codec ->
            val pcmIn = ShortArray(config.totalSamplesPerFrame) { i ->
                (sin(2.0 * PI * 440.0 * i / config.sampleRateHz) * 14_000.0).toInt().toShort()
            }

            val packet1 = codec.encode(pcmIn)
            val packet2 = codec.encode(pcmIn)
            assertTrue(packet1.size in 8..200)
            assertTrue(packet2.size in 8..200)

            val decoded1 = codec.decode(packet1)
            assertEquals(config.totalSamplesPerFrame, decoded1.size)

            // Simulate packet loss + FEC recovery from next packet + PLC
            val fecRecovered = codec.decodeFec(packet2)
            assertEquals(config.totalSamplesPerFrame, fecRecovered.size)

            val decoded2 = codec.decode(packet2)
            assertEquals(config.totalSamplesPerFrame, decoded2.size)

            val plcFrame = codec.decodePlc()
            assertEquals(config.totalSamplesPerFrame, plcFrame.size)

            codec.updateNetworkTarget(bitrateBps = 14_000, expectedLossPercent = 15)
            assertEquals(14_000, codec.currentBitrateBps)
            assertEquals(15, codec.currentExpectedLossPercent)
            assertFalse(codec.isClosed)
        }
    }
}
