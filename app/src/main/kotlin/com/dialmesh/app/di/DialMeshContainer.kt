package com.dialmesh.app.di

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.dialmesh.app.media.MediaMessageCodec
import com.dialmesh.app.notifications.MessageNotificationManager
import com.dialmesh.audio.AudioCaptureEngine
import com.dialmesh.audio.AudioPlatformAdapter
import com.dialmesh.audio.AudioPlaybackEngine
import com.dialmesh.audio.AudioSessionManager
import com.dialmesh.audio.PcmCaptureSession
import com.dialmesh.audio.PcmCaptureSessionFactory
import com.dialmesh.audio.PcmPlaybackSession
import com.dialmesh.audio.PcmPlaybackSessionFactory
import com.dialmesh.audio.SoundNotificationPolicy
import com.dialmesh.bluetooth.AdapterRadioState
import com.dialmesh.bluetooth.AndroidBleAdvertisingTransport
import com.dialmesh.bluetooth.AndroidBleGattTransport
import com.dialmesh.bluetooth.AndroidBluetoothHardwareInspector
import com.dialmesh.bluetooth.AndroidRfcommTransport
import com.dialmesh.bluetooth.BleAdvertisingTransport
import com.dialmesh.bluetooth.BleGattTransport
import com.dialmesh.bluetooth.BluetoothConnectionConfig
import com.dialmesh.bluetooth.BluetoothConnectionManager
import com.dialmesh.bluetooth.BluetoothHardwareInspector
import com.dialmesh.bluetooth.BluetoothPermissionChecker
import com.dialmesh.bluetooth.BluetoothTechnology
import com.dialmesh.bluetooth.BluetoothTransportManager
import com.dialmesh.bluetooth.ClassicRfcommTransport
import com.dialmesh.bluetooth.LocalBluetoothHardwareProfile
import com.dialmesh.bluetooth.RfcommTransport
import com.dialmesh.bluetooth.SimulatedBleAdvertisingTransport
import com.dialmesh.bluetooth.SimulatedBleGattTransport
import com.dialmesh.bluetooth.SimulatedRfcommNetwork
import com.dialmesh.bluetooth.StaticBluetoothHardwareInspector
import com.dialmesh.bluetooth.TechnologyDetail
import com.dialmesh.bluetooth.TechnologyStatus
import com.dialmesh.call.CallController
import com.dialmesh.call.CallControllerConfig
import com.dialmesh.call.DialMeshForegroundService
import com.dialmesh.call.DialMeshServiceRuntimeBridge
import com.dialmesh.codec.VoiceCodecFactory
import com.dialmesh.diagnostics.InMemoryLogger
import com.dialmesh.messaging.InMemoryMessageStore
import com.dialmesh.messaging.MessagingEngine
import com.dialmesh.messaging.SqliteMessageStore
import com.dialmesh.security.DialMeshSecurityManager
import com.dialmesh.security.SoftwareMasterKeyWrapper
import com.dialmesh.storage.ConnectionHistoryEventType
import com.dialmesh.storage.DataStoreSettingsRepository
import com.dialmesh.storage.FileKeyBlobStore
import com.dialmesh.storage.FilePeerLocalProfileStore
import com.dialmesh.storage.FileTrustedPeerStore
import com.dialmesh.storage.InMemoryKeyBlobStore
import com.dialmesh.storage.InMemoryPeerLocalProfileStore
import com.dialmesh.storage.InMemorySettingsRepository
import com.dialmesh.storage.InMemoryTrustedPeerStore
import com.dialmesh.storage.KeyBlobStore
import com.dialmesh.storage.PeerLocalProfileStore
import com.dialmesh.storage.SettingsRepository
import com.dialmesh.storage.TrustedPeerStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.Closeable

/**
 * Application-scoped dependency graph for DialMesh wiring all domain/infrastructure modules
 * including multi-technology Bluetooth (Classic RFCOMM + BLE Advertising + BLE GATT + Hardware Inspector)
 * with zero circular dependencies and zero simulated devices in production.
 */
