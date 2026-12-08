package com.dialmesh.diagnostics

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
