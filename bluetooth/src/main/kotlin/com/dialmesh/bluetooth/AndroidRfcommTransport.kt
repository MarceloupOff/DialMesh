package com.dialmesh.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Production Android implementation of [RfcommTransport] backed exclusively by
 * Android's Bluetooth Classic APIs:
 * - [BluetoothAdapter.listenUsingRfcommWithServiceRecord] (authenticated & encrypted RFCOMM)
 * - [BluetoothDevice.createRfcommSocketToServiceRecord] (authenticated & encrypted RFCOMM)
 * - [BroadcastReceiver] for discovery, bond state transitions, and adapter state transitions.
 *
 * Zero fake devices, zero Wi-Fi, zero BLE, zero Internet.
 */
class AndroidRfcommTransport(
    context: Context,
    private val permissionChecker: BluetoothPermissionChecker = BluetoothPermissionChecker(context),
    private val clockMs: () -> Long = System::currentTimeMillis,
) : RfcommTransport {

    private val appContext: Context = context.applicationContext
    private val bluetoothManager: BluetoothManager? =
        appContext.getSystemService(BluetoothManager::class.java)
    private val adapter: BluetoothAdapter? = bluetoothManager?.adapter

    private val _adapterState = MutableStateFlow(readCurrentAdapterState())
    override val adapterState: StateFlow<AdapterRadioState> = _adapterState.asStateFlow()

    private val _isDiscovering = MutableStateFlow(false)
    override val isDiscovering: StateFlow<Boolean> = _isDiscovering.asStateFlow()

    private val _events = MutableSharedFlow<BluetoothAdapterEvent>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    override val events: Flow<BluetoothAdapterEvent> = _events.asSharedFlow()

    private val receiverRegistered = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    private val broadcastReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(context: Context, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val device = extractBluetoothDevice(intent) ?: return
                    val rssiShort = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE)
                    val rssi = if (rssiShort != Short.MIN_VALUE) rssiShort.toInt() else null
                    val info = toDeviceInfo(device, rssiDbm = rssi)
                    _events.tryEmit(BluetoothAdapterEvent.DeviceFound(info))
                }

                BluetoothAdapter.ACTION_DISCOVERY_STARTED -> {
                    _isDiscovering.value = true
                    _events.tryEmit(BluetoothAdapterEvent.DiscoveryStarted)
                }

                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                    _isDiscovering.value = false
                    _events.tryEmit(BluetoothAdapterEvent.DiscoveryFinished)
                }

                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                    val device = extractBluetoothDevice(intent) ?: return
                    val prev = intent.getIntExtra(
                        BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE,
                        BluetoothDevice.BOND_NONE,
                    ).toPeerBondState()
                    val current = intent.getIntExtra(
                        BluetoothDevice.EXTRA_BOND_STATE,
                        BluetoothDevice.BOND_NONE,
                    ).toPeerBondState()
                    _events.tryEmit(
                        BluetoothAdapterEvent.BondStateChanged(
                            address = device.address,
                            previousState = prev,
                            newState = current,
                        )
                    )
                }

                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    val rawState = intent.getIntExtra(
                        BluetoothAdapter.EXTRA_STATE,
                        BluetoothAdapter.ERROR,
                    )
                    val mapped = rawState.toAdapterRadioState()
                    _adapterState.value = mapped
                    if (mapped != AdapterRadioState.ON) {
                        _isDiscovering.value = false
                    }
                    _events.tryEmit(BluetoothAdapterEvent.AdapterStateChanged(mapped))
                }
            }
        }
    }

    init {
        registerReceiverIfNeeded()
    }

    override val isSupported: Boolean
        get() = adapter != null

    override val isEnabled: Boolean
        get() = adapter?.isEnabled == true

    override val localAddressHint: String?
        get() = null // Android 12+ masks hardware MAC address by privacy design; NodeId identifies peers.

    @SuppressLint("MissingPermission")
    override fun getBondedDevices(): List<BluetoothDeviceInfo> {
        val btAdapter = adapter ?: return emptyList()
        if (!btAdapter.isEnabled || !permissionChecker.hasConnectPermission()) {
            return emptyList()
        }
        return try {
            btAdapter.bondedDevices
                ?.map { device -> toDeviceInfo(device, rssiDbm = null) }
                ?: emptyList()
        } catch (_: SecurityException) {
            emptyList()
        }
    }

    @SuppressLint("MissingPermission")
    override fun startDiscovery(): Boolean {
        val btAdapter = adapter ?: return false
        if (!btAdapter.isEnabled || !permissionChecker.hasScanPermission()) {
            return false
        }
        return try {
            if (btAdapter.isDiscovering) {
                btAdapter.cancelDiscovery()
            }
            val started = btAdapter.startDiscovery()
            if (started) {
                _isDiscovering.value = true
            }
            started
        } catch (_: SecurityException) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    override fun cancelDiscovery(): Boolean {
        val btAdapter = adapter ?: return false
        if (!permissionChecker.hasScanPermission()) {
            _isDiscovering.value = false
            return false
        }
        return try {
            val result = if (btAdapter.isDiscovering) {
                btAdapter.cancelDiscovery()
            } else {
                true
            }
            _isDiscovering.value = false
            result
        } catch (_: SecurityException) {
            _isDiscovering.value = false
            false
        }
    }

    @SuppressLint("MissingPermission")
    @Throws(IOException::class)
    override fun listenRfcomm(serviceName: String, uuid: UUID): RfcommServerSocket {
        val btAdapter = adapter ?: throw IOException("Bluetooth Classic adapter is unavailable")
        if (!btAdapter.isEnabled) {
            throw IOException("Bluetooth adapter is disabled")
        }
        if (!permissionChecker.hasConnectPermission()) {
            throw IOException("Missing BLUETOOTH_CONNECT runtime permission")
        }
        try {
            val serverSocket = btAdapter.listenUsingRfcommWithServiceRecord(serviceName, uuid)
            return AndroidRfcommServerSocket(serverSocket, permissionChecker)
        } catch (se: SecurityException) {
            throw IOException("SecurityException opening RFCOMM server socket", se)
        }
    }

    @SuppressLint("MissingPermission")
    @Throws(IOException::class)
    override fun createClientSocket(address: String, uuid: UUID): RfcommPeerSocket {
        val btAdapter = adapter ?: throw IOException("Bluetooth Classic adapter is unavailable")
        if (!btAdapter.isEnabled) {
            throw IOException("Bluetooth adapter is disabled")
        }
        if (!permissionChecker.hasConnectPermission()) {
            throw IOException("Missing BLUETOOTH_CONNECT runtime permission")
        }
        if (!BluetoothAdapter.checkBluetoothAddress(address)) {
            throw IOException("Invalid Bluetooth hardware address: $address")
        }
        try {
            val device = btAdapter.getRemoteDevice(address)
            val socket = device.createRfcommSocketToServiceRecord(uuid)
            return AndroidRfcommPeerSocket(socket, permissionChecker, alreadyConnected = false)
        } catch (se: SecurityException) {
            throw IOException("SecurityException creating RFCOMM client socket", se)
        } catch (iae: IllegalArgumentException) {
            throw IOException("Invalid Bluetooth address $address", iae)
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        cancelDiscovery()
        if (receiverRegistered.compareAndSet(true, false)) {
            try {
                appContext.unregisterReceiver(broadcastReceiver)
            } catch (_: IllegalArgumentException) {
                // Receiver already unregistered
            }
        }
    }

    private fun registerReceiverIfNeeded() {
        if (adapter == null) return
        if (receiverRegistered.compareAndSet(false, true)) {
            val filter = IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_FOUND)
                addAction(BluetoothAdapter.ACTION_DISCOVERY_STARTED)
                addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
                addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            }
            ContextCompat.registerReceiver(
                appContext,
                broadcastReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED,
            )
        }
    }

    private fun readCurrentAdapterState(): AdapterRadioState {
        val btAdapter = adapter ?: return AdapterRadioState.UNAVAILABLE
        return try {
            btAdapter.state.toAdapterRadioState()
        } catch (_: SecurityException) {
            if (btAdapter.isEnabled) AdapterRadioState.ON else AdapterRadioState.OFF
        }
    }

    @SuppressLint("MissingPermission")
    private fun toDeviceInfo(device: BluetoothDevice, rssiDbm: Int?): BluetoothDeviceInfo {
        val hasConnect = permissionChecker.hasConnectPermission()
        val safeName = if (hasConnect) {
            try {
                device.name
            } catch (_: SecurityException) {
                null
            }
        } else {
            null
        }
        val safeBond = if (hasConnect) {
            try {
                device.bondState.toPeerBondState()
            } catch (_: SecurityException) {
                PeerBondState.NONE
            }
        } else {
            PeerBondState.NONE
        }
        return BluetoothDeviceInfo(
            address = device.address,
            name = safeName,
            bondState = safeBond,
            rssiDbm = rssiDbm,
            lastSeenMs = clockMs(),
        )
    }

    private fun extractBluetoothDevice(intent: Intent): BluetoothDevice? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
    }

    companion object {
        /**
         * Builds an Intent that an Activity can launch to request bounded Bluetooth discoverability.
         */
        fun createDiscoverableIntent(
            durationSeconds: Int = BluetoothConstants.DEFAULT_DISCOVERABLE_DURATION_SECONDS,
        ): Intent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
            putExtra(
                BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION,
                durationSeconds.coerceIn(10, 300),
            )
        }
    }
}

