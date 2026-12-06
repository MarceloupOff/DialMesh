package com.dialmesh.app.di

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.dialmesh.audio.AudioCaptureEngine
import com.dialmesh.audio.AudioPlatformAdapter
import com.dialmesh.audio.AudioPlaybackEngine
import com.dialmesh.audio.AudioSessionManager
import com.dialmesh.audio.ModemSoundPlayer
import com.dialmesh.audio.PcmCaptureSession
import com.dialmesh.audio.PcmCaptureSessionFactory
import com.dialmesh.audio.PcmPlaybackSession
import com.dialmesh.audio.PcmPlaybackSessionFactory
import com.dialmesh.bluetooth.AndroidRfcommTransport
import com.dialmesh.bluetooth.BluetoothConnectionConfig
import com.dialmesh.bluetooth.BluetoothConnectionManager
import com.dialmesh.bluetooth.BluetoothPermissionChecker
import com.dialmesh.bluetooth.RfcommTransport
import com.dialmesh.bluetooth.SimulatedRfcommNetwork
import com.dialmesh.call.CallController
import com.dialmesh.call.CallControllerConfig
import com.dialmesh.call.DialMeshForegroundService
import com.dialmesh.call.DialMeshServiceRuntimeBridge
import com.dialmesh.codec.VoiceCodecFactory
import com.dialmesh.diagnostics.DiagnosticsCollector
import com.dialmesh.diagnostics.InMemoryLogger
import com.dialmesh.relay.AndroidRelayBatteryMonitor
import com.dialmesh.relay.BatteryStatusSnapshot
import com.dialmesh.relay.RelayBatteryMonitor
import com.dialmesh.relay.RelayEngine
import com.dialmesh.routing.MeshRouter
import com.dialmesh.security.DialMeshSecurityManager
import com.dialmesh.security.IdentityKeyManager
import com.dialmesh.security.SoftwareMasterKeyWrapper
import com.dialmesh.storage.DataStoreSettingsRepository
import com.dialmesh.storage.FileKeyBlobStore
import com.dialmesh.storage.FileTrustedPeerStore
import com.dialmesh.storage.InMemoryKeyBlobStore
import com.dialmesh.storage.InMemorySettingsRepository
import com.dialmesh.storage.InMemoryTrustedPeerStore
import com.dialmesh.storage.KeyBlobStore
import com.dialmesh.storage.SettingsRepository
import com.dialmesh.storage.TrustedPeerStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.io.Closeable

/**
 * Application-scoped dependency graph wiring all 10 domain/infrastructure modules into a single
 * cohesive runtime with zero circular dependencies and zero fake data.
 */
