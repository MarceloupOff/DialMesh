package com.dialmesh.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.ParcelUuid
import com.dialmesh.diagnostics.DialMeshLogger
import com.dialmesh.diagnostics.NoOpLogger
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
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * BLE Advertising & Scanning transport for low-power DialMesh node discovery and capability sensing.
 *
 * Security & privacy guarantee:
 * - Only advertises the compact 8-byte non-sensitive [BleAdvertisementPayload] (version,
 *   capability bitmask, 4-byte public NodeId prefix, connection slot counts).
 * - NEVER advertises private keys, session keys, or audio data.
 */
interface BleAdvertisingTransport : BluetoothTransport {
    val isScanning: StateFlow<Boolean>
    val isAdvertising: StateFlow<Boolean>
    val discoveredPeers: StateFlow<Map<String, BluetoothDeviceCapabilities>>
    val discoveries: Flow<BluetoothDeviceCapabilities>

    fun updateAdvertisementPayload(payload: BleAdvertisementPayload)
    fun startAdvertising(payload: BleAdvertisementPayload): Boolean
    fun stopAdvertising()
    fun startBoundedScan(durationMs: Long = BluetoothConstants.DEFAULT_BLE_SCAN_DURATION_MS): Boolean
    fun stopScan()
}

/**
 * Production Android BLE Advertising & Scanning implementation with frequency rate-limiting,
 * Android permission checks, collision-safe bounded scans, and zero sensitive data leakage.
 */
