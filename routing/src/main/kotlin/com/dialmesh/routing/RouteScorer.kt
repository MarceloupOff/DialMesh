package com.dialmesh.routing

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

/**
 * Live EWMA-smoothed link quality tracker for a direct 1-hop RFCOMM neighbor.
 *
 * Tracks:
 * - Smoothed RTT (`rttEwmaMs`),
 * - RFC 3550-style inter-arrival / RTT deviation jitter (`jitterEwmaMs`),
 * - Smoothed packet/probe loss ratio (`lossRatioEwma` in `0.0..1.0`),
 * - Link uptime stability (`connectedSinceMs`),
 * - Relay capability & free capacity advertised by the neighbor.
 */
class NeighborLinkTracker(
    val connectedSinceMs: Long,
    initialRttMs: Double = DEFAULT_INITIAL_RTT_MS,
) {
    var rttEwmaMs: Double = initialRttMs.coerceAtLeast(1.0)
        private set

    var jitterEwmaMs: Double = 0.0
        private set

    var lossRatioEwma: Double = 0.0
        private set

    var lastUpdatedMs: Long = connectedSinceMs
        private set

    var sampleCount: Long = 0L
        private set

    var relayAvailable: Boolean = false
    var activeConnections: Int = 1
    var maxConnections: Int = 4

    private var lastRawRttMs: Double? = null

    /**
     * Records a successful RTT probe or frame delivery measurement.
     */
    fun recordSuccess(rttSampleMs: Double, nowMs: Long) {
        val cleanRtt = rttSampleMs.coerceIn(0.5, 10_000.0)
        val prevRtt = lastRawRttMs
        if (prevRtt == null) {
            rttEwmaMs = cleanRtt
        } else {
            val diff = abs(cleanRtt - prevRtt)
            jitterEwmaMs += JITTER_ALPHA * (diff - jitterEwmaMs)
            rttEwmaMs += RTT_ALPHA * (cleanRtt - rttEwmaMs)
        }
        lastRawRttMs = cleanRtt
        lossRatioEwma = ((1.0 - LOSS_ALPHA) * lossRatioEwma).coerceIn(0.0, 1.0)
        sampleCount += 1L
        lastUpdatedMs = max(lastUpdatedMs, nowMs)
    }

    /**
     * Records a missed PING/PONG probe or detected sequence gap.
     */
    fun recordLossEvent(missedCount: Int = 1, nowMs: Long) {
        val count = missedCount.coerceIn(1, 10)
        repeat(count) {
            lossRatioEwma = ((1.0 - LOSS_ALPHA) * lossRatioEwma + LOSS_ALPHA * 1.0).coerceIn(0.0, 1.0)
        }
        lastUpdatedMs = max(lastUpdatedMs, nowMs)
    }

    /**
     * Synchronizes metrics from an external snapshot (e.g. `BluetoothConnectionManager` RTT/loss stats).
     */
    fun syncFromDirectLinkMetrics(
        rttMs: Double,
        jitterMs: Double,
        lossRatio: Double,
        nowMs: Long,
    ) {
        rttEwmaMs = rttMs.coerceIn(0.5, 10_000.0)
        jitterEwmaMs = jitterMs.coerceAtLeast(0.0)
        lossRatioEwma = lossRatio.coerceIn(0.0, 1.0)
        lastRawRttMs = rttEwmaMs
        sampleCount += 1L
        lastUpdatedMs = max(lastUpdatedMs, nowMs)
    }

    fun uptimeMs(nowMs: Long): Long = (nowMs - connectedSinceMs).coerceAtLeast(0L)

    companion object {
        const val DEFAULT_INITIAL_RTT_MS: Double = 35.0
        private const val RTT_ALPHA: Double = 0.20
        private const val JITTER_ALPHA: Double = 0.125
        private const val LOSS_ALPHA: Double = 0.15
    }
}

