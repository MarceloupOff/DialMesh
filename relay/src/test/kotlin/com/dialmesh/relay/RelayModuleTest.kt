package com.dialmesh.relay

import com.dialmesh.bluetooth.BluetoothConnectionManager
import com.dialmesh.bluetooth.SimulatedLinkImpairment
import com.dialmesh.bluetooth.SimulatedRfcommNetwork
import com.dialmesh.protocol.AudioFrameHeader
import com.dialmesh.protocol.NodeId
import com.dialmesh.protocol.PacketCodec
import com.dialmesh.protocol.PacketFlags
import com.dialmesh.protocol.PacketType
import com.dialmesh.protocol.SessionId
import com.dialmesh.protocol.WirePacket
import com.dialmesh.routing.MeshRouter
import com.dialmesh.storage.DialMeshSettings
import com.dialmesh.storage.InMemorySettingsRepository
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayModuleTest {

    private fun nodeId(seed: Int): NodeId =
        NodeId(ByteArray(16) { idx -> ((seed * 23 + idx + 1) and 0xFF).toByte() })

    @Test
    fun `strict consent enforcement - drops all third-party forwarding by default when relayModeEnabled is false`() = runBlocking {
        val idA = nodeId(1)
        val idB = nodeId(2) // Relay phone (consent OFF by default!)
        val idC = nodeId(3)

        val settingsRepo = InMemorySettingsRepository(DialMeshSettings()) // defaults to relayModeEnabled = false
        assertFalse("Relay Mode MUST default to false!", settingsRepo.settings.value.relayModeEnabled)

        val forwardedFrames = mutableListOf<Pair<NodeId, ByteArray>>()
        val routerB = MeshRouter(idB)
        routerB.onDirectNeighborConnected(idA, relayAvailable = false)
        routerB.onDirectNeighborConnected(idC, relayAvailable = false)

        val relayB = RelayEngine(
            localNodeId = idB,
            settingsRepository = settingsRepo,
            router = routerB,
            frameSender = { nextHop, frame ->
                forwardedFrames.add(nextHop to frame)
                Result.success(Unit)
            },
        )

        try {
            assertFalse(relayB.state.value.userConsentEnabled)
            assertFalse(relayB.state.value.relayAdvertisingAvailable)

            val callReq = WirePacket.create(
                type = PacketType.CALL_REQUEST,
                origin = idA,
                destination = idC,
                sequenceNumber = 1L,
                sessionId = SessionId.random(),
                ttl = 4,
                flags = PacketFlags.ENCRYPTED,
                payload = ByteArray(96) { (it xor 0x5A).toByte() },
            )

            val outcome = relayB.processInboundPacket(fromNeighbor = idA, packet = callReq)
            assertEquals(
                RelayForwardOutcome.Dropped(RelayForwardOutcome.DropReason.CONSENT_DISABLED),
                outcome,
            )
            assertTrue("ZERO packets may be forwarded without user consent", forwardedFrames.isEmpty())
            assertEquals(1L, relayB.state.value.packetsDroppedConsent)
        } finally {
            relayB.close()
            routerB.close()
        }
    }

    @Test
    fun `E2EE opacity and end-to-end A-B-C forwarding - ciphertext and AAD arrive bit-for-bit identical at C`() = runBlocking {
        SimulatedRfcommNetwork().use { network ->
            val addrA = "CC:00:00:00:00:01"
            val addrB = "CC:00:00:00:00:02"
            val addrC = "CC:00:00:00:00:03"

            val idA = nodeId(11)
            val idB = nodeId(12)
            val idC = nodeId(13)

            // Phone A and Phone C are out of Bluetooth range; only Phone B bridges them
            network.setLinkImpairment(addrA, addrC, SimulatedLinkImpairment(reachable = false))

            val cmA = BluetoothConnectionManager(idA, "Caller-A", network.createTransport(addrA, "Caller-A"))
            val cmB = BluetoothConnectionManager(idB, "Relay-B", network.createTransport(addrB, "Relay-B")).also { it.startServer() }
            val cmC = BluetoothConnectionManager(idC, "Callee-C", network.createTransport(addrC, "Callee-C")).also { it.startServer() }

            val settingsB = InMemorySettingsRepository(DialMeshSettings(relayModeEnabled = true, maxRelayConnections = 4))
            val routerA = MeshRouter(idA, cmA)
            val routerB = MeshRouter(idB, cmB)
            val routerC = MeshRouter(idC, cmC)
            val relayB = RelayEngine(
                localNodeId = idB,
                settingsRepository = settingsB,
                router = routerB,
                connectionManager = cmB,
            )

            try {
                assertTrue(cmA.connectToAddress(addrB, enableAutoReconnect = false).isSuccess)
                assertTrue(cmB.connectToAddress(addrC, enableAutoReconnect = false).isSuccess)

                withTimeout(3_000L) {
                    routerB.routingTable.first { it.directNeighbors.containsAll(listOf(idA, idC)) }
                }
                routerB.broadcastRouteAdvertisements()

                withTimeout(3_000L) {
                    routerA.routingTable.first { it.activeRoutes[idC]?.nextHop == idB }
                }

                // Construct an E2EE AUDIO packet at Phone A destined for Phone C
                val sessionId = SessionId.random()
                val simulatedAeadCiphertext = ByteArray(84) { i -> ((i * 37 + 0xA5) and 0xFF).toByte() }
                val audioHeader = AudioFrameHeader(
                    frameSeq = 42L,
                    codecRateHz = 16_000,
                    bitrateBps = 20_000,
                    flags = AudioFrameHeader.FLAG_INBAND_FEC,
                    encryptedOpusPayload = simulatedAeadCiphertext,
                )
                val originAudioPacket = WirePacket.create(
                    type = PacketType.AUDIO,
                    origin = idA,
                    destination = idC,
                    sequenceNumber = 1001L,
                    sessionId = sessionId,
                    ttl = 4,
                    flags = PacketFlags.ENCRYPTED,
                    payload = audioHeader.encodeBinary(),
                )
                val expectedAadAtOrigin = originAudioPacket.toAadBytes()

                withTimeout(3_000L) {
                    cmC.state.first { it.connectedPeers.containsKey(idB) }
                }

                val cInboundDeferred = async(start = CoroutineStart.UNDISPATCHED) {
                    withTimeout(3_000L) {
                        cmC.inboundPackets.first { it.packet.header.type == PacketType.AUDIO }
                    }
                }

                // Ensure RelayEngine's inbound collector on cmB is actively subscribed
                withTimeout(3_000L) {
                    relayB.state.first { it.relayAdvertisingAvailable && it.activeConnectionsCount >= 2 }
                }
                delay(25L)

                // Phone A sends to nextHop = Relay B
                assertEquals(idB, routerA.selectNextHop(idC))
                assertTrue(cmA.sendToNeighbor(idB, originAudioPacket).isSuccess)

                val arrivedAtC = cInboundDeferred.await().packet

                // Verify E2EE payload & AAD arrived 100% bit-for-bit untouched while TTL decremented & RELAYED flag set!
                assertEquals(idA, arrivedAtC.header.origin)
                assertEquals(idC, arrivedAtC.header.destination)
                assertEquals(3, arrivedAtC.header.ttl)
                assertTrue(arrivedAtC.header.isRelayed)
                assertTrue(arrivedAtC.header.isEncrypted)
                assertArrayEquals("E2EE AAD must remain identical across relay hops", expectedAadAtOrigin, arrivedAtC.toAadBytes())
                assertArrayEquals("Encrypted Opus payload must arrive bit-for-bit identical at C", originAudioPacket.payload, arrivedAtC.payload)

                val decodedAudio = AudioFrameHeader.decodeBinary(arrivedAtC.payload).getOrThrow()
                assertArrayEquals(simulatedAeadCiphertext, decodedAudio.encryptedOpusPayload)
                val updatedRelayState = withTimeout(1_000L) {
                    relayB.state.first { it.packetsForwarded >= 1L && it.activeRelayedSessions.isNotEmpty() }
                }
                assertEquals(1L, updatedRelayState.packetsForwarded)
                assertEquals(1, updatedRelayState.activeRelayedSessions.size)
            } finally {
                relayB.close()
                routerA.close()
                routerB.close()
                routerC.close()
                cmA.close()
                cmB.close()
                cmC.close()
            }
        }
    }

    @Test
    fun `instant kill switch stopRelayImmediately revokes consent, clears sessions, and blocks subsequent packets`() = runBlocking {
        val idA = nodeId(21)
        val idB = nodeId(22)
        val idC = nodeId(23)

        val settingsB = InMemorySettingsRepository(DialMeshSettings(relayModeEnabled = true))
        val routerB = MeshRouter(idB).apply {
            onDirectNeighborConnected(idA)
            onDirectNeighborConnected(idC)
        }
        val sentFrames = mutableListOf<ByteArray>()
        val relayB = RelayEngine(
            localNodeId = idB,
            settingsRepository = settingsB,
            router = routerB,
            frameSender = { _, raw ->
                sentFrames.add(raw)
                Result.success(Unit)
            },
        )

        try {
            val session = SessionId.random()
            val pkt1 = WirePacket.create(
                type = PacketType.AUDIO,
                origin = idA,
                destination = idC,
                sequenceNumber = 1L,
                sessionId = session,
                ttl = 4,
                flags = PacketFlags.ENCRYPTED,
                payload = ByteArray(40) { 1 },
            )
            assertTrue(relayB.processInboundPacket(idA, pkt1) is RelayForwardOutcome.Forwarded)
            assertEquals(1, relayB.state.value.activeRelayedSessions.size)

            // Trigger instant emergency kill switch!
            relayB.stopRelayImmediately()

            assertFalse(settingsB.settings.value.relayModeEnabled)
            assertFalse(relayB.state.value.userConsentEnabled)
            assertFalse(relayB.state.value.relayAdvertisingAvailable)
            assertTrue("Active relayed sessions must be cleared immediately", relayB.state.value.activeRelayedSessions.isEmpty())

            val pkt2 = WirePacket.create(
                type = PacketType.AUDIO,
                origin = idA,
                destination = idC,
                sequenceNumber = 2L,
                sessionId = session,
                ttl = 4,
                flags = PacketFlags.ENCRYPTED,
                payload = ByteArray(40) { 2 },
            )
            assertEquals(
                RelayForwardOutcome.Dropped(RelayForwardOutcome.DropReason.CONSENT_DISABLED),
                relayB.processInboundPacket(idA, pkt2),
            )
            assertEquals(1, sentFrames.size)
        } finally {
            relayB.close()
            routerB.close()
        }
    }

    @Test
    fun `duplicate suppression, TTL=1 drop, non-relayable type drop, critical battery gate, and rate limiting`() = runBlocking {
        val idA = nodeId(31)
        val idB = nodeId(32)
        val idC = nodeId(33)

        var batterySnap = BatteryStatusSnapshot(batteryPercent = 80, isCharging = false)
        var fakeNano = 1_000_000_000L

        val settingsB = InMemorySettingsRepository(DialMeshSettings(relayModeEnabled = true))
        val routerB = MeshRouter(idB).apply {
            onDirectNeighborConnected(idA)
            onDirectNeighborConnected(idC)
        }
        val tightRateLimiter = RelayPeerRateLimiter(
            maxBytesPerSecond = 500L,
            burstBytesCapacity = 500L,
            maxPacketsPerSecond = 3.0,
            burstPacketsCapacity = 3.0,
            nanoClock = { fakeNano },
        )

        val relayB = RelayEngine(
            localNodeId = idB,
            settingsRepository = settingsB,
            router = routerB,
            frameSender = { _, raw ->
                // Verify forwarded frame always decodes cleanly with valid CRC32
                assertTrue(PacketCodec.decode(raw).isSuccess)
                Result.success(Unit)
            },
            batteryMonitor = { batterySnap },
            rateLimiter = tightRateLimiter,
        )

        try {
            // 1. Duplicate suppression
            val pktDup = WirePacket.create(
                type = PacketType.CALL_REQUEST,
                origin = idA,
                destination = idC,
                sequenceNumber = 10L,
                ttl = 3,
                payload = ByteArray(32),
            )
            assertTrue(relayB.processInboundPacket(idA, pktDup) is RelayForwardOutcome.Forwarded)
            assertEquals(
                RelayForwardOutcome.Dropped(RelayForwardOutcome.DropReason.DUPLICATE_SUPPRESSED),
                relayB.processInboundPacket(idA, pktDup),
            )

            // 2. TTL=1 exhausted drop (`ttl - 1 == 0`)
            val pktTtl1 = WirePacket.create(
                type = PacketType.AUDIO,
                origin = idA,
                destination = idC,
                sequenceNumber = 11L,
                ttl = 1,
                payload = ByteArray(24),
            )
            assertEquals(
                RelayForwardOutcome.Dropped(RelayForwardOutcome.DropReason.TTL_EXHAUSTED),
                relayB.processInboundPacket(idA, pktTtl1),
            )

            // 3. Non-relayable type (KEEPALIVE) must never be relayed
            val pktKeepalive = WirePacket.create(
                type = PacketType.KEEPALIVE,
                origin = idA,
                destination = idC,
                sequenceNumber = 12L,
                ttl = 3,
            )
            assertEquals(
                RelayForwardOutcome.Dropped(RelayForwardOutcome.DropReason.NON_RELAYABLE_TYPE),
                relayB.processInboundPacket(idA, pktKeepalive),
            )

            // 4. Rate limiter blocks burst beyond 3 packets at frozen clock
            val p2 = WirePacket.create(PacketType.AUDIO, idA, idC, 13L, ByteArray(24), ttl = 3)
            val p3 = WirePacket.create(PacketType.AUDIO, idA, idC, 14L, ByteArray(24), ttl = 3)
            val p4 = WirePacket.create(PacketType.AUDIO, idA, idC, 15L, ByteArray(24), ttl = 3)
            assertTrue(relayB.processInboundPacket(idA, p2) is RelayForwardOutcome.Forwarded)
            assertTrue(relayB.processInboundPacket(idA, p3) is RelayForwardOutcome.Forwarded)
            assertEquals(
                RelayForwardOutcome.Dropped(RelayForwardOutcome.DropReason.RATE_LIMITED),
                relayB.processInboundPacket(idA, p4),
            )

            // Advance clock 1 second -> tokens refill, critical battery check triggers when battery <= 15%
            fakeNano += 1_000_000_000L
            batterySnap = BatteryStatusSnapshot(batteryPercent = 10, isCharging = false)
            val p5 = WirePacket.create(PacketType.AUDIO, idA, idC, 16L, ByteArray(24), ttl = 3)
            assertEquals(
                RelayForwardOutcome.Dropped(RelayForwardOutcome.DropReason.BATTERY_CRITICAL),
                relayB.processInboundPacket(idA, p5),
            )
            assertTrue(relayB.state.value.pausedForLowBattery)
            assertFalse(relayB.state.value.relayAdvertisingAvailable)
        } finally {
            relayB.close()
            routerB.close()
        }
    }
}
