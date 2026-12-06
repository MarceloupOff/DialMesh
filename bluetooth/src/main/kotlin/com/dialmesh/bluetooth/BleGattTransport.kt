package com.dialmesh.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.dialmesh.diagnostics.DialMeshLogger
import com.dialmesh.diagnostics.NoOpLogger
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Active BLE GATT session metadata.
 *
 * CRITICAL GUARANTEE: [isSignalingOnly] is ALWAYS `true`. A BLE GATT connection NEVER implies
 * that a realtime voice call channel is established (voice requires Classic RFCOMM).
 */
data class GattPeerSession(
    val address: String,
    val remoteName: String?,
    val isInboundClient: Boolean,
    val discoveredCapabilitiesMask: Int = BluetoothCapabilityFlags.BLE_GATT,
    val remoteIdentitySummary: String? = null,
    val remoteStatusSummary: String? = null,
    val mtu: Int = 23,
    val connectedAtMs: Long,
    val isSignalingOnly: Boolean = true,
)

/**
 * Inbound control/signaling message exchanged over BLE GATT.
 */
data class GattSignalingMessage(
    val peerAddress: String,
    val characteristicUuid: UUID,
    val payload: ByteArray,
    val receivedAtMs: Long,
)

/**
 * Modular BLE GATT Client + Server transport for DialMesh capability exchange, node status,
 * and non-voice control signaling.
 */
interface BleGattTransport : BluetoothTransport {
    val isServerRunning: StateFlow<Boolean>
    val connectedSessions: StateFlow<Map<String, GattPeerSession>>
    val inboundSignaling: Flow<GattSignalingMessage>

    fun updateLocalPublicMetadata(
        identitySummary: String,
        capabilityFlags: Int,
        statusSummary: String,
    )

    fun startGattServer(): Boolean
    fun stopGattServer()
    fun connectClient(address: String): Boolean
    fun disconnectClient(address: String)
    fun sendSignaling(address: String, payload: ByteArray): Boolean
}

/**
 * Production Android BLE GATT Server + Client implementation using [BluetoothGattServer] and
 * [BluetoothDevice.connectGatt] (`TRANSPORT_LE`).
 *
 * Exposes versioned DialMesh GATT Service ([BluetoothConstants.BLE_SERVICE_UUID]) with 4 characteristics:
 * - Identity (READ, public non-sensitive summary only)
 * - Capabilities (READ, 2-byte bitmask)
 * - Signaling (WRITE / NOTIFY, non-voice control packets <= 512 bytes)
 * - Status (READ / NOTIFY, relay & link availability)
 */
