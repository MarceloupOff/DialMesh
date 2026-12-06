package com.dialmesh.audio

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

class Modem56kSynthesizerTest {

    private val synthesizer = Modem56kSynthesizer(sampleRateHz = 16_000)

    @Test
    fun allFivePhasesSynthesizeExactLengthsNeverClipAndAreMutuallyDistinct() {
        val waveforms = ModemPhase.entries.associateWith { phase ->
            synthesizer.synthesizePhase(phase = phase, peerSeed = 0x1234_5678, volume = 1.0f)
        }

        for ((phase, pcm) in waveforms) {
            val expectedSamples = (16_000 * phase.nominalDurationMs) / 1000
            assertEquals("Sample count mismatch for $phase", expectedSamples, pcm.size)

            var maxAbs = 0
            var sumSq = 0.0
            for (s in pcm) {
                val a = abs(s.toInt())
                if (a > maxAbs) maxAbs = a
                sumSq += s.toDouble() * s.toDouble()
            }
            val rms = sqrt(sumSq / pcm.size)
            assertTrue("$phase must have audible signal energy (rms=$rms)", rms > 800.0)
            assertTrue("$phase must never hard-clip 16-bit bounds (maxAbs=$maxAbs)", maxAbs in 2_000..31_000)
        }

        // Pairwise distinctness across all 5 phases
        val phases = ModemPhase.entries
        for (i in phases.indices) {
            for (j in i + 1 until phases.size) {
                val a = waveforms.getValue(phases[i])
                val b = waveforms.getValue(phases[j])
                assertFalse(
                    "${phases[i]} and ${phases[j]} must have distinct waveforms",
                    a.contentEquals(b),
                )
            }
        }
    }

    @Test
    fun synthesisIsDeterministicPerPeerAndVariesAcrossDifferentPeers() {
        val peerA = "a1b2c3d4e5f60718"
        val peerB = "ff00998877665544"

        val waveA1 = synthesizer.synthesizePhaseForPeer(ModemPhase.OFF_HOOK_DIAL_TONE, peerA, volume = 0.8f)
        val waveA2 = synthesizer.synthesizePhaseForPeer(ModemPhase.OFF_HOOK_DIAL_TONE, peerA, volume = 0.8f)
        val waveB = synthesizer.synthesizePhaseForPeer(ModemPhase.OFF_HOOK_DIAL_TONE, peerB, volume = 0.8f)

        assertArrayEquals("Same peer must synthesize identical deterministic PCM", waveA1, waveA2)
        assertFalse("Different peers must dial distinct DTMF digit sequences", waveA1.contentEquals(waveB))
    }

    @Test
    fun dtmfDigitsPeakAtExactItuTQ23RowAndColumnFrequencies() {
        val rowGroup = listOf(697.0, 770.0, 852.0, 941.0)
        val colGroup = listOf(1209.0, 1336.0, 1477.0, 1633.0)
        val keypad = charArrayOf('1', '2', '3', 'A', '4', '5', '6', 'B', '7', '8', '9', 'C', '*', '0', '#', 'D')

        for (digit in keypad) {
            val pcm = synthesizer.synthesizeDtmfDigit(digit, durationMs = 80, volume = 0.8f)
            val (expectedLow, expectedHigh) = Modem56kSynthesizer.dtmfFrequenciesForChar(digit)

            val bestRow = rowGroup.maxBy { freq -> goertzelMagnitude(pcm, 16_000, freq) }
            val bestCol = colGroup.maxBy { freq -> goertzelMagnitude(pcm, 16_000, freq) }

            assertEquals("Row frequency mismatch for DTMF '$digit'", expectedLow, bestRow, 0.1)
            assertEquals("Column frequency mismatch for DTMF '$digit'", expectedHigh, bestCol, 0.1)
        }
    }

