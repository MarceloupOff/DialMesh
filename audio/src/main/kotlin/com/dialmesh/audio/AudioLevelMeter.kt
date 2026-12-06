package com.dialmesh.audio

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Snapshot of instantaneous voice signal level for UI VU meters and diagnostics.
 * Contains zero raw audio samples to preserve user privacy.
 */
data class AudioLevelSnapshot(
    val rmsNormalized: Float = 0.0f,
    val peakNormalized: Float = 0.0f,
    val dbfs: Float = MIN_DBFS,
    val isMuted: Boolean = false,
    val isSpeechLikely: Boolean = false,
) {
    companion object {
        const val MIN_DBFS: Float = -96.0f
        const val SPEECH_THRESHOLD_DBFS: Float = -42.0f

        val SILENT = AudioLevelSnapshot()
        val MUTED = AudioLevelSnapshot(isMuted = true)
    }
}

/**
 * Allocation-free 16-bit PCM signal level analyzer.
 */
object AudioLevelMeter {
    private const val FULL_SCALE = 32768.0

    fun measure(
        pcm: ShortArray,
        offset: Int = 0,
        length: Int = pcm.size - offset,
        isMuted: Boolean = false,
    ): AudioLevelSnapshot {
        if (isMuted || length <= 0 || offset < 0 || offset + length > pcm.size) {
            return if (isMuted) AudioLevelSnapshot.MUTED else AudioLevelSnapshot.SILENT
        }

        var sumSquares = 0.0
        var peakAbs = 0
        for (i in offset until (offset + length)) {
            val s = pcm[i].toInt()
            val mag = if (s == Short.MIN_VALUE.toInt()) 32768 else abs(s)
            if (mag > peakAbs) {
                peakAbs = mag
            }
            sumSquares += s.toDouble() * s.toDouble()
        }

        val rmsRaw = sqrt(sumSquares / length.toDouble())
        val rmsNorm = (rmsRaw / FULL_SCALE).toFloat().coerceIn(0.0f, 1.0f)
        val peakNorm = (peakAbs.toDouble() / FULL_SCALE).toFloat().coerceIn(0.0f, 1.0f)

        val dbfs = if (rmsNorm <= 1.5849e-5f) {
            AudioLevelSnapshot.MIN_DBFS
        } else {
            max(AudioLevelSnapshot.MIN_DBFS, (20.0 * log10(rmsNorm.toDouble())).toFloat())
                .coerceAtMost(0.0f)
        }

        return AudioLevelSnapshot(
            rmsNormalized = rmsNorm,
            peakNormalized = peakNorm,
            dbfs = dbfs,
            isMuted = false,
            isSpeechLikely = dbfs >= AudioLevelSnapshot.SPEECH_THRESHOLD_DBFS,
        )
    }
}