class AndroidBleAdvertisingTransport(
    context: Context,
    private val permissionChecker: BluetoothPermissionChecker = BluetoothPermissionChecker(context),
    private val logger: DialMeshLogger = NoOpLogger,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : BleAdvertisingTransport {

    private val appContext = context.applicationContext
    private val packageManager = appContext.packageManager
    private val bluetoothManager = appContext.getSystemService(BluetoothManager::class.java)
    private val adapter: BluetoothAdapter? = bluetoothManager?.adapter

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var scanStopJob: Job? = null
    private val lastScanStartMs = AtomicLong(0L)
    private val closed = AtomicBoolean(false)

    private val peersMap = ConcurrentHashMap<String, BluetoothDeviceCapabilities>()
    private var latestPayload: BleAdvertisementPayload? = null

    private val _isScanning = MutableStateFlow(false)
    override val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _isAdvertising = MutableStateFlow(false)
    override val isAdvertising: StateFlow<Boolean> = _isAdvertising.asStateFlow()

    private val _discoveredPeers = MutableStateFlow<Map<String, BluetoothDeviceCapabilities>>(emptyMap())
    override val discoveredPeers: StateFlow<Map<String, BluetoothDeviceCapabilities>> = _discoveredPeers.asStateFlow()

    private val _discoveries = MutableSharedFlow<BluetoothDeviceCapabilities>(
        replay = 0,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val discoveries: Flow<BluetoothDeviceCapabilities> = _discoveries.asSharedFlow()

    private val _runtimeState = MutableStateFlow(
        TransportRuntimeState(
            technology = BluetoothTechnology.BLE_ADVERTISING,
            status = evaluateInitialStatus(),
            detail = "Découverte BLE prête",
        ),
    )
    override val runtimeState: StateFlow<TransportRuntimeState> = _runtimeState.asStateFlow()

    override val transportType: BluetoothTechnology = BluetoothTechnology.BLE_ADVERTISING
    override val supportsRealtimeVoice: Boolean = false
    override val supportsDiscovery: Boolean = true
    override val supportsControlSignaling: Boolean = false

    private val serviceParcelUuid = ParcelUuid(BluetoothConstants.BLE_SERVICE_UUID)

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            _isAdvertising.value = true
            publishRuntimeState(TechnologyStatus.AVAILABLE, "Annonce BLE DialMesh active")
            logger.i(TAG, "BLE advertising started (8B non-sensitive service data)")
        }

        override fun onStartFailure(errorCode: Int) {
            _isAdvertising.value = false
            val reason = "Échec annonce BLE (code=$errorCode)"
            publishRuntimeState(TechnologyStatus.ERROR, reason, lastError = reason)
            logger.w(TAG, reason)
        }
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            handleScanResult(result)
        }

        @SuppressLint("MissingPermission")
        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            results.forEach { handleScanResult(it) }
        }

        override fun onScanFailed(errorCode: Int) {
            _isScanning.value = false
            val reason = "Échec scan BLE (code=$errorCode)"
            publishRuntimeState(TechnologyStatus.ERROR, reason, lastError = reason)
            logger.w(TAG, reason)
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleScanResult(result: ScanResult) {
        val device = result.device ?: return
        val address = device.address ?: return
        val record = result.scanRecord
        val serviceData = record?.getServiceData(serviceParcelUuid)
        val decoded = serviceData?.let { BleAdvertisementPayload.decode(it) }

        val flags = decoded?.capabilityFlags ?: BluetoothCapabilityFlags.BLE_ADVERTISING
        val supportsClassic = BluetoothCapabilityFlags.has(flags, BluetoothCapabilityFlags.CLASSIC_RFCOMM)
        val supportsGatt = BluetoothCapabilityFlags.has(flags, BluetoothCapabilityFlags.BLE_GATT)
        val supportsRelay = BluetoothCapabilityFlags.has(flags, BluetoothCapabilityFlags.RELAY_AVAILABLE)
        val supportsLeAudio = BluetoothCapabilityFlags.has(flags, BluetoothCapabilityFlags.LE_AUDIO_SUPPORTED)
        val mode = if (supportsClassic) BluetoothDeviceMode.DUAL_MODE else BluetoothDeviceMode.BLE_ONLY

        val safeName = if (permissionChecker.hasConnectPermission()) {
            runCatching { device.name }.getOrNull() ?: record?.deviceName
        } else {
            record?.deviceName
        }

        val caps = BluetoothDeviceCapabilities(
            address = address,
            name = safeName,
            nodeIdPrefixHex = decoded?.nodeIdPrefixHex,
            deviceMode = mode,
            supportsClassicRfcomm = supportsClassic,
            supportsBle = true,
            supportsGatt = supportsGatt,
            supportsRelay = supportsRelay,
            supportsLeAudio = supportsLeAudio,
            isDialMeshNode = decoded != null || (record?.serviceUuids?.contains(serviceParcelUuid) == true),
            rssiDbm = result.rssi,
            lastSeenMs = clockMs(),
            discoveredVia = setOf(BluetoothTechnology.BLE_ADVERTISING),
        )

        val merged = peersMap.compute(address) { _, existing ->
            existing?.mergeWith(caps) ?: caps
        } ?: caps
        _discoveredPeers.value = peersMap.toMap()
        _discoveries.tryEmit(merged)
    }

    override fun updateAdvertisementPayload(payload: BleAdvertisementPayload) {
        val changed = latestPayload != payload
        latestPayload = payload
        if (changed && _isAdvertising.value) {
            stopAdvertising()
            startAdvertising(payload)
        }
    }

    @SuppressLint("MissingPermission")
    override fun startAdvertising(payload: BleAdvertisementPayload): Boolean {
        latestPayload = payload
        if (closed.get() || !hasBleHardware()) {
            publishRuntimeState(TechnologyStatus.UNSUPPORTED, "Matériel BLE non disponible")
            return false
        }
        if (!permissionChecker.hasAdvertisePermission()) {
            publishRuntimeState(TechnologyStatus.PERMISSION_MISSING, "Permission BLUETOOTH_ADVERTISE manquante")
            return false
        }
        val currentAdapter = adapter
        if (currentAdapter == null || !currentAdapter.isEnabled) {
            publishRuntimeState(TechnologyStatus.DISABLED, "Radio Bluetooth désactivée")
            return false
        }
        if (!runCatching { currentAdapter.isMultipleAdvertisementSupported }.getOrDefault(false)) {
            publishRuntimeState(TechnologyStatus.UNSUPPORTED, "Publicité BLE périphérique non supportée")
            return false
        }
        val advertiser: BluetoothLeAdvertiser = currentAdapter.bluetoothLeAdvertiser ?: run {
            publishRuntimeState(TechnologyStatus.UNSUPPORTED, "BluetoothLeAdvertiser indisponible")
            return false
        }

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .setTimeout(0)
            .build()

        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false) // Keep legacy 31-byte ADV PDU compact & collision-safe
            .addServiceUuid(serviceParcelUuid)
            .addServiceData(serviceParcelUuid, payload.encode())
            .build()

        return try {
            advertiser.startAdvertising(settings, data, advertiseCallback)
            true
        } catch (t: Throwable) {
            val msg = "Erreur démarrage BLE Advertising: ${t.message}"
            publishRuntimeState(TechnologyStatus.ERROR, msg, lastError = msg)
            logger.w(TAG, msg, t)
            false
        }
    }

    @SuppressLint("MissingPermission")
    override fun stopAdvertising() {
        val currentAdapter = adapter ?: return
        if (!_isAdvertising.value) return
        if (permissionChecker.hasAdvertisePermission()) {
            runCatching { currentAdapter.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback) }
        }
        _isAdvertising.value = false
        publishRuntimeState(evaluateInitialStatus(), "Annonce BLE arrêtée")
    }

    @SuppressLint("MissingPermission")
    override fun startBoundedScan(durationMs: Long): Boolean {
        if (closed.get() || !hasBleHardware()) {
            publishRuntimeState(TechnologyStatus.UNSUPPORTED, "Scan BLE indisponible")
            return false
        }
        if (!permissionChecker.hasScanPermission()) {
            publishRuntimeState(TechnologyStatus.PERMISSION_MISSING, "Permission BLUETOOTH_SCAN manquante")
            return false
        }
        val currentAdapter = adapter
        if (currentAdapter == null || !currentAdapter.isEnabled) {
            publishRuntimeState(TechnologyStatus.DISABLED, "Radio Bluetooth désactivée")
            return false
        }
        val now = clockMs()
        if (_isScanning.value || (now - lastScanStartMs.get() < BluetoothConstants.MIN_BLE_SCAN_INTERVAL_MS)) {
            logger.d(TAG, "BLE scan rate-limited or already active")
            return _isScanning.value
        }

        val scanner: BluetoothLeScanner = currentAdapter.bluetoothLeScanner ?: run {
            publishRuntimeState(TechnologyStatus.ERROR, "BluetoothLeScanner indisponible")
            return false
        }

        val filter = ScanFilter.Builder()
            .setServiceUuid(serviceParcelUuid)
            .build()

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .build()

        return try {
            scanner.startScan(listOf(filter), settings, scanCallback)
            lastScanStartMs.set(now)
            _isScanning.value = true
            publishRuntimeState(TechnologyStatus.AVAILABLE, "Scan BLE DialMesh actif")
            scanStopJob?.cancel()
            scanStopJob = scope.launch {
                delay(durationMs.coerceIn(2_000L, 20_000L))
                stopScan()
            }
            true
        } catch (t: Throwable) {
            val msg = "Erreur démarrage scan BLE: ${t.message}"
            publishRuntimeState(TechnologyStatus.ERROR, msg, lastError = msg)
            logger.w(TAG, msg, t)
            false
        }
    }

    @SuppressLint("MissingPermission")
    override fun stopScan() {
        scanStopJob?.cancel()
        scanStopJob = null
        if (!_isScanning.value) return
        if (permissionChecker.hasScanPermission()) {
            runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
        }
        _isScanning.value = false
        publishRuntimeState(evaluateInitialStatus(), "Scan BLE terminé")
    }

    override fun start(): Boolean {
        val payload = latestPayload ?: return startBoundedScan()
        val advOk = startAdvertising(payload)
        val scanOk = startBoundedScan()
        return advOk || scanOk
    }

    override fun stop() {
        stopScan()
        stopAdvertising()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        stop()
        scope.cancel()
    }

    private fun hasBleHardware(): Boolean =
        packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) && adapter != null

    private fun evaluateInitialStatus(): TechnologyStatus = when {
        !hasBleHardware() -> TechnologyStatus.UNSUPPORTED
        !permissionChecker.hasScanPermission() && !permissionChecker.hasAdvertisePermission() ->
            TechnologyStatus.PERMISSION_MISSING
        adapter?.isEnabled != true -> TechnologyStatus.DISABLED
        else -> TechnologyStatus.AVAILABLE
    }

    private fun publishRuntimeState(
        status: TechnologyStatus,
        detail: String,
        lastError: String? = null,
    ) {
        _runtimeState.value = TransportRuntimeState(
            technology = BluetoothTechnology.BLE_ADVERTISING,
            status = status,
            isActive = _isAdvertising.value || _isScanning.value,
            connectedPeerCount = 0,
            lastError = lastError,
            detail = detail,
        )
    }

    companion object {
        private const val TAG = "BleAdvTransport"
    }
}

