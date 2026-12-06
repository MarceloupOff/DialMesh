package com.dialmesh.bluetooth

import kotlinx.coroutines.flow.StateFlow
import java.io.Closeable

/**
 * Runtime status of an individual DialMesh Bluetooth transport implementation.
 */
data class TransportRuntimeState(
    val technology: BluetoothTechnology,
    val status: TechnologyStatus = TechnologyStatus.AVAILABLE,
    val isActive: Boolean = false,
    val connectedPeerCount: Int = 0,
    val lastError: String? = null,
    val detail: String = "",
)

/**
 * Common abstraction implemented by all DialMesh Bluetooth transports:
 * - [ClassicRfcommTransport] (primary realtime voice + Mesh data)
 * - [BleAdvertisingTransport] (low-power DialMesh node discovery & presence)
 * - [BleGattTransport] (non-voice control signaling & capability exchange)
 */
interface BluetoothTransport : Closeable {
    val transportType: BluetoothTechnology
    val supportsRealtimeVoice: Boolean
    val supportsDiscovery: Boolean
    val supportsControlSignaling: Boolean
    val runtimeState: StateFlow<TransportRuntimeState>

    fun start(): Boolean
    fun stop()
}

/**
 * Recorded transport selection decision made by [BluetoothTransportManager] for a given peer.
 */
data class TransportSelectionDecision(
    val peerAddress: String,
    val peerName: String?,
    val peerMode: BluetoothDeviceMode,
    val selectedVoiceTransport: BluetoothTechnology?,
    val selectedSignalingTransport: BluetoothTechnology?,
    val isVoiceReady: Boolean,
    val reason: String,
    val decidedAtMs: Long,
)

/**
 * [BluetoothTransport] adapter wrapping the proven, production-verified [BluetoothConnectionManager]
 * (Bluetooth Classic BR/EDR RFCOMM) without altering its socket or HELLO confirmation semantics.
 */
class ClassicRfcommTransport(
    val connectionManager: BluetoothConnectionManager,
    val rawTransport: RfcommTransport,
) : BluetoothTransport {
    override val transportType: BluetoothTechnology = BluetoothTechnology.RFCOMM
    override val supportsRealtimeVoice: Boolean = true
    override val supportsDiscovery: Boolean = true
    override val supportsControlSignaling: Boolean = true

    override val runtimeState: StateFlow<TransportRuntimeState>
        get() = _runtimeState

    private val _runtimeState = kotlinx.coroutines.flow.MutableStateFlow(buildState())

    fun refreshState(lastError: String? = null): TransportRuntimeState {
        val next = buildState(lastError)
        _runtimeState.value = next
        return next
    }

    private fun buildState(lastError: String? = null): TransportRuntimeState {
        val snap = connectionManager.state.value
        val connectedCount = snap.connectedPeers.size
        val status = when {
            !rawTransport.isSupported -> TechnologyStatus.UNSUPPORTED
            snap.adapterState != AdapterRadioState.ON -> TechnologyStatus.DISABLED
            lastError != null && connectedCount == 0 -> TechnologyStatus.ERROR
            connectedCount > 0 -> TechnologyStatus.CONNECTED
            else -> TechnologyStatus.AVAILABLE
        }
        val detail = when (status) {
            TechnologyStatus.CONNECTED -> "$connectedCount lien(s) RFCOMM actif(s)"
            TechnologyStatus.AVAILABLE -> if (snap.isListeningServer) "Serveur RFCOMM en écoute" else "RFCOMM prêt"
            TechnologyStatus.DISABLED -> "Radio Bluetooth désactivée"
            TechnologyStatus.UNSUPPORTED -> "Bluetooth Classic indisponible"
            TechnologyStatus.ERROR -> lastError ?: "Erreur RFCOMM"
            TechnologyStatus.PERMISSION_MISSING -> "Permission BLUETOOTH_CONNECT manquante"
        }
        return TransportRuntimeState(
            technology = BluetoothTechnology.RFCOMM,
            status = status,
            isActive = snap.isListeningServer || connectedCount > 0 || snap.isDiscovering,
            connectedPeerCount = connectedCount,
            lastError = lastError,
            detail = detail,
        )
    }

    override fun start(): Boolean {
        val ok = connectionManager.startServer()
        refreshState(if (ok) null else "Impossible de démarrer le serveur RFCOMM")
        return ok
    }

    override fun stop() {
        connectionManager.stopDiscovery()
        connectionManager.stopServer()
        refreshState()
    }

    override fun close() {
        // Lifecycle of connectionManager is owned by the application container; do not double-close here.
    }
}
