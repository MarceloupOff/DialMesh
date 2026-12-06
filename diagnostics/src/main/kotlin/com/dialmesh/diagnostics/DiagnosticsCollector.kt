package com.dialmesh.diagnostics

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class LinkMetricsSnapshot(
    val peerId: String,
    val rttMs: Double,
    val packetLossRatio: Double,
    val jitterMs: Double,
    val hops: Int,
    val bytesSent: Long,
    val bytesReceived: Long,
    val updatedAtMs: Long,
) {
    init {
        require(rttMs >= 0.0) { "rttMs must be non-negative" }
        require(packetLossRatio in 0.0..1.0) { "packetLossRatio must be in 0.0..1.0" }
        require(jitterMs >= 0.0) { "jitterMs must be non-negative" }
        require(hops >= 1) { "hops must be >= 1" }
        require(bytesSent >= 0L) { "bytesSent must be non-negative" }
        require(bytesReceived >= 0L) { "bytesReceived must be non-negative" }
    }
}

data class RouteDiagnosticSummary(
    val destinationPeerId: String,
    val nextHopPeerId: String,
    val hopCount: Int,
    val score: Double,
    val isDirect: Boolean,
    val active: Boolean = true,
)

data class RelayDiagnosticStats(
    val enabled: Boolean = false,
    val activeRelayedSessions: Int = 0,
    val connectedPeersCount: Int = 0,
    val maxPeers: Int = 0,
    val packetsForwarded: Long = 0L,
    val bytesForwarded: Long = 0L,
    val packetsDropped: Long = 0L,
    val batteryPercent: Int = 100,
)

data class DiagnosticsSnapshot(
    val bluetoothState: String = "IDLE",
    val audioPipelineState: String = "IDLE",
    val callState: String = "IDLE",
    val activeLinks: Map<String, LinkMetricsSnapshot> = emptyMap(),
    val routes: List<RouteDiagnosticSummary> = emptyList(),
    val relayStats: RelayDiagnosticStats = RelayDiagnosticStats(),
    val errorCounts: Map<String, Long> = emptyMap(),
    val totalErrors: Long = 0L,
    val startedAtMs: Long = 0L,
    val uptimeMs: Long = 0L,
    val updatedAtMs: Long = 0L,
)

/**
 * Thread-safe technical diagnostics aggregator exposing live [DiagnosticsSnapshot] via [StateFlow].
 */
