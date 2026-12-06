package com.dialmesh.bluetooth

import com.dialmesh.diagnostics.DialMeshLogger
import com.dialmesh.diagnostics.NoOpLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Aggregated multi-technology Bluetooth state exposed to the Dashboard, Bluetooth screen,
 * Diagnostics screen, and Mesh/Call layers.
 */
data class BluetoothTransportManagerState(
    val hardwareProfile: LocalBluetoothHardwareProfile = LocalBluetoothHardwareProfile(),
    val transportStates: Map<BluetoothTechnology, TransportRuntimeState> = emptyMap(),
    val peerCapabilities: Map<String, BluetoothDeviceCapabilities> = emptyMap(),
    val activeVoiceLinkCount: Int = 0,
    val activeSignalingOnlyLinkCount: Int = 0,
    val selectionHistory: List<TransportSelectionDecision> = emptyList(),
)

/**
 * Central multi-technology Bluetooth coordinator (`DialMesh 2.0`).
 *
 * Responsibilities:
 * 1. Inspects genuine local hardware & Android capabilities via [BluetoothHardwareInspector].
 * 2. Coordinates [ClassicRfcommTransport] (primary voice & Mesh data), [BleAdvertisingTransport]
 *    (low-power DialMesh discovery), and [BleGattTransport] (capability & control signaling).
 * 3. Automatically detects Dual-Mode (Classic + BLE), Classic-only, and BLE-only peers.
 * 4. Selects the best compatible transport per peer with stability preservation (never oscillates
 *    off a stable RFCOMM voice link; NEVER announces a voice connection when only BLE signaling is active).
 * 5. Records every selection decision and transport transition with clear French explanations.
 */