class DialMeshContainer(
    val logger: InMemoryLogger,
    val settingsRepository: SettingsRepository,
    val trustedPeerStore: TrustedPeerStore,
    val peerProfileStore: PeerLocalProfileStore,
    val keyBlobStore: KeyBlobStore,
    val securityManager: DialMeshSecurityManager,
    val permissionChecker: BluetoothPermissionChecker,
    val transport: RfcommTransport,
    val connectionManager: BluetoothConnectionManager,
    val transportManager: BluetoothTransportManager,
    val audioSessionManager: AudioSessionManager,
    val audioCaptureEngine: AudioCaptureEngine,
    val audioPlaybackEngine: AudioPlaybackEngine,
    val soundPolicy: SoundNotificationPolicy,
    val callController: CallController,
    val messagingEngine: MessagingEngine,
    private val appContextForService: Context? = null,
) : Closeable {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val messageNotificationManager: MessageNotificationManager? =
        appContextForService?.let { MessageNotificationManager(it) }

    fun getString(@androidx.annotation.StringRes resId: Int, vararg args: Any): String? =
        appContextForService?.getString(resId, *args)

    init {
        if (messageNotificationManager != null) {
            appScope.launch {
                val notifiedIds = HashSet<String>()
                var initialized = false
                messagingEngine.snapshot.collect { snap ->
                    val allInbound = snap.messagesByConversation.values.flatten()
                        .filter { it.direction == com.dialmesh.messaging.MessageDirection.INBOUND }
                    if (!initialized) {
                        allInbound.forEach { notifiedIds.add(it.messageIdHex) }
                        initialized = true
                    } else {
                        for (msg in allInbound) {
                            if (notifiedIds.add(msg.messageIdHex)) {
                                val parsed = MediaMessageCodec.parseChunk(msg.bodyText)
                                // Notify only once per media message (on chunk 0)
                                if (parsed != null && parsed.index > 0) continue
                                val conv = snap.conversations.firstOrNull { it.conversationIdHex == msg.conversationIdHex }
                                val sender = conv?.peerDisplayName ?: msg.conversationIdHex.take(8)
                                messageNotificationManager.showIncomingMessage(
                                    conversationIdHex = msg.conversationIdHex,
                                    senderName = sender,
                                    previewText = MediaMessageCodec.friendlyPreview(msg.bodyText),
                                    timestampMs = msg.receivedAtEpochMs ?: msg.sentAtEpochMs,
                                )
                            }
                        }
                    }
                }
            }
        }
        appScope.launch {
            runCatching { securityManager.syncLocalMetadataToStore() }
        }

        // Propagate user settings reactively across Bluetooth, BLE advertising, and sound policy
        appScope.launch {
            settingsRepository.settings.collect { current ->
                soundPolicy.setSoundNotificationsEnabled(current.soundNotificationsEnabled)
                connectionManager.setLocalDisplayName(localBluetoothDisplayName)
                if (!current.bleDiscoveryEnabled) {
                    transportManager.bleAdvertisingTransport.stop()
                } else if (transport.isEnabled && permissionChecker.hasConnectPermission()) {
                    ensureBluetoothServicesStarted()
                }
            }
        }

        // Record genuine RFCOMM connection lifecycle transitions into persisted local history
        appScope.launch {
            connectionManager.linkEvents.collect { event ->
                when (event) {
                    is com.dialmesh.bluetooth.BluetoothLinkEvent.PeerConnected -> {
                        peerProfileStore.recordConnectionEvent(
                            peerKey = event.peer.bluetoothAddress,
                            peerName = event.peer.displayName,
                            transportLabel = "RFCOMM",
                            eventType = ConnectionHistoryEventType.CONNECTED,
                            detail = "Session confirmée (${event.peer.nodeId.shortId()})",
                        )
                    }
                    is com.dialmesh.bluetooth.BluetoothLinkEvent.PeerDisconnected -> {
                        peerProfileStore.recordConnectionEvent(
                            peerKey = event.address,
                            peerName = event.nodeId.shortId(),
                            transportLabel = "RFCOMM",
                            eventType = ConnectionHistoryEventType.DISCONNECTED,
                            detail = event.reason,
                        )
                    }
                    is com.dialmesh.bluetooth.BluetoothLinkEvent.ConnectionFailed -> {
                        peerProfileStore.recordConnectionEvent(
                            peerKey = event.address,
                            peerName = event.address,
                            transportLabel = "RFCOMM",
                            eventType = ConnectionHistoryEventType.FAILED,
                            detail = event.reason,
                        )
                    }
                    else -> Unit
                }
            }
        }

        // Start RFCOMM & optional BLE passive services whenever Bluetooth radio turns ON
        appScope.launch {
            transport.adapterState.collect {
                ensureBluetoothServicesStarted()
                transportManager.refreshHardwareAndSnapshot()
            }
        }

        // Keep ForegroundService synchronized with active calls on Android
        if (appContextForService != null) {
            appScope.launch {
                callController.uiState.collect { callSnap ->
                    if (callSnap.isCallInProgress) {
                        runCatching { DialMeshForegroundService.startOrSync(appContextForService) }
                    } else {
                        runCatching { DialMeshForegroundService.stop(appContextForService) }
                    }
                }
            }
        }
    }

    val localBluetoothDisplayName: String
        get() = resolveBluetoothDeviceName(
            context = appContextForService,
            permissionChecker = permissionChecker,
            fallback = settingsRepository.settings.value.displayName,
        )

    fun ensureRfcommServerAndBondedRefresh() {
        ensureBluetoothServicesStarted()
    }

    fun ensureBluetoothServicesStarted() {
        if (transport.isEnabled && permissionChecker.hasConnectPermission()) {
            val localName = localBluetoothDisplayName
            connectionManager.setLocalDisplayName(localName)
            connectionManager.refreshBondedDevices()
            connectionManager.startServer()
            val settings = settingsRepository.settings.value
            val btSnap = connectionManager.state.value
            if (settings.bleDiscoveryEnabled) {
                transportManager.startAvailableServices(
                    localNodeIdHex = securityManager.localIdentity.nodeIdHex,
                    displayName = localName,
                    relayAvailable = false,
                    activeConnections = btSnap.connectedPeers.size,
                    maxConnections = btSnap.maxSimultaneousConnections,
                )
            } else {
                transportManager.refreshHardwareAndSnapshot()
            }
        } else {
            transportManager.refreshHardwareAndSnapshot()
        }
    }

    override fun close() {
        appScope.cancel()
        DialMeshServiceRuntimeBridge.clear()
        runCatching { messagingEngine.close() }
        runCatching { callController.close() }
        runCatching { audioCaptureEngine.close() }
        runCatching { audioPlaybackEngine.close() }
        runCatching { transportManager.close() }
        runCatching { connectionManager.close() }
        runCatching { securityManager.close() }
    }

    companion object {
        @SuppressLint("MissingPermission")
        internal fun resolveBluetoothDeviceName(
            context: Context?,
            permissionChecker: BluetoothPermissionChecker,
            fallback: String,
        ): String {
            if (context != null && permissionChecker.hasConnectPermission()) {
                val adapterName = runCatching {
                    context.getSystemService(BluetoothManager::class.java)?.adapter?.name
                }.getOrNull()?.trim()
                if (!adapterName.isNullOrBlank()) {
                    return adapterName
                }
            }
            if (context != null) {
                val model = Build.MODEL?.trim()
                if (!model.isNullOrBlank()) {
                    return model
                }
            }
            return fallback
        }

        fun createProduction(
            context: Context,
            mainActivityClass: Class<*>? = null,
        ): DialMeshContainer {
            val appCtx = context.applicationContext
            val logger = InMemoryLogger(maxEntries = 500, initialVerboseEnabled = false)
            val settingsRepo = DataStoreSettingsRepository(context = appCtx, logger = logger)
            val trustedStore = FileTrustedPeerStore(context = appCtx, logger = logger)
            val peerProfileStore = FilePeerLocalProfileStore(context = appCtx, logger = logger)
            val keyBlobStore = FileKeyBlobStore(context = appCtx)

            val securityManager = DialMeshSecurityManager.create(
                keyBlobStore = keyBlobStore,
                trustedPeerStore = trustedStore,
                logger = logger,
            )

            val permChecker = BluetoothPermissionChecker(appCtx)
            val transport = AndroidRfcommTransport(
                context = appCtx,
                permissionChecker = permChecker,
            )

            val initialBtName = resolveBluetoothDeviceName(
                context = appCtx,
                permissionChecker = permChecker,
                fallback = settingsRepo.settings.value.displayName,
            )
            val connectionManager = BluetoothConnectionManager(
                localNodeId = securityManager.localNodeId,
                initialDisplayName = initialBtName,
                transport = transport,
                config = BluetoothConnectionConfig(),
                logger = logger,
            )

            val hardwareInspector: BluetoothHardwareInspector = AndroidBluetoothHardwareInspector(
                context = appCtx,
                permissionChecker = permChecker,
            )
            val classicTransport = ClassicRfcommTransport(connectionManager, transport)
            val bleAdvTransport: BleAdvertisingTransport = AndroidBleAdvertisingTransport(
                context = appCtx,
                permissionChecker = permChecker,
                logger = logger,
            )
            val bleGattTransport: BleGattTransport = AndroidBleGattTransport(
                context = appCtx,
                permissionChecker = permChecker,
                logger = logger,
            )
            val transportManager = BluetoothTransportManager(
                hardwareInspector = hardwareInspector,
                classicRfcommTransport = classicTransport,
                bleAdvertisingTransport = bleAdvTransport,
                bleGattTransport = bleGattTransport,
                logger = logger,
            )

            val audioSession = AudioSessionManager(
                context = appCtx,
                allowBluetoothAudioRouting = false,
                logger = logger,
            )
            val captureEngine = AudioCaptureEngine(context = appCtx, logger = logger)
            val playbackEngine = AudioPlaybackEngine(logger = logger)
            val soundPolicy = SoundNotificationPolicy(
                userSoundNotificationsEnabled = settingsRepo.settings.value.soundNotificationsEnabled,
            )

            val callController = CallController(
                connectionManager = connectionManager,
                securityManager = securityManager,
                settingsRepository = settingsRepo,
                audioCaptureEngine = captureEngine,
                audioPlaybackEngine = playbackEngine,
                audioSessionManager = audioSession,
                soundPolicy = soundPolicy,
                codecFactory = { cfg -> VoiceCodecFactory.create(cfg, allowJvmFallbackForTests = true) },
                recordAudioPermissionChecker = {
                    ContextCompat.checkSelfPermission(
                        appCtx,
                        Manifest.permission.RECORD_AUDIO,
                    ) == PackageManager.PERMISSION_GRANTED
                },
                logger = logger,
            )

            val messagingEngine = MessagingEngine(
                securityManager = securityManager,
                trustedPeerStore = trustedStore,
                settingsRepository = settingsRepo,
                connectionManager = connectionManager,
                store = SqliteMessageStore(context = appCtx, logger = logger),
                isVoiceCallActive = { callController.uiState.value.phase != com.dialmesh.call.CallPhase.IDLE },
                logger = logger,
            )

            DialMeshServiceRuntimeBridge.register(
                callController = callController,
                mainActivityClass = mainActivityClass,
            )

            return DialMeshContainer(
                logger = logger,
                settingsRepository = settingsRepo,
                trustedPeerStore = trustedStore,
                peerProfileStore = peerProfileStore,
                keyBlobStore = keyBlobStore,
                securityManager = securityManager,
                permissionChecker = permChecker,
                transport = transport,
                connectionManager = connectionManager,
                transportManager = transportManager,
                audioSessionManager = audioSession,
                audioCaptureEngine = captureEngine,
                audioPlaybackEngine = playbackEngine,
                soundPolicy = soundPolicy,
                callController = callController,
                messagingEngine = messagingEngine,
                appContextForService = appCtx,
            )
        }

        /**
         * Creates an isolated, headless in-memory container for JVM / Robolectric tests using real
         * protocol, crypto, routing, relay, multi-tech Bluetooth, and call controllers.
         */
        fun createForTesting(
            simulatedNetwork: SimulatedRfcommNetwork = SimulatedRfcommNetwork(),
            localBtAddress: String = "AA:BB:CC:00:00:01",
            allPermissionsGranted: Boolean = true,
        ): DialMeshContainer {
            val logger = InMemoryLogger(maxEntries = 200, initialVerboseEnabled = true)
            val settingsRepo = InMemorySettingsRepository()
            val trustedStore = InMemoryTrustedPeerStore()
            val peerProfileStore = InMemoryPeerLocalProfileStore()
            val keyBlobStore = InMemoryKeyBlobStore()

            val securityManager = DialMeshSecurityManager.create(
                keyBlobStore = keyBlobStore,
                trustedPeerStore = trustedStore,
                logger = logger,
                masterKeyWrapper = SoftwareMasterKeyWrapper(),
            )

            val permChecker = BluetoothPermissionChecker { allPermissionsGranted }
            val transport = simulatedNetwork.createTransport(
                address = localBtAddress,
                deviceName = "TestNode",
            )

            val connectionManager = BluetoothConnectionManager(
                localNodeId = securityManager.localNodeId,
                initialDisplayName = settingsRepo.settings.value.displayName,
                transport = transport,
                logger = logger,
            )

            val testHwProfile = LocalBluetoothHardwareProfile(
                deviceManufacturer = "TestOEM",
                deviceModel = "TestDevice",
                androidVersionRelease = "15",
                androidSdkInt = 35,
                adapterState = AdapterRadioState.ON,
                isClassicSupported = true,
                isBleSupported = true,
                isMultipleAdvertisementSupported = true,
                isLeAudioSupported = false,
                isLc3Available = false,
                technologies = BluetoothTechnology.entries.associateWith { tech ->
                    val status = when (tech) {
                        BluetoothTechnology.BLUETOOTH_MESH,
                        BluetoothTechnology.LE_AUDIO,
                        -> TechnologyStatus.UNSUPPORTED
                        else -> TechnologyStatus.AVAILABLE
                    }
                    TechnologyDetail(tech, status, status.frenchLabel, tech.category)
                },
            )
            val transportManager = BluetoothTransportManager(
                hardwareInspector = StaticBluetoothHardwareInspector(testHwProfile),
                classicRfcommTransport = ClassicRfcommTransport(connectionManager, transport),
                bleAdvertisingTransport = SimulatedBleAdvertisingTransport(supported = true),
                bleGattTransport = SimulatedBleGattTransport(supported = true),
                logger = logger,
            )

            val noopPlatform = object : AudioPlatformAdapter {
                override fun requestVoiceFocus(onFocusChange: (Int) -> Unit): Boolean = true
                override fun abandonVoiceFocus() = Unit
                override fun enterCommunicationMode() = Unit
                override fun exitCommunicationMode() = Unit
                override fun listAvailableEndpoints() = emptyList<com.dialmesh.audio.AudioDeviceEndpoint>()
                override fun selectCommunicationEndpoint(endpointId: Int): Boolean = true
                override fun clearCommunicationEndpoint() = Unit
                override fun registerDeviceHotplugListener(onDevicesUpdated: () -> Unit) = Unit
                override fun unregisterDeviceHotplugListener() = Unit
            }

            val noopCaptureFactory = PcmCaptureSessionFactory { rate, _ ->
                object : PcmCaptureSession {
                    override val negotiatedSampleRateHz: Int = rate
                    override val effectsStatus = com.dialmesh.audio.CaptureHardwareEffectsStatus()
                    private var open = true
                    override fun readSamples(buffer: ShortArray, offset: Int, length: Int): Int {
                        if (!open) return 0
                        Thread.sleep(20L)
                        buffer.fill(0, offset, offset + length)
                        return length
                    }
                    override fun close() {
                        open = false
                    }
                }
            }

            val noopPlaybackFactory = PcmPlaybackSessionFactory { rate, _ ->
                object : PcmPlaybackSession {
                    override val sampleRateHz: Int = rate
                    override fun writeSamples(buffer: ShortArray, offset: Int, length: Int): Int = length
                    override fun pause() = Unit
                    override fun resume() = Unit
                    override fun close() = Unit
                }
            }

            val audioSession = AudioSessionManager(platform = noopPlatform, logger = logger)
            val captureEngine = AudioCaptureEngine(sessionFactory = noopCaptureFactory, logger = logger)
            val playbackEngine = AudioPlaybackEngine(sessionFactory = noopPlaybackFactory, logger = logger)
            val soundPolicy = SoundNotificationPolicy(userSoundNotificationsEnabled = false)

            val callController = CallController(
                connectionManager = connectionManager,
                securityManager = securityManager,
                settingsRepository = settingsRepo,
                audioCaptureEngine = captureEngine,
                audioPlaybackEngine = playbackEngine,
                audioSessionManager = audioSession,
                soundPolicy = soundPolicy,
                codecFactory = { cfg -> VoiceCodecFactory.createForTesting(cfg) },
                recordAudioPermissionChecker = { allPermissionsGranted },
                config = CallControllerConfig(
                    handshakeTimeoutMs = 3_000L,
                    outgoingRingTimeoutMs = 5_000L,
                ),
                logger = logger,
            )

            val messagingEngine = MessagingEngine(
                securityManager = securityManager,
                trustedPeerStore = trustedStore,
                settingsRepository = settingsRepo,
                connectionManager = connectionManager,
                store = InMemoryMessageStore(),
                isVoiceCallActive = { callController.uiState.value.phase != com.dialmesh.call.CallPhase.IDLE },
                logger = logger,
            )

            return DialMeshContainer(
                logger = logger,
                settingsRepository = settingsRepo,
                trustedPeerStore = trustedStore,
                peerProfileStore = peerProfileStore,
                keyBlobStore = keyBlobStore,
                securityManager = securityManager,
                permissionChecker = permChecker,
                transport = transport,
                connectionManager = connectionManager,
                transportManager = transportManager,
                audioSessionManager = audioSession,
                audioCaptureEngine = captureEngine,
                audioPlaybackEngine = playbackEngine,
                soundPolicy = soundPolicy,
                callController = callController,
                messagingEngine = messagingEngine,
                appContextForService = null,
            )
        }
    }
}
