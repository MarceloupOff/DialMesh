package com.dialmesh.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Distinct 1990s 56K modem connection phases synchronized strictly with real RFCOMM + E2EE
 * session milestones.
 */
enum class ModemPhase(val nominalDurationMs: Int) {
    /** Line off-hook relay click + 350/440 Hz dial tone + peer-derived ITU-T DTMF burst. */
    OFF_HOOK_DIAL_TONE(940),

    /** 2100 Hz AM answer tone with 180-degree phase reversals + V.8 bis chirps + FSK warble. */
    HANDSHAKE_ANSAM(1_100),

    /** Multi-tone line probing comb + baud-rate sweep + voiceband-filtered LFSR QAM scrambler. */
    TRAINING_SCRAMBLER(1_250),

    /**
     * Harmonic carrier lock chord + crisp dual-pip confirmation.
     * MUST ONLY be triggered after RFCOMM transport + cryptographic handshake actually succeed.
     */
    SYNC_CONFIRM(520),

    /** Pulsed 480/620 Hz reorder fast-busy cadence + descending carrier drop on failure/timeout. */
    CONNECTION_FAILED(860),
}

/**
 * 100% original mathematical 16-bit PCM synthesizer generating authentic 1995-2002 56K modem
 * audio waveforms locally in pure Kotlin with zero external audio assets.
 */