private class AndroidRfcommServerSocket(
    private val delegate: BluetoothServerSocket,
    private val permissionChecker: BluetoothPermissionChecker,
) : RfcommServerSocket {

    @Throws(IOException::class)
    override fun accept(timeoutMs: Int): RfcommPeerSocket {
        val accepted = if (timeoutMs > 0) {
            delegate.accept(timeoutMs)
        } else {
            delegate.accept()
        }
        return AndroidRfcommPeerSocket(
            delegate = accepted,
            permissionChecker = permissionChecker,
            alreadyConnected = true,
        )
    }

    override fun close() {
        delegate.closeQuietly()
    }
}

private class AndroidRfcommPeerSocket(
    private val delegate: BluetoothSocket,
    private val permissionChecker: BluetoothPermissionChecker,
    private val alreadyConnected: Boolean,
) : RfcommPeerSocket {

    override val remoteAddress: String
        get() = delegate.remoteDevice.address

    @get:SuppressLint("MissingPermission")
    override val remoteName: String?
        get() = if (permissionChecker.hasConnectPermission()) {
            try {
                delegate.remoteDevice.name
            } catch (_: SecurityException) {
                null
            }
        } else {
            null
        }

    override val isConnected: Boolean
        get() = delegate.isConnected

    override val inputStream: InputStream
        @Throws(IOException::class)
        get() = delegate.inputStream

    override val outputStream: OutputStream
        @Throws(IOException::class)
        get() = delegate.outputStream

    @SuppressLint("MissingPermission")
    @Throws(IOException::class)
    override fun connect() {
        if (alreadyConnected || delegate.isConnected) return
        if (!permissionChecker.hasConnectPermission()) {
            throw IOException("Missing BLUETOOTH_CONNECT permission for socket.connect()")
        }
        try {
            delegate.connect()
        } catch (se: SecurityException) {
            delegate.closeQuietly()
            throw IOException("SecurityException connecting RFCOMM socket", se)
        } catch (ioe: IOException) {
            delegate.closeQuietly()
            throw ioe
        }
    }

    override fun close() {
        try {
            delegate.inputStream.closeQuietly()
        } catch (_: Throwable) {
        }
        try {
            delegate.outputStream.closeQuietly()
        } catch (_: Throwable) {
        }
        delegate.closeQuietly()
    }
}

private fun Int.toPeerBondState(): PeerBondState = when (this) {
    BluetoothDevice.BOND_BONDED -> PeerBondState.BONDED
    BluetoothDevice.BOND_BONDING -> PeerBondState.BONDING
    else -> PeerBondState.NONE
}

private fun Int.toAdapterRadioState(): AdapterRadioState = when (this) {
    BluetoothAdapter.STATE_ON -> AdapterRadioState.ON
    BluetoothAdapter.STATE_TURNING_ON -> AdapterRadioState.TURNING_ON
    BluetoothAdapter.STATE_TURNING_OFF -> AdapterRadioState.TURNING_OFF
    BluetoothAdapter.STATE_OFF -> AdapterRadioState.OFF
    else -> AdapterRadioState.OFF
}