class AndroidBleGattTransport(
    context: Context,
    private val permissionChecker: BluetoothPermissionChecker = BluetoothPermissionChecker(context),
    private val logger: DialMeshLogger = NoOpLogger,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : BleGattTransport {

    private val appContext = context.applicationContext
    private val packageManager = appContext.packageManager
    private val bluetoothManager = appContext.getSystemService(BluetoothManager::class.java)
    private val adapter: BluetoothAdapter? = bluetoothManager?.adapter

    private val closed = AtomicBoolean(false)
    private var gattServer: BluetoothGattServer? = null
    private var statusCharacteristicRef: BluetoothGattCharacteristic? = null
    private var signalingCharacteristicRef: BluetoothGattCharacteristic? = null

    private val clientConnections = ConcurrentHashMap<String, BluetoothGatt>()
    private val sessionsMap = ConcurrentHashMap<String, GattPeerSession>()
    private val subscribedDevices = ConcurrentHashMap<String, BluetoothDevice>()

    @Volatile
    private var localIdentityBytes: ByteArray = "DialMesh-v2".toByteArray(StandardCharsets.UTF_8)

    @Volatile
    private var localCapabilitiesBytes: ByteArray = encodeCapabilityMask(BluetoothCapabilityFlags.CLASSIC_RFCOMM or BluetoothCapabilityFlags.BLE_GATT)

    @Volatile
    private var localStatusBytes: ByteArray = "READY".toByteArray(StandardCharsets.UTF_8)

    private val _isServerRunning = MutableStateFlow(false)
    override val isServerRunning: StateFlow<Boolean> = _isServerRunning.asStateFlow()

    private val _connectedSessions = MutableStateFlow<Map<String, GattPeerSession>>(emptyMap())
    override val connectedSessions: StateFlow<Map<String, GattPeerSession>> = _connectedSessions.asStateFlow()

    private val _inboundSignaling = MutableSharedFlow<GattSignalingMessage>(
        replay = 0,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val inboundSignaling: Flow<GattSignalingMessage> = _inboundSignaling.asSharedFlow()

    private val _runtimeState = MutableStateFlow(
        TransportRuntimeState(
            technology = BluetoothTechnology.GATT_CLIENT,
            status = evaluateStatus(),
            detail = "GATT DialMesh prêt",
        ),
    )
    override val runtimeState: StateFlow<TransportRuntimeState> = _runtimeState.asStateFlow()

    override val transportType: BluetoothTechnology = BluetoothTechnology.GATT_CLIENT
    override val supportsRealtimeVoice: Boolean = false
    override val supportsDiscovery: Boolean = false
    override val supportsControlSignaling: Boolean = true

    private val serverCallback = object : BluetoothGattServerCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            val addr = device.address ?: return
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                val safeName = if (permissionChecker.hasConnectPermission()) runCatching { device.name }.getOrNull() else null
                sessionsMap[addr] = GattPeerSession(
                    address = addr,
                    remoteName = safeName,
                    isInboundClient = true,
                    connectedAtMs = clockMs(),
                )
                publishSessions()
                logger.i(TAG, "BLE GATT server peer connected (signaling only): $addr")
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                sessionsMap.remove(addr)
                subscribedDevices.remove(addr)
                publishSessions()
            }
        }

        @SuppressLint("MissingPermission")
        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic,
        ) {
            val server = gattServer ?: return
            if (!permissionChecker.hasConnectPermission()) return
            val fullValue = when (characteristic.uuid) {
                BluetoothConstants.GATT_CHAR_IDENTITY_UUID -> localIdentityBytes
                BluetoothConstants.GATT_CHAR_CAPABILITIES_UUID -> localCapabilitiesBytes
                BluetoothConstants.GATT_CHAR_STATUS_UUID -> localStatusBytes
                else -> {
                    server.sendResponse(device, requestId, BluetoothGatt.GATT_READ_NOT_PERMITTED, offset, null)
                    return
                }
            }
            val slice = if (offset >= fullValue.size) ByteArray(0) else fullValue.copyOfRange(offset, fullValue.size)
            server.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice)
        }

        @SuppressLint("MissingPermission")
        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            val server = gattServer ?: return
            if (!permissionChecker.hasConnectPermission()) return
            if (characteristic.uuid == BluetoothConstants.GATT_CHAR_SIGNALING_UUID && value != null && value.size <= MAX_GATT_SIGNALING_BYTES) {
                _inboundSignaling.tryEmit(
                    GattSignalingMessage(
                        peerAddress = device.address,
                        characteristicUuid = characteristic.uuid,
                        payload = value.copyOf(),
                        receivedAtMs = clockMs(),
                    ),
                )
                if (responseNeeded) {
                    server.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null)
                }
            } else if (responseNeeded) {
                server.sendResponse(device, requestId, BluetoothGatt.GATT_INVALID_ATTRIBUTE_LENGTH, offset, null)
            }
        }

        @SuppressLint("MissingPermission")
        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            val server = gattServer ?: return
            if (!permissionChecker.hasConnectPermission()) return
            if (descriptor.uuid == BluetoothConstants.GATT_CCCD_UUID) {
                val enable = value != null && value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                if (enable) {
                    subscribedDevices[device.address] = device
                } else {
                    subscribedDevices.remove(device.address)
                }
                if (responseNeeded) {
                    server.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null)
                }
            } else if (responseNeeded) {
                server.sendResponse(device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, offset, null)
            }
        }
    }

    override fun updateLocalPublicMetadata(
        identitySummary: String,
        capabilityFlags: Int,
        statusSummary: String,
    ) {
        localIdentityBytes = identitySummary.take(64).toByteArray(StandardCharsets.UTF_8)
        localCapabilitiesBytes = encodeCapabilityMask(capabilityFlags)
        localStatusBytes = statusSummary.take(64).toByteArray(StandardCharsets.UTF_8)
        notifySubscribedStatus()
    }

    @SuppressLint("MissingPermission")
    override fun startGattServer(): Boolean {
        if (closed.get() || !hasBleHardware()) {
            publishRuntime(TechnologyStatus.UNSUPPORTED, "GATT Server indisponible")
            return false
        }
        if (!permissionChecker.hasConnectPermission()) {
            publishRuntime(TechnologyStatus.PERMISSION_MISSING, "Permission BLUETOOTH_CONNECT manquante")
            return false
        }
        if (adapter?.isEnabled != true) {
            publishRuntime(TechnologyStatus.DISABLED, "Radio Bluetooth désactivée")
            return false
        }
        if (_isServerRunning.value && gattServer != null) return true

        val manager = bluetoothManager ?: return false
        return try {
            val server = manager.openGattServer(appContext, serverCallback) ?: run {
                publishRuntime(TechnologyStatus.ERROR, "Impossible d'ouvrir BluetoothGattServer")
                return false
            }
            val service = BluetoothGattService(
                BluetoothConstants.BLE_SERVICE_UUID,
                BluetoothGattService.SERVICE_TYPE_PRIMARY,
            )

            val identityChar = BluetoothGattCharacteristic(
                BluetoothConstants.GATT_CHAR_IDENTITY_UUID,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ,
            )
            val capabilitiesChar = BluetoothGattCharacteristic(
                BluetoothConstants.GATT_CHAR_CAPABILITIES_UUID,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ,
            )
            val signalingChar = BluetoothGattCharacteristic(
                BluetoothConstants.GATT_CHAR_SIGNALING_UUID,
                BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                BluetoothGattCharacteristic.PERMISSION_WRITE,
            ).apply {
                addDescriptor(
                    BluetoothGattDescriptor(
                        BluetoothConstants.GATT_CCCD_UUID,
                        BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
                    ),
                )
            }
            val statusChar = BluetoothGattCharacteristic(
                BluetoothConstants.GATT_CHAR_STATUS_UUID,
                BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                BluetoothGattCharacteristic.PERMISSION_READ,
            ).apply {
                addDescriptor(
                    BluetoothGattDescriptor(
                        BluetoothConstants.GATT_CCCD_UUID,
                        BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
                    ),
                )
            }

            service.addCharacteristic(identityChar)
            service.addCharacteristic(capabilitiesChar)
            service.addCharacteristic(signalingChar)
            service.addCharacteristic(statusChar)
            server.addService(service)

            gattServer = server
            signalingCharacteristicRef = signalingChar
            statusCharacteristicRef = statusChar
            _isServerRunning.value = true
            publishRuntime(evaluateStatus(), "Service GATT DialMesh actif")
            logger.i(TAG, "BLE GATT server started with DialMesh v2 service")
            true
        } catch (t: Throwable) {
            val msg = "Erreur GATT Server: ${t.message}"
            publishRuntime(TechnologyStatus.ERROR, msg, lastError = msg)
            logger.w(TAG, msg, t)
            false
        }
    }

    @SuppressLint("MissingPermission")
    override fun stopGattServer() {
        val server = gattServer
        gattServer = null
        statusCharacteristicRef = null
        signalingCharacteristicRef = null
        _isServerRunning.value = false
        subscribedDevices.clear()
        if (server != null && permissionChecker.hasConnectPermission()) {
            runCatching { server.close() }
        }
        publishRuntime(evaluateStatus(), "GATT Server arrêté")
    }

    @SuppressLint("MissingPermission")
    override fun connectClient(address: String): Boolean {
        if (closed.get() || !hasBleHardware()) return false
        if (!permissionChecker.hasConnectPermission()) {
            publishRuntime(TechnologyStatus.PERMISSION_MISSING, "Permission BLUETOOTH_CONNECT manquante")
            return false
        }
        val currentAdapter = adapter
        if (currentAdapter == null || !currentAdapter.isEnabled) {
            publishRuntime(TechnologyStatus.DISABLED, "Radio Bluetooth désactivée")
            return false
        }
        if (clientConnections.containsKey(address)) return true

        val device = runCatching { currentAdapter.getRemoteDevice(address) }.getOrNull() ?: return false
        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    cleanupClient(address, gatt, "Erreur GATT client (status=$status)")
                    return
                }
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    val safeName = if (permissionChecker.hasConnectPermission()) runCatching { device.name }.getOrNull() else null
                    sessionsMap[address] = GattPeerSession(
                        address = address,
                        remoteName = safeName,
                        isInboundClient = false,
                        connectedAtMs = clockMs(),
                    )
                    publishSessions()
                    runCatching { gatt.requestMtu(247) }
                    runCatching { gatt.discoverServices() }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    cleanupClient(address, gatt, null)
                }
            }

            override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    sessionsMap.computeIfPresent(address) { _, old -> old.copy(mtu = mtu) }
                    publishSessions()
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) return
                val service = gatt.getService(BluetoothConstants.BLE_SERVICE_UUID) ?: return
                val capChar = service.getCharacteristic(BluetoothConstants.GATT_CHAR_CAPABILITIES_UUID)
                if (capChar != null) {
                    runCatching { gatt.readCharacteristic(capChar) }
                }
            }

            override fun onCharacteristicRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
                status: Int,
            ) {
                if (status != BluetoothGatt.GATT_SUCCESS) return
                when (characteristic.uuid) {
                    BluetoothConstants.GATT_CHAR_CAPABILITIES_UUID -> {
                        val mask = decodeCapabilityMask(value)
                        sessionsMap.computeIfPresent(address) { _, old ->
                            old.copy(discoveredCapabilitiesMask = mask)
                        }
                        publishSessions()
                        val idChar = gatt.getService(BluetoothConstants.BLE_SERVICE_UUID)
                            ?.getCharacteristic(BluetoothConstants.GATT_CHAR_IDENTITY_UUID)
                        if (idChar != null) {
                            runCatching { gatt.readCharacteristic(idChar) }
                        }
                    }

                    BluetoothConstants.GATT_CHAR_IDENTITY_UUID -> {
                        val summary = String(value, StandardCharsets.UTF_8).trim()
                        sessionsMap.computeIfPresent(address) { _, old ->
                            old.copy(remoteIdentitySummary = summary)
                        }
                        publishSessions()
                    }

                    BluetoothConstants.GATT_CHAR_STATUS_UUID -> {
                        val summary = String(value, StandardCharsets.UTF_8).trim()
                        sessionsMap.computeIfPresent(address) { _, old ->
                            old.copy(remoteStatusSummary = summary)
                        }
                        publishSessions()
                    }
                }
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray,
            ) {
                _inboundSignaling.tryEmit(
                    GattSignalingMessage(
                        peerAddress = address,
                        characteristicUuid = characteristic.uuid,
                        payload = value.copyOf(),
                        receivedAtMs = clockMs(),
                    ),
                )
            }
        }

        return try {
            val gatt = device.connectGatt(appContext, false, callback, BluetoothDevice.TRANSPORT_LE)
            if (gatt != null) {
                clientConnections[address] = gatt
                true
            } else {
                false
            }
        } catch (t: Throwable) {
            logger.w(TAG, "GATT client connect failed for $address: ${t.message}", t)
            false
        }
    }

    @SuppressLint("MissingPermission")
    override fun disconnectClient(address: String) {
        val gatt = clientConnections.remove(address)
        sessionsMap.remove(address)
        if (gatt != null && permissionChecker.hasConnectPermission()) {
            runCatching { gatt.disconnect() }
            runCatching { gatt.close() }
        }
        publishSessions()
    }

    @SuppressLint("MissingPermission")
    override fun sendSignaling(address: String, payload: ByteArray): Boolean {
        if (payload.isEmpty() || payload.size > MAX_GATT_SIGNALING_BYTES) return false
        if (!permissionChecker.hasConnectPermission()) return false
        val gatt = clientConnections[address] ?: return false
        val char = gatt.getService(BluetoothConstants.BLE_SERVICE_UUID)
            ?.getCharacteristic(BluetoothConstants.GATT_CHAR_SIGNALING_UUID)
            ?: return false

        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                gatt.writeCharacteristic(
                    char,
                    payload,
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT,
                ) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run {
                    char.value = payload
                    char.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    gatt.writeCharacteristic(char)
                }
            }
        }.getOrDefault(false)
    }

    override fun start(): Boolean = startGattServer()

    override fun stop() {
        clientConnections.keys.toList().forEach { disconnectClient(it) }
        stopGattServer()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        stop()
    }

    @SuppressLint("MissingPermission")
    private fun cleanupClient(address: String, gatt: BluetoothGatt, error: String?) {
        clientConnections.remove(address)
        sessionsMap.remove(address)
        if (permissionChecker.hasConnectPermission()) {
            runCatching { gatt.close() }
        }
        publishSessions(lastError = error)
    }

    @SuppressLint("MissingPermission")
    private fun notifySubscribedStatus() {
        val server = gattServer ?: return
        val char = statusCharacteristicRef ?: return
        if (!permissionChecker.hasConnectPermission()) return
        subscribedDevices.values.forEach { device ->
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    server.notifyCharacteristicChanged(device, char, false, localStatusBytes)
                } else {
                    @Suppress("DEPRECATION")
                    run {
                        char.value = localStatusBytes
                        server.notifyCharacteristicChanged(device, char, false)
                    }
                }
            }
        }
    }

    private fun hasBleHardware(): Boolean =
        packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) && adapter != null

    private fun evaluateStatus(): TechnologyStatus = when {
        !hasBleHardware() -> TechnologyStatus.UNSUPPORTED
        !permissionChecker.hasConnectPermission() -> TechnologyStatus.PERMISSION_MISSING
        adapter?.isEnabled != true -> TechnologyStatus.DISABLED
        sessionsMap.isNotEmpty() -> TechnologyStatus.CONNECTED
        else -> TechnologyStatus.AVAILABLE
    }

    private fun publishSessions(lastError: String? = null) {
        val snapshot = sessionsMap.toMap()
        _connectedSessions.value = snapshot
        val status = if (lastError != null && snapshot.isEmpty()) TechnologyStatus.ERROR else evaluateStatus()
        val detail = when (status) {
            TechnologyStatus.CONNECTED -> "${snapshot.size} session(s) GATT (signalisation uniquement)"
            TechnologyStatus.AVAILABLE -> if (_isServerRunning.value) "GATT Server actif" else "GATT prêt"
            else -> lastError ?: status.frenchLabel
        }
        publishRuntime(status, detail, lastError)
    }

    private fun publishRuntime(status: TechnologyStatus, detail: String, lastError: String? = null) {
        _runtimeState.value = TransportRuntimeState(
            technology = BluetoothTechnology.GATT_CLIENT,
            status = status,
            isActive = _isServerRunning.value || sessionsMap.isNotEmpty(),
            connectedPeerCount = sessionsMap.size,
            lastError = lastError,
            detail = detail,
        )
    }

    companion object {
        private const val TAG = "BleGattTransport"
        const val MAX_GATT_SIGNALING_BYTES: Int = 512

        fun encodeCapabilityMask(mask: Int): ByteArray = byteArrayOf(
            ((mask shr 8) and 0xFF).toByte(),
            (mask and 0xFF).toByte(),
        )

        fun decodeCapabilityMask(bytes: ByteArray): Int {
            if (bytes.size < 2) return BluetoothCapabilityFlags.BLE_GATT
            return ((bytes[0].toInt() and 0xFF) shl 8) or (bytes[1].toInt() and 0xFF)
        }
    }
}

