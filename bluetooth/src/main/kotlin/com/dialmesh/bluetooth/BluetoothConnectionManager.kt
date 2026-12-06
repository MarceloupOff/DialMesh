package com.dialmesh.bluetooth

import com.dialmesh.diagnostics.DialMeshLogger
import com.dialmesh.diagnostics.DiagnosticsCollector
import com.dialmesh.diagnostics.LinkMetricsSnapshot
import com.dialmesh.diagnostics.NoOpLogger
import com.dialmesh.protocol.ControlPayloadCodec
import com.dialmesh.protocol.HelloPayload
import com.dialmesh.protocol.NodeId
import com.dialmesh.protocol.PacketCodec
import com.dialmesh.protocol.PacketStreamReader
import com.dialmesh.protocol.PacketStreamWriter
import com.dialmesh.protocol.PacketType
import com.dialmesh.protocol.PingPayload
import com.dialmesh.protocol.PongPayload
import com.dialmesh.protocol.ProtocolConstants
import com.dialmesh.protocol.WirePacket
import kotlinx.coroutines.CancellationException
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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.Closeable
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/**
 * Lifecycle state of a peer connection over Bluetooth Classic RFCOMM.
 *
 * CRITICAL GUARANTEE: [CONNECTED] is NEVER emitted until BOTH:
 * 1. The underlying RFCOMM socket (`BluetoothSocket.connect()` or `accept()`) is open, AND
 * 2. Bidirectional `HELLO` frames have been exchanged and verified, confirming the remote [NodeId].
 */
enum class PeerLinkState {
    DISCONNECTED,
    CONNECTING_SOCKET,
    CONFIRMING_HELLO,
    CONNECTED,
    RECONNECTING,
    FAILED,
}

/**
 * Live confirmed peer RFCOMM link summary exposed to routing, relay, call, and UI layers.
 */
data class ConnectedPeerInfo(
    val nodeId: NodeId,
    val displayName: String,
    val bluetoothAddress: String,
    val isInbound: Boolean,
    val relayAvailable: Boolean,
    val remoteActiveConnections: Int,
    val remoteMaxConnections: Int,
    val rttMs: Double,
    val jitterMs: Double,
    val packetLossRatio: Double,
    val bytesSent: Long,
    val bytesReceived: Long,
    val connectedAtMs: Long,
    val lastActivityAtMs: Long,
)

/**
 * Overall Bluetooth Classic subsystem status exposed via [StateFlow].
 */
data class BluetoothManagerState(
    val adapterState: AdapterRadioState = AdapterRadioState.OFF,
    val isListeningServer: Boolean = false,
    val isDiscovering: Boolean = false,
    val discoveredDevices: Map<String, BluetoothDeviceInfo> = emptyMap(),
    val bondedDevices: List<BluetoothDeviceInfo> = emptyList(),
    val connectedPeers: Map<NodeId, ConnectedPeerInfo> = emptyMap(),
    val pendingConnectionStates: Map<String, PeerLinkState> = emptyMap(),
    val maxSimultaneousConnections: Int = BluetoothConstants.DEFAULT_MAX_SIMULTANEOUS_CONNECTIONS,
    val dynamicSlotExhausted: Boolean = false,
    val canAcceptMoreConnections: Boolean = true,
)

/**
 * Inbound verified [WirePacket] received from a confirmed direct RFCOMM neighbor (`fromNeighbor`).
 */
data class InboundPeerPacket(
    val fromNeighbor: NodeId,
    val bluetoothAddress: String,
    val packet: WirePacket,
    val rawEncodedFrame: ByteArray,
    val receivedAtMs: Long,
)

/**
 * Connection lifecycle events emitted by [BluetoothConnectionManager].
 */
sealed interface BluetoothLinkEvent {
    data class Connecting(val address: String) : BluetoothLinkEvent
    data class ConfirmingHello(val address: String) : BluetoothLinkEvent
    data class PeerConnected(val peer: ConnectedPeerInfo) : BluetoothLinkEvent
    data class PeerDisconnected(
        val nodeId: NodeId,
        val address: String,
        val reason: String,
        val willAttemptReconnect: Boolean,
    ) : BluetoothLinkEvent
    data class ReconnectScheduled(
        val address: String,
        val attempt: Int,
        val delayMs: Long,
    ) : BluetoothLinkEvent
    data class ConnectionFailed(val address: String, val reason: String) : BluetoothLinkEvent
    data class HardwareSlotExhausted(val activeCount: Int, val reason: String) : BluetoothLinkEvent
}

/**
 * Configuration parameters for [BluetoothConnectionManager].
 */
data class BluetoothConnectionConfig(
    val serviceUuid: UUID = BluetoothConstants.SERVICE_UUID,
    val serviceName: String = BluetoothConstants.SDP_SERVICE_NAME,
    val maxSimultaneousConnections: Int = BluetoothConstants.DEFAULT_MAX_SIMULTANEOUS_CONNECTIONS,
    val discoveryDurationMs: Long = BluetoothConstants.DEFAULT_DISCOVERY_DURATION_MS,
    val helloHandshakeTimeoutMs: Long = BluetoothConstants.HELLO_HANDSHAKE_TIMEOUT_MS,
    val pingIntervalMs: Long = BluetoothConstants.DEFAULT_PING_INTERVAL_MS,
    val keepaliveIntervalMs: Long = BluetoothConstants.DEFAULT_KEEPALIVE_INTERVAL_MS,
    val readInactivityTimeoutMs: Long = BluetoothConstants.DEFAULT_READ_INACTIVITY_TIMEOUT_MS,
    val autoReconnectDroppedOutbound: Boolean = true,
    val backoffPolicy: ReconnectionBackoffPolicy = ReconnectionBackoffPolicy(),
)