class BluetoothTransportManager(
    val hardwareInspector: BluetoothHardwareInspector,
    val classicRfcommTransport: ClassicRfcommTransport,
    val bleAdvertisingTransport: BleAdvertisingTransport,
    val bleGattTransport: BleGattTransport,
    private val logger: DialMeshLogger = NoOpLogger,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val selectionHysteresisMs: Long = 4_000L,
) : Closeable {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val closed = AtomicBoolean(false)

    private val peerCapabilitiesMap = ConcurrentHashMap<String, BluetoothDeviceCapabilities>()
    private val lastDecisionByPeer = ConcurrentHashMap<String, TransportSelectionDecision>()
    private val historyLock = Any()
    private val historyBuffer = ArrayDeque<TransportSelectionDecision>(MAX_SELECTION_HISTORY)

    private val _state = MutableStateFlow(buildSnapshot())
    val state: StateFlow<BluetoothTransportManagerState> = _state.asStateFlow()

    init {
        // Reactively merge Classic discovery, bonded, and connected peers into capability matrix
        scope.launch {
            classicRfcommTransport.connectionManager.state.collect { btState ->
                classicRfcommTransport.refreshState()
                btState.bondedDevices.forEach { dev ->
                    mergePeerCapability(
                        BluetoothDeviceCapabilities(
                            address = dev.address,
                            name = dev.name,
                            deviceMode = BluetoothDeviceMode.CLASSIC_ONLY,
                            supportsClassicRfcomm = true,
                            rssiDbm = dev.rssiDbm,
                            lastSeenMs = dev.lastSeenMs.takeIf { it > 0L } ?: clockMs(),
                            discoveredVia = setOf(BluetoothTechnology.CLASSIC_BR_EDR),
                        ),
                    )
                }
                btState.discoveredDevices.values.forEach { dev ->
                    mergePeerCapability(
                        BluetoothDeviceCapabilities(
                            address = dev.address,
                            name = dev.name,
                            deviceMode = BluetoothDeviceMode.CLASSIC_ONLY,
                            supportsClassicRfcomm = true,
                            rssiDbm = dev.rssiDbm,
                            lastSeenMs = dev.lastSeenMs.takeIf { it > 0L } ?: clockMs(),
                            discoveredVia = setOf(BluetoothTechnology.CLASSIC_BR_EDR),
                        ),
                    )
                }
                btState.connectedPeers.values.forEach { peer ->
                    mergePeerCapability(
                        BluetoothDeviceCapabilities(
                            address = peer.bluetoothAddress,
                            name = peer.displayName,
                            nodeIdPrefixHex = peer.nodeId.toHex().take(8),
                            deviceMode = BluetoothDeviceMode.CLASSIC_ONLY,
                            supportsClassicRfcomm = true,
                            supportsRelay = peer.relayAvailable,
                            isDialMeshNode = true,
                            lastSeenMs = peer.lastActivityAtMs.takeIf { it > 0L } ?: clockMs(),
                            discoveredVia = setOf(BluetoothTechnology.RFCOMM),
                        ),
                    )
                }
                refreshHardwareAndSnapshot()
            }
        }

        // Reactively merge BLE Advertising discoveries into capability matrix (Dual Mode detection!)
        scope.launch {
            bleAdvertisingTransport.discoveredPeers.collect { blePeers ->
                blePeers.values.forEach { mergePeerCapability(it) }
                refreshHardwareAndSnapshot()
            }
        }

        // Reactively merge BLE GATT sessions & discovered capability masks
        scope.launch {
            bleGattTransport.connectedSessions.collect { gattSessions ->
                gattSessions.values.forEach { session ->
                    val mask = session.discoveredCapabilitiesMask
                    val supportsClassic = BluetoothCapabilityFlags.has(mask, BluetoothCapabilityFlags.CLASSIC_RFCOMM)
                    val supportsRelay = BluetoothCapabilityFlags.has(mask, BluetoothCapabilityFlags.RELAY_AVAILABLE)
                    val supportsLeAudio = BluetoothCapabilityFlags.has(mask, BluetoothCapabilityFlags.LE_AUDIO_SUPPORTED)
                    mergePeerCapability(
                        BluetoothDeviceCapabilities(
                            address = session.address,
                            name = session.remoteName,
                            deviceMode = if (supportsClassic) BluetoothDeviceMode.DUAL_MODE else BluetoothDeviceMode.BLE_ONLY,
                            supportsClassicRfcomm = supportsClassic,
                            supportsBle = true,
                            supportsGatt = true,
                            supportsRelay = supportsRelay,
                            supportsLeAudio = supportsLeAudio,
                            isDialMeshNode = true,
                            lastSeenMs = session.connectedAtMs,
                            discoveredVia = setOf(BluetoothTechnology.GATT_CLIENT),
                        ),
                    )
                }
                refreshHardwareAndSnapshot()
            }
        }

        // Observe BLE advertising & GATT runtime status changes
        scope.launch {
            bleAdvertisingTransport.runtimeState.collect { refreshHardwareAndSnapshot() }
        }
        scope.launch {
            bleGattTransport.runtimeState.collect { refreshHardwareAndSnapshot() }
        }
    }

    /**
     * Refreshes local hardware inspection (Classic, RFCOMM, BLE, GATT, A2DP, HFP, LE Audio)
     * and publishes an updated [BluetoothTransportManagerState].
     */
    fun refreshHardwareAndSnapshot(): BluetoothTransportManagerState {
        val next = buildSnapshot()
        _state.value = next
        return next
    }

    /**
     * Starts available passive services (Classic RFCOMM server + BLE GATT server + BLE advertising
     * when hardware & permissions allow). Never fails the RFCOMM server if BLE is unavailable.
     */
    fun startAvailableServices(
        localNodeIdHex: String,
        displayName: String,
        relayAvailable: Boolean,
        activeConnections: Int,
        maxConnections: Int,
    ) {
        val hw = refreshHardwareAndSnapshot().hardwareProfile
        classicRfcommTransport.start()

        val capMask = hw.localCapabilityBitmask(relayAvailable = relayAvailable)
        val payload = BleAdvertisementPayload(
            capabilityFlags = capMask,
            nodeIdPrefixHex = localNodeIdHex.take(8),
            activeConnections = activeConnections,
            maxConnections = maxConnections,
        )
        bleGattTransport.updateLocalPublicMetadata(
            identitySummary = "DM2:${localNodeIdHex.take(8)}:$displayName",
            capabilityFlags = capMask,
            statusSummary = if (relayAvailable) "RELAY_READY:$activeConnections/$maxConnections" else "DIRECT_ONLY",
        )

        if (hw.isBleSupported) {
            bleGattTransport.startGattServer()
            bleAdvertisingTransport.startAdvertising(payload)
        }
        refreshHardwareAndSnapshot()
    }

    /**
     * Runs a coordinated discovery sweep: Bluetooth Classic inquiry + bounded BLE scan (if supported).
     */
    fun startSmartDiscovery(): Boolean {
        val classicOk = classicRfcommTransport.connectionManager.startBoundedDiscovery()
        val bleOk = bleAdvertisingTransport.startBoundedScan()
        logger.i(TAG, "Smart discovery launched (Classic=$classicOk, BLE=$bleOk)")
        refreshHardwareAndSnapshot()
        return classicOk || bleOk
    }

    fun stopAllDiscovery() {
        classicRfcommTransport.connectionManager.stopDiscovery()
        bleAdvertisingTransport.stopScan()
        refreshHardwareAndSnapshot()
    }

    /**
     * Evaluates local & remote capabilities and selects the optimal transport for [peerAddress].
     *
     * Rules enforced:
     * 1. Preserves an active stable RFCOMM connection without oscillating.
     * 2. Requires Classic RFCOMM on both local and remote ends for realtime voice (`isVoiceReady = true`).
     * 3. For BLE-only peers, explicitly returns `selectedVoiceTransport = null` (`isVoiceReady = false`)
     *    and selects `GATT_CLIENT` only for non-voice signaling/capabilities.
     * 4. Applies [selectionHysteresisMs] stability hold unless connectivity state changed.
     */
    fun selectTransportForPeer(
        peerAddress: String,
        requireVoice: Boolean = true,
    ): TransportSelectionDecision {
        val now = clockMs()
        val hw = _state.value.hardwareProfile
        val peer = peerCapabilitiesMap[peerAddress]
        val existingRfcomm = classicRfcommTransport.connectionManager.state.value.connectedPeers.values
            .firstOrNull { it.bluetoothAddress.equals(peerAddress, ignoreCase = true) }
        val existingGatt = bleGattTransport.connectedSessions.value[peerAddress]

        // 1. Preserve an existing stable RFCOMM voice link
        if (existingRfcomm != null) {
            return recordDecision(
                TransportSelectionDecision(
                    peerAddress = peerAddress,
                    peerName = existingRfcomm.displayName,
                    peerMode = peer?.deviceMode ?: BluetoothDeviceMode.CLASSIC_ONLY,
                    selectedVoiceTransport = BluetoothTechnology.RFCOMM,
                    selectedSignalingTransport = if (existingGatt != null) BluetoothTechnology.GATT_CLIENT else BluetoothTechnology.RFCOMM,
                    isVoiceReady = true,
                    reason = "Lien Bluetooth Classic RFCOMM déjà établi et stable — conservé prioritairement",
                    decidedAtMs = now,
                ),
            )
        }

        // 2. Hysteresis check to avoid rapid transport flapping when state hasn't changed
        val prev = lastDecisionByPeer[peerAddress]
        if (prev != null &&
            (now - prev.decidedAtMs) < selectionHysteresisMs &&
            prev.peerMode == (peer?.deviceMode ?: BluetoothDeviceMode.UNKNOWN)
        ) {
            return prev
        }

        val localClassicReady = hw.isClassicSupported && hw.adapterState == AdapterRadioState.ON
        val localBleReady = hw.isBleSupported && hw.adapterState == AdapterRadioState.ON
        val peerMode = peer?.deviceMode ?: BluetoothDeviceMode.UNKNOWN
        val peerClassic = peer?.supportsClassicRfcomm ?: true // Unknown bonded/manual MAC defaults to trying Classic
        val peerBleGatt = peer?.supportsGatt == true || peer?.supportsBle == true

        val decision = when {
            // Dual-mode or Classic peer + Local Classic available => RFCOMM for voice, optional BLE GATT for signaling
            localClassicReady && peerClassic && peerMode != BluetoothDeviceMode.BLE_ONLY -> {
                val sigTransport = if (localBleReady && peerBleGatt) BluetoothTechnology.GATT_CLIENT else BluetoothTechnology.RFCOMM
                val reason = if (peerMode == BluetoothDeviceMode.DUAL_MODE) {
                    "Appareil Dual Mode détecté : RFCOMM sélectionné pour la voix Opus E2EE, BLE GATT disponible pour la signalisation"
                } else {
                    "Bluetooth Classic RFCOMM sélectionné pour transport vocal temps réel et Mesh E2EE"
                }
                TransportSelectionDecision(
                    peerAddress = peerAddress,
                    peerName = peer?.name,
                    peerMode = peerMode,
                    selectedVoiceTransport = BluetoothTechnology.RFCOMM,
                    selectedSignalingTransport = sigTransport,
                    isVoiceReady = true,
                    reason = reason,
                    decidedAtMs = now,
                )
            }

            // BLE-only peer (or local Classic unavailable) => NEVER claim voice ready!
            localBleReady && peerBleGatt -> {
                val reason = if (requireVoice) {
                    "Appareil BLE uniquement : signalisation GATT possible, mais appel vocal impossible sans Bluetooth Classic RFCOMM"
                } else {
                    "BLE GATT sélectionné pour la découverte de capacités et la signalisation uniquement"
                }
                TransportSelectionDecision(
                    peerAddress = peerAddress,
                    peerName = peer?.name,
                    peerMode = peerMode,
                    selectedVoiceTransport = null,
                    selectedSignalingTransport = BluetoothTechnology.GATT_CLIENT,
                    isVoiceReady = false,
                    reason = reason,
                    decidedAtMs = now,
                )
            }

            else -> {
                TransportSelectionDecision(
                    peerAddress = peerAddress,
                    peerName = peer?.name,
                    peerMode = peerMode,
                    selectedVoiceTransport = null,
                    selectedSignalingTransport = null,
                    isVoiceReady = false,
                    reason = "Aucun transport Bluetooth compatible actif ou disponible pour cet appareil",
                    decidedAtMs = now,
                )
            }
        }

        return recordDecision(decision)
    }

    /**
     * Registers or updates capability information for a peer (used by BLE, Classic, or tests).
     */
    fun mergePeerCapability(capability: BluetoothDeviceCapabilities) {
                peerCapabilitiesMap.compute(capability.address) { _, existing ->
                    existing?.mergeWith(capability) ?: capability
                }
    }

    private fun recordDecision(decision: TransportSelectionDecision): TransportSelectionDecision {
        val previous = lastDecisionByPeer.put(decision.peerAddress, decision)
        val changed = previous == null ||
            previous.selectedVoiceTransport != decision.selectedVoiceTransport ||
            previous.selectedSignalingTransport != decision.selectedSignalingTransport ||
            previous.isVoiceReady != decision.isVoiceReady
        if (changed) {
            synchronized(historyLock) {
                if (historyBuffer.size >= MAX_SELECTION_HISTORY) {
                    historyBuffer.removeFirst()
                }
                historyBuffer.addLast(decision)
            }
            logger.i(
                TAG,
                "Transport selection [${decision.peerAddress}]: voice=${decision.selectedVoiceTransport?.shortLabel ?: "NONE"}, " +
                    "sig=${decision.selectedSignalingTransport?.shortLabel ?: "NONE"} — ${decision.reason}",
            )
            refreshHardwareAndSnapshot()
        }
        return decision
    }

    private fun buildSnapshot(): BluetoothTransportManagerState {
        val rfcommState = classicRfcommTransport.runtimeState.value
        val bleAdvState = bleAdvertisingTransport.runtimeState.value
        val gattState = bleGattTransport.runtimeState.value

        val hw = hardwareInspector.inspect(
            activeRfcommPeerCount = rfcommState.connectedPeerCount,
            activeGattPeerCount = gattState.connectedPeerCount,
            isBleAdvertisingActive = bleAdvertisingTransport.isAdvertising.value,
            lastRfcommError = rfcommState.lastError,
            lastBleError = bleAdvState.lastError,
            lastGattError = gattState.lastError,
        )

        val historyCopy = synchronized(historyLock) { historyBuffer.toList().reversed() }

        return BluetoothTransportManagerState(
            hardwareProfile = hw,
            transportStates = linkedMapOf(
                BluetoothTechnology.RFCOMM to rfcommState,
                BluetoothTechnology.BLE_ADVERTISING to bleAdvState,
                BluetoothTechnology.GATT_CLIENT to gattState,
            ),
            peerCapabilities = peerCapabilitiesMap.toMap(),
            activeVoiceLinkCount = rfcommState.connectedPeerCount,
            activeSignalingOnlyLinkCount = gattState.connectedPeerCount,
            selectionHistory = historyCopy,
        )
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        scope.cancel()
        bleAdvertisingTransport.close()
        bleGattTransport.close()
        classicRfcommTransport.close()
    }

    companion object {
        private const val TAG = "BtTransportManager"
        private const val MAX_SELECTION_HISTORY = 30
    }
}
