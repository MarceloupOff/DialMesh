package com.dialmesh.audio

import java.util.TreeMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Outcome of a single 20 ms playout tick from [AdaptiveJitterBuffer.pop].
 */
sealed interface JitterPopResult {
    /** Exact expected packet in sequence was available in time. */
    data class Frame(
        val sequenceNumber: Long,
        val payload: ByteArray,
        val arrivalTimestampMs: Long,
    ) : JitterPopResult

    /**
     * Packet [missingSequenceNumber] was lost/late, BUT packet [nextSequenceNumber] (`N + 1`)
     * has already arrived in the jitter buffer. The caller should invoke
     * `VoiceCodec.decodeFec(nextPacketPayload)` to reconstruct frame `N`; packet `N + 1`
     * remains buffered for normal decoding on the next playout tick.
     */
    data class NextFrameForFec(
        val missingSequenceNumber: Long,
        val nextSequenceNumber: Long,
        val nextPacketPayload: ByteArray,
    ) : JitterPopResult

    /**
     * Packet [missingSequenceNumber] is missing and `N + 1` is not available; caller should
     * invoke `VoiceCodec.decodePlc()` to conceal the 20 ms gap smoothly.
     */
    data class MissingFrameForPlc(
        val missingSequenceNumber: Long,
    ) : JitterPopResult

    /**
     * Initial pre-buffering or post-stall re-buffering in progress; caller should play silence
     * until [bufferedFrames] reaches [targetFrames].
     */
    data class Buffering(
        val bufferedFrames: Int,
        val targetFrames: Int,
    ) : JitterPopResult
}

data class JitterBufferStats(
    val bufferedFrames: Int,
    val targetDepthFrames: Int,
    val targetDepthMs: Int,
    val estimatedJitterMs: Double,
    val packetsReceived: Long,
    val framesPlayed: Long,
    val fecRecoveriesSignaled: Long,
    val plcFramesSignaled: Long,
    val duplicatePacketsDropped: Long,
    val latePacketsDropped: Long,
    val overflowPacketsDropped: Long,
    val underrunEvents: Long,
    val isPlayoutActive: Boolean,
)

/**
 * Bounded, clock-abstracted adaptive VoIP jitter buffer with RFC 3550 EWMA interarrival
 * jitter estimation, out-of-order resequencing, duplicate/late rejection, and Opus FEC/PLC
 * playout signaling.
 *
 * Defaults:
 * - 20 ms frames
 * - Adaptive target depth: `2..8` frames (`40..160 ms`), initial `3` frames (`60 ms`)
 * - Hard maximum capacity: `25` frames (`500 ms`) — drops oldest queued frames on burst
 *   overflow so Bluetooth RFCOMM stalls never leave permanent half-second voice lag!
 */