class DialMeshContainer(
    val logger: InMemoryLogger,
    val diagnostics: DiagnosticsCollector,
    val settingsRepository: SettingsRepository,
    val trustedPeerStore: TrustedPeerStore,
    val keyBlobStore: KeyBlobStore,
    val securityManager: DialMeshSecurityManager,
    val permissionChecker: BluetoothPermissionChecker,
    val transport: RfcommTransport,
    val connectionManager: BluetoothConnectionManager,
    val meshRouter: MeshRouter,
    val relayEngine: RelayEngine,
    val audioSessionManager: AudioSessionManager,
    val audioCaptureEngine: AudioCaptureEngine,
    val audioPlaybackEngine: AudioPlaybackEngine,
    val modemSoundPlayer: ModemSoundPlayer,
    val previewModemPlayer: ModemSoundPlayer,
    val callController: CallController,
    private val appContextForService: Context? = null,
) : Closeable {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        appScope.launch {
            runCatching { securityManager.syncLocalMetadataToStore() }
        }

        // Propagate user settings reactively across logging, Bluetooth display name, and link caps
        appScope.launch {
            settingsRepository.settings.collect { current ->
                logger.setVerboseEnabled(current.verboseDiagnosticsEnabled)
                connectionManager.setLocalDisplayName(current.displayName)
                connectionManager.setMaxSimultaneousConnections(
                    maxOf(current.maxRelayConnections, 2)
                )
                previewModemPlayer.setEnabled(current.modemSoundEnabled)
                previewModemPlayer.setVolume(current.modemVolume)
            }
        }

        // Automatically open RFCOMM server socket whenever Bluetooth radio is ON and CONNECT permission is granted
        appScope.launch {
            transport.adapterState.collect {
                ensureRfcommServerAndBondedRefresh()
            }
        }

        // Keep ForegroundService synchronized with active calls & explicit Relay Mode consent on Android
        if (appContextForService != null) {
            appScope.launch {
                combine(
                    callController.uiState,
                    relayEngine.state,
                    settingsRepository.settings,
                ) { callSnap, relaySnap, settingsSnap ->
                    val needsService = callSnap.isCallInProgress ||
                        (relaySnap.userConsentEnabled && settingsSnap.persistentNotificationsEnabled)
                    needsService
                }.collect { shouldRunForeground ->
                    if (shouldRunForeground) {
                        runCatching { DialMeshForegroundService.startOrSync(appContextForService) }
                    } else {
                        runCatching { DialMeshForegroundService.stop(appContextForService) }
                    }
                }
            }
        }
    }

    fun ensureRfcommServerAndBondedRefresh() {
        if (transport.isEnabled && permissionChecker.hasConnectPermission()) {
            connectionManager.refreshBondedDevices()
            connectionManager.startServer()
        }
    }

    override fun close() {
        appScope.cancel()
        DialMeshServiceRuntimeBridge.clear()
        runCatching { previewModemPlayer.close() }
        runCatching { callController.close() }
        runCatching { modemSoundPlayer.close() }
        runCatching { audioCaptureEngine.close() }
        runCatching { audioPlaybackEngine.close() }
        runCatching { relayEngine.close() }
        runCatching { meshRouter.close() }
        runCatching { connectionManager.close() }
        runCatching { securityManager.close() }
    }

    companion object {
        fun createProduction(
            context: Context,
            mainActivityClass: Class<*>? = null,
        ): DialMeshContainer {
            val appCtx = context.applicationContext
            val logger = InMemoryLogger(maxEntries = 500, initialVerboseEnabled = false)
            val diagnostics = DiagnosticsCollector(logger = logger)
            val settingsRepo = DataStoreSettingsRepository(context = appCtx, logger = logger)
            val trustedStore = FileTrustedPeerStore(context = appCtx, logger = logger)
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

            val connectionManager = BluetoothConnectionManager(
                localNodeId = securityManager.localNodeId,
                initialDisplayName = settingsRepo.settings.value.displayName,
                transport = transport,
                config = BluetoothConnectionConfig(),
                logger = logger,
                diagnostics = diagnostics,
            )

            val meshRouter = MeshRouter(
                localNodeId = securityManager.localNodeId,
                connectionManager = connectionManager,
                logger = logger,
                diagnostics = diagnostics,
            )

            val relayEngine = RelayEngine(
                localNodeId = securityManager.localNodeId,
                settingsRepository = settingsRepo,
                router = meshRouter,
                connectionManager = connectionManager,
                batteryMonitor = AndroidRelayBatteryMonitor(appCtx),
                logger = logger,
                diagnostics = diagnostics,
            )

            val audioSession = AudioSessionManager(
                context = appCtx,
                allowBluetoothAudioRouting = false,
                logger = logger,
            )
            val captureEngine = AudioCaptureEngine(context = appCtx, logger = logger)
            val playbackEngine = AudioPlaybackEngine(logger = logger)
            val modemPlayer = ModemSoundPlayer(logger = logger)
            val previewPlayer = ModemSoundPlayer(logger = logger)

            val callController = CallController(
                connectionManager = connectionManager,
                meshRouter = meshRouter,
                relayEngine = relayEngine,
                securityManager = securityManager,
                settingsRepository = settingsRepo,
                audioCaptureEngine = captureEngine,
                audioPlaybackEngine = playbackEngine,
                audioSessionManager = audioSession,
                modemSoundPlayer = modemPlayer,
                codecFactory = { cfg -> VoiceCodecFactory.create(cfg, allowJvmFallbackForTests = true) },
                recordAudioPermissionChecker = {
                    ContextCompat.checkSelfPermission(
                        appCtx,
                        Manifest.permission.RECORD_AUDIO,
                    ) == PackageManager.PERMISSION_GRANTED
                },
                diagnostics = diagnostics,
                logger = logger,
            )

            DialMeshServiceRuntimeBridge.register(
                callController = callController,
                relayEngine = relayEngine,
                mainActivityClass = mainActivityClass,
            )

            return DialMeshContainer(
                logger = logger,
                diagnostics = diagnostics,
                settingsRepository = settingsRepo,
                trustedPeerStore = trustedStore,
                keyBlobStore = keyBlobStore,
                securityManager = securityManager,
                permissionChecker = permChecker,
                transport = transport,
                connectionManager = connectionManager,
                meshRouter = meshRouter,
                relayEngine = relayEngine,
                audioSessionManager = audioSession,
                audioCaptureEngine = captureEngine,
                audioPlaybackEngine = playbackEngine,
                modemSoundPlayer = modemPlayer,
                previewModemPlayer = previewPlayer,
                callController = callController,
                appContextForService = appCtx,
            )
        }

        /**
         * Creates an isolated, headless in-memory container for JVM / Robolectric tests using real
         * protocol, crypto, routing, relay, and call controllers over [SimulatedRfcommNetwork].
         */
        fun createForTesting(
            simulatedNetwork: SimulatedRfcommNetwork = SimulatedRfcommNetwork(),
            localBtAddress: String = "AA:BB:CC:00:00:01",
            allPermissionsGranted: Boolean = true,
        ): DialMeshContainer {
            val logger = InMemoryLogger(maxEntries = 200, initialVerboseEnabled = true)
            val diagnostics = DiagnosticsCollector(logger = logger)
            val settingsRepo = InMemorySettingsRepository()
            val trustedStore = InMemoryTrustedPeerStore()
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
                diagnostics = diagnostics,
            )

            val meshRouter = MeshRouter(
                localNodeId = securityManager.localNodeId,
                connectionManager = connectionManager,
                logger = logger,
                diagnostics = diagnostics,
            )

            val relayEngine = RelayEngine(
                localNodeId = securityManager.localNodeId,
                settingsRepository = settingsRepo,
                router = meshRouter,
                connectionManager = connectionManager,
                batteryMonitor = RelayBatteryMonitor { BatteryStatusSnapshot(88, isCharging = true) },
                logger = logger,
                diagnostics = diagnostics,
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
            val modemPlayer = ModemSoundPlayer(playbackSessionFactory = noopPlaybackFactory, logger = logger)
            val previewPlayer = ModemSoundPlayer(playbackSessionFactory = noopPlaybackFactory, logger = logger)

            val callController = CallController(
                connectionManager = connectionManager,
                meshRouter = meshRouter,
                relayEngine = relayEngine,
                securityManager = securityManager,
                settingsRepository = settingsRepo,
                audioCaptureEngine = captureEngine,
                audioPlaybackEngine = playbackEngine,
                audioSessionManager = audioSession,
                modemSoundPlayer = modemPlayer,
                codecFactory = { cfg -> VoiceCodecFactory.createForTesting(cfg) },
                recordAudioPermissionChecker = { allPermissionsGranted },
                config = CallControllerConfig(
                    handshakeTimeoutMs = 3_000L,
                    outgoingRingTimeoutMs = 5_000L,
                ),
                diagnostics = diagnostics,
                logger = logger,
            )

            return DialMeshContainer(
                logger = logger,
                diagnostics = diagnostics,
                settingsRepository = settingsRepo,
                trustedPeerStore = trustedStore,
                keyBlobStore = keyBlobStore,
                securityManager = securityManager,
                permissionChecker = permChecker,
                transport = transport,
                connectionManager = connectionManager,
                meshRouter = meshRouter,
                relayEngine = relayEngine,
                audioSessionManager = audioSession,
                audioCaptureEngine = captureEngine,
                audioPlaybackEngine = playbackEngine,
                modemSoundPlayer = modemPlayer,
                previewModemPlayer = previewPlayer,
                callController = callController,
                appContextForService = null,
            )
        }
    }
}
