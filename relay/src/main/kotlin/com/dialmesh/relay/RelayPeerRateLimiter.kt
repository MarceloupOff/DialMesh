package com.dialmesh.relay

import kotlin.math.min

/**
 * Thread-safe token-bucket rate limiter enforcing per-peer packets/sec and bytes/sec budgets
 * on relayed traffic so a noisy or malicious peer cannot starve the relay phone's Bluetooth radio,
 * CPU, or battery.
 *
 * Default budget comfortably sustains a 32 kbps Opus VoIP stream (~50 pkt/s, ~4.5 KB/s) plus
 * signaling bursts while blocking packet floods.
 */
class RelayPeerRateLimiter(
    val maxBytesPerSecond: Long = DEFAULT_MAX_BYTES_PER_SECOND,
    val burstBytesCapacity: Long = DEFAULT_BURST_BYTES_CAPACITY,
    val maxPacketsPerSecond: Double = DEFAULT_MAX_PACKETS_PER_SECOND,
    val burstPacketsCapacity: Double = DEFAULT_BURST_PACKETS_CAPACITY,
    private val nanoClock: () -> Long = System::nanoTime,
) {
    private class PeerBucket(
        var byteTokens: Double,
        var packetTokens: Double,
        var lastRefillNano: Long,
    )

    private val lock = Any()
    private val buckets = HashMap<String, PeerBucket>()

    /**
     * Attempts to consume tokens for forwarding a frame of size [packetBytes] from [peerKey].
     * Returns `true` if allowed, `false` if rate-limited.
     */
    fun tryAcquire(peerKey: String, packetBytes: Int): Boolean {
        if (packetBytes < 0) return false
        val costBytes = packetBytes.coerceAtLeast(1).toDouble()
        val nowNano = nanoClock()
        synchronized(lock) {
            val bucket = buckets.getOrPut(peerKey) {
                PeerBucket(
                    byteTokens = burstBytesCapacity.toDouble(),
                    packetTokens = burstPacketsCapacity,
                    lastRefillNano = nowNano,
                )
            }
            val elapsedSec = ((nowNano - bucket.lastRefillNano).coerceAtLeast(0L)) / 1_000_000_000.0
            if (elapsedSec > 0.0) {
                bucket.byteTokens = min(
                    burstBytesCapacity.toDouble(),
                    bucket.byteTokens + elapsedSec * maxBytesPerSecond.toDouble(),
                )
                bucket.packetTokens = min(
                    burstPacketsCapacity,
                    bucket.packetTokens + elapsedSec * maxPacketsPerSecond,
                )
                bucket.lastRefillNano = nowNano
            }
            if (bucket.byteTokens < costBytes || bucket.packetTokens < 1.0) {
                return false
            }
            bucket.byteTokens -= costBytes
            bucket.packetTokens -= 1.0
            return true
        }
    }

    fun removePeer(peerKey: String) {
        synchronized(lock) {
            buckets.remove(peerKey)
        }
    }

    fun clear() {
        synchronized(lock) {
            buckets.clear()
        }
    }

    companion object {
        const val DEFAULT_MAX_BYTES_PER_SECOND: Long = 16_384L // 16 KB/s (~128 kbps ceiling per peer)
        const val DEFAULT_BURST_BYTES_CAPACITY: Long = 24_576L // 24 KB burst tolerance
        const val DEFAULT_MAX_PACKETS_PER_SECOND: Double = 85.0 // 20ms VoIP = 50 pkt/s + control headroom
        const val DEFAULT_BURST_PACKETS_CAPACITY: Double = 120.0
    }
}
