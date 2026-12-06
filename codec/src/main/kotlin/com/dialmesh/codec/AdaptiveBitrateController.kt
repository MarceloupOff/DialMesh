package com.dialmesh.codec

import com.dialmesh.diagnostics.DialMeshLogger
import com.dialmesh.diagnostics.LinkMetricsSnapshot
import com.dialmesh.diagnostics.NoOpLogger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Link telemetry sample fed into [AdaptiveBitrateController].
 *
 * @property rttMs Measured round-trip latency in milliseconds (`>= 0`).
 * @property lossRatio Observed packet loss fraction (`0.0..1.0`).
 * @property jitterMs Interarrival jitter estimate in milliseconds (`>= 0`).
 * @property hopCount Active Bluetooth RFCOMM hop count (`1` = direct peer, `2+` = relayed).
 * @property timestampMs Monotonic timestamp in milliseconds.
 */
data class LinkQualityTelemetry(
    val rttMs: Double,
    val lossRatio: Double,
    val jitterMs: Double,
    val hopCount: Int = 1,
    val timestampMs: Long,
) {
    init {
        require(rttMs >= 0.0) { "rttMs must be non-negative" }
        require(lossRatio in 0.0..1.0) { "lossRatio must be in 0.0..1.0" }
        require(jitterMs >= 0.0) { "jitterMs must be non-negative" }
        require(hopCount >= 1) { "hopCount must be >= 1" }
    }
}

enum class VoiceQualityTier {
    CRITICAL_SURVIVAL,
    CONSTRAINED_MESH,
    BALANCED_VOIP,
    HIGH_CLARITY,
}

data class BitrateDecision(
    val targetBitrateBps: Int,
    val expectedLossPercent: Int,
    val enableFec: Boolean,
    val qualityTier: VoiceQualityTier,
    val changed: Boolean,
    val reason: String,
)

/**
 * AIMD + Hysteresis adaptive bitrate controller tailored for Bluetooth Classic RFCOMM
 * single-hop and multi-hop voice links.
 *
 * Key design properties:
 * - **Fast multiplicative/stepped backoff** on congestion, RTT spike, jitter surge, or packet loss
 *   (minimum `downgradeCooldownMs` between backoffs to avoid cascading overshoot).
 * - **Cautious additive recovery** only after link telemetry remains healthy continuously across
 *   `upgradeHoldWindowMs` (default 4,000 ms), preventing wild bitrate oscillation.
 * - **Multi-hop RFCOMM airtime cap**: when routed across 2+ Bluetooth hops sharing piconet time
 *   slots, caps peak bitrate (`24 kbps` at 2 hops, `16 kbps` at 3+ hops) so voice frames never
 *   saturate relay buffers.
 */
