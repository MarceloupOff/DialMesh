package com.dialmesh.bluetooth

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

/**
 * Configurable impairment profile for a simulated RFCOMM link between two virtual phones.
 * Used in deterministic multi-phone topologies (2-phone direct, 3-phone A->B->C relay,
 * 4-phone diamond failover, packet loss / delay / sudden link drop injection).
 */
data class SimulatedLinkImpairment(
    val baseDelayMs: Long = 0L,
    val jitterMs: Long = 0L,
    val frameDropProbability: Double = 0.0,
    val reachable: Boolean = true,
)

/**
 * Deterministic in-memory Bluetooth Classic RFCOMM network simulator implementing the exact
 * [RfcommTransport], [RfcommServerSocket], and [RfcommPeerSocket] contracts used by
 * [BluetoothConnectionManager].
 *
 * NOTE: This class is NEVER instantiated by production Android code (`AndroidRfcommTransport`
 * is used on device). It exists so multi-node RFCOMM framing, HELLO confirmation, piconet slot
 * caps, multi-hop routing, and relay failover tests run deterministically in JVM unit tests.
 */
class SimulatedRfcommNetwork(
    private val clockMs: () -> Long = System::currentTimeMillis,
    randomSeed: Long = 0x56_000L,
) : Closeable {

    private val random = Random(randomSeed)
    private val nodes = ConcurrentHashMap<String, VirtualNode>()
    private val linkImpairments = ConcurrentHashMap<Pair<String, String>, SimulatedLinkImpairment>()
    private val activePipePairs = ConcurrentHashMap.newKeySet<SimulatedPipePair>()

    /**
     * Registers a virtual Bluetooth Classic phone in the simulated RFCOMM radio environment.
     */
    fun createTransport(
        address: String,
        deviceName: String,
        maxHardwareSlots: Int = BluetoothConstants.DEFAULT_MAX_SIMULTANEOUS_CONNECTIONS,
        initiallyEnabled: Boolean = true,
    ): SimulatedRfcommTransport {
        val node = VirtualNode(
            address = address,
            deviceName = deviceName,
            maxHardwareSlots = maxHardwareSlots,
            initiallyEnabled = initiallyEnabled,
        )
        val prev = nodes.putIfAbsent(address, node)
        require(prev == null) { "Simulated node with address $address already exists" }
        return node.transport
    }

    /**
     * Mutually bonds (pairs) two virtual phones.
     */
    fun bondPair(addressA: String, addressB: String) {
        val a = requireNotNull(nodes[addressA]) { "Unknown node $addressA" }
        val b = requireNotNull(nodes[addressB]) { "Unknown node $addressB" }
        a.bondedPeers.add(b.address)
        b.bondedPeers.add(a.address)
        a.transport.emitEvent(
            BluetoothAdapterEvent.BondStateChanged(
                address = b.address,
                previousState = PeerBondState.NONE,
                newState = PeerBondState.BONDED,
            )
        )
        b.transport.emitEvent(
            BluetoothAdapterEvent.BondStateChanged(
                address = a.address,
                previousState = PeerBondState.NONE,
                newState = PeerBondState.BONDED,
            )
        )
    }

    /**
     * Removes bonding between two virtual phones and emits `BOND_NONE` events.
     */
    fun unbondPair(addressA: String, addressB: String) {
        val a = nodes[addressA]
        val b = nodes[addressB]
        a?.bondedPeers?.remove(addressB)
        b?.bondedPeers?.remove(addressA)
        a?.transport?.emitEvent(
            BluetoothAdapterEvent.BondStateChanged(
                address = addressB,
                previousState = PeerBondState.BONDED,
                newState = PeerBondState.NONE,
            )
        )
        b?.transport?.emitEvent(
            BluetoothAdapterEvent.BondStateChanged(
                address = addressA,
                previousState = PeerBondState.BONDED,
                newState = PeerBondState.NONE,
            )
        )
    }

    /**
     * Configures RF reachability, delay, jitter, or frame loss between `addressA` and `addressB`
     * (symmetric in both directions unless overridden with [setDirectionalLinkImpairment]).
     */
    fun setLinkImpairment(
        addressA: String,
        addressB: String,
        impairment: SimulatedLinkImpairment,
    ) {
        linkImpairments[addressA to addressB] = impairment
        linkImpairments[addressB to addressA] = impairment
        if (!impairment.reachable) {
            severActiveLinksBetween(addressA, addressB)
        }
    }

    fun setDirectionalLinkImpairment(
        fromAddress: String,
        toAddress: String,
        impairment: SimulatedLinkImpairment,
    ) {
        linkImpairments[fromAddress to toAddress] = impairment
        if (!impairment.reachable) {
            severActiveLinksBetween(fromAddress, toAddress)
        }
    }

    /**
     * Simulates a phone going completely out of range or powering off its Bluetooth radio:
     * immediately breaks all active RFCOMM sockets involving `address` and makes it unreachable.
     */
    fun dropNode(address: String) {
        val node = nodes[address] ?: return
        node.transport.setAdapterEnabled(false)
        activePipePairs.filter { it.addressA == address || it.addressB == address }
            .forEach { it.sever() }
    }

    /**
     * Restores a previously dropped virtual phone's Bluetooth adapter.
     */
    fun restoreNode(address: String) {
        val node = nodes[address] ?: return
        node.transport.setAdapterEnabled(true)
    }

    /**
     * Severs any open RFCOMM sockets between `addressA` and `addressB`.
     */
    fun severActiveLinksBetween(addressA: String, addressB: String) {
        activePipePairs.filter {
            (it.addressA == addressA && it.addressB == addressB) ||
                (it.addressA == addressB && it.addressB == addressA)
        }.forEach { it.sever() }
    }

    internal fun impairmentFor(fromAddress: String, toAddress: String): SimulatedLinkImpairment {
        return linkImpairments[fromAddress to toAddress] ?: SimulatedLinkImpairment()
    }

    internal fun sampleDelayMs(fromAddress: String, toAddress: String): Long {
        val imp = impairmentFor(fromAddress, toAddress)
        val jitterOffset = if (imp.jitterMs > 0L) {
            synchronized(random) { random.nextLong(-imp.jitterMs, imp.jitterMs + 1) }
        } else {
            0L
        }
        return (imp.baseDelayMs + jitterOffset).coerceAtLeast(0L)
    }

    internal fun shouldDropChunk(fromAddress: String, toAddress: String): Boolean {
        val prob = impairmentFor(fromAddress, toAddress).frameDropProbability
        if (prob <= 0.0) return false
        if (prob >= 1.0) return true
        return synchronized(random) { random.nextDouble() < prob }
    }

    override fun close() {
        activePipePairs.toList().forEach { it.sever() }
        nodes.values.forEach { it.transport.close() }
        nodes.clear()
    }

    internal inner class VirtualNode(
        val address: String,
        val deviceName: String,
        @Volatile var maxHardwareSlots: Int,
        initiallyEnabled: Boolean,
    ) {
        val bondedPeers = ConcurrentHashMap.newKeySet<String>()
        val listeners = ConcurrentHashMap<UUID, SimulatedServerSocket>()
        val openSockets = ConcurrentHashMap.newKeySet<SimulatedPeerSocket>()
        val transport = SimulatedRfcommTransport(this, initiallyEnabled)

        fun tryAcquireSlot(socket: SimulatedPeerSocket): Boolean {
            synchronized(this) {
                openSockets.removeIf { !it.isConnected }
                if (openSockets.size >= maxHardwareSlots) {
                    return false
                }
                openSockets.add(socket)
                return true
            }
        }

        fun releaseSlot(socket: SimulatedPeerSocket) {
            synchronized(this) {
                openSockets.remove(socket)
            }
        }
    }

    inner class SimulatedRfcommTransport internal constructor(
        private val node: VirtualNode,
        initiallyEnabled: Boolean,
    ) : RfcommTransport {

        private val _adapterState = MutableStateFlow(
            if (initiallyEnabled) AdapterRadioState.ON else AdapterRadioState.OFF
        )
        override val adapterState: StateFlow<AdapterRadioState> = _adapterState.asStateFlow()

        private val _isDiscovering = MutableStateFlow(false)
        override val isDiscovering: StateFlow<Boolean> = _isDiscovering.asStateFlow()

        private val _events = MutableSharedFlow<BluetoothAdapterEvent>(
            replay = 0,
            extraBufferCapacity = 64,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        override val events: Flow<BluetoothAdapterEvent> = _events.asSharedFlow()

        @Volatile
        var cancelDiscoveryCallCount: Int = 0
            private set

        override val isSupported: Boolean = true

        override val isEnabled: Boolean
            get() = _adapterState.value == AdapterRadioState.ON

        override val localAddressHint: String = node.address

        fun setMaxHardwareSlots(slots: Int) {
            node.maxHardwareSlots = slots.coerceAtLeast(0)
        }

        fun setAdapterEnabled(enabled: Boolean) {
            val next = if (enabled) AdapterRadioState.ON else AdapterRadioState.OFF
            _adapterState.value = next
            if (!enabled) {
                _isDiscovering.value = false
                node.listeners.values.toList().forEach { it.close() }
                node.openSockets.toList().forEach { it.close() }
            }
            emitEvent(BluetoothAdapterEvent.AdapterStateChanged(next))
        }

        internal fun emitEvent(event: BluetoothAdapterEvent) {
            _events.tryEmit(event)
        }

        override fun getBondedDevices(): List<BluetoothDeviceInfo> {
            if (!isEnabled) return emptyList()
            return node.bondedPeers.mapNotNull { peerAddr ->
                val peerNode = nodes[peerAddr] ?: return@mapNotNull null
                BluetoothDeviceInfo(
                    address = peerNode.address,
                    name = peerNode.deviceName,
                    bondState = PeerBondState.BONDED,
                    lastSeenMs = clockMs(),
                )
            }
        }

        override fun startDiscovery(): Boolean {
            if (!isEnabled) return false
            _isDiscovering.value = true
            emitEvent(BluetoothAdapterEvent.DiscoveryStarted)
            for ((otherAddr, otherNode) in nodes) {
                if (otherAddr == node.address) continue
                if (!otherNode.transport.isEnabled) continue
                val imp = impairmentFor(node.address, otherAddr)
                if (!imp.reachable) continue
                val bonded = if (node.bondedPeers.contains(otherAddr)) {
                    PeerBondState.BONDED
                } else {
                    PeerBondState.NONE
                }
                emitEvent(
                    BluetoothAdapterEvent.DeviceFound(
                        BluetoothDeviceInfo(
                            address = otherNode.address,
                            name = otherNode.deviceName,
                            bondState = bonded,
                            rssiDbm = -55,
                            lastSeenMs = clockMs(),
                        )
                    )
                )
            }
            return true
        }

        override fun cancelDiscovery(): Boolean {
            cancelDiscoveryCallCount += 1
            val wasDiscovering = _isDiscovering.value
            _isDiscovering.value = false
            if (wasDiscovering) {
                emitEvent(BluetoothAdapterEvent.DiscoveryFinished)
            }
            return true
        }

        @Throws(IOException::class)
        override fun listenRfcomm(serviceName: String, uuid: UUID): RfcommServerSocket {
            if (!isEnabled) throw IOException("Adapter disabled on ${node.address}")
            val server = SimulatedServerSocket(node, uuid)
            val prev = node.listeners.put(uuid, server)
            prev?.close()
            return server
        }

        @Throws(IOException::class)
        override fun createClientSocket(address: String, uuid: UUID): RfcommPeerSocket {
            if (!isEnabled) throw IOException("Adapter disabled on ${node.address}")
            val remoteNode = nodes[address]
                ?: throw IOException("Unknown Bluetooth address $address")
            return SimulatedClientPendingSocket(
                localNode = node,
                remoteNode = remoteNode,
                uuid = uuid,
            )
        }

        override fun close() {
            cancelDiscovery()
            node.listeners.values.toList().forEach { it.close() }
            node.listeners.clear()
            node.openSockets.toList().forEach { it.close() }
            node.openSockets.clear()
        }
    }

    internal inner class SimulatedServerSocket(
        private val hostNode: VirtualNode,
        private val uuid: UUID,
    ) : RfcommServerSocket {
        private val acceptQueue = LinkedBlockingQueue<AcceptItem>()
        private val closed = AtomicBoolean(false)

        fun enqueueIncoming(socket: SimulatedPeerSocket): Boolean {
            if (closed.get() || !hostNode.transport.isEnabled) return false
            return acceptQueue.offer(AcceptItem.Connected(socket))
        }

        @Throws(IOException::class)
        override fun accept(timeoutMs: Int): RfcommPeerSocket {
            if (closed.get()) throw IOException("RFCOMM server socket closed")
            try {
                val item = if (timeoutMs > 0) {
                    acceptQueue.poll(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
                        ?: throw IOException("RFCOMM accept timed out after ${timeoutMs}ms")
                } else {
                    acceptQueue.take()
                }
                return when (item) {
                    is AcceptItem.Connected -> item.socket
                    AcceptItem.Poison -> throw IOException("RFCOMM server socket closed")
                }
            } catch (ie: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Interrupted waiting on RFCOMM accept", ie)
            }
        }

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                hostNode.listeners.remove(uuid, this)
                acceptQueue.offer(AcceptItem.Poison)
            }
        }
    }

    private sealed interface AcceptItem {
        data class Connected(val socket: SimulatedPeerSocket) : AcceptItem
        data object Poison : AcceptItem
    }

    private inner class SimulatedClientPendingSocket(
        private val localNode: VirtualNode,
        private val remoteNode: VirtualNode,
        private val uuid: UUID,
    ) : RfcommPeerSocket {
        @Volatile
        private var establishedSocket: SimulatedPeerSocket? = null
        private val closed = AtomicBoolean(false)

        override val remoteAddress: String get() = remoteNode.address
        override val remoteName: String get() = remoteNode.deviceName
        override val isConnected: Boolean get() = establishedSocket?.isConnected == true

        override val inputStream: InputStream
            get() = establishedSocket?.inputStream
                ?: throw IOException("Socket not yet connected to ${remoteNode.address}")

        override val outputStream: OutputStream
            get() = establishedSocket?.outputStream
                ?: throw IOException("Socket not yet connected to ${remoteNode.address}")

        @Throws(IOException::class)
        override fun connect() {
            if (closed.get()) throw IOException("Socket already closed")
            if (establishedSocket?.isConnected == true) return
            if (!localNode.transport.isEnabled) {
                throw IOException("Local Bluetooth adapter is OFF")
            }
            if (!remoteNode.transport.isEnabled) {
                throw IOException("Remote device ${remoteNode.address} is unreachable (adapter OFF)")
            }
            val impFwd = impairmentFor(localNode.address, remoteNode.address)
            val impRev = impairmentFor(remoteNode.address, localNode.address)
            if (!impFwd.reachable || !impRev.reachable) {
                throw IOException("RFCOMM connect failed: ${remoteNode.address} out of range")
            }

            val connectDelay = sampleDelayMs(localNode.address, remoteNode.address)
            if (connectDelay > 0L) {
                try {
                    Thread.sleep(connectDelay.coerceAtMost(2_000L))
                } catch (ie: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("Interrupted during RFCOMM connect", ie)
                }
            }

            val server = remoteNode.listeners[uuid]
                ?: throw IOException("Connection refused: no SDP service $uuid on ${remoteNode.address}")

            val pair = SimulatedPipePair(
                network = this@SimulatedRfcommNetwork,
                nodeA = localNode,
                nodeB = remoteNode,
            )
            if (!localNode.tryAcquireSlot(pair.socketA)) {
                throw IOException("Bluetooth Classic hardware piconet slot exhausted on ${localNode.address}")
            }
            if (!remoteNode.tryAcquireSlot(pair.socketB)) {
                localNode.releaseSlot(pair.socketA)
                throw IOException("Remote Bluetooth Classic piconet slot exhausted on ${remoteNode.address}")
            }
            activePipePairs.add(pair)
            if (!server.enqueueIncoming(pair.socketB)) {
                pair.sever()
                throw IOException("Remote RFCOMM listener closed during connect")
            }
            establishedSocket = pair.socketA
        }

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                establishedSocket?.close()
            }
        }
    }

    private inner class SimulatedPipePair(
        val network: SimulatedRfcommNetwork,
        private val nodeA: VirtualNode,
        private val nodeB: VirtualNode,
    ) {
        val addressA: String = nodeA.address
        val addressB: String = nodeB.address

        private val severed = AtomicBoolean(false)
        private val pipeAtoB = ChunkedBlockingPipe(
            fromAddr = addressA,
            toAddr = addressB,
            network = network,
        )
        private val pipeBtoA = ChunkedBlockingPipe(
            fromAddr = addressB,
            toAddr = addressA,
            network = network,
        )

        val socketA = SimulatedPeerSocket(
            owner = nodeA,
            remoteAddress = nodeB.address,
            remoteName = nodeB.deviceName,
            inbound = pipeBtoA.inputStream,
            outbound = pipeAtoB.outputStream,
            onClose = ::sever,
            isAlive = { !severed.get() },
        )

        val socketB = SimulatedPeerSocket(
            owner = nodeB,
            remoteAddress = nodeA.address,
            remoteName = nodeA.deviceName,
            inbound = pipeAtoB.inputStream,
            outbound = pipeBtoA.outputStream,
            onClose = ::sever,
            isAlive = { !severed.get() },
        )

        fun sever() {
            if (severed.compareAndSet(false, true)) {
                pipeAtoB.close()
                pipeBtoA.close()
                nodeA.releaseSlot(socketA)
                nodeB.releaseSlot(socketB)
                activePipePairs.remove(this)
            }
        }
    }

    internal class SimulatedPeerSocket(
        private val owner: VirtualNode,
        override val remoteAddress: String,
        override val remoteName: String?,
        private val inbound: InputStream,
        private val outbound: OutputStream,
        private val onClose: () -> Unit,
        private val isAlive: () -> Boolean,
    ) : RfcommPeerSocket {

        override val isConnected: Boolean
            get() = isAlive() && owner.transport.isEnabled

        override val inputStream: InputStream get() = inbound
        override val outputStream: OutputStream get() = outbound

        override fun connect() {
            // Already connected
        }

        override fun close() {
            onClose()
        }
    }
}

