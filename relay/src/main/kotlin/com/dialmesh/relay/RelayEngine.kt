package com.dialmesh.relay

import com.dialmesh.bluetooth.BluetoothConnectionManager
import com.dialmesh.diagnostics.DialMeshLogger
import com.dialmesh.diagnostics.DiagnosticsCollector
import com.dialmesh.diagnostics.NoOpLogger
import com.dialmesh.diagnostics.RelayDiagnosticStats
import com.dialmesh.protocol.ControlPayloadCodec
import com.dialmesh.protocol.DeduplicationCache
import com.dialmesh.protocol.HopGuard
import com.dialmesh.protocol.NodeId
import com.dialmesh.protocol.PacketCodec
import com.dialmesh.protocol.PacketType
import com.dialmesh.protocol.RelayStatusPayload
import com.dialmesh.protocol.SessionId
import com.dialmesh.protocol.WirePacket
import com.dialmesh.routing.MeshRouter
import com.dialmesh.storage.SettingsRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Outcome of evaluating a transit frame at [RelayEngine].
 */
sealed interface RelayForwardOutcome {
    data class Forwarded(
        val nextHop: NodeId,
        val decrementedTtl: Int,
        val forwardedBytes: Int,
    ) : RelayForwardOutcome

    enum class DropReason {
        LOCAL_DESTINATION,
        CONSENT_DISABLED,
        BATTERY_CRITICAL,
        INVALID_WIRE_FRAME,
        NON_RELAYABLE_TYPE,
        SELF_ORIGIN_LOOP,
        DUPLICATE_SUPPRESSED,
        TTL_EXHAUSTED,
        RATE_LIMITED,
        NO_ROUTE_TO_DESTINATION,
        ROUTE_HAIRPIN_LOOP,
        NEIGHBOR_SEND_FAILED,
    }

    data class Dropped(val reason: DropReason) : RelayForwardOutcome
}

/**
 * Active transit session metadata tracked purely from outer unencrypted headers (`origin`, `destination`,
 * `sessionId`) without EVER inspecting, decoding, or decrypting E2EE payloads.
 */
data class ActiveRelayedSessionSummary(
    val sessionKey: String,
    val originNodeId: NodeId,
    val destinationNodeId: NodeId,
    val nextHopNodeId: NodeId,
    val packetsForwarded: Long,
    val bytesForwarded: Long,
    val startedAtMs: Long,
    val lastPacketAtMs: Long,
)

/**
 * Rich live state of the Relay Mode subsystem exposed via [StateFlow] for UI & foreground service notifications.
 */
data class RelayState(
    val userConsentEnabled: Boolean = false,
    val relayAdvertisingAvailable: Boolean = false,
    val pausedForLowBattery: Boolean = false,
    val activeRelayedSessions: List<ActiveRelayedSessionSummary> = emptyList(),
    val connectedPeerIds: List<NodeId> = emptyList(),
    val activeConnectionsCount: Int = 0,
    val maxAllowedConnections: Int = 3,
    val hardwareMaxConnections: Int = 4,
    val packetsForwarded: Long = 0L,
    val bytesForwarded: Long = 0L,
    val packetsDroppedConsent: Long = 0L,
    val packetsDroppedLoopOrDup: Long = 0L,
    val packetsDroppedTtl: Long = 0L,
    val packetsDroppedRateLimit: Long = 0L,
    val packetsDroppedNoRoute: Long = 0L,
    val batteryPercent: Int = 100,
    val isBatteryCharging: Boolean = false,
)

/**
 * Pluggable outbound frame sender so [RelayEngine] works both directly with [BluetoothConnectionManager]
 * and in isolated pure-JVM unit tests.
 */
fun interface RelayFrameSender {
    fun sendRawFrame(nextHop: NodeId, encodedFrame: ByteArray): Result<Unit>
}

