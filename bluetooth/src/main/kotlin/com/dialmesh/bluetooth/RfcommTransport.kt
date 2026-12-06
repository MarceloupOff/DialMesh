package com.dialmesh.bluetooth

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/**
 * Bonding state of a Bluetooth Classic device (mirrors Android `BluetoothDevice.BOND_*` without
 * requiring Android framework classes in pure JVM unit tests).
 */
enum class PeerBondState {
    NONE,
    BONDING,
    BONDED,
}

/**
 * Adapter radio state (mirrors Android `BluetoothAdapter.STATE_*`).
 */
enum class AdapterRadioState {
    OFF,
    TURNING_ON,
    ON,
    TURNING_OFF,
    UNAVAILABLE,
}

/**
 * Metadata of a paired or discovered Bluetooth Classic device.
 */
data class BluetoothDeviceInfo(
    val address: String,
    val name: String?,
    val bondState: PeerBondState,
    val rssiDbm: Int? = null,
    val lastSeenMs: Long = 0L,
)

/**
 * Events emitted by the underlying Bluetooth adapter & broadcast receivers.
 */
sealed interface BluetoothAdapterEvent {
    data object DiscoveryStarted : BluetoothAdapterEvent
    data object DiscoveryFinished : BluetoothAdapterEvent
    data class DeviceFound(val device: BluetoothDeviceInfo) : BluetoothAdapterEvent
    data class BondStateChanged(
        val address: String,
        val previousState: PeerBondState,
        val newState: PeerBondState,
    ) : BluetoothAdapterEvent
    data class AdapterStateChanged(val state: AdapterRadioState) : BluetoothAdapterEvent
}

/**
 * Represents a connected (or connecting) Bluetooth Classic RFCOMM peer socket.
 */
interface RfcommPeerSocket : Closeable {
    val remoteAddress: String
    val remoteName: String?
    val isConnected: Boolean
    val inputStream: InputStream
    val outputStream: OutputStream

    /**
     * Blocking connect call. On Android `BluetoothSocket`, `cancelDiscovery()` MUST be invoked
     * before calling `connect()`. No-op if already connected (e.g. accepted from server socket).
     */
    @Throws(IOException::class)
    fun connect()
}

/**
 * Represents a listening Bluetooth Classic RFCOMM server socket registered in SDP.
 */
interface RfcommServerSocket : Closeable {
    /**
     * Blocks until an incoming RFCOMM connection is established or the server socket is closed.
     */
    @Throws(IOException::class)
    fun accept(timeoutMs: Int = -1): RfcommPeerSocket
}

/**
 * Transport abstraction wrapping Android's Bluetooth Classic RFCOMM APIs in production
 * (`AndroidRfcommTransport`) and deterministic piped streams in unit tests (`SimulatedRfcommNetwork`).
 */
interface RfcommTransport : Closeable {
    val isSupported: Boolean
    val isEnabled: Boolean
    val localAddressHint: String?
    val adapterState: StateFlow<AdapterRadioState>
    val isDiscovering: StateFlow<Boolean>
    val events: Flow<BluetoothAdapterEvent>

    /**
     * Returns currently paired (`BOND_BONDED`) Bluetooth Classic devices.
     */
    fun getBondedDevices(): List<BluetoothDeviceInfo>

    /**
     * Starts Bluetooth Classic inquiry scan (`startDiscovery()`).
     * Returns true if discovery was initiated.
     */
    fun startDiscovery(): Boolean

    /**
     * Cancels active inquiry scan (`cancelDiscovery()`).
     * MUST always be called before initiating an outgoing RFCOMM `connect()`.
     */
    fun cancelDiscovery(): Boolean

    /**
     * Opens an encrypted, authenticated RFCOMM server socket registered in SDP.
     */
    @Throws(IOException::class)
    fun listenRfcomm(serviceName: String, uuid: UUID): RfcommServerSocket

    /**
     * Creates an outgoing encrypted, authenticated RFCOMM client socket to `address` and `uuid`.
     * Caller must invoke [cancelDiscovery] and then [RfcommPeerSocket.connect].
     */
    @Throws(IOException::class)
    fun createClientSocket(address: String, uuid: UUID): RfcommPeerSocket
}

/**
 * Safely closes any [Closeable] without throwing or leaking exceptions.
 */
fun Closeable?.closeQuietly() {
    if (this == null) return
    try {
        close()
    } catch (_: Throwable) {
        // Ignored intentionally during teardown
    }
}