class DiagnosticsCollector(
    val logger: DialMeshLogger = InMemoryLogger(),
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val startedAt: Long = clockMs()

    private var bluetoothState: String = "IDLE"
    private var audioPipelineState: String = "IDLE"
    private var callState: String = "IDLE"
    private val links = LinkedHashMap<String, LinkMetricsSnapshot>()
    private var routes: List<RouteDiagnosticSummary> = emptyList()
    private var relayStats: RelayDiagnosticStats = RelayDiagnosticStats()
    private val errors = LinkedHashMap<String, Long>()
    private var totalErrors: Long = 0L

    private val _snapshot = MutableStateFlow(buildSnapshotLocked(startedAt))
    val snapshot: StateFlow<DiagnosticsSnapshot> = _snapshot.asStateFlow()

    fun updateBluetoothState(state: String) {
        updateLocked { bluetoothState = state }
    }

    fun updateAudioPipelineState(state: String) {
        updateLocked { audioPipelineState = state }
    }

    fun updateCallState(state: String) {
        updateLocked { callState = state }
    }

    fun updateLinkMetrics(metrics: LinkMetricsSnapshot) {
        updateLocked { links[metrics.peerId] = metrics }
    }

    fun removeLinkMetrics(peerId: String) {
        updateLocked { links.remove(peerId) }
    }

    fun updateRoutes(newRoutes: List<RouteDiagnosticSummary>) {
        val copy = newRoutes.toList()
        updateLocked { routes = copy }
    }

    fun updateRelayStats(stats: RelayDiagnosticStats) {
        updateLocked { relayStats = stats }
    }

    fun recordError(category: String, detail: String? = null, throwable: Throwable? = null) {
        val cleanCategory = LogSanitizer.sanitizeTag(category)
        updateLocked {
            errors[cleanCategory] = (errors[cleanCategory] ?: 0L) + 1L
            totalErrors += 1L
        }
        if (detail != null || throwable != null) {
            logger.e(cleanCategory, detail ?: (throwable?.message ?: "Error recorded"), throwable)
        }
    }

    fun refreshUptime() {
        updateLocked { /* rebuilds snapshot with fresh uptime */ }
    }

    fun resetMetrics() {
        updateLocked {
            links.clear()
            routes = emptyList()
            relayStats = RelayDiagnosticStats()
            errors.clear()
            totalErrors = 0L
        }
    }

    fun exportDiagnosticReport(): String {
        val snap = snapshot.value
        val recentLogs = logger.entries.value.takeLast(50)
        return buildString {
            appendLine("=== DIALMESH 56K DIAGNOSTIC REPORT ===")
            appendLine("UptimeMs: ${snap.uptimeMs}")
            appendLine("Bluetooth: ${snap.bluetoothState}")
            appendLine("AudioPipeline: ${snap.audioPipelineState}")
            appendLine("CallState: ${snap.callState}")
            appendLine("ActiveLinks: ${snap.activeLinks.size}")
            for ((peer, m) in snap.activeLinks) {
                appendLine(
                    "  Link[$peer] hops=${m.hops} rttMs=${"%.1f".format(m.rttMs)} " +
                        "loss=${"%.2f".format(m.packetLossRatio * 100)}% jitterMs=${"%.1f".format(m.jitterMs)} " +
                        "tx=${m.bytesSent}B rx=${m.bytesReceived}B",
                )
            }
            appendLine("Routes: ${snap.routes.size}")
            for (r in snap.routes) {
                appendLine(
                    "  Route[dst=${r.destinationPeerId} via=${r.nextHopPeerId}] " +
                        "hops=${r.hopCount} direct=${r.isDirect} score=${"%.2f".format(r.score)} active=${r.active}",
                )
            }
            appendLine(
                "Relay: enabled=${snap.relayStats.enabled} sessions=${snap.relayStats.activeRelayedSessions} " +
                    "peers=${snap.relayStats.connectedPeersCount}/${snap.relayStats.maxPeers} " +
                    "fwdPkts=${snap.relayStats.packetsForwarded} fwdBytes=${snap.relayStats.bytesForwarded} " +
                    "dropped=${snap.relayStats.packetsDropped} battery=${snap.relayStats.batteryPercent}%",
            )
            appendLine("TotalErrors: ${snap.totalErrors} ${snap.errorCounts}")
            appendLine("--- Recent Sanitized Logs (${recentLogs.size}) ---")
            for (entry in recentLogs) {
                val errSuffix = entry.errorType?.let { " [$it]" }.orEmpty()
                appendLine("[${entry.timestampMs}] ${entry.level.name}/${entry.tag}: ${entry.message}$errSuffix")
            }
        }
    }

    private inline fun updateLocked(block: () -> Unit) {
        val next = synchronized(lock) {
            block()
            buildSnapshotLocked(clockMs())
        }
        _snapshot.value = next
    }

    private fun buildSnapshotLocked(nowMs: Long): DiagnosticsSnapshot = DiagnosticsSnapshot(
        bluetoothState = bluetoothState,
        audioPipelineState = audioPipelineState,
        callState = callState,
        activeLinks = LinkedHashMap(links),
        routes = routes,
        relayStats = relayStats,
        errorCounts = LinkedHashMap(errors),
        totalErrors = totalErrors,
        startedAtMs = startedAt,
        uptimeMs = (nowMs - startedAt).coerceAtLeast(0L),
        updatedAtMs = nowMs,
    )
}