/**
 * Automatic Consented Bluetooth Classic Multi-Hop Relay Engine (`RelayEngine`).
 *
 * STRICT PRIVACY, CONSENT & HARDWARE GUARANTEES:
 * 1. **Explicit User Consent**: Reads `settingsRepository.settings.value.relayModeEnabled` (which
 *    defaults to `false`). NEVER forwards third-party traffic unless the phone's owner explicitly
 *    enabled Relay Mode.
 * 2. **Hardware Capability & Battery Gate**: Only advertises `relayAvailable = true` when:
 *    - `relayModeEnabled == true`,
 *    - `hardwareMaxConnections >= 2`,
 *    - `activeConnections < effectiveMaxConnections`,
 *    - `canAcceptMoreConnections` / radio has link capacity, and
 *    - Battery is not critically low (`> 15%` or charging).
 * 3. **Zero Audio / Zero E2EE Decryption**:
 *    - NEVER accesses `AudioRecord`, microphone, `AudioTrack`, Opus decoder, or E2EE session keys.
 *    - NEVER auto-answers incoming calls on the relay phone.
 *    - Validates outer `WirePacket` framing + CRC32, checks relayable whitelist, enforces
 *      `DeduplicationCache`, decrements `TTL` via `HopGuard` (leaving `WirePacket.payload`
 *      ciphertext 100% bit-for-bit untouched!), applies per-peer token-bucket rate limiting,
 *      resolves `nextHop` via [MeshRouter], and forwards raw frame bytes over RFCOMM.
 * 4. **Instant Kill Switch (`stopRelayImmediately()`)**:
 *    - Immediately sets `relayModeEnabled = false` in [SettingsRepository], clears transient relay
 *      session state, broadcasts `RELAY_STATUS(relayEnabled = false)` to all neighbors so callers
 *      fail over cleanly, and refreshes UI state without crashing.
 */
