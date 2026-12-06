package com.dialmesh.routing

import com.dialmesh.bluetooth.BluetoothConnectionManager
import com.dialmesh.bluetooth.BluetoothLinkEvent
import com.dialmesh.bluetooth.ConnectedPeerInfo
import com.dialmesh.diagnostics.DialMeshLogger
import com.dialmesh.diagnostics.DiagnosticsCollector
import com.dialmesh.diagnostics.NoOpLogger
import com.dialmesh.diagnostics.RouteDiagnosticSummary
import com.dialmesh.protocol.ControlPayloadCodec
import com.dialmesh.protocol.DeduplicationCache
import com.dialmesh.protocol.HopGuard
import com.dialmesh.protocol.NodeId
import com.dialmesh.protocol.PacketType
import com.dialmesh.protocol.ProtocolConstants
import com.dialmesh.protocol.RelayStatusPayload
import com.dialmesh.protocol.RouteAdvertisementPayload
import com.dialmesh.protocol.RouteEntryDto
import com.dialmesh.protocol.RouteRequestPayload
import com.dialmesh.protocol.RouteResponsePayload
import com.dialmesh.protocol.WirePacket
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Represents a loop-free candidate route to [destination] via direct 1-hop neighbor [nextHop].
 */
data class RouteCandidate(
    val destination: NodeId,
    val nextHop: NodeId,
    val path: List<NodeId>, // Ordered transit/endpoint nodes AFTER localNodeId, ending in destination
    val hopCount: Int,
    val estimatedRttMs: Double,
    val packetLossRatio: Double,
    val jitterMs: Double,
    val uptimeMs: Long,
    val relayCapacityRatio: Double,
    val originSequenceNumber: Long,
    val score: Double,
    val learnedAtMs: Long,
) {
    val isDirect: Boolean get() = hopCount == 1 && nextHop == destination
}

/**
 * Snapshot of the entire multi-hop routing table exposed via [StateFlow].
 */
data class RoutingTableSnapshot(
    val localNodeId: NodeId,
    val activeRoutes: Map<NodeId, RouteCandidate> = emptyMap(),
    val allCandidates: Map<NodeId, List<RouteCandidate>> = emptyMap(),
    val directNeighbors: Set<NodeId> = emptySet(),
    val updatedAtMs: Long = 0L,
)

/**
 * Events emitted when routes are discovered, switched (after hysteresis confirmation or failover),
 * or invalidated.
 */
sealed interface RouteChangeEvent {
    data class RouteEstablished(val route: RouteCandidate) : RouteChangeEvent
    data class RouteSwitched(
        val destination: NodeId,
        val previousNextHop: NodeId,
        val newRoute: RouteCandidate,
        val reason: String,
    ) : RouteChangeEvent
    data class RouteInvalidated(val destination: NodeId, val reason: String) : RouteChangeEvent
}

/**
 * Configuration for [MeshRouter].
 */
data class MeshRouterConfig(
    val maxHops: Int = ProtocolConstants.DEFAULT_TTL_HOPS, // Strict hop limit = 4
    val hysteresisDelta: Double = RouteScorer.DEFAULT_HYSTERESIS_DELTA,
    val confirmationWindowMs: Long = RouteScorer.DEFAULT_CONFIRMATION_WINDOW_MS,
    val minConfirmationProbes: Int = RouteScorer.DEFAULT_MIN_CONFIRMATION_PROBES,
    val routeStaleTimeoutMs: Long = 25_000L,
    val periodicAdvertisementIntervalMs: Long = 6_000L,
    val autoBindConnectionManager: Boolean = true,
)

/**
 * Multi-hop Bluetooth Classic routing engine (`MeshRouter`).
 *
 * Responsibilities:
 * - Tracks 1-hop direct RFCOMM neighbors (live RTT, EWMA packet loss, EWMA jitter, uptime, relay capacity)
 *   and multi-hop routes learned via `ROUTE_ADVERTISEMENT`, `ROUTE_REQUEST`, and `ROUTE_RESPONSE`.
 * - Enforces strict 3-layer loop prevention:
 *   1. Path vector (`visitedNodes` / `routePath`) rejecting `localNodeId` or any duplicate node,
 *   2. Strict hop cap (`maxHops = 4`, `TTL` decremented on every hop),
 *   3. Sequence-number freshness per origin + `DeduplicationCache`.
 * - Composite route scoring with **Direct-path preference** (1-hop direct RFCOMM always wins whenever
 *   usable for voice) and **Hysteresis + Confirmation Window** anti-flapping before switching an active route.
 * - Immediate dead-neighbor pruning & fast failover to alternate paths or `ROUTE_REQUEST` discovery.
 */
