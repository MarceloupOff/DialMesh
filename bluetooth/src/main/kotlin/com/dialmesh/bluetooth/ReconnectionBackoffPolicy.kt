package com.dialmesh.bluetooth

import kotlin.math.min
import kotlin.random.Random

/**
 * Controlled exponential backoff calculator (`1s -> 2s -> 4s -> 8s -> 16s -> max 30s`)
 * with bounded random jitter and explicit maximum attempts cap to prevent infinite battery-draining
 * reconnect loops over Bluetooth Classic RFCOMM.
 */
class ReconnectionBackoffPolicy(
    val initialDelayMs: Long = BluetoothConstants.INITIAL_RECONNECT_DELAY_MS,
    val maxDelayMs: Long = BluetoothConstants.MAX_RECONNECT_DELAY_MS,
    val maxAttempts: Int = BluetoothConstants.DEFAULT_MAX_RECONNECT_ATTEMPTS,
    val jitterRatio: Double = BluetoothConstants.RECONNECT_JITTER_RATIO,
    private val random: Random = Random.Default,
) {
    init {
        require(initialDelayMs > 0L) { "initialDelayMs must be positive" }
        require(maxDelayMs >= initialDelayMs) { "maxDelayMs must be >= initialDelayMs" }
        require(maxAttempts >= 0) { "maxAttempts must be >= 0" }
        require(jitterRatio in 0.0..0.5) { "jitterRatio must be in 0.0..0.5" }
    }

    /**
     * Computes the backoff delay in milliseconds for 1-based [attempt] (`1..maxAttempts`),
     * or returns `null` if [attempt] exceeds [maxAttempts].
     */
    fun nextDelayMs(attempt: Int): Long? {
        if (attempt < 1 || attempt > maxAttempts) return null
        val shift = (attempt - 1).coerceAtMost(20)
        val exponential = initialDelayMs.saturatingShl(shift)
        val capped = min(exponential, maxDelayMs)
        if (jitterRatio == 0.0) return capped
        val maxJitter = (capped * jitterRatio).toLong()
        if (maxJitter <= 0L) return capped
        val delta = synchronized(random) { random.nextLong(-maxJitter, maxJitter + 1L) }
        return (capped + delta).coerceIn(1L, maxDelayMs)
    }

    /**
     * Base (jitter-free) delay for deterministic assertions.
     */
    fun baseDelayMs(attempt: Int): Long? {
        if (attempt < 1 || attempt > maxAttempts) return null
        val shift = (attempt - 1).coerceAtMost(20)
        return min(initialDelayMs.saturatingShl(shift), maxDelayMs)
    }

    private fun Long.saturatingShl(bits: Int): Long {
        if (bits <= 0) return this
        val maxBeforeShift = Long.MAX_VALUE shr bits
        return if (this > maxBeforeShift) Long.MAX_VALUE else (this shl bits)
    }
}