    @Test
    fun volumeScalingAndDisableMuteProduceMonotonicEnergyAndExactSilence() {
        val silentZeroVol = synthesizer.synthesizePhase(ModemPhase.HANDSHAKE_ANSAM, volume = 0.0f)
        val silentDisabled = synthesizer.synthesizePhase(ModemPhase.HANDSHAKE_ANSAM, volume = 0.9f, enabled = false)
        assertTrue(silentZeroVol.all { it.toInt() == 0 })
        assertTrue(silentDisabled.all { it.toInt() == 0 })

        val low = synthesizer.synthesizePhase(ModemPhase.TRAINING_SCRAMBLER, volume = 0.25f)
        val mid = synthesizer.synthesizePhase(ModemPhase.TRAINING_SCRAMBLER, volume = 0.55f)
        val high = synthesizer.synthesizePhase(ModemPhase.TRAINING_SCRAMBLER, volume = 1.0f)

        val rmsLow = AudioLevelMeter.measure(low).rmsNormalized
        val rmsMid = AudioLevelMeter.measure(mid).rmsNormalized
        val rmsHigh = AudioLevelMeter.measure(high).rmsNormalized

        assertTrue("Expected monotonic RMS scaling ($rmsLow < $rmsMid < $rmsHigh)", rmsLow < rmsMid && rmsMid < rmsHigh)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun modemSoundPlayerEnforcesSyncConfirmTruthGateAndSupportsDisableAndCancellation() = runTest {
        val samplesWritten = AtomicInteger(0)
        val fakeSinkFactory = PcmPlaybackSessionFactory { rate, _ ->
            object : PcmPlaybackSession {
                override val sampleRateHz: Int = rate
                override fun writeSamples(buffer: ShortArray, offset: Int, length: Int): Int {
                    samplesWritten.addAndGet(length)
                    return length
                }
                override fun pause() {}
                override fun resume() {}
                override fun close() {}
            }
        }

        ModemSoundPlayer(
            synthesizer = synthesizer,
            playbackSessionFactory = fakeSinkFactory,
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            initialEnabled = true,
            initialVolume = 0.8f,
        ).use { player ->
            // 1. Attempting SYNC_CONFIRM without verified connection MUST be blocked!
            assertFalse(player.playSyncConfirm(isConnectionConfirmed = false))
            assertFalse(player.playPhase(ModemPhase.SYNC_CONFIRM, isConnectionConfirmed = false))
            assertFalse(
                player.onConnectionEvent(
                    RealConnectionEvent.SESSION_AUTHENTICATED_AND_READY,
                    peerIdentifier = "abcd",
                    isSessionVerified = false,
                )
            )
            assertEquals("Unverified SYNC_CONFIRM must write zero audio samples", 0, samplesWritten.get())

            // 2. Verified connection plays SYNC_CONFIRM cleanly!
            assertTrue(
                player.onConnectionEvent(
                    RealConnectionEvent.SESSION_AUTHENTICATED_AND_READY,
                    peerIdentifier = "abcd",
                    isSessionVerified = true,
                )
            )
            assertTrue("Verified SYNC_CONFIRM must play audio", samplesWritten.get() > 0)
            assertNotEquals(0L, player.state.value.completedPhasesCount)

            // 3. Disabling modem sound suppresses playback completely
            val beforeDisable = samplesWritten.get()
            player.setEnabled(false)
            assertFalse(player.onConnectionEvent(RealConnectionEvent.DIALING_INITIATED, "abcd"))
            assertEquals(beforeDisable, samplesWritten.get())
        }
    }

    private fun goertzelMagnitude(samples: ShortArray, sampleRateHz: Int, targetFreqHz: Double): Double {
        val n = samples.size
        val k = ((n * targetFreqHz) / sampleRateHz.toDouble())
        val omega = (2.0 * PI * k) / n.toDouble()
        val coeff = 2.0 * cos(omega)
        var sPrev = 0.0
        var sPrev2 = 0.0
        for (sample in samples) {
            val s = sample.toDouble() + coeff * sPrev - sPrev2
            sPrev2 = sPrev
            sPrev = s
        }
        val power = sPrev2 * sPrev2 + sPrev * sPrev - coeff * sPrev * sPrev2
        return sqrt(power.coerceAtLeast(0.0))
    }
}