/**
 * Thread-safe in-memory byte stream pipe supporting configurable link latency, reachability checks,
 * and optional packet/flush drop injection without `PipedInputStream`'s single-thread deadlocks.
 */
private class ChunkedBlockingPipe(
    private val fromAddr: String,
    private val toAddr: String,
    private val network: SimulatedRfcommNetwork,
) : Closeable {

    private sealed interface PipeEvent {
        data class Data(val bytes: ByteArray, val deliverAtNano: Long) : PipeEvent
        data object Closed : PipeEvent
    }

    private val queue = LinkedBlockingQueue<PipeEvent>()
    private val closed = AtomicBoolean(false)

    val outputStream: OutputStream = object : OutputStream() {
        private val writeBuf = java.io.ByteArrayOutputStream(256)

        @Synchronized
        override fun write(b: Int) {
            ensureOpen()
            writeBuf.write(b)
        }

        @Synchronized
        override fun write(b: ByteArray, off: Int, len: Int) {
            ensureOpen()
            if (len <= 0) return
            writeBuf.write(b, off, len)
        }

        @Synchronized
        override fun flush() {
            ensureOpen()
            val bytes = writeBuf.toByteArray()
            writeBuf.reset()
            if (bytes.isEmpty()) return
            if (!network.impairmentFor(fromAddr, toAddr).reachable) {
                close()
                throw IOException("Simulated RFCOMM link unreachable ($fromAddr -> $toAddr)")
            }
            if (network.shouldDropChunk(fromAddr, toAddr)) {
                // Simulate frame loss over noisy RF link
                return
            }
            val delayMs = network.sampleDelayMs(fromAddr, toAddr)
            val deliverAtNano = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(delayMs)
            queue.offer(PipeEvent.Data(bytes, deliverAtNano))
        }

        override fun close() {
            this@ChunkedBlockingPipe.close()
        }

        private fun ensureOpen() {
            if (closed.get()) {
                throw IOException("RFCOMM stream closed ($fromAddr -> $toAddr)")
            }
        }
    }

    val inputStream: InputStream = object : InputStream() {
        private var currentChunk: ByteArray? = null
        private var currentPos: Int = 0

        @Synchronized
        override fun read(): Int {
            val buf = ByteArray(1)
            val n = read(buf, 0, 1)
            return if (n == -1) -1 else (buf[0].toInt() and 0xFF)
        }

        @Synchronized
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (currentChunk == null || currentPos >= currentChunk!!.size) {
                val event = try {
                    queue.take()
                } catch (ie: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("RFCOMM read interrupted", ie)
                }
                when (event) {
                    PipeEvent.Closed -> throw IOException("RFCOMM peer closed stream")
                    is PipeEvent.Data -> {
                        val remainingNano = event.deliverAtNano - System.nanoTime()
                        if (remainingNano > 0L) {
                            try {
                                TimeUnit.NANOSECONDS.sleep(remainingNano)
                            } catch (ie: InterruptedException) {
                                Thread.currentThread().interrupt()
                                throw IOException("RFCOMM delayed read interrupted", ie)
                            }
                        }
                        if (closed.get()) {
                            throw IOException("RFCOMM stream closed")
                        }
                        currentChunk = event.bytes
                        currentPos = 0
                    }
                }
            }
            val chunk = currentChunk!!
            val toCopy = minOf(len, chunk.size - currentPos)
            System.arraycopy(chunk, currentPos, b, off, toCopy)
            currentPos += toCopy
            return toCopy
        }

        override fun close() {
            this@ChunkedBlockingPipe.close()
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            queue.offer(PipeEvent.Closed)
        }
    }
}