class AdaptiveJitterBuffer(
    val frameDurationMs: Int = 20,
    val minTargetDepthFrames: Int = 2,
    val maxTargetDepthFrames: Int = 8,
    initialTargetDepthFrames: Int = 3,
    val maxCapacityFrames: Int = 25,
    val maxConsecutivePlcBeforeRebuffer: Int = 10,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    init {
        require(frameDurationMs > 0) { "frameDurationMs must be > 0" }
        require(minTargetDepthFrames >= 1) { "minTargetDepthFrames must be >= 1" }
        require(maxTargetDepthFrames >= minTargetDepthFrames) {
            "maxTargetDepthFrames ($maxTargetDepthFrames) must be >= minTargetDepthFrames ($minTargetDepthFrames)"
        }
        require(initialTargetDepthFrames in minTargetDepthFrames..maxTargetDepthFrames) {
            "initialTargetDepthFrames must be in $minTargetDepthFrames..$maxTargetDepthFrames"
        }
        require(maxCapacityFrames >= maxTargetDepthFrames) {
            "maxCapacityFrames ($maxCapacityFrames) must be >= maxTargetDepthFrames ($maxTargetDepthFrames)"
        }
        require(maxConsecutivePlcBeforeRebuffer >= 1) {
            "maxConsecutivePlcBeforeRebuffer must be >= 1"
        }
    }

    private data class QueuedPacket(
        val sequenceNumber: Long,
        val payload: ByteArray,
        val arrivalMs: Long,
    )

    private val lock = ReentrantLock()
    private val queue = TreeMap<Long, QueuedPacket>()

    private var targetDepthFrames: Int = initialTargetDepthFrames
    private val initialTargetFrames: Int = initialTargetDepthFrames

    private var playoutActive: Boolean = false
    private var nextExpectedSeq: Long? = null

    // RFC 3550 jitter estimation state
    private var lastArrivalSeq: Long? = null
    private var lastArrivalTimeMs: Long = 0L
    private var jitterEstimateMs: Double = 0.0
    private var consecutiveOnTimePops: Int = 0
    private var consecutiveEmptyPlcPops: Int = 0

    // Telemetry counters
    private var packetsReceived: Long = 0L
    private var framesPlayed: Long = 0L
    private var fecSignaled: Long = 0L
    private var plcSignaled: Long = 0L
    private var duplicatesDropped: Long = 0L
    private var lateDropped: Long = 0L
    private var overflowDropped: Long = 0L
    private var underrunEvents: Long = 0L

    val size: Int
        get() = lock.withLock { queue.size }

    val currentTargetDepthFrames: Int
        get() = lock.withLock { targetDepthFrames }

    val estimatedJitterMs: Double
        get() = lock.withLock { jitterEstimateMs }

    /**
     * Pushes an incoming encoded voice packet into the jitter buffer.
     * @return `true` if accepted into the buffer, `false` if rejected as duplicate/late/empty.
     */
    fun push(
        sequenceNumber: Long,
        payload: ByteArray,
        arrivalTimestampMs: Long = clockMs(),
    ): Boolean = lock.withLock {
        require(sequenceNumber >= 0L) { "sequenceNumber must be non-negative: $sequenceNumber" }
        if (payload.isEmpty()) {
            return false
        }
        packetsReceived++

        updateJitterEstimateLocked(sequenceNumber, arrivalTimestampMs)

        val expected = nextExpectedSeq
        if (playoutActive && expected != null && sequenceNumber < expected) {
            lateDropped++
            return false
        }

        if (queue.containsKey(sequenceNumber)) {
            duplicatesDropped++
            return false
        }

        queue[sequenceNumber] = QueuedPacket(
            sequenceNumber = sequenceNumber,
            payload = payload.copyOf(),
            arrivalMs = arrivalTimestampMs,
        )

        if (!playoutActive && expected == null) {
            nextExpectedSeq = queue.firstKey()
        } else if (!playoutActive && expected != null && sequenceNumber < expected) {
            // Earlier sequence arrived while still pre-buffering
            nextExpectedSeq = sequenceNumber
        }

        // Enforce strict upper latency bound by evicting oldest frames on burst overflow
        while (queue.size > maxCapacityFrames) {
            val evicted = queue.pollFirstEntry()
            if (evicted != null) {
                overflowDropped++
                val currentExpected = nextExpectedSeq
                if (currentExpected != null && evicted.key >= currentExpected) {
                    nextExpectedSeq = queue.firstKey()
                }
            }
        }

        adaptTargetDepthLocked(allowShrink = false)
        true
    }

    /** Convenience overload for 32-bit sequence numbers. */
    fun push(
        sequenceNumber: Int,
        payload: ByteArray,
        arrivalTimestampMs: Long = clockMs(),
    ): Boolean = push(sequenceNumber.toLong() and 0xFFFF_FFFFL, payload, arrivalTimestampMs)

    /**
     * Pops the action for the next 20 ms playout tick.
     */
    fun pop(): JitterPopResult = lock.withLock {
        if (!playoutActive) {
            if (queue.size < targetDepthFrames) {
                return JitterPopResult.Buffering(
                    bufferedFrames = queue.size,
                    targetFrames = targetDepthFrames,
                )
            }
            playoutActive = true
            consecutiveEmptyPlcPops = 0
            if (nextExpectedSeq == null || queue.firstKey() < nextExpectedSeq!!) {
                nextExpectedSeq = queue.firstKey()
            }
        }

        val expected = nextExpectedSeq ?: run {
            playoutActive = false
            return JitterPopResult.Buffering(bufferedFrames = 0, targetFrames = targetDepthFrames)
        }

        // Case 1: Exact expected sequence number is ready!
        val exact = queue.remove(expected)
        if (exact != null) {
            nextExpectedSeq = expected + 1L
            framesPlayed++
            consecutiveEmptyPlcPops = 0
            consecutiveOnTimePops++

            // If buffer has built up excessive slack well above targetDepth + margin, trim gently
            // during continuous speech overrun; otherwise gradually decay targetDepth if stable.
            if (consecutiveOnTimePops >= 50) {
                consecutiveOnTimePops = 0
                adaptTargetDepthLocked(allowShrink = true)
            }
            return JitterPopResult.Frame(
                sequenceNumber = exact.sequenceNumber,
                payload = exact.payload,
                arrivalTimestampMs = exact.arrivalMs,
            )
        }

        consecutiveOnTimePops = 0

        // Case 2: Packet `expected` is missing, BUT `expected + 1` is already buffered -> Opus FEC!
        val nextPkt = queue[expected + 1L]
        if (nextPkt != null) {
            nextExpectedSeq = expected + 1L
            fecSignaled++
            consecutiveEmptyPlcPops = 0
            return JitterPopResult.NextFrameForFec(
                missingSequenceNumber = expected,
                nextSequenceNumber = nextPkt.sequenceNumber,
                nextPacketPayload = nextPkt.payload,
            )
        }

        // Case 3: Packet `expected` is missing and later packets (`expected + 2`...) ARE in queue
        // -> Gap loss (packet dropped or severely out-of-order): conceal `expected` via PLC and advance!
        if (queue.isNotEmpty()) {
            nextExpectedSeq = expected + 1L
            plcSignaled++
            consecutiveEmptyPlcPops = 0
            return JitterPopResult.MissingFrameForPlc(missingSequenceNumber = expected)
        }

        // Case 4: Queue is completely empty (network stall / jitter spike underrun)
        if (consecutiveEmptyPlcPops == 0) {
            underrunEvents++
            // Bump target depth by +1 frame on underrun to absorb jitter bursts smoothly
            targetDepthFrames = min(maxTargetDepthFrames, targetDepthFrames + 1)
        }

        consecutiveEmptyPlcPops++
        if (consecutiveEmptyPlcPops > maxConsecutivePlcBeforeRebuffer) {
            // Stream stalled (> 200 ms); transition cleanly back to Buffering until packets resume
            playoutActive = false
            nextExpectedSeq = null
            consecutiveEmptyPlcPops = 0
            return JitterPopResult.Buffering(
                bufferedFrames = 0,
                targetFrames = targetDepthFrames,
            )
        }

        nextExpectedSeq = expected + 1L
        plcSignaled++
        return JitterPopResult.MissingFrameForPlc(missingSequenceNumber = expected)
    }

    fun snapshotStats(): JitterBufferStats = lock.withLock {
        JitterBufferStats(
            bufferedFrames = queue.size,
            targetDepthFrames = targetDepthFrames,
            targetDepthMs = targetDepthFrames * frameDurationMs,
            estimatedJitterMs = jitterEstimateMs,
            packetsReceived = packetsReceived,
            framesPlayed = framesPlayed,
            fecRecoveriesSignaled = fecSignaled,
            plcFramesSignaled = plcSignaled,
            duplicatePacketsDropped = duplicatesDropped,
            latePacketsDropped = lateDropped,
            overflowPacketsDropped = overflowDropped,
            underrunEvents = underrunEvents,
            isPlayoutActive = playoutActive,
        )
    }

    fun reset() = lock.withLock {
        queue.clear()
        targetDepthFrames = initialTargetFrames
        playoutActive = false
        nextExpectedSeq = null
        lastArrivalSeq = null
        lastArrivalTimeMs = 0L
        jitterEstimateMs = 0.0
        consecutiveOnTimePops = 0
        consecutiveEmptyPlcPops = 0
    }

    private fun updateJitterEstimateLocked(seq: Long, arrivalMs: Long) {
        val prevSeq = lastArrivalSeq
        if (prevSeq != null && seq != prevSeq) {
            val arrivalDeltaMs = (arrivalMs - lastArrivalTimeMs).toDouble()
            val nominalSendDeltaMs = ((seq - prevSeq) * frameDurationMs).toDouble()
            // Cap extreme multi-second silence/reconnect gaps so a single pause doesn't pin jitter
            if (abs(nominalSendDeltaMs) <= 2_000.0 && abs(arrivalDeltaMs) <= 2_000.0) {
                val transitDiff = abs(arrivalDeltaMs - nominalSendDeltaMs)
                // RFC 3550 Section 6.4.1 EWMA: J = J + (|D| - J) / 16
                jitterEstimateMs += (transitDiff - jitterEstimateMs) / 16.0
            }
        }
        lastArrivalSeq = seq
        lastArrivalTimeMs = arrivalMs
    }

    private fun adaptTargetDepthLocked(allowShrink: Boolean) {
        // Desired playout cushion ~= 2.2x interarrival jitter + 1 frame base safety margin
        val desiredFrames = ceil((jitterEstimateMs * 2.2) / frameDurationMs.toDouble()).roundToInt() + 1
        val clampedDesired = desiredFrames.coerceIn(minTargetDepthFrames, maxTargetDepthFrames)

        if (clampedDesired > targetDepthFrames) {
            // Expand promptly when jitter rises
            targetDepthFrames = clampedDesired
        } else if (allowShrink && clampedDesired < targetDepthFrames && consecutiveEmptyPlcPops == 0) {
            // Shrink by at most 1 frame after sustained smooth playout to avoid oscillation
            targetDepthFrames = max(clampedDesired, targetDepthFrames - 1)
        }
    }
}