class Modem56kSynthesizer(
    val sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ,
) {
    init {
        require(sampleRateHz in setOf(8_000, 12_000, 16_000, 24_000, 48_000)) {
            "Unsupported synthesizer sampleRateHz=$sampleRateHz"
        }
    }

    /**
     * Synthesizes the complete 16-bit mono PCM waveform for [phase].
     *
     * - Deterministic for a given `(phase, peerSeed, volume)`.
     * - Guaranteed non-clipping within `[-32767, 32767]`.
     * - Returns exact zero-filled silence when `volume <= 0f` or `!enabled`.
     */
    fun synthesizePhase(
        phase: ModemPhase,
        peerSeed: Int = DEFAULT_PEER_SEED,
        volume: Float = 0.75f,
        enabled: Boolean = true,
    ): ShortArray {
        val clampedVolume = if (enabled) volume.coerceIn(0.0f, 1.0f) else 0.0f
        val totalSamples = msToSamples(phase.nominalDurationMs)
        if (clampedVolume <= 0.0f) {
            return ShortArray(totalSamples)
        }

        val floatWave = when (phase) {
            ModemPhase.OFF_HOOK_DIAL_TONE -> buildOffHookAndDtmf(totalSamples, peerSeed)
            ModemPhase.HANDSHAKE_ANSAM -> buildHandshakeAnsam(totalSamples, peerSeed)
            ModemPhase.TRAINING_SCRAMBLER -> buildTrainingScrambler(totalSamples, peerSeed)
            ModemPhase.SYNC_CONFIRM -> buildSyncConfirm(totalSamples, peerSeed)
            ModemPhase.CONNECTION_FAILED -> buildConnectionFailed(totalSamples)
        }

        applyBoundaryMicroFade(floatWave, fadeSamples = msToSamples(6))
        return quantizeToPcm16(floatWave, clampedVolume)
    }

    fun synthesizePhaseForPeer(
        phase: ModemPhase,
        peerIdentifier: String,
        volume: Float = 0.75f,
        enabled: Boolean = true,
    ): ShortArray {
        val seed = peerSeedFromIdentifier(peerIdentifier)
        return synthesizePhase(phase, seed, volume, enabled)
    }

    /**
     * Synthesizes a single ITU-T Q.23 dual-tone multi-frequency (DTMF) keypad symbol.
     */
    fun synthesizeDtmfDigit(
        digit: Char,
        durationMs: Int = 65,
        volume: Float = 0.75f,
    ): ShortArray {
        require(durationMs > 0) { "durationMs must be > 0" }
        val samples = msToSamples(durationMs)
        val clampedVolume = volume.coerceIn(0.0f, 1.0f)
        if (clampedVolume <= 0.0f) {
            return ShortArray(samples)
        }
        val (lowHz, highHz) = dtmfFrequenciesForChar(digit)
        val buf = FloatArray(samples)
        val fade = min(msToSamples(4), samples / 4).coerceAtLeast(1)
        for (i in 0 until samples) {
            val t = i.toDouble() / sampleRateHz.toDouble()
            // High-group tone has +2 dB pre-emphasis (twist) per ITU-T Q.23 PSTN spec
            val raw = 0.44 * sin(TWO_PI * lowHz * t) + 0.55 * sin(TWO_PI * highHz * t)
            buf[i] = (raw * raisedCosineWindow(i, samples, fade)).toFloat()
        }
        return quantizeToPcm16(buf, clampedVolume)
    }

    /**
     * Synthesizes a multi-digit DTMF dialing sequence with crisp inter-digit gaps.
     */
    fun synthesizeDtmfSequence(
        digits: String,
        toneMs: Int = 65,
        gapMs: Int = 35,
        volume: Float = 0.75f,
    ): ShortArray {
        if (digits.isEmpty()) return ShortArray(0)
        val toneSamples = msToSamples(toneMs)
        val gapSamples = msToSamples(gapMs)
        val total = digits.length * toneSamples + (digits.length - 1).coerceAtLeast(0) * gapSamples
        val out = ShortArray(total)
        var cursor = 0
        for (idx in digits.indices) {
            val tone = synthesizeDtmfDigit(digits[idx], toneMs, volume)
            System.arraycopy(tone, 0, out, cursor, tone.size)
            cursor += tone.size
            if (idx < digits.lastIndex) {
                cursor += gapSamples
            }
        }
        return out
    }

    private fun buildOffHookAndDtmf(totalSamples: Int, peerSeed: Int): FloatArray {
        val out = FloatArray(totalSamples)
        val clickEnd = msToSamples(18)
        val dialToneStart = msToSamples(14)
        val dialToneEnd = msToSamples(240)

        // 1. Mechanical line-seizure hook relay impulse
        for (i in 0 until min(clickEnd, totalSamples)) {
            val t = i.toDouble() / sampleRateHz.toDouble()
            val decay = exp(-t * 260.0)
            out[i] += (0.70 * decay * (sin(TWO_PI * 1180.0 * t) + 0.5 * sin(TWO_PI * 2740.0 * t))).toFloat()
        }

        // 2. Precision North American dial tone (350 Hz + 440 Hz)
        val dialLen = (dialToneEnd - dialToneStart).coerceAtLeast(1)
        val dialFade = msToSamples(6).coerceAtLeast(1)
        for (i in dialToneStart until min(dialToneEnd, totalSamples)) {
            val t = (i - dialToneStart).toDouble() / sampleRateHz.toDouble()
            val env = raisedCosineWindow(i - dialToneStart, dialLen, dialFade)
            out[i] += (0.42 * env * (sin(TWO_PI * 350.0 * t) + sin(TWO_PI * 440.0 * t))).toFloat()
        }

        // 3. 7-digit rapid DTMF burst derived deterministically from peerSeed
        val digits = dialStringFromSeed(peerSeed, digitCount = 7)
        val toneSamples = msToSamples(62)
        val gapSamples = msToSamples(32)
        val dtmfFade = msToSamples(4).coerceAtLeast(1)
        var cursor = msToSamples(265)

        for (ch in digits) {
            if (cursor >= totalSamples) break
            val (lowHz, highHz) = dtmfFrequenciesForChar(ch)
            val len = min(toneSamples, totalSamples - cursor)
            for (j in 0 until len) {
                val t = j.toDouble() / sampleRateHz.toDouble()
                val env = raisedCosineWindow(j, len, dtmfFade)
                val sample = env * (0.42 * sin(TWO_PI * lowHz * t) + 0.52 * sin(TWO_PI * highHz * t))
                out[cursor + j] = sample.toFloat()
            }
            cursor += toneSamples + gapSamples
        }

        return out
    }

    private fun buildHandshakeAnsam(totalSamples: Int, peerSeed: Int): FloatArray {
        val out = FloatArray(totalSamples)
        val v8ChirpEnd = msToSamples(220)
        val ansamEnd = msToSamples(780)

        // 1. V.8 bis dual-tone capability negotiation chirp (1375 Hz + 2002 Hz -> 400 Hz burst)
        val seg1Fade = msToSamples(6).coerceAtLeast(1)
        for (i in 0 until min(v8ChirpEnd, totalSamples)) {
            val t = i.toDouble() / sampleRateHz.toDouble()
            val dual = if (i < msToSamples(130)) {
                0.42 * sin(TWO_PI * 1375.0 * t) + 0.42 * sin(TWO_PI * 2002.0 * t)
            } else {
                0.55 * sin(TWO_PI * 980.0 * t) + 0.30 * sin(TWO_PI * 1650.0 * t)
            }
            out[i] = (dual * raisedCosineWindow(i, v8ChirpEnd, seg1Fade)).toFloat()
        }

        // 2. ITU-T V.8 ANSam: 2100 Hz amplitude-modulated at 15 Hz with 180-deg phase reversals!
        val reversalIntervalSamples = msToSamples(260).coerceAtLeast(1)
        var carrierPhase = 0.0
        var phaseSign = 1.0
        val phaseInc = TWO_PI * 2100.0 / sampleRateHz.toDouble()
        for (i in v8ChirpEnd until min(ansamEnd, totalSamples)) {
            val local = i - v8ChirpEnd
            if (local > 0 && local % reversalIntervalSamples == 0) {
                phaseSign = -phaseSign
            }
            val t = local.toDouble() / sampleRateHz.toDouble()
            val amEnvelope = 1.0 + 0.22 * cos(TWO_PI * 15.0 * t)
            // Soft 2 ms cross-damping around phase flip prevents ugly full-scale click while keeping iconic metallic "tick"
            val distToFlip = min(local % reversalIntervalSamples, reversalIntervalSamples - (local % reversalIntervalSamples))
            val flipShape = (distToFlip.toDouble() / msToSamples(2).coerceAtLeast(1).toDouble()).coerceAtMost(1.0)
            val sample = 0.62 * amEnvelope * sin(carrierPhase) * phaseSign * (0.35 + 0.65 * flipShape)
            out[i] = sample.toFloat()
            carrierPhase += phaseInc
        }

        // 3. V.34 INFO0 FSK 300-baud binary warble (1200 Hz / 2400 Hz) keyed by peerSeed bits
        var fskPhase = 0.0
        val symbolSamples = (sampleRateHz / 300).coerceAtLeast(1)
        var bitState = (peerSeed xor 0x5A3C_96E1) or 1
        for (i in ansamEnd until totalSamples) {
            val local = i - ansamEnd
            if (local % symbolSamples == 0) {
                val lsb = bitState and 1
                bitState = (bitState ushr 1) xor (if (lsb != 0) 0xB400 else 0)
            }
            val freq = if ((bitState and 1) == 0) 1200.0 else 2225.0
            fskPhase += TWO_PI * freq / sampleRateHz.toDouble()
            val env = raisedCosineWindow(local, (totalSamples - ansamEnd).coerceAtLeast(1), msToSamples(6).coerceAtLeast(1))
            out[i] = (0.64 * env * sin(fskPhase)).toFloat()
        }

        return out
    }

    private fun buildTrainingScrambler(totalSamples: Int, peerSeed: Int): FloatArray {
        val out = FloatArray(totalSamples)
        val probeEnd = msToSamples(320)
        val sweepEnd = msToSamples(580)

        // 1. V.34 L1/L2 multi-tone line probing comb (150 Hz harmonic grid across PSTN band)
        val probeFreqs = doubleArrayOf(
            450.0, 600.0, 750.0, 1050.0, 1200.0, 1350.0,
            1650.0, 1950.0, 2250.0, 2550.0, 2850.0, 3150.0,
        )
        val probeFade = msToSamples(8).coerceAtLeast(1)
        for (i in 0 until min(probeEnd, totalSamples)) {
            val t = i.toDouble() / sampleRateHz.toDouble()
            var sum = 0.0
            for (k in probeFreqs.indices) {
                // Newman-like quadratic phase offsets keep crest factor low and metallic!
                val phaseOffset = PI * k * k / probeFreqs.size.toDouble()
                sum += sin(TWO_PI * probeFreqs[k] * t + phaseOffset)
            }
            val env = raisedCosineWindow(i, probeEnd, probeFade)
            out[i] = (0.18 * env * sum).toFloat()
        }

        // 2. Baud-rate negotiation upward/dual-carrier sweep (1400->2600 Hz + counter-tone)
        val sweepLen = (sweepEnd - probeEnd).coerceAtLeast(1)
        var sweepPhaseA = 0.0
        var sweepPhaseB = 0.0
        for (i in probeEnd until min(sweepEnd, totalSamples)) {
            val progress = (i - probeEnd).toDouble() / sweepLen.toDouble()
            val freqA = 1350.0 + 1350.0 * progress
            val freqB = 2700.0 - 900.0 * progress
            sweepPhaseA += TWO_PI * freqA / sampleRateHz.toDouble()
            sweepPhaseB += TWO_PI * freqB / sampleRateHz.toDouble()
            val env = raisedCosineWindow(i - probeEnd, sweepLen, msToSamples(5).coerceAtLeast(1))
            out[i] = (env * (0.44 * sin(sweepPhaseA) + 0.34 * sin(sweepPhaseB))).toFloat()
        }

        // 3. Band-limited QAM/Trellis Equalizer Training Scrambler (voiceband 450..3200 Hz)
        var lfsr = ((peerSeed and 0xFFFF) or 0xACE1) and 0xFFFF
        // 2nd-order resonant bandpass state centered at ~1850 Hz (PSTN QAM carrier center)
        val f0 = 1850.0 / sampleRateHz.toDouble()
        val r = 0.84
        val a1 = -2.0 * r * cos(TWO_PI * f0)
        val a2 = r * r
        var y1 = 0.0
        var y2 = 0.0
        var x1 = 0.0
        var x2 = 0.0
        var carrierPhase = 0.0
        val scramblerLen = (totalSamples - sweepEnd).coerceAtLeast(1)

        for (i in sweepEnd until totalSamples) {
            val local = i - sweepEnd
            // Step Galois LFSR at 3200 baud symbol rate for authentic modem scrambler texture
            val baudStep = (sampleRateHz / 3200).coerceAtLeast(1)
            if (local % baudStep == 0) {
                val bit = ((lfsr ushr 0) xor (lfsr ushr 2) xor (lfsr ushr 3) xor (lfsr ushr 5)) and 1
                lfsr = (lfsr ushr 1) or (bit shl 15)
            }
            val pseudoNoise = (((lfsr and 0xFF).toDouble() / 127.5) - 1.0)
            val bp = (1.0 - r * r) * 0.5 * (pseudoNoise - x2) - a1 * y1 - a2 * y2
            x2 = x1
            x1 = pseudoNoise
            y2 = y1
            y1 = bp

            carrierPhase += TWO_PI * 1800.0 / sampleRateHz.toDouble()
            val qamMod = 0.62 * bp + 0.24 * sin(carrierPhase) * pseudoNoise
            val env = raisedCosineWindow(local, scramblerLen, msToSamples(8).coerceAtLeast(1))
            out[i] = (qamMod * env).toFloat()
        }

        return out
    }

    private fun buildSyncConfirm(totalSamples: Int, peerSeed: Int): FloatArray {
        val out = FloatArray(totalSamples)
        val lockChordEnd = msToSamples(250)
        val pip1Start = msToSamples(265)
        val pip1End = msToSamples(365)
        val pip2Start = msToSamples(395)

        // 1. Clean phase-locked harmonic carrier chord (880 Hz + 1320 Hz + 1760 Hz)
        val detune = ((peerSeed and 0x0F) - 8) * 0.5
        val chordFade = msToSamples(8).coerceAtLeast(1)
        for (i in 0 until min(lockChordEnd, totalSamples)) {
            val t = i.toDouble() / sampleRateHz.toDouble()
            val env = raisedCosineWindow(i, lockChordEnd, chordFade) * exp(-t * 2.4)
            val chord = 0.42 * sin(TWO_PI * (880.0 + detune) * t) +
                0.30 * sin(TWO_PI * 1320.0 * t) +
                0.20 * sin(TWO_PI * 1760.0 * t)
            out[i] = (env * chord).toFloat()
        }

        // 2. Crisp retro dual-pip confirmation (2093 Hz C7 -> 2637 Hz E7)
        val pipFade = msToSamples(4).coerceAtLeast(1)
        val pip1Len = (pip1End - pip1Start).coerceAtLeast(1)
        for (i in pip1Start until min(pip1End, totalSamples)) {
            val local = i - pip1Start
            val t = local.toDouble() / sampleRateHz.toDouble()
            val env = raisedCosineWindow(local, pip1Len, pipFade) * exp(-t * 5.0)
            out[i] = (0.65 * env * sin(TWO_PI * 2093.0 * t)).toFloat()
        }

        val pip2Len = (totalSamples - pip2Start).coerceAtLeast(1)
        for (i in pip2Start until totalSamples) {
            val local = i - pip2Start
            val t = local.toDouble() / sampleRateHz.toDouble()
            val env = raisedCosineWindow(local, pip2Len, pipFade) * exp(-t * 5.0)
            out[i] = (0.68 * env * (0.75 * sin(TWO_PI * 2637.0 * t) + 0.25 * sin(TWO_PI * 1318.5 * t))).toFloat()
        }

        return out
    }

    private fun buildConnectionFailed(totalSamples: Int): FloatArray {
        val out = FloatArray(totalSamples)
        // Two crisp North American reorder / fast-busy pulses (480 Hz + 620 Hz)
        val pulse1End = msToSamples(180)
        val pulse2Start = msToSamples(290)
        val pulse2End = msToSamples(470)
        val dropStart = msToSamples(520)

        val fade = msToSamples(5).coerceAtLeast(1)
        renderDualTone(out, 0, min(pulse1End, totalSamples), 480.0, 620.0, 0.44, fade)
        if (pulse2Start < totalSamples) {
            renderDualTone(out, pulse2Start, min(pulse2End, totalSamples), 480.0, 620.0, 0.44, fade)
        }

        // Descending 3-step carrier disconnect tone (960 Hz -> 640 Hz -> 420 Hz)
        if (dropStart < totalSamples) {
            val dropLen = totalSamples - dropStart
            val stepLen = (dropLen / 3).coerceAtLeast(1)
            val stepFreqs = doubleArrayOf(960.0, 640.0, 420.0)
            var phase = 0.0
            for (i in dropStart until totalSamples) {
                val local = i - dropStart
                val stepIdx = (local / stepLen).coerceAtMost(2)
                phase += TWO_PI * stepFreqs[stepIdx] / sampleRateHz.toDouble()
                val env = raisedCosineWindow(local, dropLen, fade)
                out[i] = (0.60 * env * sin(phase)).toFloat()
            }
        }

        return out
    }

    private fun renderDualTone(
        target: FloatArray,
        start: Int,
        endExclusive: Int,
        freqA: Double,
        freqB: Double,
        amplitudeEach: Double,
        fadeSamples: Int,
    ) {
        val len = endExclusive - start
        if (len <= 0) return
        for (i in 0 until len) {
            val t = i.toDouble() / sampleRateHz.toDouble()
            val env = raisedCosineWindow(i, len, fadeSamples)
            target[start + i] = (env * amplitudeEach * (sin(TWO_PI * freqA * t) + sin(TWO_PI * freqB * t))).toFloat()
        }
    }

    private fun applyBoundaryMicroFade(samples: FloatArray, fadeSamples: Int) {
        val fade = min(fadeSamples, samples.size / 2)
        if (fade <= 0) return
        for (i in 0 until fade) {
            val gain = 0.5f * (1.0f - cos(PI * i.toDouble() / fade.toDouble()).toFloat())
            samples[i] *= gain
            samples[samples.lastIndex - i] *= gain
        }
    }

    private fun quantizeToPcm16(floatWave: FloatArray, volume: Float): ShortArray {
        val pcm = ShortArray(floatWave.size)
        for (i in floatWave.indices) {
            val raw = floatWave[i] * volume
            // Smooth soft-knee limiter prevents harsh digital clipping on multi-tone peaks
            val softLimited = raw / (1.0f + 0.18f * abs(raw))
            val scaled = (softLimited * MAX_SAFE_PCM_AMPLITUDE).roundToInt()
                .coerceIn(-MAX_SAFE_PCM_AMPLITUDE, MAX_SAFE_PCM_AMPLITUDE)
            pcm[i] = scaled.toShort()
        }
        return pcm
    }

    private fun raisedCosineWindow(index: Int, totalLength: Int, fadeSamples: Int): Double {
        if (totalLength <= 0) return 0.0
        val fade = min(fadeSamples, totalLength / 2)
        if (fade <= 0) return 1.0
        return when {
            index < fade -> 0.5 * (1.0 - cos(PI * index.toDouble() / fade.toDouble()))
            index >= totalLength - fade -> {
                val rem = (totalLength - 1 - index).coerceAtLeast(0)
                0.5 * (1.0 - cos(PI * rem.toDouble() / fade.toDouble()))
            }
            else -> 1.0
        }
    }

    private fun msToSamples(durationMs: Int): Int =
        ((sampleRateHz.toLong() * durationMs.toLong()) / 1000L).toInt().coerceAtLeast(1)

    companion object {
        const val DEFAULT_SAMPLE_RATE_HZ: Int = 16_000
        const val DEFAULT_PEER_SEED: Int = 0x444D_3536 // "DM56"
        private const val MAX_SAFE_PCM_AMPLITUDE: Int = 30_500
        private const val TWO_PI: Double = 2.0 * PI

        private val DTMF_KEYPAD_CHARS = charArrayOf(
            '0', '1', '2', '3', '4', '5', '6', '7',
            '8', '9', 'A', 'B', 'C', 'D', '*', '#',
        )

        /**
         * Maps any character (including hex NodeId digits `0-9`, `A-F`, `*`, `#`) to its
         * standard ITU-T Q.23 `(lowGroupHz, highGroupHz)` pair.
         */
        fun dtmfFrequenciesForChar(ch: Char): Pair<Double, Double> {
            val normalized = when (val upper = ch.uppercaseChar()) {
                'E' -> '*'
                'F' -> '#'
                in '0'..'9', in 'A'..'D', '*', '#' -> upper
                else -> DTMF_KEYPAD_CHARS[(upper.code and 0x7FFF) % DTMF_KEYPAD_CHARS.size]
            }
            return when (normalized) {
                '1' -> 697.0 to 1209.0
                '2' -> 697.0 to 1336.0
                '3' -> 697.0 to 1477.0
                'A' -> 697.0 to 1633.0
                '4' -> 770.0 to 1209.0
                '5' -> 770.0 to 1336.0
                '6' -> 770.0 to 1477.0
                'B' -> 770.0 to 1633.0
                '7' -> 852.0 to 1209.0
                '8' -> 852.0 to 1336.0
                '9' -> 852.0 to 1477.0
                'C' -> 852.0 to 1633.0
                '*' -> 941.0 to 1209.0
                '0' -> 941.0 to 1336.0
                '#' -> 941.0 to 1477.0
                'D' -> 941.0 to 1633.0
                else -> 697.0 to 1209.0
            }
        }

        /** Deterministically hashes a peer NodeId / address string into a 32-bit seed. */
        fun peerSeedFromIdentifier(identifier: String): Int {
            if (identifier.isBlank()) return DEFAULT_PEER_SEED
            var hash = -0x7ee3_623b // FNV-1a 32-bit offset basis
            for (c in identifier.trim().lowercase()) {
                hash = (hash xor c.code) * 0x0100_0193
            }
            return if (hash == 0) DEFAULT_PEER_SEED else hash
        }

        /** Extracts a deterministic keypad dialing sequence from [peerSeed]. */
        fun dialStringFromSeed(peerSeed: Int, digitCount: Int = 7): String {
            require(digitCount in 1..16) { "digitCount must be in 1..16" }
            var state = if (peerSeed == 0) DEFAULT_PEER_SEED else peerSeed
            val sb = StringBuilder(digitCount)
            repeat(digitCount) {
                state = state xor (state shl 13)
                state = state xor (state ushr 17)
                state = state xor (state shl 5)
                val idx = (state ushr 1) % DTMF_KEYPAD_CHARS.size
                sb.append(DTMF_KEYPAD_CHARS[idx])
            }
            return sb.toString()
        }
    }
}
