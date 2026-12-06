package com.dialmesh.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.model.DialMeshScreen
import com.dialmesh.app.model.PeerListItemUi
import com.dialmesh.app.ui.components.rememberHapticClick
import com.dialmesh.app.ui.screens.BluetoothScreen
import com.dialmesh.app.ui.screens.CallScreen
import com.dialmesh.app.ui.screens.DevicesScreen
import com.dialmesh.app.ui.screens.DiagnosticsScreen
import com.dialmesh.app.ui.screens.HomeScreen
import com.dialmesh.app.ui.screens.IncomingCallGlobalBanner
import com.dialmesh.app.ui.screens.RelayScreen
import com.dialmesh.app.ui.screens.SafetyNumberVerificationDialog
import com.dialmesh.app.ui.screens.SettingsScreen
import com.dialmesh.app.ui.theme.DialMeshPalette
import com.dialmesh.audio.AudioRouteType
import com.dialmesh.storage.AudioQualityProfile
import com.dialmesh.storage.PrivacyAuthPolicy
import com.dialmesh.storage.ThemeMode
import com.dialmesh.storage.TrustedPeerRecord

/**
 * Root Material 3 / One UI application shell for DialMesh 2.0.
 */
@Composable
fun DialMeshAppShell(
    state: AppUiState,
    onNavigate: (DialMeshScreen) -> Unit,
    onRequestBluetoothPermissions: () -> Unit,
    onRequestEnableBluetooth: () -> Unit,
    onRequestDiscoverable: () -> Unit,
    onRefreshBluetoothHardware: () -> Unit,
    onStartDiscovery: () -> Unit,
    onStopDiscovery: () -> Unit,
    onRefreshBonded: () -> Unit,
    onConnectRfcomm: (PeerListItemUi) -> Unit,
    onDisconnectRfcomm: (PeerListItemUi) -> Unit,
    onCallPeer: (PeerListItemUi) -> Unit,
    onAcceptIncoming: () -> Unit,
    onRejectIncoming: () -> Unit,
    onHangUp: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeakerphone: () -> Unit,
    onSelectAudioRoute: (AudioRouteType) -> Unit,
    onOpenCallSafetyVerification: () -> Unit,
    onInspectPeerSafety: (PeerListItemUi) -> Unit,
    onSetPeerVerifiedFromDialog: (String, Boolean) -> Unit,
    onDismissSafetyDialog: () -> Unit,
    onSetRelayEnabled: (Boolean) -> Unit,
    onStopRelayImmediately: () -> Unit,
    onCopyDiagnosticReport: () -> Unit,
    onClearLogs: () -> Unit,
    onUpdateDisplayName: (String) -> Unit,
    onUpdateThemeMode: (ThemeMode) -> Unit,
    onUpdateHapticFeedback: (Boolean) -> Unit,
    onUpdateSoundNotifications: (Boolean) -> Unit,
    onUpdateBleDiscovery: (Boolean) -> Unit,
    onUpdateAudioQuality: (AudioQualityProfile) -> Unit,
    onUpdateMaxRelayConnections: (Int) -> Unit,
    onUpdatePrivacyPolicy: (PrivacyAuthPolicy) -> Unit,
    onToggleTrustedPeerVerified: (TrustedPeerRecord) -> Unit,
    onRemoveTrustedPeer: (String) -> Unit,
    onUpdatePersistentNotifications: (Boolean) -> Unit,
    onUpdateVerboseDiagnostics: (Boolean) -> Unit,
    onResetDefaults: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val navTabs = listOf(
        Triple(DialMeshScreen.HOME, Icons.Rounded.Dashboard, "Accueil"),
        Triple(DialMeshScreen.DEVICES, Icons.Rounded.Hub, "Réseau"),
        Triple(DialMeshScreen.BLUETOOTH, Icons.Rounded.Bluetooth, "Bluetooth"),
        Triple(DialMeshScreen.CALL, Icons.Rounded.Call, "Appel"),
        Triple(DialMeshScreen.RELAY, Icons.Rounded.Router, "Relais"),
        Triple(DialMeshScreen.SETTINGS, Icons.Rounded.Settings, "Réglages"),
    )

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surface,
                tonalElevation = 3.dp,
            ) {
                navTabs.forEach { (screen, icon, label) ->
                    val selected = state.currentScreen == screen ||
                        (screen == DialMeshScreen.SETTINGS && state.currentScreen == DialMeshScreen.DIAGNOSTICS)
                    val onClick = rememberHapticClick { onNavigate(screen) }
                    NavigationBarItem(
                        selected = selected,
                        onClick = onClick,
                        icon = {
                            BadgedBox(
                                badge = {
                                    when {
                                        screen == DialMeshScreen.CALL && state.callUi.isCallActiveOrPending ->
                                            Badge(containerColor = DialMeshPalette.SuccessGreen)
                                        screen == DialMeshScreen.RELAY && state.relayState.userConsentEnabled ->
                                            Badge(containerColor = DialMeshPalette.CyanAccent)
                                    }
                                },
                            ) {
                                Icon(imageVector = icon, contentDescription = label)
                            }
                        },
                        label = {
                            Text(
                                text = label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        },
                    )
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (state.callUi.isIncomingRinging && state.currentScreen != DialMeshScreen.CALL) {
                IncomingCallGlobalBanner(
                    callUi = state.callUi,
                    onAccept = onAcceptIncoming,
                    onReject = onRejectIncoming,
                )
            }

            state.transientBannerMessage?.let { msg ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
            }

            Box(modifier = Modifier.weight(1f)) {
                when (state.currentScreen) {
                    DialMeshScreen.HOME -> HomeScreen(
                        state = state,
                        onRequestBluetoothPermissions = onRequestBluetoothPermissions,
                        onRequestEnableBluetooth = onRequestEnableBluetooth,
                        onStartDiscovery = onStartDiscovery,
                        onStopDiscovery = onStopDiscovery,
                        onRequestDiscoverable = onRequestDiscoverable,
                        onCallPeer = onCallPeer,
                        onNavigateToDevices = { onNavigate(DialMeshScreen.DEVICES) },
                        onNavigateToBluetooth = { onNavigate(DialMeshScreen.BLUETOOTH) },
                        onNavigateToCall = { onNavigate(DialMeshScreen.CALL) },
                        onNavigateToRelay = { onNavigate(DialMeshScreen.RELAY) },
                        onNavigateToDiagnostics = { onNavigate(DialMeshScreen.DIAGNOSTICS) },
                        onNavigateToSettings = { onNavigate(DialMeshScreen.SETTINGS) },
                    )

                    DialMeshScreen.DEVICES -> DevicesScreen(
                        state = state,
                        onStartDiscovery = onStartDiscovery,
                        onStopDiscovery = onStopDiscovery,
                        onRefreshBonded = onRefreshBonded,
                        onRequestDiscoverable = onRequestDiscoverable,
                        onConnectRfcomm = onConnectRfcomm,
                        onDisconnectRfcomm = onDisconnectRfcomm,
                        onCallPeer = onCallPeer,
                        onInspectSafety = onInspectPeerSafety,
                    )

                    DialMeshScreen.BLUETOOTH -> BluetoothScreen(
                        state = state,
                        onRefreshHardware = onRefreshBluetoothHardware,
                        onRequestPermissions = onRequestBluetoothPermissions,
                    )

                    DialMeshScreen.CALL -> CallScreen(
                        state = state,
                        onAcceptIncoming = onAcceptIncoming,
                        onRejectIncoming = onRejectIncoming,
                        onHangUp = onHangUp,
                        onToggleMute = onToggleMute,
                        onToggleSpeakerphone = onToggleSpeakerphone,
                        onSelectAudioRoute = onSelectAudioRoute,
                        onOpenSafetyVerification = onOpenCallSafetyVerification,
                        onNavigateToDevices = { onNavigate(DialMeshScreen.DEVICES) },
                    )

                    DialMeshScreen.RELAY -> RelayScreen(
                        state = state,
                        onSetRelayEnabled = onSetRelayEnabled,
                        onStopRelayImmediately = onStopRelayImmediately,
                    )

                    DialMeshScreen.DIAGNOSTICS -> DiagnosticsScreen(
                        state = state,
                        onCopyReport = onCopyDiagnosticReport,
                        onClearLogs = onClearLogs,
                    )

                    DialMeshScreen.SETTINGS -> SettingsScreen(
                        state = state,
                        onUpdateDisplayName = onUpdateDisplayName,
                        onUpdateThemeMode = onUpdateThemeMode,
                        onUpdateHapticFeedback = onUpdateHapticFeedback,
                        onUpdateSoundNotifications = onUpdateSoundNotifications,
                        onUpdateBleDiscovery = onUpdateBleDiscovery,
                        onUpdateAudioQuality = onUpdateAudioQuality,
                        onSetRelayEnabled = onSetRelayEnabled,
                        onUpdateMaxRelayConnections = onUpdateMaxRelayConnections,
                        onUpdatePrivacyPolicy = onUpdatePrivacyPolicy,
                        onToggleTrustedPeerVerified = onToggleTrustedPeerVerified,
                        onRemoveTrustedPeer = onRemoveTrustedPeer,
                        onUpdatePersistentNotifications = onUpdatePersistentNotifications,
                        onUpdateVerboseDiagnostics = onUpdateVerboseDiagnostics,
                        onNavigateToDiagnostics = { onNavigate(DialMeshScreen.DIAGNOSTICS) },
                        onResetDefaults = onResetDefaults,
                    )
                }
            }
        }
    }

    state.safetyDialog?.let { dialog ->
        SafetyNumberVerificationDialog(
            dialog = dialog,
            onSetVerified = { verified -> onSetPeerVerifiedFromDialog(dialog.nodeIdHex, verified) },
            onDismiss = onDismissSafetyDialog,
        )
    }
}
