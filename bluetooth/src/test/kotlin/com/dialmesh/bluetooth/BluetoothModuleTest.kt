package com.dialmesh.bluetooth

import android.Manifest
import com.dialmesh.protocol.NodeId
import com.dialmesh.protocol.PacketCodec
import com.dialmesh.protocol.PacketStreamReader
import com.dialmesh.protocol.PacketStreamWriter
import com.dialmesh.protocol.PacketType
import com.dialmesh.protocol.WirePacket
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class BluetoothModuleTest {

    private fun deterministicNodeId(seedByte: Int): NodeId =
        NodeId(ByteArray(16) { idx -> ((seedByte * 31 + idx + 1) and 0xFF).toByte() })

    @Test
    fun `permission checker verifies Android 12+ Bluetooth permissions and never requests location`() {
        val grantedSet = mutableSetOf(Manifest.permission.BLUETOOTH_CONNECT)
        val checker = BluetoothPermissionChecker { perm -> grantedSet.contains(perm) }

        val partial = checker.checkStatus()
        assertFalse(partial.canScan)
        assertTrue(partial.canConnect)
        assertFalse(partial.canAdvertise)
        assertTrue(partial.canUsePairedPeers)
        assertFalse(partial.canDiscoverAndCall)
        assertFalse(partial.allGranted)

        val missing = partial.missingManifestPermissions(includeAdvertise = true).toList()
        assertEquals(
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE),
            missing,
        )
        // Strict privacy rule: ZERO location permissions requested anywhere
        assertFalse(BluetoothPermissionChecker.REQUIRED_PERMISSIONS.any { it.contains("LOCATION") })
        assertTrue(checker.rationaleFor(BluetoothPermissionRequirement.SCAN).contains("without using GPS", ignoreCase = true))

        grantedSet.add(Manifest.permission.BLUETOOTH_SCAN)
        grantedSet.add(Manifest.permission.BLUETOOTH_ADVERTISE)
        assertTrue(checker.checkStatus().allGranted)
    }

    @Test
    fun `reconnection backoff policy follows 1s 2s 4s 8s 16s 30s cap with jitter and max attempts`() {
        val policyNoJitter = ReconnectionBackoffPolicy(
            initialDelayMs = 1_000L,
            maxDelayMs = 30_000L,
            maxAttempts = 6,
            jitterRatio = 0.0,
        )
        assertEquals(1_000L, policyNoJitter.nextDelayMs(1))
        assertEquals(2_000L, policyNoJitter.nextDelayMs(2))
        assertEquals(4_000L, policyNoJitter.nextDelayMs(3))
        assertEquals(8_000L, policyNoJitter.nextDelayMs(4))
        assertEquals(16_000L, policyNoJitter.nextDelayMs(5))
        assertEquals(30_000L, policyNoJitter.nextDelayMs(6))
        assertNull(policyNoJitter.nextDelayMs(7))
        assertNull(policyNoJitter.nextDelayMs(0))

        val policyJittered = ReconnectionBackoffPolicy(
            initialDelayMs = 1_000L,
            maxDelayMs = 30_000L,
            maxAttempts = 5,
            jitterRatio = 0.20,
            random = Random(42L),
        )
        for (attempt in 1..5) {
            val base = policyJittered.baseDelayMs(attempt)!!
            val d = policyJittered.nextDelayMs(attempt)!!
            val minExpected = (base * 0.80).toLong()
            val maxExpected = minOf(30_000L, (base * 1.20).toLong())
            assertTrue("Delay $d out of bounds [$minExpected..$maxExpected]", d in minExpected..maxExpected)
        }
    }

    @Test
    fun `RFCOMM connection confirms HELLO session, cancels discovery before connect, and frames packets`() = runBlocking {
        SimulatedRfcommNetwork().use { network ->
            val addrA = "AA:BB:CC:DD:EE:01"
            val addrB = "AA:BB:CC:DD:EE:02"
            val idA = deterministicNodeId(1)
            val idB = deterministicNodeId(2)

            val transportA = network.createTransport(addrA, "Phone-A")
            val transportB = network.createTransport(addrB, "Phone-B")
            network.bondPair(addrA, addrB)

            val mgrA = BluetoothConnectionManager(
                localNodeId = idA,
                initialDisplayName = "Phone-A",
                transport = transportA,
            )
            val mgrB = BluetoothConnectionManager(
                localNodeId = idB,
                initialDisplayName = "Phone-B",
                transport = transportB,
            )

            try {
                assertTrue(mgrB.startServer())
                // Start bounded discovery on A first to verify connectToAddress cancels active discovery!
                assertTrue(mgrA.startBoundedDiscovery(durationMs = 10_000L))
                assertTrue(transportA.isDiscovering.value)
                val cancelBefore = transportA.cancelDiscoveryCallCount

                val inboundDeferred = async {
                    withTimeout(3_000L) {
                        mgrB.inboundPackets.first { it.packet.header.type == PacketType.AUDIO }
                    }
                }

                val connRes = mgrA.connectToAddress(addrB, enableAutoReconnect = false)
                assertTrue("Expected connect success: $connRes", connRes.isSuccess)
                assertFalse("Discovery MUST be cancelled before RFCOMM connect", transportA.isDiscovering.value)
                assertTrue(transportA.cancelDiscoveryCallCount > cancelBefore)

                val peerInfoOnA = connRes.getOrThrow()
                assertEquals(idB, peerInfoOnA.nodeId)
                assertEquals("Phone-B", peerInfoOnA.displayName)

                // Wait briefly for B's server side to register session
                withTimeout(2_000L) {
                    mgrB.state.first { it.connectedPeers.containsKey(idA) }
                }

                // Send framed binary AUDIO packet over RFCOMM
                val audioBytes = ByteArray(64) { (it * 7).toByte() }
                val pkt = WirePacket.create(
                    type = PacketType.AUDIO,
                    origin = idA,
                    destination = idB,
                    sequenceNumber = mgrA.nextSequenceNumber(),
                    payload = audioBytes,
                )
                assertTrue(mgrA.sendToNeighbor(idB, pkt).isSuccess)

                val received = inboundDeferred.await()
                assertEquals(idA, received.fromNeighbor)
                assertArrayEquals(audioBytes, received.packet.payload)
            } finally {
                mgrA.close()
                mgrB.close()
            }
        }
    }

    @Test
    fun `never claims CONNECTED if peer closes socket before completing HELLO confirmation`() = runBlocking {
        SimulatedRfcommNetwork().use { network ->
            val addrA = "AA:BB:CC:DD:EE:11"
            val addrBroken = "AA:BB:CC:DD:EE:12"
            val idA = deterministicNodeId(11)

            val transportA = network.createTransport(addrA, "Phone-A")
            val transportBroken = network.createTransport(addrBroken, "Broken-Peer")

            // Broken peer accepts raw RFCOMM socket and immediately closes without sending HELLO!
            val rawServer = transportBroken.listenRfcomm(
                BluetoothConstants.SDP_SERVICE_NAME,
                BluetoothConstants.SERVICE_UUID,
            )
            val acceptThread = Thread {
                runCatching {
                    val sock = rawServer.accept(2_000)
                    sock.closeQuietly()
                }
            }.apply { isDaemon = true; start() }

            val mgrA = BluetoothConnectionManager(
                localNodeId = idA,
                initialDisplayName = "Phone-A",
                transport = transportA,
                config = BluetoothConnectionConfig(helloHandshakeTimeoutMs = 1_500L),
            )
            try {
                val res = mgrA.connectToAddress(addrBroken, enableAutoReconnect = false)
                assertTrue("Connection must fail without valid HELLO", res.isFailure)
                assertTrue("Connected peers map must remain empty", mgrA.state.value.connectedPeers.isEmpty())
                assertEquals(PeerLinkState.FAILED, mgrA.state.value.pendingConnectionStates[addrBroken])
            } finally {
                rawServer.closeQuietly()
                acceptThread.join(1_000L)
                mgrA.close()
            }
        }
    }

    @Test
    fun `enforces multi-connection hardware cap and marks canAcceptMoreConnections false when exhausted`() = runBlocking {
        SimulatedRfcommNetwork().use { network ->
            val addrHub = "AA:00:00:00:00:01"
            val addrP1 = "AA:00:00:00:00:02"
            val addrP2 = "AA:00:00:00:00:03"
            val addrP3 = "AA:00:00:00:00:04"

            // Constrain hub hardware to max 2 simultaneous RFCOMM links
            val tHub = network.createTransport(addrHub, "Hub", maxHardwareSlots = 2)
            val tP1 = network.createTransport(addrP1, "P1")
            val tP2 = network.createTransport(addrP2, "P2")
            val tP3 = network.createTransport(addrP3, "P3")

            val hubMgr = BluetoothConnectionManager(
                localNodeId = deterministicNodeId(20),
                initialDisplayName = "Hub",
                transport = tHub,
                config = BluetoothConnectionConfig(maxSimultaneousConnections = 2),
            )
            val p1Mgr = BluetoothConnectionManager(deterministicNodeId(21), "P1", tP1).also { it.startServer() }
            val p2Mgr = BluetoothConnectionManager(deterministicNodeId(22), "P2", tP2).also { it.startServer() }
            val p3Mgr = BluetoothConnectionManager(deterministicNodeId(23), "P3", tP3).also { it.startServer() }

            try {
                assertTrue(hubMgr.canAcceptMoreConnections)
                assertTrue(hubMgr.connectToAddress(addrP1, enableAutoReconnect = false).isSuccess)
                assertTrue(hubMgr.canAcceptMoreConnections)
                assertTrue(hubMgr.connectToAddress(addrP2, enableAutoReconnect = false).isSuccess)

                // Now at 2/2 hardware cap!
                assertFalse("Hub must report canAcceptMoreConnections=false at cap", hubMgr.canAcceptMoreConnections)
                val thirdAttempt = hubMgr.connectToAddress(addrP3, enableAutoReconnect = false)
                assertTrue("3rd connection beyond cap must be rejected cleanly", thirdAttempt.isFailure)
                assertEquals(2, hubMgr.activeConnectionCount)
            } finally {
                hubMgr.close()
                p1Mgr.close()
                p2Mgr.close()
                p3Mgr.close()
            }
        }
    }

    @Test
    fun `detects abrupt RFCOMM disconnect and automatically reconnects with backoff when peer returns`() = runBlocking {
        SimulatedRfcommNetwork().use { network ->
            val addrA = "AA:11:22:33:44:01"
            val addrB = "AA:11:22:33:44:02"
            val idA = deterministicNodeId(31)
            val idB = deterministicNodeId(32)

            val tA = network.createTransport(addrA, "A")
            val tB = network.createTransport(addrB, "B")

            val fastBackoff = ReconnectionBackoffPolicy(
                initialDelayMs = 120L,
                maxDelayMs = 500L,
                maxAttempts = 5,
                jitterRatio = 0.0,
            )
            val mgrA = BluetoothConnectionManager(
                localNodeId = idA,
                initialDisplayName = "A",
                transport = tA,
                config = BluetoothConnectionConfig(
                    pingIntervalMs = 200L,
                    keepaliveIntervalMs = 300L,
                    readInactivityTimeoutMs = 1_500L,
                    autoReconnectDroppedOutbound = true,
                    backoffPolicy = fastBackoff,
                ),
            )
            val mgrB = BluetoothConnectionManager(
                localNodeId = idB,
                initialDisplayName = "B",
                transport = tB,
            )

            try {
                assertTrue(mgrB.startServer())
                assertTrue(mgrA.connectToAddress(addrB, enableAutoReconnect = true).isSuccess)
                assertNotNull(mgrA.getConnectedPeer(idB))

                // Sever active RFCOMM socket between A and B (simulating temporary RF fade)
                network.severActiveLinksBetween(addrA, addrB)

                // Wait for disconnect detection and automatic reconnection!
                withTimeout(4_000L) {
                    mgrA.state.first { it.connectedPeers.isEmpty() }
                    mgrA.state.first { it.connectedPeers.containsKey(idB) }
                }
                assertNotNull("A should have automatically reconnected to B", mgrA.getConnectedPeer(idB))
            } finally {
                mgrA.close()
                mgrB.close()
            }
        }
    }

    @Test
    fun `stream framing rejects oversized corrupt header without crashing`() {
        val corruptBytes = byteArrayOf(
            0x44, 0x4D, // "DM" sync magic
            0x00, 0x10, 0x00, 0x00, // 1 MB claimed frame length (> MAX_FRAME_BYTES = 2200!)
        )
        val reader = PacketStreamReader(corruptBytes.inputStream())
        val res = reader.readNextResult()
        assertNotNull(res)
        assertTrue("Oversized stream frame must fail validation before allocation", res!!.isFailure)
    }
}