class RelayEngine(
    val localNodeId: NodeId,
    private val settingsRepository: SettingsRepository,
    private val router: MeshRouter,
    private val connectionManager: BluetoothConnectionManager? = null,
    private val frameSender: RelayFrameSender = RelayFrameSender { nextHop, raw ->
        connectionManager?.sendRawFrameToNeighbor(nextHop, raw)
            ?: Result.failure(IllegalStateException("No frameSender / connectionManager configured"))
    },
    private val batteryMonitor: RelayBatteryMonitor = RelayBatteryMonitor { BatteryStatusSnapshot(100, false) },
    private val rateLimiter: RelayPeerRateLimiter = RelayPeerRateLimiter(),
    private val deduplicationCache: DeduplicationCache = DeduplicationCache(maxSize = 4096, ttlMs = 30_000L),
    private val logger: DialMeshLogger = NoOpLogger,
    private val diagnostics: DiagnosticsCollector? = null,
    private val clockMs: () -> Long = System::currentTimeMillis,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    parentScope: CoroutineScope? = null,
) : Closeable {

    private class MutableSessionRecord(
        val sessionKey: String,
        val originNodeId: NodeId,
        val destinationNodeId: NodeId,
        @Volatile var nextHopNodeId: NodeId,
        val startedAtMs: Long,
        @Volatile var lastPacketAtMs: Long,
        val packets: AtomicLong = AtomicLong(0L),
        val bytes: AtomicLong = AtomicLong(0L),
    ) {
        fun toSummary(): ActiveRelayedSessionSummary = ActiveRelayedSessionSummary(
            sessionKey = sessionKey,
            originNodeId = originNodeId,
            destinationNodeId = destinationNodeId,
            nextHopNodeId = nextHopNodeId,
            packetsForwarded = packets.get(),
            bytesForwarded = bytes.get(),
            startedAtMs = startedAtMs,
            lastPacketAtMs = lastPacketAtMs,
        )
    }

    private val ownsScope = parentScope == null
    private val scope = parentScope ?: CoroutineScope(SupervisorJob() + dispatcher)
    private val closed = AtomicBoolean(false)

    private val relayedSessions = ConcurrentHashMap<String, MutableSessionRecord>()

    private val packetsForwarded = AtomicLong(0L)
    private val bytesForwarded = AtomicLong(0L)
    private val droppedConsent = AtomicLong(0L)
    private val droppedLoopOrDup = AtomicLong(0L)
    private val droppedTtl = AtomicLong(0L)
    private val droppedRateLimit = AtomicLong(0L)
    private val droppedNoRoute = AtomicLong(0L)
    private val statusSeqCounter = AtomicLong(50_000L)

    private val _state = MutableStateFlow(buildRelayState())
    val state: StateFlow<RelayState> = _state.asStateFlow()

    private var housekeepingJob: Job? = null

    init {
        observeSettingsAndBluetooth()
        startHousekeepingLoop()
        syncCapabilityFlagsAndState(notifyNeighborsOnDisable = false)
    }

    /**
     * Explicit whitelist of packet types permitted to transit a consented relay node.
     * Note: `ROUTE_REQUEST` and `ROUTE_RESPONSE` are handled directly by [MeshRouter] with
     * path-vector updates; unicast/E2EE call & signaling frames (`HANDSHAKE`, `CALL_*`, `AUDIO`,
     * `PING`, `PONG`) are forwarded opaquely by [RelayEngine].
     */
    fun isWhitelistedForTransit(type: PacketType): Boolean = when (type) {
        PacketType.HANDSHAKE,
        PacketType.PING,
        PacketType.PONG,
        PacketType.CALL_REQUEST,
        PacketType.CALL_ACCEPT,
        PacketType.CALL_REJECT,
        PacketType.CALL_END,
        PacketType.AUDIO,
        PacketType.ROUTE_REQUEST,
        PacketType.ROUTE_RESPONSE,
        PacketType.TEXT_MESSAGE,
        PacketType.MESSAGE_ACK,
        PacketType.MESSAGE_KEY_EXCHANGE -> true

        PacketType.HELLO,
        PacketType.ROUTE_ADVERTISEMENT,
        PacketType.RELAY_STATUS,
        PacketType.KEEPALIVE,
        PacketType.ERROR -> false
    }

    /**
     * Evaluates and (if consented & valid) forwards a raw encoded [WirePacket] received from [fromNeighbor].
     */
    fun processInboundRawFrame(
        fromNeighbor: NodeId,
        rawEncodedFrame: ByteArray,
    ): RelayForwardOutcome {
        val decoded = PacketCodec.decode(rawEncodedFrame).getOrElse { err ->
            logger.w(TAG, "Relay rejected corrupt wire frame from ${fromNeighbor.shortId()}: ${err.message}")
            diagnostics?.recordError("RELAY_INVALID_FRAME", err.message, err)
            return RelayForwardOutcome.Dropped(RelayForwardOutcome.DropReason.INVALID_WIRE_FRAME)
        }
        return processInboundPacket(fromNeighbor, decoded)
    }

    /**
     * Evaluates and (if consented & valid) forwards a decoded [WirePacket] received from [fromNeighbor].
     *
     * Note: `packet.payload` (containing E2EE ChaCha20-Poly1305 / AES-GCM ciphertext + auth tag)
     * is NEVER decrypted, decoded, logged, or mutated — `HopGuard.decrementOrDrop` only decrements
     * outer `header.ttl`, sets `PacketFlags.RELAYED`, and recomputes the outer frame CRC32!
     */
    fun processInboundPacket(
        fromNeighbor: NodeId,
        packet: WirePacket,
    ): RelayForwardOutcome {
        val dest = packet.header.destination
        // Packets addressed to this phone (or broadcast link control) are NOT third-party transit traffic
        if (dest == localNodeId || dest.isBroadcast) {
            return RelayForwardOutcome.Dropped(RelayForwardOutcome.DropReason.LOCAL_DESTINATION)
        }

        // Route discovery frames with path vectors are handled by MeshRouter
        if (packet.header.type == PacketType.ROUTE_REQUEST || packet.header.type == PacketType.ROUTE_RESPONSE) {
            val routed = router.onRoutingPacketReceived(fromNeighbor, packet)
            return if (routed.isNotEmpty()) {
                val (nh, fwdPkt) = routed.first()
                val encoded = PacketCodec.encode(fwdPkt)
                packetsForwarded.incrementAndGet()
                bytesForwarded.addAndGet(encoded.size.toLong())
                refreshStateOnly()
                RelayForwardOutcome.Forwarded(nh, fwdPkt.header.ttl, encoded.size)
            } else {
                val consent = settingsRepository.settings.value.relayModeEnabled
                if (!consent) {
                    droppedConsent.incrementAndGet()
                    refreshStateOnly()
                    RelayForwardOutcome.Dropped(RelayForwardOutcome.DropReason.CONSENT_DISABLED)
                } else {
                    RelayForwardOutcome.Dropped(RelayForwardOutcome.DropReason.NO_ROUTE_TO_DESTINATION)
                }
            }
        }

        // 1. STRICT USER CONSENT CHECK
        val currentSettings = settingsRepository.settings.value
        if (!currentSettings.relayModeEnabled) {
            droppedConsent.incrementAndGet()
            refreshStateOnly()
            return RelayForwardOutcome.Dropped(RelayForwardOutcome.DropReason.CONSENT_DISABLED)
        }

        // 2. Battery protection check
        val battery = batteryMonitor.readStatus()
        if (battery.isCriticallyLowForRelay) {
            droppedConsent.incrementAndGet()
            syncCapabilityFlagsAndState(notifyNeighborsOnDisable = true)
            return RelayForwardOutcome.Dropped(RelayForwardOutcome.DropReason.BATTERY_CRITICAL)
        }

        // 3. Whitelist check
        if (!isWhitelistedForTransit(packet.header.type) || !packet.header.type.isRelayable) {
            return RelayForwardOutcome.Dropped(RelayForwardOutcome.DropReason.NON_RELAYABLE_TYPE)
        }

        // 4. Origin loop check
        if (packet.header.origin == localNodeId) {
            droppedLoopOrDup.incrementAndGet()
            refreshStateOnly()
            return RelayForwardOutcome.Dropped(RelayForwardOutcome.DropReason.SELF_ORIGIN_LOOP)
        }

        // 5. Deduplication check (suppresses duplicate / looped frames)
        if (!deduplicationCache.markSeenIfNew(packet)) {
            droppedLoopOrDup.incrementAndGet()
            refreshStateOnly()
            return RelayForwardOutcome.Dropped(RelayForwardOutcome.DropReason.DUPLICATE_SUPPRESSED)
        }

        // 6. TTL decrement & hop guard (`ttl - 1 > 0`)
        val relayedPacket = HopGuard.decrementOrDrop(packet, localNodeId)
        if (relayedPacket == null) {
            droppedTtl.incrementAndGet()
            refreshStateOnly()
            return RelayForwardOutcome.Dropped(RelayForwardOutcome.DropReason.TTL_EXHAUSTED)
        }

        val encodedRelayedFrame = PacketCodec.encode(relayedPacket)

        // 7. Per-peer token-bucket rate / bandwidth limit
        if (!rateLimiter.tryAcquire(fromNeighbor.toHex(), encodedRelayedFrame.size)) {
            droppedRateLimit.incrementAndGet()
            refreshStateOnly()
            return RelayForwardOutcome.Dropped(RelayForwardOutcome.DropReason.RATE_LIMITED)
        }

        // 8. Lookup next hop in MeshRouter & prevent hairpin loop back to sender
        val nextHop = router.selectNextHop(dest)
        if (nextHop == null) {
            droppedNoRoute.incrementAndGet()
            refreshStateOnly()
            return RelayForwardOutcome.Dropped(RelayForwardOutcome.DropReason.NO_ROUTE_TO_DESTINATION)
        }
        if (nextHop == fromNeighbor || nextHop == packet.header.origin) {
            droppedLoopOrDup.incrementAndGet()
            refreshStateOnly()
            return RelayForwardOutcome.Dropped(RelayForwardOutcome.DropReason.ROUTE_HAIRPIN_LOOP)
        }

        // 9. Forward raw encrypted packet bytes to nextHop
        val sendRes = frameSender.sendRawFrame(nextHop, encodedRelayedFrame)
        if (sendRes.isFailure) {
            droppedNoRoute.incrementAndGet()
            refreshStateOnly()
            return RelayForwardOutcome.Dropped(RelayForwardOutcome.DropReason.NEIGHBOR_SEND_FAILED)
        }

        val now = clockMs()
        packetsForwarded.incrementAndGet()
        bytesForwarded.addAndGet(encodedRelayedFrame.size.toLong())

        if (packet.header.type == PacketType.CALL_END || packet.header.type == PacketType.CALL_REJECT) {
            val key = buildSessionKey(packet.header.origin, dest, packet.header.sessionId)
            relayedSessions.remove(key)
            // Also remove reverse direction key for same sessionId
            val revKey = buildSessionKey(dest, packet.header.origin, packet.header.sessionId)
            relayedSessions.remove(revKey)
        } else {
            recordActiveTransitSession(
                origin = packet.header.origin,
                destination = dest,
                sessionId = packet.header.sessionId,
                nextHop = nextHop,
                frameBytes = encodedRelayedFrame.size,
                nowMs = now,
            )
        }

        refreshStateOnly()
        return RelayForwardOutcome.Forwarded(
            nextHop = nextHop,
            decrementedTtl = relayedPacket.header.ttl,
            forwardedBytes = encodedRelayedFrame.size,
        )
    }

    /**
     * Enables or disables Relay Mode consent in persistent user settings and immediately updates
     * neighbor advertisements.
     */
    suspend fun setRelayModeEnabled(enabled: Boolean) {
        settingsRepository.updateRelayModeEnabled(enabled)
        if (!enabled) {
            clearTransientSessionsAndNotifyNeighborsDisabled()
        } else {
            syncCapabilityFlagsAndState(notifyNeighborsOnDisable = false)
            broadcastRelayStatus(enabledOverride = computeRelayAdvertisingAvailable())
            router.broadcastRouteAdvertisements()
        }
    }

    /**
     * Instant emergency/UI kill switch: immediately revokes Relay Mode consent, purges transient
     * relayed session tables, and broadcasts `RELAY_STATUS(relayEnabled = false)` to all neighbors
     * so multi-hop callers fail over cleanly without crashing any connection.
     */
    suspend fun stopRelayImmediately() {
        logger.i(TAG, "Instant Relay Kill Switch triggered — disabling Relay Mode immediately")
        settingsRepository.updateRelayModeEnabled(false)
        clearTransientSessionsAndNotifyNeighborsDisabled()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        housekeepingJob?.cancel()
        relayedSessions.clear()
        rateLimiter.clear()
        if (ownsScope) {
            scope.cancel()
        }
    }

    private fun clearTransientSessionsAndNotifyNeighborsDisabled() {
        relayedSessions.clear()
        rateLimiter.clear()
        connectionManager?.setLocalRelayAdvertised(false)
        router.setLocalRelayCapability(relayAvailable = false, availableSlots = 0)
        broadcastRelayStatus(enabledOverride = false)
        refreshStateOnly()
    }

    private fun broadcastRelayStatus(enabledOverride: Boolean) {
        val cm = connectionManager ?: return
        val battery = batteryMonitor.readStatus()
        val maxAllowed = effectiveMaxAllowedConnections()
        val payload = RelayStatusPayload(
            relayEnabled = enabledOverride,
            activeRelayedSessions = relayedSessions.size,
            connectedPeersCount = cm.activeConnectionCount,
            maxPeers = maxAllowed,
            batteryPercent = battery.batteryPercent,
            timestampMs = clockMs(),
        )
        val encoded = ControlPayloadCodec.encode(payload)
        cm.broadcastToNeighbors { neighborId, seq ->
            WirePacket.create(
                type = PacketType.RELAY_STATUS,
                origin = localNodeId,
                destination = neighborId,
                sequenceNumber = seq,
                ttl = 1,
                payload = encoded,
            )
        }
    }

    private fun recordActiveTransitSession(
        origin: NodeId,
        destination: NodeId,
        sessionId: SessionId,
        nextHop: NodeId,
        frameBytes: Int,
        nowMs: Long,
    ) {
        val pairOrdered = if (origin < destination) {
            "${origin.shortId()}<->${destination.shortId()}"
        } else {
            "${destination.shortId()}<->${origin.shortId()}"
        }
        val key = "$pairOrdered:${sessionId.shortId()}"
        val rec = relayedSessions.computeIfAbsent(key) {
            MutableSessionRecord(
                sessionKey = key,
                originNodeId = origin,
                destinationNodeId = destination,
                nextHopNodeId = nextHop,
                startedAtMs = nowMs,
                lastPacketAtMs = nowMs,
            )
        }
        rec.nextHopNodeId = nextHop
        rec.lastPacketAtMs = nowMs
        rec.packets.incrementAndGet()
        rec.bytes.addAndGet(frameBytes.toLong())
    }

    private fun buildSessionKey(a: NodeId, b: NodeId, sessionId: SessionId): String {
        val pairOrdered = if (a < b) "${a.shortId()}<->${b.shortId()}" else "${b.shortId()}<->${a.shortId()}"
        return "$pairOrdered:${sessionId.shortId()}"
    }

    private fun effectiveMaxAllowedConnections(): Int {
        val userMax = settingsRepository.settings.value.maxRelayConnections
        val hwMax = connectionManager?.maxSimultaneousConnections ?: 4
        return minOf(userMax, hwMax).coerceAtLeast(1)
    }

    private fun computeRelayAdvertisingAvailable(): Boolean {
        val settings = settingsRepository.settings.value
        if (!settings.relayModeEnabled) return false
        val battery = batteryMonitor.readStatus()
        if (battery.isCriticallyLowForRelay) return false

        val hwMax = connectionManager?.maxSimultaneousConnections ?: 4
        if (hwMax < 2) return false // A relay requires at least 2 simultaneous RFCOMM links (caller + callee)!

        val maxAllowed = minOf(settings.maxRelayConnections, hwMax)
        if (maxAllowed < 2) return false

        val activeConns = connectionManager?.activeConnectionCount
            ?: router.routingTable.value.directNeighbors.size
        val hwCanAccept = connectionManager?.canAcceptMoreConnections ?: true

        // Advertise relay availability when either:
        // - we already hold >= 2 peers (can bridge existing connected peers), OR
        // - we hold < maxAllowed connections AND radio can accept another peer!
        return (activeConns >= 2 && activeConns <= maxAllowed) || (activeConns < maxAllowed && hwCanAccept)
    }

    private fun syncCapabilityFlagsAndState(notifyNeighborsOnDisable: Boolean) {
        val wasAdvertising = _state.value.relayAdvertisingAvailable
        val canRelay = computeRelayAdvertisingAvailable()
        val maxAllowed = effectiveMaxAllowedConnections()
        val activeConns = connectionManager?.activeConnectionCount
            ?: router.routingTable.value.directNeighbors.size
        val freeSlots = (maxAllowed - activeConns).coerceAtLeast(0)

        connectionManager?.setLocalRelayAdvertised(canRelay)
        router.setLocalRelayCapability(relayAvailable = canRelay, availableSlots = freeSlots)

        refreshStateOnly()
        if (wasAdvertising && !canRelay && notifyNeighborsOnDisable) {
            broadcastRelayStatus(enabledOverride = false)
        }
    }

    private fun refreshStateOnly() {
        val next = buildRelayState()
        _state.value = next
        diagnostics?.updateRelayStats(
            RelayDiagnosticStats(
                enabled = next.userConsentEnabled,
                activeRelayedSessions = next.activeRelayedSessions.size,
                connectedPeersCount = next.activeConnectionsCount,
                maxPeers = next.maxAllowedConnections,
                packetsForwarded = next.packetsForwarded,
                bytesForwarded = next.bytesForwarded,
                packetsDropped = next.packetsDroppedConsent +
                    next.packetsDroppedLoopOrDup +
                    next.packetsDroppedTtl +
                    next.packetsDroppedRateLimit +
                    next.packetsDroppedNoRoute,
                batteryPercent = next.batteryPercent,
            )
        )
    }

    private fun buildRelayState(): RelayState {
        val settings = settingsRepository.settings.value
        val battery = batteryMonitor.readStatus()
        val hwMax = connectionManager?.maxSimultaneousConnections ?: 4
        val maxAllowed = minOf(settings.maxRelayConnections, hwMax).coerceAtLeast(1)
        val connectedPeers = connectionManager?.state?.value?.connectedPeers?.keys?.toList()
            ?: router.routingTable.value.directNeighbors.toList()
        val canAdvertise = computeRelayAdvertisingAvailable()

        return RelayState(
            userConsentEnabled = settings.relayModeEnabled,
            relayAdvertisingAvailable = canAdvertise,
            pausedForLowBattery = settings.relayModeEnabled && battery.isCriticallyLowForRelay,
            activeRelayedSessions = relayedSessions.values.map { it.toSummary() }
                .sortedByDescending { it.lastPacketAtMs },
            connectedPeerIds = connectedPeers,
            activeConnectionsCount = connectedPeers.size,
            maxAllowedConnections = maxAllowed,
            hardwareMaxConnections = hwMax,
            packetsForwarded = packetsForwarded.get(),
            bytesForwarded = bytesForwarded.get(),
            packetsDroppedConsent = droppedConsent.get(),
            packetsDroppedLoopOrDup = droppedLoopOrDup.get(),
            packetsDroppedTtl = droppedTtl.get(),
            packetsDroppedRateLimit = droppedRateLimit.get(),
            packetsDroppedNoRoute = droppedNoRoute.get(),
            batteryPercent = battery.batteryPercent,
            isBatteryCharging = battery.isCharging,
        )
    }

    private fun observeSettingsAndBluetooth() {
        scope.launch {
            var previousRelayConsent = settingsRepository.settings.value.relayModeEnabled
            settingsRepository.settings.collect { newSettings ->
                val wasEnabled = previousRelayConsent
                previousRelayConsent = newSettings.relayModeEnabled
                if (wasEnabled && !newSettings.relayModeEnabled) {
                    clearTransientSessionsAndNotifyNeighborsDisabled()
                } else {
                    syncCapabilityFlagsAndState(notifyNeighborsOnDisable = true)
                    if (!wasEnabled && newSettings.relayModeEnabled) {
                        broadcastRelayStatus(enabledOverride = computeRelayAdvertisingAvailable())
                        router.broadcastRouteAdvertisements()
                    }
                }
            }
        }

        if (connectionManager != null) {
            scope.launch {
                connectionManager.state.collect {
                    syncCapabilityFlagsAndState(notifyNeighborsOnDisable = false)
                }
            }

            scope.launch {
                connectionManager.inboundPackets.collect { inbound ->
                    val dest = inbound.packet.header.destination
                    if (dest != localNodeId && !dest.isBroadcast) {
                        processInboundPacket(inbound.fromNeighbor, inbound.packet)
                    }
                }
            }
        }
    }

    private fun startHousekeepingLoop() {
        housekeepingJob = scope.launch {
            while (isActive && !closed.get()) {
                delay(5_000L)
                val now = clockMs()
                val removed = relayedSessions.entries.removeIf { (_, rec) ->
                    (now - rec.lastPacketAtMs) > SESSION_IDLE_EXPIRY_MS
                }
                deduplicationCache.pruneExpired()
                if (removed) {
                    refreshStateOnly()
                } else {
                    syncCapabilityFlagsAndState(notifyNeighborsOnDisable = true)
                }
            }
        }
    }

    companion object {
        private const val TAG = "RelayEngine"
        const val SESSION_IDLE_EXPIRY_MS: Long = 15_000L
    }
}