class MeshRouter(
    val localNodeId: NodeId,
    private val connectionManager: BluetoothConnectionManager? = null,
    private val config: MeshRouterConfig = MeshRouterConfig(),
    private val deduplicationCache: DeduplicationCache = DeduplicationCache(maxSize = 2048, ttlMs = 30_000L),
    private val logger: DialMeshLogger = NoOpLogger,
    private val diagnostics: DiagnosticsCollector? = null,
    private val clockMs: () -> Long = System::currentTimeMillis,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    parentScope: CoroutineScope? = null,
) : Closeable {

    private data class LearnedRemoteRoute(
        val destination: NodeId,
        val viaNeighbor: NodeId,
        val path: List<NodeId>,
        val hopCount: Int,
        val reportedDownstreamRttMs: Double,
        val reportedDownstreamLoss: Double,
        val relayAvailable: Boolean,
        val originSeq: Long,
        val learnedAtMs: Long,
    )

    private data class PendingHysteresisSwitch(
        val candidateNextHop: NodeId,
        val firstBeatAtMs: Long,
        var consecutiveProbes: Int,
    )

    private val lock = Any()
    private val ownsScope = parentScope == null
    private val scope = parentScope ?: CoroutineScope(SupervisorJob() + dispatcher)
    private val closed = AtomicBoolean(false)

    private val localAdSeq = AtomicLong(1L)
    private val routeReqCounter = AtomicLong(1L)
    private val packetSeqCounter = AtomicLong(10_000L)

    @Volatile
    private var localRelayAdvertised: Boolean = false

    @Volatile
    private var localAvailableRelaySlots: Int = 0

    private val directNeighbors = LinkedHashMap<NodeId, NeighborLinkTracker>()
    // destination -> (viaNeighbor -> LearnedRemoteRoute)
    private val learnedMultiHop = LinkedHashMap<NodeId, MutableMap<NodeId, LearnedRemoteRoute>>()
    // origin -> highest accepted advertisement/route sequence number
    private val highestOriginSeq = HashMap<NodeId, Long>()
    // currently selected active route per destination
    private val activeRoutes = LinkedHashMap<NodeId, RouteCandidate>()
    // hysteresis anti-flapping tracker per destination
    private val pendingSwitches = HashMap<NodeId, PendingHysteresisSwitch>()

    private val _routingTable = MutableStateFlow(
        RoutingTableSnapshot(localNodeId = localNodeId, updatedAtMs = clockMs())
    )
    val routingTable: StateFlow<RoutingTableSnapshot> = _routingTable.asStateFlow()

    private val _events = MutableSharedFlow<RouteChangeEvent>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: Flow<RouteChangeEvent> = _events.asSharedFlow()

    private var periodicJob: Job? = null

    init {
        if (connectionManager != null && config.autoBindConnectionManager) {
            bindToConnectionManager(connectionManager)
        }
    }

    fun setLocalRelayCapability(relayAvailable: Boolean, availableSlots: Int) {
        localRelayAdvertised = relayAvailable
        localAvailableRelaySlots = availableSlots.coerceAtLeast(0)
    }

    /**
     * Registers or updates a direct 1-hop RFCOMM neighbor and triggers immediate route re-evaluation.
     */
    fun onDirectNeighborConnected(
        neighborId: NodeId,
        initialRttMs: Double = NeighborLinkTracker.DEFAULT_INITIAL_RTT_MS,
        relayAvailable: Boolean = false,
        activeConnections: Int = 1,
        maxConnections: Int = 4,
    ) {
        if (neighborId == localNodeId) return
        val now = clockMs()
        synchronized(lock) {
            val tracker = directNeighbors.getOrPut(neighborId) {
                NeighborLinkTracker(connectedSinceMs = now, initialRttMs = initialRttMs)
            }
            tracker.relayAvailable = relayAvailable
            tracker.activeConnections = activeConnections
            tracker.maxConnections = maxConnections
            recomputeAllRoutesLocked(now)
        }
        publishSnapshot()
    }

    /**
     * Updates live link quality telemetry for a direct 1-hop neighbor and re-evaluates candidate routes.
     */
    fun updateNeighborLinkQuality(
        neighborId: NodeId,
        rttMs: Double,
        packetLossRatio: Double,
        jitterMs: Double,
        relayAvailable: Boolean? = null,
        activeConnections: Int? = null,
        maxConnections: Int? = null,
    ) {
        if (neighborId == localNodeId) return
        val now = clockMs()
        synchronized(lock) {
            val tracker = directNeighbors.getOrPut(neighborId) {
                NeighborLinkTracker(connectedSinceMs = now, initialRttMs = rttMs)
            }
            tracker.syncFromDirectLinkMetrics(
                rttMs = rttMs,
                jitterMs = jitterMs,
                lossRatio = packetLossRatio,
                nowMs = now,
            )
            if (relayAvailable != null) tracker.relayAvailable = relayAvailable
            if (activeConnections != null) tracker.activeConnections = activeConnections
            if (maxConnections != null) tracker.maxConnections = maxConnections
            recomputeAllRoutesLocked(now)
        }
        publishSnapshot()
    }

    fun recordNeighborRttSample(neighborId: NodeId, rttSampleMs: Double) {
        val now = clockMs()
        synchronized(lock) {
            val tracker = directNeighbors[neighborId] ?: return
            tracker.recordSuccess(rttSampleMs, now)
            recomputeAllRoutesLocked(now)
        }
        publishSnapshot()
    }

    fun recordNeighborLoss(neighborId: NodeId, missedProbes: Int = 1) {
        val now = clockMs()
        synchronized(lock) {
            val tracker = directNeighbors[neighborId] ?: return
            tracker.recordLossEvent(missedProbes, now)
            recomputeAllRoutesLocked(now)
        }
        publishSnapshot()
    }

    /**
     * Immediately removes a disconnected direct neighbor, invalidates every active/candidate route
     * passing through it, selects alternate healthy paths without waiting on hysteresis, and triggers
     * `ROUTE_REQUEST` discovery for any newly unreachable destinations!
     */
    fun onDirectNeighborDisconnected(neighborId: NodeId, reason: String = "Neighbor disconnected") {
        val now = clockMs()
        val orphanedDestinations = mutableListOf<NodeId>()
        synchronized(lock) {
            directNeighbors.remove(neighborId)
            val destIter = learnedMultiHop.entries.iterator()
            while (destIter.hasNext()) {
                val (dest, viaMap) = destIter.next()
                viaMap.remove(neighborId)
                viaMap.entries.removeIf { (_, route) -> route.path.contains(neighborId) }
                if (viaMap.isEmpty()) {
                    destIter.remove()
                }
                if (dest != neighborId && !directNeighbors.containsKey(dest) && !learnedMultiHop.containsKey(dest)) {
                    orphanedDestinations.add(dest)
                }
            }

            // Track destinations that previously routed via neighborId
            val previouslyActiveViaNeighbor = activeRoutes.values
                .filter { it.nextHop == neighborId }
                .map { it.destination }

            recomputeAllRoutesLocked(now, disconnectReason = reason)

            for (dest in previouslyActiveViaNeighbor) {
                if (dest != neighborId && !activeRoutes.containsKey(dest) && !orphanedDestinations.contains(dest)) {
                    orphanedDestinations.add(dest)
                }
            }
        }
        publishSnapshot()

        // Proactively broadcast ROUTE_REQUEST for destinations that lost their active relay path
        if (connectionManager != null && orphanedDestinations.isNotEmpty()) {
            for (dest in orphanedDestinations) {
                initiateRouteDiscovery(dest)
            }
        }
    }

    /**
     * Resolves the current best loop-free route to [destination] (or `null` if unreachable).
     */
    fun resolveRoute(destination: NodeId): RouteCandidate? = synchronized(lock) {
        activeRoutes[destination]
    }

    /**
     * Resolves the immediate 1-hop RFCOMM neighbor (`nextHop`) to reach [destination].
     */
    fun selectNextHop(destination: NodeId): NodeId? = resolveRoute(destination)?.nextHop

    /**
     * Returns all currently known loop-free candidate routes to [destination], sorted best-score first.
     */
    fun getCandidatesFor(destination: NodeId): List<RouteCandidate> = synchronized(lock) {
        buildCandidatesForDestinationLocked(destination, clockMs())
    }

    /**
     * Builds a `ROUTE_ADVERTISEMENT` packet containing this node's reachable routes for [targetNeighbor]
     * (applying split-horizon so we never advertise a route back to the neighbor we learned it from!).
     */
    fun buildRouteAdvertisementPacket(targetNeighbor: NodeId): WirePacket {
        val now = clockMs()
        val adSeq = localAdSeq.getAndIncrement()
        val entries = synchronized(lock) {
            recomputeAllRoutesLocked(now)
            activeRoutes.values.mapNotNull { route ->
                // Split-horizon: do not advertise a route back to its own nextHop or to destination itself
                if (route.destination == targetNeighbor || route.nextHop == targetNeighbor) {
                    return@mapNotNull null
                }
                if (route.hopCount >= config.maxHops) {
                    return@mapNotNull null
                }
                // Only advertise multi-hop transit through us if we actually consent & have relay slots!
                if (!localRelayAdvertised) {
                    return@mapNotNull null
                }
                RouteEntryDto(
                    destinationNodeId = route.destination,
                    hopCount = route.hopCount,
                    estimatedRttMs = route.estimatedRttMs,
                    packetLossRatio = route.packetLossRatio,
                    relayAvailable = localRelayAdvertised,
                    sequenceNumber = maxOf(route.originSequenceNumber, adSeq),
                )
            }
        }

        val payload = RouteAdvertisementPayload(
            advertiserNodeId = localNodeId,
            advertisementSeq = adSeq,
            relayAvailable = localRelayAdvertised,
            availableSlots = localAvailableRelaySlots,
            routes = entries,
            visitedNodes = listOf(localNodeId),
            timestampMs = now,
        )
        return WirePacket.create(
            type = PacketType.ROUTE_ADVERTISEMENT,
            origin = localNodeId,
            destination = targetNeighbor,
            sequenceNumber = nextPacketSeq(),
            ttl = 1,
            payload = ControlPayloadCodec.encode(payload),
        )
    }

    /**
     * Broadcasts fresh route advertisements to all connected 1-hop RFCOMM neighbors.
     */
    fun broadcastRouteAdvertisements(): Int {
        val cm = connectionManager ?: return 0
        var count = 0
        val neighbors = synchronized(lock) { directNeighbors.keys.toList() }
        for (neighbor in neighbors) {
            val pkt = buildRouteAdvertisementPacket(neighbor)
            if (cm.sendToNeighbor(neighbor, pkt).isSuccess) {
                count++
            }
        }
        return count
    }

    /**
     * Initiates on-demand multi-hop `ROUTE_REQUEST` discovery for [targetNodeId].
     * Returns the created `ROUTE_REQUEST` packets (and transmits them if [connectionManager] is attached).
     */
    fun initiateRouteDiscovery(targetNodeId: NodeId): List<WirePacket> {
        if (targetNodeId == localNodeId || targetNodeId.isZero || targetNodeId.isBroadcast) {
            return emptyList()
        }
        val now = clockMs()
        val reqId = routeReqCounter.getAndIncrement()
        val reqPayload = RouteRequestPayload(
            requestId = reqId,
            originNodeId = localNodeId,
            targetNodeId = targetNodeId,
            visitedNodes = listOf(localNodeId),
            maxHops = config.maxHops,
            timestampMs = now,
        )
        val encoded = ControlPayloadCodec.encode(reqPayload)
        val seq = nextPacketSeq()
        // Record our own request in dedup cache so echoed copies are ignored
        deduplicationCache.markSeenIfNew(localNodeId, PacketType.ROUTE_REQUEST, seq)

        val neighbors = synchronized(lock) { directNeighbors.keys.toList() }
        val packets = neighbors.map { neighbor ->
            val pkt = WirePacket.create(
                type = PacketType.ROUTE_REQUEST,
                origin = localNodeId,
                destination = NodeId.BROADCAST,
                sequenceNumber = seq,
                ttl = config.maxHops.coerceIn(1, ProtocolConstants.MAX_TTL_HOPS),
                payload = encoded,
            )
            connectionManager?.sendToNeighbor(neighbor, pkt)
            pkt
        }
        return packets
    }

    /**
     * Processes an inbound routing or relay-status packet received from direct neighbor [fromNeighbor].
     * Returns any outbound response/forwarded routing packets produced (and automatically transmits them
     * if [connectionManager] is attached).
     */
    fun onRoutingPacketReceived(
        fromNeighbor: NodeId,
        packet: WirePacket,
    ): List< Pair<NodeId, WirePacket> > {
        if (fromNeighbor == localNodeId || packet.header.origin == localNodeId) {
            return emptyList()
        }
        if (!deduplicationCache.markSeenIfNew(packet)) {
            return emptyList()
        }

        return when (packet.header.type) {
            PacketType.ROUTE_ADVERTISEMENT -> {
                handleRouteAdvertisement(fromNeighbor, packet)
                emptyList()
            }

            PacketType.ROUTE_REQUEST -> handleRouteRequest(fromNeighbor, packet)
            PacketType.ROUTE_RESPONSE -> handleRouteResponse(fromNeighbor, packet)
            PacketType.RELAY_STATUS -> {
                handleRelayStatus(fromNeighbor, packet)
                emptyList()
            }

            else -> emptyList()
        }
    }

    /**
     * Prunes expired multi-hop routes and re-evaluates all route scores & confirmation windows.
     */
    fun pruneStaleRoutesAndReevaluate() {
        val now = clockMs()
        synchronized(lock) {
            val destIter = learnedMultiHop.entries.iterator()
            while (destIter.hasNext()) {
                val (_, viaMap) = destIter.next()
                viaMap.entries.removeIf { (_, route) ->
                    (now - route.learnedAtMs) > config.routeStaleTimeoutMs
                }
                if (viaMap.isEmpty()) {
                    destIter.remove()
                }
            }
            recomputeAllRoutesLocked(now)
        }
        publishSnapshot()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        periodicJob?.cancel()
        if (ownsScope) {
            scope.cancel()
        }
    }

    private fun handleRouteAdvertisement(fromNeighbor: NodeId, packet: WirePacket) {
        val ad = ControlPayloadCodec.decode<RouteAdvertisementPayload>(packet.payload).getOrElse { err ->
            logger.w(TAG, "Dropped malformed ROUTE_ADVERTISEMENT from $fromNeighbor: ${err.message}")
            return
        }
        if (ad.advertiserNodeId != fromNeighbor) {
            logger.w(TAG, "Rejected ROUTE_ADVERTISEMENT with spoofed advertiser ${ad.advertiserNodeId} != $fromNeighbor")
            return
        }
        // Loop check on visitedNodes path vector: reject if localNodeId or duplicate appears
        if (!HopGuard.isLoopFreePath(ad.visitedNodes, localNodeId, maxHops = config.maxHops)) {
            logger.d(TAG, "Rejected looped ROUTE_ADVERTISEMENT from $fromNeighbor: visited=${ad.visitedNodes}")
            return
        }

        val now = clockMs()
        synchronized(lock) {
            val prevAdSeq = highestOriginSeq[fromNeighbor] ?: -1L
            if (ad.advertisementSeq <= prevAdSeq) {
                return
            }
            highestOriginSeq[fromNeighbor] = ad.advertisementSeq

            val neighborTracker = directNeighbors.getOrPut(fromNeighbor) {
                NeighborLinkTracker(connectedSinceMs = now)
            }
            neighborTracker.relayAvailable = ad.relayAvailable
            if (ad.availableSlots >= 0) {
                neighborTracker.maxConnections = (neighborTracker.activeConnections + ad.availableSlots).coerceAtLeast(1)
            }

            if (!ad.relayAvailable) {
                // Neighbor disabled relaying: purge all multi-hop routes transiting through fromNeighbor!
                val iter = learnedMultiHop.entries.iterator()
                while (iter.hasNext()) {
                    val (_, viaMap) = iter.next()
                    viaMap.remove(fromNeighbor)
                    if (viaMap.isEmpty()) iter.remove()
                }
                recomputeAllRoutesLocked(now, disconnectReason = "Relay disabled on $fromNeighbor")
            } else {
                for (entry in ad.routes) {
                    val dest = entry.destinationNodeId
                    if (dest == localNodeId || dest == fromNeighbor || dest.isZero || dest.isBroadcast) {
                        continue
                    }
                    val totalHops = entry.hopCount + 1
                    if (totalHops !in 2..config.maxHops) {
                        continue
                    }
                    if (!entry.relayAvailable) {
                        learnedMultiHop[dest]?.remove(fromNeighbor)
                        continue
                    }
                    val path = buildList {
                        add(fromNeighbor)
                        add(dest)
                    }
                    val viaMap = learnedMultiHop.getOrPut(dest) { LinkedHashMap() }
                    val existing = viaMap[fromNeighbor]
                    if (existing == null || entry.sequenceNumber >= existing.originSeq) {
                        viaMap[fromNeighbor] = LearnedRemoteRoute(
                            destination = dest,
                            viaNeighbor = fromNeighbor,
                            path = path,
                            hopCount = totalHops,
                            reportedDownstreamRttMs = entry.estimatedRttMs.coerceAtLeast(1.0),
                            reportedDownstreamLoss = entry.packetLossRatio.coerceIn(0.0, 1.0),
                            relayAvailable = true,
                            originSeq = entry.sequenceNumber,
                            learnedAtMs = now,
                        )
                    }
                }
                recomputeAllRoutesLocked(now)
            }
        }
        publishSnapshot()
    }

    private fun handleRouteRequest(
        fromNeighbor: NodeId,
        packet: WirePacket,
    ): List<Pair<NodeId, WirePacket>> {
        val req = ControlPayloadCodec.decode<RouteRequestPayload>(packet.payload).getOrElse { err ->
            logger.w(TAG, "Dropped malformed ROUTE_REQUEST: ${err.message}")
            return emptyList()
        }
        if (req.originNodeId == localNodeId) return emptyList()
        if (!HopGuard.isLoopFreePath(req.visitedNodes, localNodeId, maxHops = config.maxHops)) {
            logger.d(TAG, "Loop-rejected ROUTE_REQUEST #${req.requestId} (visited=${req.visitedNodes})")
            return emptyList()
        }

        val now = clockMs()
        // Learn reverse route back to req.originNodeId via fromNeighbor!
        if (req.visitedNodes.isNotEmpty() && req.visitedNodes.first() == req.originNodeId && req.visitedNodes.last() == fromNeighbor) {
            val reverseTransit = req.visitedNodes.reversed() // starts with fromNeighbor, ends with originNodeId
            val reverseHops = reverseTransit.size
            if (reverseHops in 2..config.maxHops) {
                synchronized(lock) {
                    val viaMap = learnedMultiHop.getOrPut(req.originNodeId) { LinkedHashMap() }
                    viaMap[fromNeighbor] = LearnedRemoteRoute(
                        destination = req.originNodeId,
                        viaNeighbor = fromNeighbor,
                        path = reverseTransit,
                        hopCount = reverseHops,
                        reportedDownstreamRttMs = (reverseHops - 1) * 35.0,
                        reportedDownstreamLoss = 0.0,
                        relayAvailable = true,
                        originSeq = req.requestId,
                        learnedAtMs = now,
                    )
                    recomputeAllRoutesLocked(now)
                }
                publishSnapshot()
            }
        }

        val outbound = mutableListOf<Pair<NodeId, WirePacket>>()

        // Case 1: WE are the targetNodeId -> reply directly with ROUTE_RESPONSE along reverse path!
        if (req.targetNodeId == localNodeId) {
            val fullPath = req.visitedNodes + localNodeId
            val hopCount = (fullPath.size - 1).coerceAtLeast(1)
            val resp = RouteResponsePayload(
                requestId = req.requestId,
                targetNodeId = localNodeId,
                routePath = fullPath,
                estimatedRttMs = hopCount * 35.0,
                hopCount = hopCount,
                timestampMs = now,
            )
            val respPkt = WirePacket.create(
                type = PacketType.ROUTE_RESPONSE,
                origin = localNodeId,
                destination = req.originNodeId,
                sequenceNumber = nextPacketSeq(),
                ttl = config.maxHops.coerceIn(1, ProtocolConstants.MAX_TTL_HOPS),
                payload = ControlPayloadCodec.encode(resp),
            )
            connectionManager?.sendToNeighbor(fromNeighbor, respPkt)
            outbound.add(fromNeighbor to respPkt)
            return outbound
        }

        // Case 2: Intermediate node — ONLY forward ROUTE_REQUEST if local relay mode is enabled & TTL allows!
        if (!localRelayAdvertised) {
            return emptyList()
        }
        val remainingTtl = packet.header.ttl - 1
        if (remainingTtl <= 0) {
            return emptyList()
        }
        val updatedVisited = req.visitedNodes + localNodeId
        if (updatedVisited.size >= config.maxHops) {
            return emptyList()
        }

        val updatedReq = req.copy(visitedNodes = updatedVisited)
        val encodedUpdated = ControlPayloadCodec.encode(updatedReq)
        val neighbors = synchronized(lock) {
            directNeighbors.keys.filter { it != fromNeighbor && !updatedVisited.contains(it) }
        }
        for (n in neighbors) {
            val fwd = packet.withRelayedHop(remainingTtl).let { relayedHeaderPkt ->
                WirePacket.create(
                    type = PacketType.ROUTE_REQUEST,
                    origin = packet.header.origin,
                    destination = NodeId.BROADCAST,
                    sequenceNumber = packet.header.sequenceNumber,
                    ttl = remainingTtl,
                    flags = relayedHeaderPkt.header.flags,
                    payload = encodedUpdated,
                )
            }
            connectionManager?.sendToNeighbor(n, fwd)
            outbound.add(n to fwd)
        }
        return outbound
    }

    private fun handleRouteResponse(
        fromNeighbor: NodeId,
        packet: WirePacket,
    ): List<Pair<NodeId, WirePacket>> {
        val resp = ControlPayloadCodec.decode<RouteResponsePayload>(packet.payload).getOrElse { err ->
            logger.w(TAG, "Dropped malformed ROUTE_RESPONSE: ${err.message}")
            return emptyList()
        }

        val path = resp.routePath
        // Validate loop-free path: zero duplicates, reasonable length, contains localNodeId
        if (path.size < 2 || path.distinct().size != path.size) {
            logger.d(TAG, "Rejected invalid/looped ROUTE_RESPONSE path=$path")
            return emptyList()
        }
        val myIndex = path.indexOf(localNodeId)
        if (myIndex < 0 || myIndex >= path.lastIndex) {
            return emptyList()
        }
        val downstreamSuffix = path.subList(myIndex + 1, path.size)
        if (downstreamSuffix.first() != fromNeighbor || downstreamSuffix.last() != resp.targetNodeId) {
            return emptyList()
        }
        val hopsToTarget = downstreamSuffix.size
        if (hopsToTarget > config.maxHops) {
            return emptyList()
        }

        val now = clockMs()
        if (hopsToTarget >= 2) {
            synchronized(lock) {
                val viaMap = learnedMultiHop.getOrPut(resp.targetNodeId) { LinkedHashMap() }
                viaMap[fromNeighbor] = LearnedRemoteRoute(
                    destination = resp.targetNodeId,
                    viaNeighbor = fromNeighbor,
                    path = downstreamSuffix.toList(),
                    hopCount = hopsToTarget,
                    reportedDownstreamRttMs = (resp.estimatedRttMs / resp.hopCount.coerceAtLeast(1)) * (hopsToTarget - 1),
                    reportedDownstreamLoss = 0.0,
                    relayAvailable = true,
                    originSeq = resp.requestId,
                    learnedAtMs = now,
                )
                recomputeAllRoutesLocked(now)
            }
            publishSnapshot()
        }

        // If we are an intermediate hop on the return path to packet.header.destination, forward upstream!
        val outbound = mutableListOf<Pair<NodeId, WirePacket>>()
        if (packet.header.destination != localNodeId && myIndex > 0 && localRelayAdvertised) {
            val upstreamNeighbor = path[myIndex - 1]
            val decremented = HopGuard.decrementOrDrop(packet, localNodeId)
            if (decremented != null) {
                val hasUpstream = synchronized(lock) { directNeighbors.containsKey(upstreamNeighbor) }
                if (hasUpstream) {
                    connectionManager?.sendToNeighbor(upstreamNeighbor, decremented)
                    outbound.add(upstreamNeighbor to decremented)
                }
            }
        }
        return outbound
    }

    private fun handleRelayStatus(fromNeighbor: NodeId, packet: WirePacket) {
        val status = ControlPayloadCodec.decode<RelayStatusPayload>(packet.payload).getOrElse { return }
        val now = clockMs()
        synchronized(lock) {
            val tracker = directNeighbors[fromNeighbor] ?: return
            tracker.relayAvailable = status.relayEnabled
            tracker.activeConnections = status.connectedPeersCount
            tracker.maxConnections = status.maxPeers.coerceAtLeast(1)

            if (!status.relayEnabled) {
                // Neighbor instantly turned off Relay Mode -> immediately purge transit routes via neighbor!
                val iter = learnedMultiHop.entries.iterator()
                while (iter.hasNext()) {
                    val (_, viaMap) = iter.next()
                    viaMap.remove(fromNeighbor)
                    if (viaMap.isEmpty()) iter.remove()
                }
                recomputeAllRoutesLocked(now, disconnectReason = "Neighbor $fromNeighbor stopped relaying")
            } else {
                recomputeAllRoutesLocked(now)
            }
        }
        publishSnapshot()
    }

    private fun recomputeAllRoutesLocked(nowMs: Long, disconnectReason: String? = null) {
        val allDestinations = LinkedHashSet<NodeId>()
        allDestinations.addAll(directNeighbors.keys)
        allDestinations.addAll(learnedMultiHop.keys)
        allDestinations.addAll(activeRoutes.keys)
        allDestinations.remove(localNodeId)

        for (dest in allDestinations) {
            val candidates = buildCandidatesForDestinationLocked(dest, nowMs)
            val currentActive = activeRoutes[dest]

            if (candidates.isEmpty()) {
                if (currentActive != null) {
                    activeRoutes.remove(dest)
                    pendingSwitches.remove(dest)
                    _events.tryEmit(
                        RouteChangeEvent.RouteInvalidated(
                            destination = dest,
                            reason = disconnectReason ?: "No viable paths remaining",
                        )
                    )
                }
                continue
            }

            val bestCandidate = candidates.first()

            if (currentActive == null) {
                activeRoutes[dest] = bestCandidate
                pendingSwitches.remove(dest)
                _events.tryEmit(RouteChangeEvent.RouteEstablished(bestCandidate))
                continue
            }

            // Refresh the current active route's live score if its nextHop is still among candidates
            val updatedCurrent = candidates.firstOrNull { it.nextHop == currentActive.nextHop }
            if (updatedCurrent == null) {
                // Current nextHop died or lost route -> FAILOVER IMMEDIATELY without hysteresis delay!
                activeRoutes[dest] = bestCandidate
                pendingSwitches.remove(dest)
                _events.tryEmit(
                    RouteChangeEvent.RouteSwitched(
                        destination = dest,
                        previousNextHop = currentActive.nextHop,
                        newRoute = bestCandidate,
                        reason = disconnectReason ?: "Active path unavailable; fast failover",
                    )
                )
                continue
            }

            if (bestCandidate.nextHop == updatedCurrent.nextHop) {
                // Current path is still the best; keep updated live metrics & clear any pending switch
                activeRoutes[dest] = bestCandidate
                pendingSwitches.remove(dest)
                continue
            }

            // Direct-path preference fast restoration: if a direct 1-hop RFCOMM connection is healthy &
            // usable for voice and current path is multi-hop, still confirm briefly or switch once margin holds.
            val margin = bestCandidate.score - updatedCurrent.score
            if (margin >= config.hysteresisDelta) {
                val pending = pendingSwitches[dest]
                if (pending == null || pending.candidateNextHop != bestCandidate.nextHop) {
                    val newPending = PendingHysteresisSwitch(
                        candidateNextHop = bestCandidate.nextHop,
                        firstBeatAtMs = nowMs,
                        consecutiveProbes = 1,
                    )
                    pendingSwitches[dest] = newPending
                    if (config.confirmationWindowMs <= 0L && config.minConfirmationProbes <= 1) {
                        activeRoutes[dest] = bestCandidate
                        pendingSwitches.remove(dest)
                        _events.tryEmit(
                            RouteChangeEvent.RouteSwitched(
                                destination = dest,
                                previousNextHop = updatedCurrent.nextHop,
                                newRoute = bestCandidate,
                                reason = "Better route score (+${"%.1f".format(margin)})",
                            )
                        )
                    } else {
                        activeRoutes[dest] = updatedCurrent
                    }
                } else {
                    pending.consecutiveProbes += 1
                    val heldMs = nowMs - pending.firstBeatAtMs
                    if (heldMs >= config.confirmationWindowMs &&
                        pending.consecutiveProbes >= config.minConfirmationProbes
                    ) {
                        activeRoutes[dest] = bestCandidate
                        pendingSwitches.remove(dest)
                        _events.tryEmit(
                            RouteChangeEvent.RouteSwitched(
                                destination = dest,
                                previousNextHop = updatedCurrent.nextHop,
                                newRoute = bestCandidate,
                                reason = "Confirmed better route (+${"%.1f".format(margin)} over ${heldMs}ms)",
                            )
                        )
                    } else {
                        activeRoutes[dest] = updatedCurrent
                    }
                }
            } else {
                // Margin below hysteresis delta -> reset confirmation window to prevent route flapping!
                pendingSwitches.remove(dest)
                activeRoutes[dest] = updatedCurrent
            }
        }
    }

    private fun buildCandidatesForDestinationLocked(dest: NodeId, nowMs: Long): List<RouteCandidate> {
        if (dest == localNodeId) return emptyList()
        val list = ArrayList<RouteCandidate>(4)

        // 1. Direct 1-hop RFCOMM link (if connected)
        directNeighbors[dest]?.let { tracker ->
            val score = RouteScorer.computeScore(
                RouteScorer.ScoreInputs(
                    hopCount = 1,
                    endToEndRttMs = tracker.rttEwmaMs,
                    packetLossRatio = tracker.lossRatioEwma,
                    jitterMs = tracker.jitterEwmaMs,
                    uptimeMs = tracker.uptimeMs(nowMs),
                    relayAvailableCapacityRatio = 1.0,
                )
            )
            list.add(
                RouteCandidate(
                    destination = dest,
                    nextHop = dest,
                    path = listOf(dest),
                    hopCount = 1,
                    estimatedRttMs = tracker.rttEwmaMs,
                    packetLossRatio = tracker.lossRatioEwma,
                    jitterMs = tracker.jitterEwmaMs,
                    uptimeMs = tracker.uptimeMs(nowMs),
                    relayCapacityRatio = 1.0,
                    originSequenceNumber = Long.MAX_VALUE,
                    score = score,
                    learnedAtMs = tracker.lastUpdatedMs,
                )
            )
        }

        // 2. Multi-hop relayed routes via active direct neighbors that advertise relayAvailable == true
        val viaMap = learnedMultiHop[dest]
        if (viaMap != null) {
            for ((viaNeighbor, remoteRoute) in viaMap) {
                if ((nowMs - remoteRoute.learnedAtMs) > config.routeStaleTimeoutMs) continue
                val firstHopTracker = directNeighbors[viaNeighbor] ?: continue
                if (!firstHopTracker.relayAvailable || !remoteRoute.relayAvailable) continue
                if (remoteRoute.hopCount > config.maxHops) continue
                if (remoteRoute.path.contains(localNodeId)) continue
                if (remoteRoute.path.distinct().size != remoteRoute.path.size) continue

                val totalRtt = firstHopTracker.rttEwmaMs + remoteRoute.reportedDownstreamRttMs
                val combinedDelivery = (1.0 - firstHopTracker.lossRatioEwma) * (1.0 - remoteRoute.reportedDownstreamLoss)
                val combinedLoss = (1.0 - combinedDelivery).coerceIn(0.0, 1.0)
                val freeSlots = (firstHopTracker.maxConnections - firstHopTracker.activeConnections).coerceAtLeast(0)
                val capacityRatio = if (firstHopTracker.maxConnections > 0) {
                    (freeSlots.toDouble() / firstHopTracker.maxConnections.toDouble()).coerceIn(0.15, 1.0)
                } else {
                    0.5
                }

                val score = RouteScorer.computeScore(
                    RouteScorer.ScoreInputs(
                        hopCount = remoteRoute.hopCount,
                        endToEndRttMs = totalRtt,
                        packetLossRatio = combinedLoss,
                        jitterMs = firstHopTracker.jitterEwmaMs * 1.25,
                        uptimeMs = firstHopTracker.uptimeMs(nowMs),
                        relayAvailableCapacityRatio = capacityRatio,
                    )
                )

                list.add(
                    RouteCandidate(
                        destination = dest,
                        nextHop = viaNeighbor,
                        path = remoteRoute.path,
                        hopCount = remoteRoute.hopCount,
                        estimatedRttMs = totalRtt,
                        packetLossRatio = combinedLoss,
                        jitterMs = firstHopTracker.jitterEwmaMs * 1.25,
                        uptimeMs = firstHopTracker.uptimeMs(nowMs),
                        relayCapacityRatio = capacityRatio,
                        originSequenceNumber = remoteRoute.originSeq,
                        score = score,
                        learnedAtMs = remoteRoute.learnedAtMs,
                    )
                )
            }
        }

        list.sortWith(
            compareByDescending<RouteCandidate> { it.score }
                .thenBy { it.hopCount }
                .thenBy { it.estimatedRttMs }
        )
        return list
    }

    private fun publishSnapshot() {
        val now = clockMs()
        val snap = synchronized(lock) {
            val allCandMap = LinkedHashMap<NodeId, List<RouteCandidate>>()
            val dests = LinkedHashSet<NodeId>().apply {
                addAll(directNeighbors.keys)
                addAll(learnedMultiHop.keys)
            }
            for (d in dests) {
                allCandMap[d] = buildCandidatesForDestinationLocked(d, now)
            }
            RoutingTableSnapshot(
                localNodeId = localNodeId,
                activeRoutes = LinkedHashMap(activeRoutes),
                allCandidates = allCandMap,
                directNeighbors = LinkedHashSet(directNeighbors.keys),
                updatedAtMs = now,
            )
        }
        _routingTable.value = snap
        diagnostics?.updateRoutes(
            snap.activeRoutes.values.map { r ->
                RouteDiagnosticSummary(
                    destinationPeerId = r.destination.shortId(),
                    nextHopPeerId = r.nextHop.shortId(),
                    hopCount = r.hopCount,
                    score = r.score,
                    isDirect = r.isDirect,
                    active = true,
                )
            }
        )
    }

    private fun bindToConnectionManager(cm: BluetoothConnectionManager) {
        // Seed any already-connected peers
        for ((_, peer) in cm.state.value.connectedPeers) {
            syncConnectedPeer(peer)
        }

        scope.launch {
            cm.linkEvents.collect { event ->
                when (event) {
                    is BluetoothLinkEvent.PeerConnected -> {
                        syncConnectedPeer(event.peer)
                        broadcastRouteAdvertisements()
                    }

                    is BluetoothLinkEvent.PeerDisconnected -> {
                        onDirectNeighborDisconnected(event.nodeId, event.reason)
                        broadcastRouteAdvertisements()
                    }

                    else -> Unit
                }
            }
        }

        scope.launch {
            cm.state.collect { btState ->
                for ((_, peer) in btState.connectedPeers) {
                    updateNeighborLinkQuality(
                        neighborId = peer.nodeId,
                        rttMs = peer.rttMs,
                        packetLossRatio = peer.packetLossRatio,
                        jitterMs = peer.jitterMs,
                        relayAvailable = peer.relayAvailable,
                        activeConnections = peer.remoteActiveConnections,
                        maxConnections = peer.remoteMaxConnections,
                    )
                }
            }
        }

        scope.launch {
            cm.inboundPackets.collect { inbound ->
                when (inbound.packet.header.type) {
                    PacketType.ROUTE_ADVERTISEMENT,
                    PacketType.ROUTE_REQUEST,
                    PacketType.ROUTE_RESPONSE,
                    PacketType.RELAY_STATUS -> {
                        onRoutingPacketReceived(inbound.fromNeighbor, inbound.packet)
                    }

                    else -> Unit
                }
            }
        }

        periodicJob = scope.launch {
            while (isActive && !closed.get()) {
                delay(config.periodicAdvertisementIntervalMs.coerceAtLeast(500L))
                pruneStaleRoutesAndReevaluate()
                broadcastRouteAdvertisements()
            }
        }
    }

    private fun syncConnectedPeer(peer: ConnectedPeerInfo) {
        onDirectNeighborConnected(
            neighborId = peer.nodeId,
            initialRttMs = peer.rttMs,
            relayAvailable = peer.relayAvailable,
            activeConnections = peer.remoteActiveConnections,
            maxConnections = peer.remoteMaxConnections,
        )
    }

    private fun nextPacketSeq(): Long =
        connectionManager?.nextSequenceNumber() ?: packetSeqCounter.getAndIncrement()

    companion object {
        private const val TAG = "MeshRouter"
    }
}