class AdaptiveBitrateController(
    val minBitrateBps: Int = 10_000,
    val maxBitrateBps: Int = 32_000,
    initialBitrateBps: Int = 20_000,
    val upgradeHoldWindowMs: Long = 4_000L,
    val downgradeCooldownMs: Long = 800L,
    val upgradeStepBps: Int = 2_000,
    val deadbandBps: Int = 1_500,
    private val logger: DialMeshLogger = NoOpLogger,
) {
    init {
        require(minBitrateBps >= OpusConfig.MIN_VOIP_BITRATE_BPS) {
            "minBitrateBps must be >= ${OpusConfig.MIN_VOIP_BITRATE_BPS}"
        }
        require(maxBitrateBps in minBitrateBps..OpusConfig.MAX_VOIP_BITRATE_BPS) {
            "maxBitrateBps must be in [$minBitrateBps, ${OpusConfig.MAX_VOIP_BITRATE_BPS}]"
        }
        require(initialBitrateBps in minBitrateBps..maxBitrateBps) {
            "initialBitrateBps must be in [$minBitrateBps, $maxBitrateBps]"
        }
    }

    private val lock = ReentrantLock()

    private var currentBitrate: Int = initialBitrateBps
    private var currentLossPercent: Int = OpusConfig.DEFAULT_EXPECTED_LOSS_PERCENT
    private var smoothedRttMs: Double = -1.0
    private var smoothedLossRatio: Double = 0.0
    private var smoothedJitterMs: Double = 0.0

    private var lastDowngradeAtMs: Long = Long.MIN_VALUE / 2
    private var healthySinceMs: Long? = null
    private var lastAppliedUpperBound: Int = maxBitrateBps

    val currentBitrateBps: Int
        get() = lock.withLock { currentBitrate }

    val currentExpectedLossPercent: Int
        get() = lock.withLock { currentLossPercent }

    fun evaluate(telemetry: LinkQualityTelemetry): BitrateDecision = lock.withLock {
        val alphaFast = 0.35
        val alphaSlow = 0.20

        smoothedRttMs = if (smoothedRttMs < 0.0) {
            telemetry.rttMs
        } else {
            val a = if (telemetry.rttMs > smoothedRttMs) alphaFast else alphaSlow
            smoothedRttMs + a * (telemetry.rttMs - smoothedRttMs)
        }

        val lossAlpha = if (telemetry.lossRatio > smoothedLossRatio) 0.40 else 0.15
        smoothedLossRatio += lossAlpha * (telemetry.lossRatio - smoothedLossRatio)

        val jitterAlpha = if (telemetry.jitterMs > smoothedJitterMs) 0.35 else 0.15
        smoothedJitterMs += jitterAlpha * (telemetry.jitterMs - smoothedJitterMs)

        // Multi-hop RFCOMM ceiling preserves piconet scheduling headroom on relay phones
        val hopCeilingBps = when {
            telemetry.hopCount >= 3 -> min(maxBitrateBps, 16_000)
            telemetry.hopCount == 2 -> min(maxBitrateBps, 24_000)
            else -> maxBitrateBps
        }.coerceAtLeast(minBitrateBps)

        val targetCeilingBps = computeQualityCeiling(
            rttMs = smoothedRttMs,
            lossRatio = smoothedLossRatio,
            jitterMs = smoothedJitterMs,
            hopCeilingBps = hopCeilingBps,
        )

        val prevBitrate = currentBitrate
        val prevLossPct = currentLossPercent
        var reason = "steady"

        if (hopCeilingBps < currentBitrate) {
            // Immediate cap when switching onto a multi-hop relay path
            currentBitrate = hopCeilingBps
            healthySinceMs = null
            reason = "multi-hop cap (${telemetry.hopCount} hops)"
        } else if (targetCeilingBps + deadbandBps <= currentBitrate) {
            // Congestion or link degradation detected -> step down promptly
            healthySinceMs = null
            if (telemetry.timestampMs - lastDowngradeAtMs >= downgradeCooldownMs) {
                val dropped = max(
                    targetCeilingBps,
                    ((currentBitrate * 0.75).roundToInt() / 1000) * 1000,
                ).coerceIn(minBitrateBps, hopCeilingBps)
                if (dropped < currentBitrate) {
                    currentBitrate = dropped
                    lastDowngradeAtMs = telemetry.timestampMs
                    reason = "link congestion backoff (rtt=${smoothedRttMs.roundToInt()}ms, " +
                        "loss=${(smoothedLossRatio * 100).roundToInt()}%, " +
                        "jitter=${smoothedJitterMs.roundToInt()}ms)"
                }
            } else {
                reason = "downgrade cooldown active"
            }
        } else if (targetCeilingBps >= currentBitrate + upgradeStepBps) {
            // Candidate for additive recovery -> require continuous healthy window (hysteresis)
            val start = healthySinceMs
            if (start == null) {
                healthySinceMs = telemetry.timestampMs
                reason = "observing link stability before upgrade"
            } else if (telemetry.timestampMs - start >= upgradeHoldWindowMs) {
                val steppedUp = min(currentBitrate + upgradeStepBps, targetCeilingBps)
                    .coerceIn(minBitrateBps, hopCeilingBps)
                if (steppedUp > currentBitrate) {
                    currentBitrate = steppedUp
                    healthySinceMs = telemetry.timestampMs
                    reason = "sustained link stability upgrade"
                }
            } else {
                reason = "holding within hysteresis window"
            }
        } else {
            // Within deadband of optimal ceiling -> reset upgrade timer so transient dips don't accumulate
            healthySinceMs = null
        }

        lastAppliedUpperBound = hopCeilingBps

        // Map smoothed loss + jitter risk to Opus expected packet loss percentage (0..30%) with 2% hysteresis
        val rawLossPct = ((smoothedLossRatio * 100.0) + (if (smoothedJitterMs > 45.0) 4.0 else 0.0))
            .roundToInt()
            .coerceIn(2, 30)
        if (abs(rawLossPct - currentLossPercent) >= 2) {
            currentLossPercent = rawLossPct
        }

        val tier = when {
            currentBitrate <= 12_000 -> VoiceQualityTier.CRITICAL_SURVIVAL
            currentBitrate <= 18_000 -> VoiceQualityTier.CONSTRAINED_MESH
            currentBitrate <= 24_000 -> VoiceQualityTier.BALANCED_VOIP
            else -> VoiceQualityTier.HIGH_CLARITY
        }

        val changed = (currentBitrate != prevBitrate) || (currentLossPercent != prevLossPct)
        if (changed) {
            logger.d(
                "AdaptiveBitrate",
                "bitrate=${currentBitrate}bps lossTarget=${currentLossPercent}% tier=$tier ($reason)",
            )
        }
        BitrateDecision(
            targetBitrateBps = currentBitrate,
            expectedLossPercent = currentLossPercent,
            enableFec = true,
            qualityTier = tier,
            changed = changed,
            reason = reason,
        )
    }

    fun evaluate(metrics: LinkMetricsSnapshot): BitrateDecision = evaluate(
        LinkQualityTelemetry(
            rttMs = metrics.rttMs,
            lossRatio = metrics.packetLossRatio,
            jitterMs = metrics.jitterMs,
            hopCount = metrics.hops,
            timestampMs = metrics.updatedAtMs,
        )
    )

    fun applyTo(codec: VoiceCodec, telemetry: LinkQualityTelemetry): BitrateDecision {
        val decision = evaluate(telemetry)
        if (decision.changed && !codec.isClosed) {
            codec.updateNetworkTarget(
                bitrateBps = decision.targetBitrateBps,
                expectedLossPercent = decision.expectedLossPercent,
            )
        }
        return decision
    }

    fun applyTo(codec: VoiceCodec, metrics: LinkMetricsSnapshot): BitrateDecision =
        applyTo(
            codec = codec,
            telemetry = LinkQualityTelemetry(
                rttMs = metrics.rttMs,
                lossRatio = metrics.packetLossRatio,
                jitterMs = metrics.jitterMs,
                hopCount = metrics.hops,
                timestampMs = metrics.updatedAtMs,
            ),
        )

    fun reset(initialBitrateBps: Int = 20_000.coerceIn(minBitrateBps, maxBitrateBps)) = lock.withLock {
        currentBitrate = initialBitrateBps.coerceIn(minBitrateBps, maxBitrateBps)
        currentLossPercent = OpusConfig.DEFAULT_EXPECTED_LOSS_PERCENT
        smoothedRttMs = -1.0
        smoothedLossRatio = 0.0
        smoothedJitterMs = 0.0
        lastDowngradeAtMs = Long.MIN_VALUE / 2
        healthySinceMs = null
    }

    private fun computeQualityCeiling(
        rttMs: Double,
        lossRatio: Double,
        jitterMs: Double,
        hopCeilingBps: Int,
    ): Int {
        val metricCeiling = when {
            lossRatio >= 0.15 || rttMs >= 320.0 || jitterMs >= 80.0 -> minBitrateBps
            lossRatio >= 0.08 || rttMs >= 220.0 || jitterMs >= 50.0 -> 14_000
            lossRatio >= 0.04 || rttMs >= 140.0 || jitterMs >= 30.0 -> 20_000
            lossRatio >= 0.015 || rttMs >= 85.0 || jitterMs >= 18.0 -> 26_000
            else -> maxBitrateBps
        }
        return metricCeiling.coerceIn(minBitrateBps, hopCeilingBps)
    }
}
