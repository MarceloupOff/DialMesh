package com.dialmesh.diagnostics

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsModuleTest {

    @Test
    fun ringBufferEnforcesMaxEntriesInChronologicalOrder() {
        var now = 1_000L
        val logger = InMemoryLogger(maxEntries = 10, clockMs = { now++ })

        for (i in 1..25) {
            logger.i("TestTag", "Event #$i")
        }

        val entries = logger.entries.value
        assertEquals(10, entries.size)
        assertEquals("Event #16", entries.first().message)
        assertEquals("Event #25", entries.last().message)
        assertEquals(16L, entries.first().id)
        assertEquals(25L, entries.last().id)
    }

    @Test
    fun concurrentLoggingIsThreadSafeAndBounded() {
        val logger = InMemoryLogger(maxEntries = 150)
        val threads = 8
        val perThread = 200
        val pool = Executors.newFixedThreadPool(threads)
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(threads)

        repeat(threads) { t ->
            pool.execute {
                startGate.await()
                repeat(perThread) { idx ->
                    logger.d("Worker-$t", "msg-$idx")
                }
                doneGate.countDown()
            }
        }

        startGate.countDown()
        assertTrue(doneGate.await(10, TimeUnit.SECONDS))
        pool.shutdown()

        val entries = logger.entries.value
        assertEquals(150, entries.size)
        val ids = entries.map { it.id }
        assertEquals(ids.sorted(), ids)
        assertEquals((threads * perThread).toLong(), ids.last())
    }

    @Test
    fun sanitizerRedactsSecretsAndRawAudioWhileKeepingNodeIdHex() {
        val logger = InMemoryLogger(maxEntries = 20)
        val nodeIdHex = "a1b2c3d4e5f60718293a4b5c6d7e8f90" // 32 hex chars (128-bit public NodeId)
        val secretHex = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef" // 64 hex chars

        logger.i("Crypto", "Handshake ok peer=$nodeIdHex shared_secret=$secretHex")
        logger.w("Crypto", "txKey: SuperSecretKeyMaterialValue123")
        logger.d("Audio", "Captured pcmSamples=[12, -345, 1024, -88, 0, 512, -777, 999, 42]")
        logger.e(
            "KeyStore",
            "-----BEGIN PRIVATE KEY-----\nMIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSjAgEAAoIBAQ\n-----END PRIVATE KEY-----",
            IllegalStateException("key load failed"),
        )

        val messages = logger.entries.value.map { it.message }
        assertTrue(messages[0].contains(nodeIdHex))
        assertFalse(messages[0].contains(secretHex))
        assertTrue(messages[0].contains("shared_secret=[REDACTED]"))

        assertFalse(messages[1].contains("SuperSecretKeyMaterialValue123"))
        assertTrue(messages[1].contains("txKey:[REDACTED]"))

        assertFalse(messages[2].contains("-777"))
        assertTrue(messages[2].contains("[REDACTED_SAMPLE_ARRAY]"))

        assertFalse(messages[3].contains("BEGIN PRIVATE KEY"))
        assertTrue(messages[3].contains("[REDACTED_PEM]"))
        assertEquals("IllegalStateException", logger.entries.value[3].errorType)
    }

    @Test
    fun verboseToggleFiltersVerboseLogsOnly() {
        val logger = InMemoryLogger(maxEntries = 20, initialVerboseEnabled = false)
        logger.v("BT", "low-level poll")
        logger.d("BT", "socket connected")
        assertEquals(1, logger.entries.value.size)
        assertEquals(LogLevel.DEBUG, logger.entries.value.single().level)

        logger.setVerboseEnabled(true)
        logger.v("BT", "poll enabled")
        assertEquals(2, logger.entries.value.size)
    }

    @Test
    fun diagnosticsCollectorTracksTelemetryErrorsAndExportsSafeReport() {
        var now = 5_000L
        val logger = InMemoryLogger(clockMs = { now })
        val collector = DiagnosticsCollector(logger = logger, clockMs = { now })

        now = 8_500L
        collector.updateBluetoothState("CONNECTED (2 peers)")
        collector.updateAudioPipelineState("DUPLEX_ACTIVE_16KHZ")
        collector.updateCallState("IN_CALL")
        collector.updateLinkMetrics(
            LinkMetricsSnapshot(
                peerId = "A1B2-C3D4",
                rttMs = 34.5,
                packetLossRatio = 0.02,
                jitterMs = 6.2,
                hops = 2,
                bytesSent = 16_000L,
                bytesReceived = 15_800L,
                updatedAtMs = now,
            ),
        )
        collector.updateRoutes(
            listOf(
                RouteDiagnosticSummary(
                    destinationPeerId = "A1B2-C3D4",
                    nextHopPeerId = "E5F6-0718",
                    hopCount = 2,
                    score = 0.87,
                    isDirect = false,
                    active = true,
                ),
            ),
        )
        collector.updateRelayStats(
            RelayDiagnosticStats(
                enabled = true,
                activeRelayedSessions = 1,
                connectedPeersCount = 2,
                maxPeers = 3,
                packetsForwarded = 420L,
                bytesForwarded = 31_200L,
                packetsDropped = 2L,
                batteryPercent = 84,
            ),
        )
        collector.recordError("RFCOMM", "Transient timeout private_key=deadbeef", null)

        val snap = collector.snapshot.value
        assertEquals(3_500L, snap.uptimeMs)
        assertEquals("IN_CALL", snap.callState)
        assertEquals(1, snap.activeLinks.size)
        assertEquals(1L, snap.totalErrors)
        assertEquals(1L, snap.errorCounts["RFCOMM"])

        val report = collector.exportDiagnosticReport()
        assertTrue(report.contains("DIALMESH 56K DIAGNOSTIC REPORT"))
        assertTrue(report.contains("A1B2-C3D4"))
        assertFalse(report.contains("deadbeef"))

        collector.removeLinkMetrics("A1B2-C3D4")
        assertTrue(collector.snapshot.value.activeLinks.isEmpty())
    }
}
