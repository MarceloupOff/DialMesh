package com.dialmesh.routing

import com.dialmesh.bluetooth.BluetoothConnectionConfig
import com.dialmesh.bluetooth.BluetoothConnectionManager
import com.dialmesh.bluetooth.SimulatedLinkImpairment
import com.dialmesh.bluetooth.SimulatedRfcommNetwork
import com.dialmesh.protocol.ControlPayloadCodec
import com.dialmesh.protocol.HopGuard
import com.dialmesh.protocol.NodeId
import com.dialmesh.protocol.PacketType
import com.dialmesh.protocol.RouteAdvertisementPayload
import com.dialmesh.protocol.RouteEntryDto
import com.dialmesh.protocol.RouteRequestPayload
import com.dialmesh.protocol.WirePacket
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutingModuleTest {

    private fun nodeId(seed: Int): NodeId =
        NodeId(ByteArray(16) { idx -> ((seed * 17 + idx + 1) and 0xFF).toByte() })

    @Test
    fun `direct 1-hop RFCOMM route is ALWAYS preferred over 2-hop relay when direct link is usable for voice`() {
        var nowMs = 10_000L
        val idA = nodeId(1)
        val idB = nodeId(2) // Relay
        val idC = nodeId(3) // Destination

        val routerA = MeshRouter(
            localNodeId = idA,
            config = MeshRouterConfig(hysteresisDelta = 8.0, confirmationWindowMs = 0L, minConfirmationProbes = 1),
            clockMs = { nowMs },
        )

        // Direct link A -> C has moderate latency (110ms) and 4% packet loss — well within usable voice bounds!
        routerA.onDirectNeighborConnected(idC, initialRttMs = 110.0, relayAvailable = false)
        routerA.updateNeighborLinkQuality(idC, rttMs = 110.0, packetLossRatio = 0.04, jitterMs = 12.0)

        // Relay B -> C has super-low RTT (15ms + 15ms = 30ms) and 0% loss
        routerA.onDirectNeighborConnected(idB, initialRttMs = 15.0, relayAvailable = true, activeConnections = 1, maxConnections = 4)
        val adFromB = RouteAdvertisementPayload(
            advertiserNodeId = idB,
            advertisementSeq = 1L,
            relayAvailable = true,
            availableSlots = 3,
            routes = listOf(
                RouteEntryDto(
                    destinationNodeId = idC,
                    hopCount = 1,
                    estimatedRttMs = 15.0,
                    packetLossRatio = 0.0,
                    relayAvailable = true,
                    sequenceNumber = 1L,
                )
            ),
            visitedNodes = listOf(idB),
            timestampMs = nowMs,
        )
        routerA.onRoutingPacketReceived(
            fromNeighbor = idB,
            packet = WirePacket.create(
                type = PacketType.ROUTE_ADVERTISEMENT,
                origin = idB,
                destination = idA,
                sequenceNumber = 1L,
                ttl = 1,
                payload = ControlPayloadCodec.encode(adFromB),
            ),
        )

        val chosen = routerA.resolveRoute(idC)
        assertNotNull(chosen)
        assertTrue("Direct 1-hop RFCOMM path MUST win when usable for voice", chosen!!.isDirect)
        assertEquals(idC, chosen.nextHop)
        assertEquals(1, chosen.hopCount)
        routerA.close()
    }

    @Test
    fun `hysteresis and confirmation window prevent route flapping on transient RTT spikes`() {
        var nowMs = 50_000L
        val idA = nodeId(1)
        val idB1 = nodeId(2)
        val idB2 = nodeId(3)
        val idD = nodeId(4)

        val routerA = MeshRouter(
            localNodeId = idA,
            config = MeshRouterConfig(
                hysteresisDelta = 10.0,
                confirmationWindowMs = 3_000L,
                minConfirmationProbes = 2,
            ),
            clockMs = { nowMs },
        )

        routerA.onDirectNeighborConnected(idB1, initialRttMs = 30.0, relayAvailable = true, activeConnections = 1, maxConnections = 4)
        routerA.onDirectNeighborConnected(idB2, initialRttMs = 65.0, relayAvailable = true, activeConnections = 1, maxConnections = 4)

        fun sendAd(relay: NodeId, seq: Long, rttToD: Double, lossToD: Double = 0.0) {
            val ad = RouteAdvertisementPayload(
                advertiserNodeId = relay,
                advertisementSeq = seq,
                relayAvailable = true,
                availableSlots = 2,
                routes = listOf(
                    RouteEntryDto(
                        destinationNodeId = idD,
                        hopCount = 1,
                        estimatedRttMs = rttToD,
                        packetLossRatio = lossToD,
                        relayAvailable = true,
                        sequenceNumber = seq,
                    )
                ),
                visitedNodes = listOf(relay),
                timestampMs = nowMs,
            )
            routerA.onRoutingPacketReceived(
                fromNeighbor = relay,
                packet = WirePacket.create(
                    type = PacketType.ROUTE_ADVERTISEMENT,
                    origin = relay,
                    destination = idA,
                    sequenceNumber = seq,
                    ttl = 1,
                    payload = ControlPayloadCodec.encode(ad),
                ),
            )
        }

        sendAd(idB1, seq = 1L, rttToD = 30.0)
        sendAd(idB2, seq = 1L, rttToD = 65.0)
        assertEquals(idB1, routerA.selectNextHop(idD))

        // 1) Minor improvement on B2 that does NOT exceed hysteresisDelta -> stays on B1
        nowMs += 1_000L
        routerA.updateNeighborLinkQuality(idB2, rttMs = 28.0, packetLossRatio = 0.0, jitterMs = 2.0)
        sendAd(idB2, seq = 2L, rttToD = 25.0)
        assertEquals("Route must NOT flap when score delta < hysteresisDelta", idB1, routerA.selectNextHop(idD))

        // 2) Severe degradation on B1 (55% packet loss + 400ms RTT -> TEST D unstable link):
        //    First probe at t = 52_000ms starts confirmation window, does NOT switch immediately!
        nowMs += 1_000L
        routerA.updateNeighborLinkQuality(idB1, rttMs = 400.0, packetLossRatio = 0.55, jitterMs = 80.0)
        assertEquals("Must wait for confirmation window before non-failure switch", idB1, routerA.selectNextHop(idD))

        // Transient recovery before 3s window -> cancels switch (anti-flapping verified!)
        nowMs += 1_000L
        routerA.updateNeighborLinkQuality(idB1, rttMs = 30.0, packetLossRatio = 0.0, jitterMs = 3.0)
        nowMs += 3_000L
        routerA.pruneStaleRoutesAndReevaluate()
        assertEquals("Recovered route must stay on B1 without flapping", idB1, routerA.selectNextHop(idD))

        // 3) Sustained degradation on B1 across full 3,000ms confirmation window -> switches cleanly to B2!
        nowMs += 500L
        routerA.updateNeighborLinkQuality(idB1, rttMs = 420.0, packetLossRatio = 0.60, jitterMs = 90.0)
        assertEquals(idB1, routerA.selectNextHop(idD))
        nowMs += 3_200L
        routerA.pruneStaleRoutesAndReevaluate()
        assertEquals("Sustained better route B2 must win after confirmation window", idB2, routerA.selectNextHop(idD))

        routerA.close()
    }

    @Test
    fun `loop prevention rejects A-B-C-A cycle, duplicate visitedNodes, and TTL exhaustion`() {
        val idA = nodeId(10)
        val idB = nodeId(11)
        val idC = nodeId(12)
        val idTarget = nodeId(13)

        val routerA = MeshRouter(localNodeId = idA)
        routerA.setLocalRelayCapability(relayAvailable = true, availableSlots = 2)
        routerA.onDirectNeighborConnected(idB, relayAvailable = true)
        routerA.onDirectNeighborConnected(idC, relayAvailable = true)

        // Case 1: ROUTE_REQUEST arriving from C that already visited [idA, idB, idC] -> looped back to A!
        val loopedReq = RouteRequestPayload(
            requestId = 99L,
            originNodeId = idB,
            targetNodeId = idTarget,
            visitedNodes = listOf(idB, idC, idA),
            maxHops = 4,
            timestampMs = 1_000L,
        )
        val outLoop = routerA.onRoutingPacketReceived(
            fromNeighbor = idC,
            packet = WirePacket.create(
                type = PacketType.ROUTE_REQUEST,
                origin = idB,
                destination = NodeId.BROADCAST,
                sequenceNumber = 77L,
                ttl = 3,
                payload = ControlPayloadCodec.encode(loopedReq),
            ),
        )
        assertTrue("Looped ROUTE_REQUEST containing localNodeId must be dropped", outLoop.isEmpty())

        // Case 2: Duplicate visitedNodes [idB, idC, idB] -> rejected by HopGuard
        assertFalse(HopGuard.isLoopFreePath(listOf(idB, idC, idB), idA, maxHops = 4))

        // Case 3: Valid ROUTE_REQUEST with TTL = 1 at intermediate node -> ttl - 1 == 0 -> dropped!
        val ttlExhaustedReq = RouteRequestPayload(
            requestId = 100L,
            originNodeId = idC,
            targetNodeId = idTarget,
            visitedNodes = listOf(idC),
            maxHops = 4,
            timestampMs = 1_000L,
        )
        val outTtl = routerA.onRoutingPacketReceived(
            fromNeighbor = idC,
            packet = WirePacket.create(
                type = PacketType.ROUTE_REQUEST,
                origin = idC,
                destination = NodeId.BROADCAST,
                sequenceNumber = 78L,
                ttl = 1,
                payload = ControlPayloadCodec.encode(ttlExhaustedReq),
            ),
        )
        assertTrue("Intermediate ROUTE_REQUEST with TTL=1 must be dropped", outTtl.isEmpty())

        routerA.close()
    }

    @Test
    fun `TEST B and TEST C - simulated 3-phone A-B-C relay discovery and 4-phone fast failover when Relay B1 drops`() = runBlocking {
        SimulatedRfcommNetwork().use { network ->
            val addrA = "BB:00:00:00:00:01"
            val addrB1 = "BB:00:00:00:00:02"
            val addrB2 = "BB:00:00:00:00:03"
            val addrC = "BB:00:00:00:00:04"

            val idA = nodeId(41)
            val idB1 = nodeId(42)
            val idB2 = nodeId(43)
            val idC = nodeId(44)

            // Make A and C OUT OF DIRECT RANGE of each other!
            network.setLinkImpairment(addrA, addrC, SimulatedLinkImpairment(reachable = false))
            // Make B1 faster (10ms) than B2 (40ms) so A initially picks A -> B1 -> C
            network.setLinkImpairment(addrA, addrB1, SimulatedLinkImpairment(baseDelayMs = 5L))
            network.setLinkImpairment(addrB1, addrC, SimulatedLinkImpairment(baseDelayMs = 5L))
            network.setLinkImpairment(addrA, addrB2, SimulatedLinkImpairment(baseDelayMs = 20L))
            network.setLinkImpairment(addrB2, addrC, SimulatedLinkImpairment(baseDelayMs = 20L))

            val tA = network.createTransport(addrA, "Phone-A")
            val tB1 = network.createTransport(addrB1, "Relay-B1")
            val tB2 = network.createTransport(addrB2, "Relay-B2")
            val tC = network.createTransport(addrC, "Phone-C")

            val cmA = BluetoothConnectionManager(idA, "Phone-A", tA)
            val cmB1 = BluetoothConnectionManager(idB1, "Relay-B1", tB1).also { it.setLocalRelayAdvertised(true); it.startServer() }
            val cmB2 = BluetoothConnectionManager(idB2, "Relay-B2", tB2).also { it.setLocalRelayAdvertised(true); it.startServer() }
            val cmC = BluetoothConnectionManager(idC, "Phone-C", tC).also { it.startServer() }

            val routerA = MeshRouter(idA, cmA)
            val routerB1 = MeshRouter(idB1, cmB1).also { it.setLocalRelayCapability(true, 2) }
            val routerB2 = MeshRouter(idB2, cmB2).also { it.setLocalRelayCapability(true, 2) }
            val routerC = MeshRouter(idC, cmC)

            try {
                // Verify direct A -> C fails because out of range
                assertTrue(cmA.connectToAddress(addrC, enableAutoReconnect = false).isFailure)

                // Establish diamond topology: A<->B1<->C and A<->B2<->C
                assertTrue(cmA.connectToAddress(addrB1, enableAutoReconnect = false).isSuccess)
                assertTrue(cmB1.connectToAddress(addrC, enableAutoReconnect = false).isSuccess)
                assertTrue(cmA.connectToAddress(addrB2, enableAutoReconnect = false).isSuccess)
                assertTrue(cmB2.connectToAddress(addrC, enableAutoReconnect = false).isSuccess)

                // Wait for servers to register reverse sessions and broadcast route advertisements
                withTimeout(3_000L) {
                    routerB1.routingTable.first { it.directNeighbors.containsAll(listOf(idA, idC)) }
                    routerB2.routingTable.first { it.directNeighbors.containsAll(listOf(idA, idC)) }
                }
                routerB1.broadcastRouteAdvertisements()
                routerB2.broadcastRouteAdvertisements()

                // A discovers multi-hop routes to C via both B1 and B2!
                withTimeout(3_000L) {
                    routerA.routingTable.first { it.allCandidates[idC]?.size == 2 }
                }

                val initialRoute = routerA.resolveRoute(idC)
                assertNotNull("Phone A must discover 2-hop route to C", initialRoute)
                assertEquals(2, initialRoute!!.hopCount)
                val primaryRelay = initialRoute.nextHop
                assertTrue(primaryRelay == idB1 || primaryRelay == idB2)

                // TEST C: Sudden Relay Drop! Kill the active primary relay mid-session -> immediate failover!
                val survivingRelay = if (primaryRelay == idB1) idB2 else idB1
                val droppedAddr = if (primaryRelay == idB1) addrB1 else addrB2
                network.dropNode(droppedAddr)

                withTimeout(3_000L) {
                    routerA.routingTable.first { it.activeRoutes[idC]?.nextHop == survivingRelay }
                }

                val failoverRoute = routerA.resolveRoute(idC)
                assertNotNull(failoverRoute)
                assertEquals("Must immediately fail over to surviving relay without waiting on hysteresis", survivingRelay, failoverRoute!!.nextHop)
                assertEquals(2, failoverRoute.hopCount)

                // Drop second relay too -> route cleanly invalidated (no phantom stale routes!)
                val secondAddr = if (survivingRelay == idB1) addrB1 else addrB2
                network.dropNode(secondAddr)
                withTimeout(3_000L) {
                    routerA.routingTable.first { !it.activeRoutes.containsKey(idC) }
                }
                assertNull(routerA.resolveRoute(idC))
            } finally {
                routerA.close()
                routerB1.close()
                routerB2.close()
                routerC.close()
                cmA.close()
                cmB1.close()
                cmB2.close()
                cmC.close()
            }
        }
    }
}
