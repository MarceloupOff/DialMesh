package com.dialmesh.app

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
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
import com.dialmesh.bluetooth.BluetoothPermissionChecker

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels {
        val app = application as DialMeshApplication
        MainViewModel.Factory(app.container)
    }

    private var pendingCallTargetAfterAudioPerm: PeerListItemUi? = null
    private var pendingAcceptIncomingAfterAudioPerm: Boolean = false
    private var pendingActionAfterBtPerm: (() -> Unit)? = null

    private val bluetoothPermissionsLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        syncPermissionsIntoViewModel()
        val pending = pendingActionAfterBtPerm
        pendingActionAfterBtPerm = null
        if (hasBluetoothCorePermissions()) {
            pending?.invoke()
        } else {
            viewModel.postBanner("Permissions Bluetooth requises pour détecter et connecter les pairs.")
        }
    }

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        syncPermissionsIntoViewModel()
        val micGranted = grants[Manifest.permission.RECORD_AUDIO] == true || hasRecordAudioPermission()
        val pendingPeer = pendingCallTargetAfterAudioPerm
        val pendingAccept = pendingAcceptIncomingAfterAudioPerm
        pendingCallTargetAfterAudioPerm = null
        pendingAcceptIncomingAfterAudioPerm = false

        if (micGranted) {
            when {
                pendingPeer != null -> viewModel.startCallToPeer(pendingPeer)
                pendingAccept -> viewModel.acceptIncomingCall()
            }
        } else {
            viewModel.postBanner("Permission microphone refusée : impossible d'ouvrir un appel vocal.")
        }
    }

    private val enableBluetoothLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        syncPermissionsIntoViewModel()
    }

    private val discoverableLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        syncPermissionsIntoViewModel()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        syncPermissionsIntoViewModel()

        setContent {
            val state by viewModel.uiState.collectAsStateWithLifecycle()

            DialMeshTheme {
                DialMeshAppShell(
                    state = state,
                    onNavigate = viewModel::navigateTo,
                    onRequestBluetoothPermissions = { requestBluetoothAndNotificationPermissions(null) },
                    onRequestEnableBluetooth = ::requestEnableBluetoothAdapter,
                    onRequestDiscoverable = ::requestBluetoothDiscoverability,
                    onStartDiscovery = {
                        ensureBluetoothThen { viewModel.startBluetoothDiscovery() }
                    },
                    onStopDiscovery = viewModel::stopBluetoothDiscovery,
                    onRefreshBonded = {
                        ensureBluetoothThen { viewModel.refreshBondedDevices() }
                    },
                    onSelectPeer = viewModel::selectDialTarget,
                    onConnectRfcomm = { peer ->
                        ensureBluetoothThen { viewModel.connectRfcommToPeer(peer) }
                    },
                    onDisconnectRfcomm = viewModel::disconnectRfcommFromPeer,
                    onCallPeer = { peer ->
                        ensureBluetoothThen {
                            if (hasRecordAudioPermission()) {
                                viewModel.startCallToPeer(peer)
                            } else {
                                pendingCallTargetAfterAudioPerm = peer
                                requestAudioAndNotificationPermissions()
                            }
                        }
                    },
                    onAcceptIncoming = {
                        if (hasRecordAudioPermission()) {
                            viewModel.acceptIncomingCall()
                        } else {
                            pendingAcceptIncomingAfterAudioPerm = true
                            requestAudioAndNotificationPermissions()
                        }
                    },
                    onRejectIncoming = viewModel::rejectIncomingCall,
                    onHangUp = viewModel::hangUpCall,
                    onToggleMute = viewModel::toggleMicMute,
                    onToggleSpeakerphone = viewModel::toggleSpeakerphone,
                    onOpenCallSafetyVerification = viewModel::openSafetyVerificationForCurrentCall,
                    onInspectPeerSafety = viewModel::openSafetyVerificationForPeer,
                    onSetPeerVerifiedFromDialog = viewModel::setPeerVerified,
                    onDismissSafetyDialog = viewModel::dismissSafetyDialog,
                    onSetRelayEnabled = { enabled ->
                        if (enabled) {
                            ensureBluetoothThen { viewModel.setRelayModeEnabled(true) }
                        } else {
                            viewModel.setRelayModeEnabled(false)
                        }
                    },
                    onStopRelayImmediately = viewModel::stopRelayImmediately,
                    onCopyDiagnosticReport = ::copyDiagnosticsToClipboard,
                    onClearLogs = viewModel::clearDiagnosticLogs,
                    onUpdateDisplayName = viewModel::updateDisplayName,
                    onUpdateModemSoundEnabled = viewModel::updateModemSoundEnabled,
                    onUpdateModemVolume = viewModel::updateModemVolume,
                    onPreviewModemSequence = viewModel::startModemPreview,
                    onStopModemPreview = viewModel::stopModemPreview,
                    onUpdateAudioQuality = viewModel::updateAudioQuality,
                    onUpdateMaxRelayConnections = viewModel::updateMaxRelayConnections,
                    onUpdatePrivacyPolicy = viewModel::updatePrivacyPolicy,
                    onToggleTrustedPeerVerified = { rec ->
                        viewModel.setPeerVerified(rec.nodeIdHex, !rec.verifiedByUser)
                    },
                    onRemoveTrustedPeer = viewModel::removeTrustedPeer,
                    onUpdatePersistentNotifications = viewModel::updatePersistentNotifications,
                    onUpdateVerboseDiagnostics = viewModel::updateVerboseDiagnostics,
                    onResetDefaults = viewModel::resetSettingsToDefaults,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        syncPermissionsIntoViewModel()
    }

    private fun ensureBluetoothThen(action: () -> Unit) {
        if (hasBluetoothCorePermissions()) {
            action()
        } else {
            requestBluetoothAndNotificationPermissions(action)
        }
    }

    private fun requestBluetoothAndNotificationPermissions(afterGrant: (() -> Unit)?) {
        pendingActionAfterBtPerm = afterGrant
        val perms = buildList {
            addAll(BluetoothPermissionChecker.REQUIRED_PERMISSIONS)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()
        bluetoothPermissionsLauncher.launch(perms)
    }

    private fun requestAudioAndNotificationPermissions() {
        val perms = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()
        audioPermissionLauncher.launch(perms)
    }

    private fun requestEnableBluetoothAdapter() {
        ensureBluetoothThen {
            runCatching {
                enableBluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            }.onFailure {
                viewModel.postBanner("Ouvrez les réglages système pour activer le Bluetooth.")
            }
        }
    }

    private fun requestBluetoothDiscoverability() {
        if (!isGranted(Manifest.permission.BLUETOOTH_ADVERTISE) || !isGranted(Manifest.permission.BLUETOOTH_CONNECT)) {
            requestBluetoothAndNotificationPermissions { requestBluetoothDiscoverability() }
            return
        }
        runCatching {
            discoverableLauncher.launch(AndroidRfcommTransport.createDiscoverableIntent(120))
        }.onFailure {
            viewModel.postBanner("Impossible d'ouvrir la fenêtre de visibilité Bluetooth.")
        }
    }

    private fun copyDiagnosticsToClipboard() {
        val report = viewModel.buildDiagnosticReport()
        val cm = getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText("Rapport Diagnostic DialMesh", report))
        viewModel.postBanner("Rapport de diagnostic copié dans le presse-papiers.")
    }

    private fun syncPermissionsIntoViewModel() {
        val snap = RuntimePermissionsUiState(
            bluetoothScanGranted = isGranted(Manifest.permission.BLUETOOTH_SCAN),
            bluetoothConnectGranted = isGranted(Manifest.permission.BLUETOOTH_CONNECT),
            bluetoothAdvertiseGranted = isGranted(Manifest.permission.BLUETOOTH_ADVERTISE),
            recordAudioGranted = hasRecordAudioPermission(),
            postNotificationsGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                isGranted(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                true
            },
        )
        viewModel.updateRuntimePermissions(snap)
    }

    private fun hasBluetoothCorePermissions(): Boolean =
        isGranted(Manifest.permission.BLUETOOTH_SCAN) && isGranted(Manifest.permission.BLUETOOTH_CONNECT)

    private fun hasRecordAudioPermission(): Boolean =
        isGranted(Manifest.permission.RECORD_AUDIO)

    private fun isGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
}
