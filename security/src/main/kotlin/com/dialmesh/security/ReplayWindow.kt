package com.dialmesh.security

/**
 * 128-packet bitmask anti-replay sliding window (`windowSize = 128`, modeled with two 64-bit unsigned bitmasks,
 * also configurable to `64`).
 *
 * CRITICAL INVARIANT:
 * - Call [canAccept] BEFORE attempting AEAD tag verification to cheaply drop duplicates and ancient sequences.
 * - Call [commitVerified] ONLY AFTER AEAD authentication tag verification succeeds!
 *   Thus forged/tampered packets with a huge sequence number NEVER advance the replay window or DoS legitimate audio!
 */
class ReplayWindow(
    val windowSize: Int = DEFAULT_WINDOW_SIZE,
) {
    init {
        require(windowSize == 64 || windowSize == 128) {
            "ReplayWindow supports 64-packet or 128-packet bitmask windows, got $windowSize"
        }
    }

    private var initialized: Boolean = false
    private var highestSeq: Long = -1L

    // Bit 0 of lowMask represents highestSeq; bit k represents (highestSeq - k).
    // lowMask covers offsets [0..63], highMask covers offsets [64..127].
    private var lowMask: Long = 0L
    private var highMask: Long = 0L

    val highestSeenSequence: Long
        @Synchronized get() = highestSeq

    val hasSeenAny: Boolean
        @Synchronized get() = initialized

    /**
     * Checks whether [sequenceNumber] is eligible for decryption without mutating window state.
     */
    @Synchronized
    fun canAccept(sequenceNumber: Long): ReplayCheckResult {
        if (sequenceNumber < 0L) {
            return ReplayCheckResult.InvalidNegativeSequence
        }
        if (!initialized) {
            return ReplayCheckResult.Acceptable
        }
        if (sequenceNumber > highestSeq) {
            return ReplayCheckResult.Acceptable
        }

        val age = highestSeq - sequenceNumber
        // Reject any packet sequence <= highestSeq - windowSize (i.e. age >= windowSize)
        if (age >= windowSize) {
            return ReplayCheckResult.AncientSequence(sequenceNumber, highestSeq, windowSize)
        }

        val bitIndex = age.toInt()
        val alreadySeen = if (bitIndex < 64) {
            (lowMask and (1L shl bitIndex)) != 0L
        } else {
            (highMask and (1L shl (bitIndex - 64))) != 0L
        }
        return if (alreadySeen) {
            ReplayCheckResult.DuplicateReplay(sequenceNumber)
        } else {
            ReplayCheckResult.Acceptable
        }
    }

    /**
     * Commits [sequenceNumber] into the sliding window AFTER AEAD authentication succeeds.
     * Throws [SecurityException] if [sequenceNumber] is a replay or ancient (guards against race conditions).
     */
    @Synchronized
    fun commitVerified(sequenceNumber: Long) {
        when (val check = canAccept(sequenceNumber)) {
            is ReplayCheckResult.Acceptable -> Unit
            is ReplayCheckResult.DuplicateReplay ->
                throw SecurityException("Duplicate packet replay rejected: seq=${check.sequenceNumber}")
            is ReplayCheckResult.AncientSequence ->
                throw SecurityException(
                    "Ancient packet sequence rejected: seq=${check.sequenceNumber}, highest=${check.highestSeq}, window=${check.windowSize}",
                )
            ReplayCheckResult.InvalidNegativeSequence ->
                throw SecurityException("Negative packet sequence number rejected: seq=$sequenceNumber")
        }

        if (!initialized) {
            initialized = true
            highestSeq = sequenceNumber
            lowMask = 1L // bit 0 marks highestSeq itself as seen
            highMask = 0L
            return
        }

        if (sequenceNumber > highestSeq) {
            val shift = sequenceNumber - highestSeq
            shiftWindowLeft(shift)
            highestSeq = sequenceNumber
            lowMask = lowMask or 1L
        } else {
            val bitIndex = (highestSeq - sequenceNumber).toInt()
            if (bitIndex < 64) {
                lowMask = lowMask or (1L shl bitIndex)
            } else {
                highMask = highMask or (1L shl (bitIndex - 64))
            }
        }
    }

    @Synchronized
    fun reset() {
        initialized = false
        highestSeq = -1L
        lowMask = 0L
        highMask = 0L
    }

    private fun shiftWindowLeft(shiftAmount: Long) {
        if (shiftAmount >= windowSize) {
            lowMask = 0L
            highMask = 0L
            return
        }
        val s = shiftAmount.toInt()
        if (windowSize == 64) {
            lowMask = if (s >= 64) 0L else (lowMask shl s)
            highMask = 0L
        } else {
            // 128-bit left shift across (highMask, lowMask)
            if (s >= 64) {
                val rem = s - 64
                highMask = if (rem == 0) lowMask else (lowMask shl rem)
                lowMask = 0L
            } else if (s > 0) {
                highMask = (highMask shl s) or (lowMask ushr (64 - s))
                lowMask = lowMask shl s
            }
        }
    }

    companion object {
        const val DEFAULT_WINDOW_SIZE = 128
    }
}

sealed interface ReplayCheckResult {
    data object Acceptable : ReplayCheckResult
    data object InvalidNegativeSequence : ReplayCheckResult
    data class DuplicateReplay(val sequenceNumber: Long) : ReplayCheckResult
    data class AncientSequence(
        val sequenceNumber: Long,
        val highestSeq: Long,
        val windowSize: Int,
    ) : ReplayCheckResult
}
