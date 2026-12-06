package com.dialmesh.app

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dialmesh.app.model.PeerListItemUi
import com.dialmesh.app.model.RuntimePermissionsUiState
import com.dialmesh.app.ui.DialMeshAppShell
import com.dialmesh.app.ui.theme.DialMeshTheme
import com.dialmesh.app.viewmodel.MainViewModel
import com.dialmesh.bluetooth.AndroidRfcommTransport
import com.dialmesh.bluetooth.BluetoothConstants

class MainActivity : ComponentActivity() {

    private val app: DialMeshApplication
        get() = application as DialMeshApplication

    private val viewModel: MainViewModel by viewModels {
        MainViewModel.Factory(app.container)
    }

    private var pendingCallAfterMicGrant: PeerListItemUi? = null
    private var pendingAcceptAfterMicGrant: Boolean = false

    private val btPermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        syncPermissionsToViewModel()
    }

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        syncPermissionsToViewModel()
        val peerToDial = pendingCallAfterMicGrant
        val acceptPending = pendingAcceptAfterMicGrant
        pendingCallAfterMicGrant = null
        pendingAcceptAfterMicGrant = false

        if (granted) {
            if (acceptPending) {
                viewModel.acceptIncomingCall()
            } else if (peerToDial != null) {
                viewModel.startCallToPeer(peerToDial)
            }
        } else {
            viewModel.postBanner("Permission microphone refusée — requise uniquement pendant un appel vocal.")
        }
    }

    private val enableBluetoothLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        syncPermissionsToViewModel()
    }

    private val discoverableLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode > 0) {
            viewModel.postBanner("Téléphone détectable en Bluetooth pendant ${result.resultCode}s.")
        } else {
            viewModel.postBanner("Visibilité Bluetooth annulée.")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.BLACK),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.BLACK),
        )
        super.onCreate(savedInstanceState)

        syncPermissionsToViewModel()

        setContent {
            val state by viewModel.uiState.collectAsStateWithLifecycle()

            DialMeshTheme(
                themeMode = state.settings.themeMode,
                hapticsEnabled = state.settings.hapticFeedbackEnabled,
                reduceAnimationsOverride = state.settings.reduceAnimationsOverride,
                animationIntensity = state.settings.animationIntensity,
            ) {
                DialMeshAppShell(
                    state = state,
                    onNavigate = viewModel::navigateTo,
                    onNavigateBack = viewModel::navigateBack,
                    onRequestBluetoothPermissions = ::requestBluetoothAndNotificationPermissions,
                    onRequestEnableBluetooth = ::requestEnableBluetooth,
                    onRequestDiscoverable = ::requestBluetoothDiscoverable,
                    onRefreshBluetoothHardware = viewModel::refreshBluetoothHardware,
                    onStartDiscovery = {
                        if (!isGranted(Manifest.permission.BLUETOOTH_SCAN) ||
                            !isGranted(Manifest.permission.BLUETOOTH_CONNECT)
                        ) {
                            requestBluetoothAndNotificationPermissions()
                        } else {
                            viewModel.startBluetoothDiscovery()
                        }
                    },
                    onStopDiscovery = viewModel::stopBluetoothDiscovery,
                    onRefreshBonded = {
                        if (!isGranted(Manifest.permission.BLUETOOTH_CONNECT)) {
                            requestBluetoothAndNotificationPermissions()
                        } else {
                            viewModel.refreshBondedDevices()
                        }
                    },
                    onSelectPeerFilter = viewModel::selectPeerFilter,
                    onConnectRfcomm = { peer ->
                        if (!isGranted(Manifest.permission.BLUETOOTH_CONNECT)) {
                            requestBluetoothAndNotificationPermissions()
                        } else {
                            viewModel.connectRfcommToPeer(peer)
                        }
                    },
                    onDisconnectRfcomm = viewModel::disconnectRfcommFromPeer,
                    onTogglePeerFavorite = viewModel::togglePeerFavorite,
                    onOpenRenamePeer = viewModel::openRenamePeerDialog,
                    onSavePeerAlias = viewModel::savePeerAlias,
                    onDismissRenamePeer = viewModel::dismissRenamePeerDialog,
                    onClearConnectionHistory = viewModel::clearConnectionHistory,
                    onCallPeer = ::initiateCallWithMicPermissionGuard,
                    onAcceptIncoming = ::acceptIncomingWithMicPermissionGuard,
                    onRejectIncoming = viewModel::rejectIncomingCall,
                    onHangUp = viewModel::hangUpCall,
                    onToggleMute = viewModel::toggleMicMute,
                    onToggleSpeakerphone = viewModel::toggleSpeakerphone,
                    onSelectAudioRoute = viewModel::selectAudioRoute,
                    onOpenCallSafetyVerification = viewModel::openSafetyVerificationForCurrentCall,
                    onInspectPeerSafety = viewModel::openSafetyVerificationForPeer,
                    onSetPeerVerifiedFromDialog = { hex, verified ->
                        viewModel.setPeerVerified(hex, verified)
                        viewModel.dismissSafetyDialog()
                    },
                    onDismissSafetyDialog = viewModel::dismissSafetyDialog,
                    onSetRelayEnabled = { enable ->
                        if (enable && !isGranted(Manifest.permission.BLUETOOTH_CONNECT)) {
                            requestBluetoothAndNotificationPermissions()
                        } else {
                            viewModel.setRelayModeEnabled(enable)
                        }
                    },
                    onStopRelayImmediately = viewModel::stopRelayImmediately,
                    onRunAllDiagnosticTests = viewModel::runAllDiagnosticTests,
                    onRunSingleDiagnosticTest = viewModel::runDiagnosticTest,
                    onCopyDiagnosticReport = ::copySanitizedDiagnosticsToClipboard,
                    onClearLogs = viewModel::clearDiagnosticLogs,
                    onUpdateDisplayName = viewModel::updateDisplayName,
                    onUpdateThemeMode = viewModel::updateThemeMode,
                    onUpdateReduceAnimations = viewModel::updateReduceAnimationsOverride,
                    onUpdateAnimationIntensity = viewModel::updateAnimationIntensity,
                    onUpdateHapticFeedback = viewModel::updateHapticFeedbackEnabled,
                    onUpdateSoundNotifications = viewModel::updateSoundNotificationsEnabled,
                    onUpdateBleDiscovery = viewModel::updateBleDiscoveryEnabled,
                    onUpdateAutoReconnect = viewModel::updateAutoReconnectEnabled,
                    onUpdateAudioQuality = viewModel::updateAudioQuality,
                    onUpdateMaxRelayConnections = viewModel::updateMaxRelayConnections,
                    onUpdatePrivacyPolicy = viewModel::updatePrivacyPolicy,
                    onToggleTrustedPeerVerified = { peer ->
                        viewModel.setPeerVerified(peer.nodeIdHex, !peer.verifiedByUser)
                    },
                    onRemoveTrustedPeer = viewModel::removeTrustedPeer,
                    onUpdatePersistentNotifications = viewModel::updatePersistentNotificationsEnabled,
                    onUpdateVerboseDiagnostics = viewModel::updateVerboseDiagnosticsEnabled,
                    onUpdateMessagingReadReceipts = viewModel::updateMessagingReadReceiptsEnabled,
                    onUpdateRelayStoreAndForward = viewModel::updateRelayStoreAndForwardEnabled,
                    onUpdateRelayMessageRetentionMinutes = viewModel::updateRelayMessageRetentionMinutes,
                    onOpenConversationById = viewModel::openConversationById,
                    onOpenConversationWithPeer = viewModel::openConversationWithPeer,
                    onCloseActiveConversation = viewModel::closeActiveConversation,
                    onSendTextMessage = viewModel::sendTextMessage,
                    onRetryTextMessage = viewModel::retryTextMessage,
                    onDeleteTextMessage = viewModel::deleteTextMessage,
                    onDeleteConversation = viewModel::deleteConversation,
                    onToggleConversationFavorite = viewModel::toggleConversationFavorite,
                    onOpenNewConversationPicker = viewModel::openNewConversationPicker,
                    onDismissNewConversationPicker = viewModel::dismissNewConversationPicker,
                    onOpenConversationInfo = viewModel::openConversationInfo,
                    onDismissConversationInfo = viewModel::dismissConversationInfo,
                    onResetDefaults = viewModel::resetSettingsToDefaults,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        syncPermissionsToViewModel()
    }

    private fun syncPermissionsToViewModel() {
        val notifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            isGranted(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            true
        }
        viewModel.updateRuntimePermissions(
            RuntimePermissionsUiState(
                bluetoothScanGranted = isGranted(Manifest.permission.BLUETOOTH_SCAN),
                bluetoothConnectGranted = isGranted(Manifest.permission.BLUETOOTH_CONNECT),
                bluetoothAdvertiseGranted = isGranted(Manifest.permission.BLUETOOTH_ADVERTISE),
                recordAudioGranted = isGranted(Manifest.permission.RECORD_AUDIO),
                postNotificationsGranted = notifGranted,
            ),
        )
    }

    private fun requestBluetoothAndNotificationPermissions() {
        val toRequest = mutableListOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_ADVERTISE,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            toRequest += Manifest.permission.POST_NOTIFICATIONS
        }
        btPermissionsLauncher.launch(toRequest.toTypedArray())
    }

    private fun requestEnableBluetooth() {
        if (!isGranted(Manifest.permission.BLUETOOTH_CONNECT)) {
            requestBluetoothAndNotificationPermissions()
            return
        }
        runCatching {
            enableBluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        }.onFailure {
            viewModel.postBanner("Impossible d'ouvrir la demande d'activation Bluetooth.")
        }
    }

    private fun requestBluetoothDiscoverable() {
        if (!isGranted(Manifest.permission.BLUETOOTH_ADVERTISE)) {
            requestBluetoothAndNotificationPermissions()
            return
        }
        runCatching {
            val intent = AndroidRfcommTransport.createDiscoverableIntent(
                durationSeconds = BluetoothConstants.DEFAULT_DISCOVERABLE_DURATION_SECONDS,
            )
            discoverableLauncher.launch(intent)
        }.onFailure {
            viewModel.postBanner("Demande de visibilité Bluetooth indisponible sur cet appareil.")
        }
    }

    private fun initiateCallWithMicPermissionGuard(peer: PeerListItemUi) {
        if (!isGranted(Manifest.permission.BLUETOOTH_CONNECT)) {
            requestBluetoothAndNotificationPermissions()
            return
        }
        if (isGranted(Manifest.permission.RECORD_AUDIO)) {
            viewModel.startCallToPeer(peer)
        } else {
            pendingCallAfterMicGrant = peer
            pendingAcceptAfterMicGrant = false
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun acceptIncomingWithMicPermissionGuard() {
        if (isGranted(Manifest.permission.RECORD_AUDIO)) {
            viewModel.acceptIncomingCall()
        } else {
            pendingAcceptAfterMicGrant = true
            pendingCallAfterMicGrant = null
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun copySanitizedDiagnosticsToClipboard() {
        val report = viewModel.buildSanitizedDiagnosticReport()
        val clipboard = getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText("DialMesh 2.0 Diagnostics", report))
        viewModel.postBanner("Rapport de diagnostic anonymisé copié dans le presse-papiers.")
    }

    private fun isGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
}