/**
 * Deterministic in-memory [BleGattTransport] for JVM unit tests.
 */
class SimulatedBleGattTransport(
    private val supported: Boolean = true,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : BleGattTransport {

    private val _isServerRunning = MutableStateFlow(false)
    override val isServerRunning: StateFlow<Boolean> = _isServerRunning.asStateFlow()

    private val _connectedSessions = MutableStateFlow<Map<String, GattPeerSession>>(emptyMap())
    override val connectedSessions: StateFlow<Map<String, GattPeerSession>> = _connectedSessions.asStateFlow()

    private val _inboundSignaling = MutableSharedFlow<GattSignalingMessage>(
        replay = 0,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val inboundSignaling: Flow<GattSignalingMessage> = _inboundSignaling.asSharedFlow()

    private val _runtimeState = MutableStateFlow(
        TransportRuntimeState(
            technology = BluetoothTechnology.GATT_CLIENT,
            status = if (supported) TechnologyStatus.AVAILABLE else TechnologyStatus.UNSUPPORTED,
            detail = if (supported) "GATT simulé prêt" else "GATT non supporté",
        ),
    )
    override val runtimeState: StateFlow<TransportRuntimeState> = _runtimeState.asStateFlow()

    override val transportType: BluetoothTechnology = BluetoothTechnology.GATT_CLIENT
    override val supportsRealtimeVoice: Boolean = false
    override val supportsDiscovery: Boolean = false
    override val supportsControlSignaling: Boolean = true

    val sentSignalingPayloads = mutableListOf<Pair<String, ByteArray>>()
    private val remoteCapabilitiesRegistry = ConcurrentHashMap<String, Int>()

    fun registerSimulatedRemoteCapabilities(address: String, capabilityMask: Int) {
        remoteCapabilitiesRegistry[address] = capabilityMask
    }

    override fun updateLocalPublicMetadata(identitySummary: String, capabilityFlags: Int, statusSummary: String) {
        // No-op in simulation
    }

    override fun startGattServer(): Boolean {
        if (!supported) return false
        _isServerRunning.value = true
        updateState()
        return true
    }

    override fun stopGattServer() {
        _isServerRunning.value = false
        updateState()
    }

    override fun connectClient(address: String): Boolean {
        if (!supported) return false
        val mask = remoteCapabilitiesRegistry[address] ?: BluetoothCapabilityFlags.BLE_GATT
        val updated = _connectedSessions.value.toMutableMap()
        updated[address] = GattPeerSession(
            address = address,
            remoteName = "GATT-$address",
            isInboundClient = false,
            discoveredCapabilitiesMask = mask,
            connectedAtMs = clockMs(),
            isSignalingOnly = true,
        )
        _connectedSessions.value = updated
        updateState()
        return true
    }

    override fun disconnectClient(address: String) {
        val updated = _connectedSessions.value.toMutableMap()
        updated.remove(address)
        _connectedSessions.value = updated
        updateState()
    }

    override fun sendSignaling(address: String, payload: ByteArray): Boolean {
        if (!_connectedSessions.value.containsKey(address)) return false
        sentSignalingPayloads += address to payload.copyOf()
        return true
    }

    override fun start(): Boolean = startGattServer()
    override fun stop() {
        _connectedSessions.value = emptyMap()
        stopGattServer()
    }

    override fun close() = stop()

    private fun updateState() {
        val count = _connectedSessions.value.size
        val status = when {
            !supported -> TechnologyStatus.UNSUPPORTED
            count > 0 -> TechnologyStatus.CONNECTED
            else -> TechnologyStatus.AVAILABLE
        }
        _runtimeState.value = TransportRuntimeState(
            technology = BluetoothTechnology.GATT_CLIENT,
            status = status,
            isActive = _isServerRunning.value || count > 0,
            connectedPeerCount = count,
            detail = if (count > 0) "$count session(s) GATT (signalisation uniquement)" else "GATT prêt",
        )
    }
}