/**
 * Deterministic in-memory [BleAdvertisingTransport] for JVM unit & integration tests.
 */
class SimulatedBleAdvertisingTransport(
    private val supported: Boolean = true,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : BleAdvertisingTransport {

    private val _isScanning = MutableStateFlow(false)
    override val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _isAdvertising = MutableStateFlow(false)
    override val isAdvertising: StateFlow<Boolean> = _isAdvertising.asStateFlow()

    private val _discoveredPeers = MutableStateFlow<Map<String, BluetoothDeviceCapabilities>>(emptyMap())
    override val discoveredPeers: StateFlow<Map<String, BluetoothDeviceCapabilities>> = _discoveredPeers.asStateFlow()

    private val _discoveries = MutableSharedFlow<BluetoothDeviceCapabilities>(
        replay = 0,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val discoveries: Flow<BluetoothDeviceCapabilities> = _discoveries.asSharedFlow()

    private val _runtimeState = MutableStateFlow(
        TransportRuntimeState(
            technology = BluetoothTechnology.BLE_ADVERTISING,
            status = if (supported) TechnologyStatus.AVAILABLE else TechnologyStatus.UNSUPPORTED,
            detail = if (supported) "BLE simulé prêt" else "BLE non supporté",
        ),
    )
    override val runtimeState: StateFlow<TransportRuntimeState> = _runtimeState.asStateFlow()

    override val transportType: BluetoothTechnology = BluetoothTechnology.BLE_ADVERTISING
    override val supportsRealtimeVoice: Boolean = false
    override val supportsDiscovery: Boolean = true
    override val supportsControlSignaling: Boolean = false

    var currentPayload: BleAdvertisementPayload? = null
        private set

    fun injectAdvertisement(
        address: String,
        name: String?,
        payload: BleAdvertisementPayload,
        rssiDbm: Int = -62,
    ) {
        val supportsClassic = BluetoothCapabilityFlags.has(payload.capabilityFlags, BluetoothCapabilityFlags.CLASSIC_RFCOMM)
        val supportsGatt = BluetoothCapabilityFlags.has(payload.capabilityFlags, BluetoothCapabilityFlags.BLE_GATT)
        val supportsRelay = BluetoothCapabilityFlags.has(payload.capabilityFlags, BluetoothCapabilityFlags.RELAY_AVAILABLE)
        val supportsLeAudio = BluetoothCapabilityFlags.has(payload.capabilityFlags, BluetoothCapabilityFlags.LE_AUDIO_SUPPORTED)
        val caps = BluetoothDeviceCapabilities(
            address = address,
            name = name,
            nodeIdPrefixHex = payload.nodeIdPrefixHex,
            deviceMode = if (supportsClassic) BluetoothDeviceMode.DUAL_MODE else BluetoothDeviceMode.BLE_ONLY,
            supportsClassicRfcomm = supportsClassic,
            supportsBle = true,
            supportsGatt = supportsGatt,
            supportsRelay = supportsRelay,
            supportsLeAudio = supportsLeAudio,
            isDialMeshNode = true,
            rssiDbm = rssiDbm,
            lastSeenMs = clockMs(),
            discoveredVia = setOf(BluetoothTechnology.BLE_ADVERTISING),
        )
        val updated = _discoveredPeers.value.toMutableMap()
        updated[address] = updated[address]?.mergeWith(caps) ?: caps
        _discoveredPeers.value = updated
        _discoveries.tryEmit(updated[address]!!)
    }

    override fun updateAdvertisementPayload(payload: BleAdvertisementPayload) {
        currentPayload = payload
    }

    override fun startAdvertising(payload: BleAdvertisementPayload): Boolean {
        if (!supported) return false
        currentPayload = payload
        _isAdvertising.value = true
        _runtimeState.value = _runtimeState.value.copy(
            status = TechnologyStatus.AVAILABLE,
            isActive = true,
            detail = "Annonce BLE active",
        )
        return true
    }

    override fun stopAdvertising() {
        _isAdvertising.value = false
        _runtimeState.value = _runtimeState.value.copy(isActive = _isScanning.value)
    }

    override fun startBoundedScan(durationMs: Long): Boolean {
        if (!supported) return false
        _isScanning.value = true
        _runtimeState.value = _runtimeState.value.copy(
            status = TechnologyStatus.AVAILABLE,
            isActive = true,
            detail = "Scan BLE actif",
        )
        return true
    }

    override fun stopScan() {
        _isScanning.value = false
        _runtimeState.value = _runtimeState.value.copy(isActive = _isAdvertising.value)
    }

    override fun start(): Boolean = supported && startBoundedScan()
    override fun stop() {
        stopScan()
        stopAdvertising()
    }

    override fun close() = stop()
}