/**
 * Pure, deterministic composite route scoring function used by `MeshRouter`.
 *
 * Evaluates candidate paths (`0.0 .. 150.0`) from:
 * 1. Link stability / uptime saturation curve,
 * 2. End-to-end RTT latency penalty,
 * 3. Observed packet loss ratio penalty,
 * 4. Jitter penalty,
 * 5. Multi-hop relay hop-count penalty,
 * 6. Relay available capacity bonus,
 * 7. **Direct-path preference**: any direct 1-hop RFCOMM connection whose RTT and packet loss
 *    are within usable realtime voice thresholds (`rttMs <= MAX_USABLE_DIRECT_RTT_MS` and
 *    `lossRatio <= MAX_USABLE_DIRECT_LOSS_RATIO`) receives [DIRECT_PATH_PREFERENCE_BONUS],
 *    guaranteeing direct RFCOMM is always chosen over relayed paths unless the direct link
 *    is genuinely degraded beyond usable voice bounds.
 */
object RouteScorer {
    /** Usable direct-link RTT threshold for interactive Opus voice (ms). */
    const val MAX_USABLE_DIRECT_RTT_MS: Double = 320.0

    /** Usable direct-link packet loss threshold (22% — Opus FEC+PLC handles up to ~20%). */
    const val MAX_USABLE_DIRECT_LOSS_RATIO: Double = 0.22

    /**Usable direct-link jitter threshold (ms). */
    const val MAX_USABLE_DIRECT_JITTER_MS: Double = 120.0

    /** Strong preference bonus ensuring usable 1-hop direct RFCOMM beats any multi-hop relay. */
    const val DIRECT_PATH_PREFERENCE_BONUS: Double = 45.0

    /** Minimum score margin a candidate route must exceed the current active route by to switch. */
    const val DEFAULT_HYSTERESIS_DELTA: Double = 10.0

    /** Continuous duration (ms) a candidate must beat the active route before switching. */
    const val DEFAULT_CONFIRMATION_WINDOW_MS: Long = 3_000L

    /** Minimum consecutive evaluations required inside confirmation window to prevent single-spike flips. */
    const val DEFAULT_MIN_CONFIRMATION_PROBES: Int = 2

    data class ScoreInputs(
        val hopCount: Int,
        val endToEndRttMs: Double,
        val packetLossRatio: Double,
        val jitterMs: Double,
        val uptimeMs: Long,
        val relayAvailableCapacityRatio: Double = 1.0,
    )

    fun isDirectLinkUsableForVoice(
        rttMs: Double,
        lossRatio: Double,
        jitterMs: Double,
    ): Boolean {
        return rttMs <= MAX_USABLE_DIRECT_RTT_MS &&
            lossRatio <= MAX_USABLE_DIRECT_LOSS_RATIO &&
            jitterMs <= MAX_USABLE_DIRECT_JITTER_MS
    }

    fun computeScore(inputs: ScoreInputs): Double {
        val hops = inputs.hopCount.coerceAtLeast(1)
        val rtt = inputs.endToEndRttMs.coerceAtLeast(0.0)
        val loss = inputs.packetLossRatio.coerceIn(0.0, 1.0)
        val jitter = inputs.jitterMs.coerceAtLeast(0.0)
        val uptimeSec = (inputs.uptimeMs.coerceAtLeast(0L)) / 1_000.0
        val capacityRatio = inputs.relayAvailableCapacityRatio.coerceIn(0.0, 1.0)

        // Base 100-point quality scale:
        // - Latency component (0..30): exponential decay with 180ms time constant
        val latencyScore = 30.0 * exp(-rtt / 180.0)

        // - Packet delivery component (0..35): quadratic sensitivity to heavy voice packet loss
        val deliveryRatio = 1.0 - loss
        val lossScore = 35.0 * (deliveryRatio * deliveryRatio)

        // - Jitter component (0..15): exponential decay with 60ms time constant
        val jitterScore = 15.0 * exp(-jitter / 60.0)

        // - Uptime stability component (0..12): saturates smoothly over ~15 seconds of stable link
        val stabilityScore = 12.0 * (1.0 - exp(-uptimeSec / 8.0))

        // - Relay capacity headroom component (0..8)
        val capacityScore = if (hops == 1) 8.0 else (8.0 * capacityRatio)

        // - Multi-hop penalty: each extra Bluetooth Classic piconet hop doubles air-time & contention
        val hopPenalty = (hops - 1) * 14.0

        val directBonus = if (
            hops == 1 && isDirectLinkUsableForVoice(rtt, loss, jitter)
        ) {
            DIRECT_PATH_PREFERENCE_BONUS
        } else {
            0.0
        }

        return (latencyScore + lossScore + jitterScore + stabilityScore + capacityScore - hopPenalty + directBonus)
            .coerceAtLeast(0.0)
    }
}