/**
 * Manages Bluetooth Classic RFCOMM discovery, server listening, multi-peer socket pools,
 * mandatory `HELLO` session confirmation, adaptive piconet connection caps, periodic
 * `PING`/`PONG` RTT + `KEEPALIVE` liveness probes, and bounded exponential backoff reconnection.
 */
class BluetoothConnectionManager(
    val localNodeId: NodeId,
    initialDisplayName: String,
    private val transport: RfcommTransport,
    private val config: BluetoothConnectionConfig = BluetoothConnectionConfig(),
    private val logger: DialMeshLogger = NoOpLogger,
    private val diagnostics: DiagnosticsCollector? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val nanoClock: () -> Long = System::nanoTime,
    parentScope: CoroutineScope? = null,
) : Closeable {

    private val ownsScope = parentScope == null
    private val scope: CoroutineScope = parentScope
        ?: CoroutineScope(SupervisorJob() + ioDispatcher)

    @Volatile
    private var localDisplayName: String = initialDisplayName

    @Volatile
    private var localRelayAdvertised: Boolean = false

    @Volatile
    private var effectiveMaxConnections: Int = config.maxSimultaneousConnections.coerceIn(1, 7)

    @Volatile
    private var dynamicSlotExhausted: Boolean = false

    private val sequenceCounter = AtomicLong(1L)
    private val pingIdCounter = AtomicLong(1L)
    private val closed = AtomicBoolean(false)

    private val activeSessions = ConcurrentHashMap<NodeId, ActivePeerSession>()
    private val addressToNodeId = ConcurrentHashMap<String, NodeId>()
    private val pendingAddressStates = ConcurrentHashMap<String, PeerLinkState>()
    private val reconnectJobs = ConcurrentHashMap<String, Job>()
    private val discoveredDevices = ConcurrentHashMap<String, BluetoothDeviceInfo>()

    @Volatile
    private var serverSocket: RfcommServerSocket? = null
    private var serverAcceptJob: Job? = null
    private var discoveryTimeoutJob: Job? = null
    private var maintenanceJob: Job? = null

    private val _state = MutableStateFlow(buildManagerState())
    val state: StateFlow<BluetoothManagerState> = _state.asStateFlow()

    private val _inboundPackets = MutableSharedFlow<InboundPeerPacket>(
        replay = 0,
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val inboundPackets: Flow<InboundPeerPacket> = _inboundPackets.asSharedFlow()

    private val _linkEvents = MutableSharedFlow<BluetoothLinkEvent>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val linkEvents: Flow<BluetoothLinkEvent> = _linkEvents.asSharedFlow()

    init {
        observeTransportEvents()
        startMaintenanceLoop()
        refreshState()
    }

    val activeConnectionCount: Int
        get() = activeSessions.size

    val maxSimultaneousConnections: Int
        get() = effectiveMaxConnections

    val canAcceptMoreConnections: Boolean
        get() = !closed.get() &&
            transport.isEnabled &&
            !dynamicSlotExhausted &&
            activeSessions.size < effectiveMaxConnections

    fun setLocalDisplayName(name: String) {
        localDisplayName = name.trim().ifEmpty { "MODEM-NODE" }
    }

    /**
     * Updates whether this node advertises relay availability in `HELLO` handshakes.
     * Automatically masked to `false` if hardware connection slots cannot hold >= 2 links or are full!
     */
    fun setLocalRelayAdvertised(relayEnabledAndPermitted: Boolean) {
        localRelayAdvertised = relayEnabledAndPermitted
    }

    fun setMaxSimultaneousConnections(maxConnections: Int) {
        effectiveMaxConnections = maxConnections.coerceIn(1, 7)
        if (activeSessions.size < effectiveMaxConnections) {
            dynamicSlotExhausted = false
        }
        refreshState()
    }

    /**
     * Refreshes paired (`BOND_BONDED`) Bluetooth Classic devices from the adapter.
     */
    fun refreshBondedDevices(): List<BluetoothDeviceInfo> {
        val bonded = transport.getBondedDevices()
        refreshState(bondedOverride = bonded)
        return bonded
    }

    /**
     * Starts a bounded Bluetooth Classic inquiry scan (`startDiscovery`), automatically stopping
     * after [durationMs] so scanning never drains battery indefinitely or starves RFCOMM throughput.
     */
    fun startBoundedDiscovery(durationMs: Long = config.discoveryDurationMs): Boolean {
        if (closed.get() || !transport.isEnabled) return false
        discoveryTimeoutJob?.cancel()
        val started = transport.startDiscovery()
        if (started) {
            logger.i(TAG, "Started bounded Bluetooth Classic discovery for ${durationMs}ms")
            discoveryTimeoutJob = scope.launch {
                delay(durationMs.coerceIn(1_000L, 60_000L))
                if (transport.isDiscovering.value) {
                    transport.cancelDiscovery()
                    logger.d(TAG, "Bounded discovery window elapsed; cancelled discovery")
                }
                refreshState()
            }
        }
        refreshState()
        return started
    }

    /**
     * Immediately cancels Bluetooth Classic discovery.
     */
    fun stopDiscovery() {
        discoveryTimeoutJob?.cancel()
        discoveryTimeoutJob = null
        transport.cancelDiscovery()
        refreshState()
    }

    /**
     * Starts listening for incoming authenticated RFCOMM connections on [BluetoothConstants.SERVICE_UUID].
     */
    fun startServer(): Boolean {
        if (closed.get() || !transport.isEnabled) return false
        if (serverAcceptJob?.isActive == true) return true

        val openedServer = try {
            transport.listenRfcomm(config.serviceName, config.serviceUuid)
        } catch (ioe: IOException) {
            logger.e(TAG, "Failed opening RFCOMM server socket", ioe)
            diagnostics?.recordError("BT_SERVER_OPEN", ioe.message, ioe)
            return false
        }
        serverSocket = openedServer
        serverAcceptJob = scope.launch(ioDispatcher) {
            logger.i(TAG, "Listening for incoming RFCOMM peers on ${config.serviceName} (${config.serviceUuid})")
            refreshState()
            try {
                while (isActive && !closed.get()) {
                    val accepted = try {
                        openedServer.accept()
                    } catch (ioe: IOException) {
                        if (closed.get() || !isActive || serverSocket !== openedServer) {
                            break
                        }
                        logger.w(TAG, "Transient RFCOMM accept error: ${ioe.message}")
                        delay(250L)
                        continue
                    }

                    if (!canAcceptMoreConnections) {
                        logger.w(
                            TAG,
                            "Rejecting incoming RFCOMM socket from ${accepted.remoteAddress}: " +
                                "connection cap reached (${activeSessions.size}/$effectiveMaxConnections)",
                        )
                        accepted.closeQuietly()
                        continue
                    }

                    launch(ioDispatcher) {
                        completeHandshakeAndRunSession(
                            socket = accepted,
                            address = accepted.remoteAddress,
                            isInbound = true,
                            enableAutoReconnect = false,
                        )
                    }
                }
            } finally {
                openedServer.closeQuietly()
                if (serverSocket === openedServer) {
                    serverSocket = null
                }
                refreshState()
            }
        }
        refreshState()
        return true
    }

    fun stopServer() {
        val srv = serverSocket
        serverSocket = null
        srv.closeQuietly()
        serverAcceptJob?.cancel()
        serverAcceptJob = null
        refreshState()
    }

    /**
     * Initiates an outgoing Bluetooth Classic RFCOMM connection to [address]:
     * 1. Cancels any Scheduled Reconnect for [address],
     * 2. Enforces local hardware multi-connection cap,
     * 3. **Cancels active Bluetooth discovery** (`cancelDiscovery()`) before `socket.connect()`,
     * 4. Connects the RFCOMM socket and performs bidirectional `HELLO` verification before
     *    transitioning to [PeerLinkState.CONNECTED] and returning [ConnectedPeerInfo].
     */
    suspend fun connectToAddress(
        address: String,
        enableAutoReconnect: Boolean = config.autoReconnectDroppedOutbound,
    ): Result<ConnectedPeerInfo> = connectToAddressInternal(
        address = address,
        enableAutoReconnect = enableAutoReconnect,
        cancelExistingReconnectJob = true,
    )

    private suspend fun connectToAddressInternal(
        address: String,
        enableAutoReconnect: Boolean,
        cancelExistingReconnectJob: Boolean,
    ): Result<ConnectedPeerInfo> = withContext(ioDispatcher) {
        if (closed.get()) {
            return@withContext Result.failure(IOException("BluetoothConnectionManager is closed"))
        }
        if (cancelExistingReconnectJob) {
            reconnectJobs.remove(address)?.cancel()
        }

        // Return existing confirmed session if already connected to this address
        addressToNodeId[address]?.let { existingId ->
            activeSessions[existingId]?.let { session ->
                return@withContext Result.success(session.toConnectedPeerInfo())
            }
        }

        if (activeSessions.size >= effectiveMaxConnections || dynamicSlotExhausted) {
            val msg = "Max simultaneous RFCOMM connections reached (${activeSessions.size}/$effectiveMaxConnections)"
            _linkEvents.tryEmit(BluetoothLinkEvent.ConnectionFailed(address, msg))
            return@withContext Result.failure(IOException(msg))
        }

        // CRITICAL Android Bluetooth Classic best practice: ALWAYS cancel inquiry scan before connect()!
        discoveryTimeoutJob?.cancel()
        transport.cancelDiscovery()

        pendingAddressStates[address] = PeerLinkState.CONNECTING_SOCKET
        _linkEvents.tryEmit(BluetoothLinkEvent.Connecting(address))
        refreshState()

        val clientSocket = try {
            transport.createClientSocket(address, config.serviceUuid)
        } catch (ioe: IOException) {
            pendingAddressStates[address] = PeerLinkState.FAILED
            refreshState()
            _linkEvents.tryEmit(BluetoothLinkEvent.ConnectionFailed(address, ioe.message ?: "Socket creation failed"))
            diagnostics?.recordError("BT_CONNECT", ioe.message, ioe)
            return@withContext Result.failure(ioe)
        }

        try {
            clientSocket.connect()
        } catch (ioe: IOException) {
            clientSocket.closeQuietly()
            handlePossibleHardwareSlotExhaustion(ioe)
            pendingAddressStates[address] = PeerLinkState.FAILED
            refreshState()
            _linkEvents.tryEmit(BluetoothLinkEvent.ConnectionFailed(address, ioe.message ?: "RFCOMM connect failed"))
            diagnostics?.recordError("BT_CONNECT", "Failed connecting to $address: ${ioe.message}", ioe)
            return@withContext Result.failure(ioe)
        }

        completeHandshakeAndRunSession(
            socket = clientSocket,
            address = address,
            isInbound = false,
            enableAutoReconnect = enableAutoReconnect,
        )
    }

    /**
     * Sends a [WirePacket] directly over an established 1-hop RFCOMM session to [neighborNodeId].
     */
    fun sendToNeighbor(neighborNodeId: NodeId, packet: WirePacket): Result<Unit> {
        val session = activeSessions[neighborNodeId]
            ?: return Result.failure(IOException("No active RFCOMM link to neighbor $neighborNodeId"))
        return session.sendPacket(packet)
    }

    /**
     * Forwards a pre-encoded wire frame directly to [neighborNodeId] (used by `RelayEngine` so
     * relayed payloads pass bit-for-bit untouched with updated outer header/CRC).
     */
    fun sendRawFrameToNeighbor(neighborNodeId: NodeId, encodedFrame: ByteArray): Result<Unit> {
        val session = activeSessions[neighborNodeId]
            ?: return Result.failure(IOException("No active RFCOMM link to neighbor $neighborNodeId"))
        return session.sendRawFrame(encodedFrame)
    }

    /**
     * Broadcasts a control [WirePacket] to all currently connected direct 1-hop neighbors.
     * Returns the count of neighbors to which the frame was successfully written.
     */
    fun broadcastToNeighbors(
        packetFactory: (neighborNodeId: NodeId, sequenceNumber: Long) -> WirePacket,
    ): Int {
        var sentCount = 0
        for ((neighborId, session) in activeSessions) {
            val pkt = packetFactory(neighborId, nextSequenceNumber())
            if (session.sendPacket(pkt).isSuccess) {
                sentCount++
            }
        }
        return sentCount
    }

    /**
     * Intentionally disconnects from [nodeId] and cancels any automatic reconnect loop for its address.
     */
    fun disconnectPeer(nodeId: NodeId, reason: String = "Disconnected by user") {
        val session = activeSessions.remove(nodeId) ?: return
        addressToNodeId.remove(session.address, nodeId)
        reconnectJobs.remove(session.address)?.cancel()
        pendingAddressStates.remove(session.address)
        session.closeSession(reason = reason, allowReconnect = false)
        if (activeSessions.size < effectiveMaxConnections) {
            dynamicSlotExhausted = false
        }
        refreshState()
    }

    fun nextSequenceNumber(): Long = sequenceCounter.getAndIncrement()

    fun getConnectedPeer(nodeId: NodeId): ConnectedPeerInfo? =
        activeSessions[nodeId]?.toConnectedPeerInfo()

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        discoveryTimeoutJob?.cancel()
        maintenanceJob?.cancel()
        reconnectJobs.values.forEach { it.cancel() }
        reconnectJobs.clear()
        stopServer()
        activeSessions.values.toList().forEach {
            it.closeSession(reason = "Manager closed", allowReconnect = false)
        }
        activeSessions.clear()
        addressToNodeId.clear()
        pendingAddressStates.clear()
        transport.closeQuietly()
        if (ownsScope) {
            scope.cancel()
        }
        refreshState()
    }

    private suspend fun completeHandshakeAndRunSession(
        socket: RfcommPeerSocket,
        address: String,
        isInbound: Boolean,
        enableAutoReconnect: Boolean,
    ): Result<ConnectedPeerInfo> {
        pendingAddressStates[address] = PeerLinkState.CONFIRMING_HELLO
        _linkEvents.tryEmit(BluetoothLinkEvent.ConfirmingHello(address))
        refreshState()

        val reader: PacketStreamReader
        val writer: PacketStreamWriter
        try {
            reader = PacketStreamReader(socket.inputStream)
            writer = PacketStreamWriter(socket.outputStream)
        } catch (ioe: IOException) {
            socket.closeQuietly()
            pendingAddressStates[address] = PeerLinkState.FAILED
            refreshState()
            return Result.failure(ioe)
        }

        val remoteHello: HelloPayload = try {
            withTimeout(config.helloHandshakeTimeoutMs) {
                withContext(ioDispatcher) {
                    val effectiveRelayFlag = localRelayAdvertised &&
                        effectiveMaxConnections >= 2 &&
                        !dynamicSlotExhausted &&
                        (activeSessions.size + 1) < effectiveMaxConnections

                    val localHello = HelloPayload(
                        nodeId = localNodeId,
                        displayName = localDisplayName,
                        protocolVersion = ProtocolConstants.PROTOCOL_VERSION.toInt(),
                        relayAvailable = effectiveRelayFlag,
                        activeConnections = activeSessions.size + 1,
                        maxConnections = effectiveMaxConnections,
                        capabilitiesBitmask = 0x01,
                        timestampMs = clockMs(),
                    )
                    val helloPacket = WirePacket.create(
                        type = PacketType.HELLO,
                        origin = localNodeId,
                        destination = NodeId.BROADCAST,
                        sequenceNumber = nextSequenceNumber(),
                        ttl = 1,
                        payload = ControlPayloadCodec.encode(localHello),
                    )
                    writer.writePacket(helloPacket)

                    val firstInbound = reader.readNextResult()
                        ?: throw IOException("Peer closed RFCOMM stream before sending HELLO")
                    val wire = firstInbound.getOrElse { err ->
                        throw IOException("Invalid HELLO wire packet: ${err.message}", err)
                    }
                    if (wire.header.type != PacketType.HELLO) {
                        throw IOException("Expected initial HELLO packet, received ${wire.header.type}")
                    }
                    val decodedHello = ControlPayloadCodec.decode<HelloPayload>(wire.payload).getOrElse { err ->
                        throw IOException("Malformed HelloPayload: ${err.message}", err)
                    }
                    if (decodedHello.nodeId != wire.header.origin) {
                        throw IOException("HELLO nodeId mismatch against WirePacket origin")
                    }
                    if (decodedHello.nodeId == localNodeId) {
                        throw IOException("Self-connection rejected (remote NodeId == localNodeId)")
                    }
                    decodedHello
                }
            }
        } catch (t: Throwable) {
            socket.closeQuietly()
            if (t is CancellationException) throw t
            pendingAddressStates[address] = PeerLinkState.FAILED
            refreshState()
            val msg = t.message ?: "HELLO session confirmation timed out"
            logger.w(TAG, "RFCOMM HELLO handshake failed with $address: $msg")
            _linkEvents.tryEmit(BluetoothLinkEvent.ConnectionFailed(address, msg))
            diagnostics?.recordError("BT_HELLO", msg, t)
            return Result.failure(if (t is IOException) t else IOException(msg, t))
        }

        val remoteId = remoteHello.nodeId

        // Deduplicate simultaneous cross-dial between the same two peers deterministically:
        val existing = activeSessions[remoteId]
        if (existing != null && existing.isSocketAlive()) {
            // Tie-breaker: keep outbound initiated by smaller NodeId, or keep existing healthy session
            val keepNew = isInbound && (remoteId < localNodeId)
            if (!keepNew) {
                socket.closeQuietly()
                pendingAddressStates.remove(address)
                refreshState()
                return Result.success(existing.toConnectedPeerInfo())
            } else {
                existing.closeSession("Superseded by deterministic tie-break link", allowReconnect = false)
            }
        }

        if (activeSessions.size >= effectiveMaxConnections) {
            socket.closeQuietly()
            pendingAddressStates.remove(address)
            refreshState()
            return Result.failure(IOException("Connection cap exceeded after HELLO"))
        }

        val now = clockMs()
        val session = ActivePeerSession(
            nodeId = remoteId,
            displayName = remoteHello.displayName,
            address = address,
            isInbound = isInbound,
            socket = socket,
            reader = reader,
            writer = writer,
            connectedAtMs = now,
            relayAvailable = remoteHello.relayAvailable,
            remoteActiveConnections = remoteHello.activeConnections,
            remoteMaxConnections = remoteHello.maxConnections,
            autoReconnectOnDrop = enableAutoReconnect,
        )

        activeSessions[remoteId] = session
        addressToNodeId[address] = remoteId
        pendingAddressStates.remove(address)

        session.startReadLoop()
        val info = session.toConnectedPeerInfo()
        logger.i(TAG, "Confirmed RFCOMM session with ${remoteId.shortId()} (${remoteHello.displayName}) @ $address")
        _linkEvents.tryEmit(BluetoothLinkEvent.PeerConnected(info))
        publishLinkDiagnostics(session)
        refreshState()
        return Result.success(info)
    }

    private fun handlePossibleHardwareSlotExhaustion(ioe: IOException) {
        val msg = ioe.message?.lowercase().orEmpty()
        val looksLikeSlotLimit = activeSessions.isNotEmpty() && (
            msg.contains("slot") ||
                msg.contains("busy") ||
                msg.contains("max") ||
                msg.contains("resource") ||
                msg.contains("l2cap") ||
                activeSessions.size >= 3
            )
        if (looksLikeSlotLimit) {
            dynamicSlotExhausted = true
            effectiveMaxConnections = activeSessions.size.coerceAtLeast(1)
            logger.w(
                TAG,
                "Hardware RFCOMM link limit detected at ${activeSessions.size} active links; " +
                    "marking canAcceptMoreConnections=false",
            )
            _linkEvents.tryEmit(
                BluetoothLinkEvent.HardwareSlotExhausted(
                    activeCount = activeSessions.size,
                    reason = ioe.message ?: "RFCOMM slot limit",
                )
            )
        }
    }

    private fun scheduleReconnectIfAllowed(address: String, reason: String) {
        if (closed.get() || !transport.isEnabled) return
        if (reconnectJobs.containsKey(address)) return

        val job = scope.launch(ioDispatcher) {
            var attempt = 1
            while (isActive && !closed.get() && transport.isEnabled) {
                val existingNode = addressToNodeId[address]
                if (existingNode != null && activeSessions.containsKey(existingNode)) {
                    break
                }
                val delayMs = config.backoffPolicy.nextDelayMs(attempt)
                if (delayMs == null) {
                    logger.w(TAG, "Max reconnect attempts (${config.backoffPolicy.maxAttempts}) reached for $address")
                    pendingAddressStates[address] = PeerLinkState.FAILED
                    refreshState()
                    _linkEvents.tryEmit(
                        BluetoothLinkEvent.ConnectionFailed(
                            address = address,
                            reason = "Reconnect exhausted after ${config.backoffPolicy.maxAttempts} attempts ($reason)",
                        )
                    )
                    break
                }

                pendingAddressStates[address] = PeerLinkState.RECONNECTING
                refreshState()
                _linkEvents.tryEmit(BluetoothLinkEvent.ReconnectScheduled(address, attempt, delayMs))
                logger.d(TAG, "Scheduling RFCOMM reconnect #$attempt to $address in ${delayMs}ms")

                delay(delayMs)
                if (!isActive || closed.get() || !transport.isEnabled) break

                val result = connectToAddressInternal(
                    address = address,
                    enableAutoReconnect = true,
                    cancelExistingReconnectJob = false,
                )
                if (result.isSuccess) {
                    logger.i(TAG, "Reconnected RFCOMM session to $address on attempt #$attempt")
                    break
                }
                attempt += 1
            }
            reconnectJobs.remove(address)
        }
        reconnectJobs[address] = job
    }

    private fun observeTransportEvents() {
        scope.launch {
            transport.events.collect { event ->
                when (event) {
                    is BluetoothAdapterEvent.DeviceFound -> {
                        discoveredDevices[event.device.address] = event.device
                        refreshState()
                    }

                    BluetoothAdapterEvent.DiscoveryStarted,
                    BluetoothAdapterEvent.DiscoveryFinished -> {
                        refreshState()
                    }

                    is BluetoothAdapterEvent.BondStateChanged -> {
                        discoveredDevices.computeIfPresent(event.address) { _, existing ->
                            existing.copy(bondState = event.newState, lastSeenMs = clockMs())
                        }
                        if (event.previousState == PeerBondState.BONDED && event.newState == PeerBondState.NONE) {
                            // Peer was unpaired — tear down any active session to respect OS bond revocation
                            addressToNodeId[event.address]?.let { nodeId ->
                                disconnectPeer(nodeId, reason = "Bluetooth bond removed by OS")
                            }
                        }
                        refreshState()
                    }

                    is BluetoothAdapterEvent.AdapterStateChanged -> {
                        if (event.state != AdapterRadioState.ON) {
                            stopServer()
                            activeSessions.values.toList().forEach {
                                it.closeSession("Bluetooth adapter turned ${event.state}", allowReconnect = false)
                            }
                            activeSessions.clear()
                            addressToNodeId.clear()
                            dynamicSlotExhausted = false
                        }
                        refreshState()
                    }
                }
            }
        }
    }

    private fun startMaintenanceLoop() {
        val tickMs = minOf(config.pingIntervalMs, config.keepaliveIntervalMs)
            .coerceIn(200L, 5_000L)
        maintenanceJob = scope.launch(ioDispatcher) {
            while (isActive && !closed.get()) {
                delay(tickMs)
                val nowMs = clockMs()
                for (session in activeSessions.values.toList()) {
                    session.performPeriodicMaintenance(nowMs)
                }
            }
        }
    }

    private fun publishLinkDiagnostics(session: ActivePeerSession) {
        diagnostics?.updateLinkMetrics(
            LinkMetricsSnapshot(
                peerId = session.nodeId.shortId(),
                rttMs = session.rttMs,
                packetLossRatio = session.packetLossRatio,
                jitterMs = session.jitterMs,
                hops = 1,
                bytesSent = session.bytesSent.get(),
                bytesReceived = session.bytesReceived.get(),
                updatedAtMs = clockMs(),
            )
        )
    }

    private fun refreshState(bondedOverride: List<BluetoothDeviceInfo>? = null) {
        val next = buildManagerState(bondedOverride)
        _state.value = next
        val btSummary = when {
            next.adapterState != AdapterRadioState.ON -> "ADAPTER_${next.adapterState.name}"
            next.connectedPeers.isNotEmpty() -> "CONNECTED(${next.connectedPeers.size}/${next.maxSimultaneousConnections})"
            next.isListeningServer -> "LISTENING_RFCOMM"
            else -> "READY"
        }
        diagnostics?.updateBluetoothState(btSummary)
    }

    private fun buildManagerState(bondedOverride: List<BluetoothDeviceInfo>? = null): BluetoothManagerState {
        val bonded = bondedOverride ?: if (transport.isEnabled) transport.getBondedDevices() else emptyList()
        val connectedMap = LinkedHashMap<NodeId, ConnectedPeerInfo>()
        for ((id, s) in activeSessions) {
            connectedMap[id] = s.toConnectedPeerInfo()
        }
        return BluetoothManagerState(
            adapterState = transport.adapterState.value,
            isListeningServer = serverAcceptJob?.isActive == true && serverSocket != null,
            isDiscovering = transport.isDiscovering.value,
            discoveredDevices = HashMap(discoveredDevices),
            bondedDevices = bonded,
            connectedPeers = connectedMap,
            pendingConnectionStates = HashMap(pendingAddressStates),
            maxSimultaneousConnections = effectiveMaxConnections,
            dynamicSlotExhausted = dynamicSlotExhausted,
            canAcceptMoreConnections = canAcceptMoreConnections,
        )
    }

    private inner class ActivePeerSession(
        val nodeId: NodeId,
        @Volatile var displayName: String,
        val address: String,
        val isInbound: Boolean,
        private val socket: RfcommPeerSocket,
        private val reader: PacketStreamReader,
        private val writer: PacketStreamWriter,
        val connectedAtMs: Long,
        @Volatile var relayAvailable: Boolean,
        @Volatile var remoteActiveConnections: Int,
        @Volatile var remoteMaxConnections: Int,
        @Volatile var autoReconnectOnDrop: Boolean,
    ) {
        val bytesSent = AtomicLong(0L)
        val bytesReceived = AtomicLong(0L)

        @Volatile
        var rttMs: Double = 35.0
            private set

        @Volatile
        var jitterMs: Double = 0.0
            private set

        @Volatile
        var packetLossRatio: Double = 0.0
            private set

        @Volatile
        var lastInboundAtMs: Long = connectedAtMs
            private set

        @Volatile
        var lastOutboundAtMs: Long = connectedAtMs
            private set

        @Volatile
        private var lastPingSentAtMs: Long = 0L

        private val outstandingPings = ConcurrentHashMap<Long, Long>() // pingId -> sentAtMs
        private var lastRawRttMs: Double? = null
        private val sessionClosed = AtomicBoolean(false)
        private var readJob: Job? = null

        fun isSocketAlive(): Boolean = !sessionClosed.get() && socket.isConnected

        fun startReadLoop() {
            readJob = scope.launch(ioDispatcher) {
                try {
                    while (isActive && !sessionClosed.get()) {
                        val nextResult = reader.readNextResult() ?: break
                        val now = clockMs()
                        lastInboundAtMs = now

                        val packet = nextResult.getOrElse { err ->
                            logger.w(TAG, "Dropped corrupt RFCOMM frame from ${nodeId.shortId()}: ${err.message}")
                            diagnostics?.recordError("BT_FRAME_VALIDATION", err.message, err)
                            continue
                        }

                        val rawEncoded = PacketCodec.encode(packet)
                        bytesReceived.addAndGet((rawEncoded.size + PacketStreamReader.STREAM_PREFIX_BYTES).toLong())
                        handleInboundFrame(packet, rawEncoded, now)
                    }
                    onUnexpectedDisconnect("Peer closed RFCOMM stream")
                } catch (ce: CancellationException) {
                    throw ce
                } catch (ioe: IOException) {
                    onUnexpectedDisconnect(ioe.message ?: "RFCOMM I/O disconnect")
                } catch (t: Throwable) {
                    onUnexpectedDisconnect("Unexpected stream error: ${t.message}")
                }
            }
        }

        private fun handleInboundFrame(packet: WirePacket, rawEncoded: ByteArray, nowMs: Long) {
            // Link-local PING/PONG & KEEPALIVE addressed directly to localNodeId are handled here
            if (packet.header.destination == localNodeId || packet.header.destination.isBroadcast) {
                when (packet.header.type) {
                    PacketType.KEEPALIVE -> {
                        // Activity timestamp already refreshed
                        return
                    }

                    PacketType.PING -> {
                        if (packet.header.destination == localNodeId) {
                            ControlPayloadCodec.decode<PingPayload>(packet.payload).onSuccess { ping ->
                                val pong = PongPayload(
                                    pingId = ping.pingId,
                                    originTimestampNano = ping.originTimestampNano,
                                    echoedTimestampNano = nanoClock(),
                                )
                                val pongPkt = WirePacket.create(
                                    type = PacketType.PONG,
                                    origin = localNodeId,
                                    destination = packet.header.origin,
                                    sequenceNumber = nextSequenceNumber(),
                                    ttl = ProtocolConstants.DEFAULT_TTL_HOPS,
                                    payload = ControlPayloadCodec.encode(pong),
                                )
                                sendPacket(pongPkt)
                            }
                            if (packet.header.origin == nodeId) {
                                return
                            }
                        }
                    }

                    PacketType.PONG -> {
                        if (packet.header.destination == localNodeId && packet.header.origin == nodeId) {
                            ControlPayloadCodec.decode<PongPayload>(packet.payload).onSuccess { pong ->
                                outstandingPings.remove(pong.pingId)
                                val elapsedNano = (nanoClock() - pong.originTimestampNano).coerceAtLeast(100_000L)
                                val measuredRttMs = elapsedNano / 1_000_000.0
                                updateRttMetrics(measuredRttMs)
                                publishLinkDiagnostics(this)
                                refreshState()
                            }
                            return
                        }
                    }

                    PacketType.HELLO -> {
                        ControlPayloadCodec.decode<HelloPayload>(packet.payload).onSuccess { hello ->
                            if (hello.nodeId == nodeId) {
                                displayName = hello.displayName
                                relayAvailable = hello.relayAvailable
                                remoteActiveConnections = hello.activeConnections
                                remoteMaxConnections = hello.maxConnections
                                refreshState()
                            }
                        }
                        return
                    }

                    else -> Unit
                }
            }

            _inboundPackets.tryEmit(
                InboundPeerPacket(
                    fromNeighbor = nodeId,
                    bluetoothAddress = address,
                    packet = packet,
                    rawEncodedFrame = rawEncoded,
                    receivedAtMs = nowMs,
                )
            )
        }

        private fun updateRttMetrics(sampleMs: Double) {
            val clean = sampleMs.coerceIn(0.5, 10_000.0)
            val prev = lastRawRttMs
            if (prev == null) {
                rttMs = clean
            } else {
                val diff = abs(clean - prev)
                jitterMs += 0.125 * (diff - jitterMs)
                rttMs += 0.20 * (clean - rttMs)
            }
            lastRawRttMs = clean
            packetLossRatio = (packetLossRatio * 0.85).coerceIn(0.0, 1.0)
        }

        fun performPeriodicMaintenance(nowMs: Long) {
            if (sessionClosed.get()) return

            // 1. Check dead-socket read inactivity timeout
            val idleInboundMs = nowMs - lastInboundAtMs
            if (idleInboundMs > config.readInactivityTimeoutMs) {
                logger.w(TAG, "Peer ${nodeId.shortId()} timed out after ${idleInboundMs}ms inactivity")
                onUnexpectedDisconnect("Keepalive timeout (${idleInboundMs}ms)")
                return
            }

            // 2. Expire unanswered PING probes -> update loss EWMA
            val pingTimeoutMs = (config.pingIntervalMs * 2).coerceAtLeast(2_000L)
            for ((pingId, sentAt) in outstandingPings) {
                if (nowMs - sentAt > pingTimeoutMs) {
                    if (outstandingPings.remove(pingId) != null) {
                        packetLossRatio = (0.85 * packetLossRatio + 0.15).coerceIn(0.0, 1.0)
                        publishLinkDiagnostics(this)
                    }
                }
            }

            // 3. Send periodic PING for live RTT measurement
            if (nowMs - lastPingSentAtMs >= config.pingIntervalMs) {
                lastPingSentAtMs = nowMs
                val pingId = pingIdCounter.getAndIncrement()
                outstandingPings[pingId] = nowMs
                val ping = PingPayload(
                    pingId = pingId,
                    originTimestampNano = nanoClock(),
                )
                val pkt = WirePacket.create(
                    type = PacketType.PING,
                    origin = localNodeId,
                    destination = nodeId,
                    sequenceNumber = nextSequenceNumber(),
                    ttl = 1,
                    payload = ControlPayloadCodec.encode(ping),
                )
                sendPacket(pkt)
                return
            }

            // 4. Send lightweight KEEPALIVE if outbound has been quiet
            if (nowMs - lastOutboundAtMs >= config.keepaliveIntervalMs) {
                val ka = WirePacket.create(
                    type = PacketType.KEEPALIVE,
                    origin = localNodeId,
                    destination = nodeId,
                    sequenceNumber = nextSequenceNumber(),
                    ttl = 1,
                )
                sendPacket(ka)
            }
        }

        fun sendPacket(packet: WirePacket): Result<Unit> = runCatching {
            val encoded = PacketCodec.encode(packet)
            sendRawFrame(encoded).getOrThrow()
        }

        fun sendRawFrame(encodedFrame: ByteArray): Result<Unit> = runCatching {
            if (sessionClosed.get() || !socket.isConnected) {
                throw IOException("RFCOMM session with $nodeId is closed")
            }
            try {
                writer.writeRawFrame(encodedFrame)
                lastOutboundAtMs = clockMs()
                bytesSent.addAndGet((encodedFrame.size + PacketStreamReader.STREAM_PREFIX_BYTES).toLong())
            } catch (ioe: IOException) {
                onUnexpectedDisconnect(ioe.message ?: "RFCOMM write failed")
                throw ioe
            }
        }

        private fun onUnexpectedDisconnect(reason: String) {
            val shouldReconnect = autoReconnectOnDrop && !closed.get() && transport.isEnabled
            closeSession(reason = reason, allowReconnect = shouldReconnect)
        }

        fun closeSession(reason: String, allowReconnect: Boolean) {
            if (!sessionClosed.compareAndSet(false, true)) return
            activeSessions.remove(nodeId, this)
            addressToNodeId.remove(address, nodeId)
            diagnostics?.removeLinkMetrics(nodeId.shortId())

            socket.closeQuietly()
            readJob?.cancel()

            if (activeSessions.size < effectiveMaxConnections) {
                dynamicSlotExhausted = false
            }

            val willReconnect = allowReconnect && !closed.get() && transport.isEnabled
            logger.i(TAG, "RFCOMM session closed for ${nodeId.shortId()} ($address): $reason [reconnect=$willReconnect]")
            _linkEvents.tryEmit(
                BluetoothLinkEvent.PeerDisconnected(
                    nodeId = nodeId,
                    address = address,
                    reason = reason,
                    willAttemptReconnect = willReconnect,
                )
            )
            refreshState()
            if (willReconnect) {
                scheduleReconnectIfAllowed(address, reason)
            }
        }

        fun toConnectedPeerInfo(): ConnectedPeerInfo = ConnectedPeerInfo(
            nodeId = nodeId,
            displayName = displayName,
            bluetoothAddress = address,
            isInbound = isInbound,
            relayAvailable = relayAvailable,
            remoteActiveConnections = remoteActiveConnections,
            remoteMaxConnections = remoteMaxConnections,
            rttMs = rttMs,
            jitterMs = jitterMs,
            packetLossRatio = packetLossRatio,
            bytesSent = bytesSent.get(),
            bytesReceived = bytesReceived.get(),
            connectedAtMs = connectedAtMs,
            lastActivityAtMs = maxOf(lastInboundAtMs, lastOutboundAtMs),
        )
    }

    companion object {
        private const val TAG = "BtConnMgr"
    }
}
