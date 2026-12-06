package com.dialmesh.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.model.DialMeshScreen
import com.dialmesh.app.model.PeerListItemUi
import com.dialmesh.app.ui.components.LedIndicator
import com.dialmesh.app.ui.screens.CallScreen
import com.dialmesh.app.ui.screens.DevicesScreen
import com.dialmesh.app.ui.screens.DiagnosticsScreen
import com.dialmesh.app.ui.screens.HomeScreen
import com.dialmesh.app.ui.screens.IncomingCallGlobalBanner
import com.dialmesh.app.ui.screens.RelayScreen
import com.dialmesh.app.ui.screens.SafetyNumberVerificationDialog
import com.dialmesh.app.ui.screens.SettingsScreen
import com.dialmesh.app.ui.theme.DialMeshColors
import com.dialmesh.storage.AudioQualityProfile
import com.dialmesh.storage.PrivacyAuthPolicy
import com.dialmesh.storage.TrustedPeerRecord

/**
 * Root Compose shell hosting all 6 DialMesh screens, the persistent hardware bottom navigation
 * bar, the global incoming-call consent banner, transient status banner, and 60-digit Safety
 * Number verification modal.
 */
@Composable
fun DialMeshAppShell(
    state: AppUiState,
    onNavigate: (DialMeshScreen) -> Unit,
    onRequestBluetoothPermissions: () -> Unit,
    onRequestEnableBluetooth: () -> Unit,
    onRequestDiscoverable: () -> Unit,
    onStartDiscovery: () -> Unit,
    onStopDiscovery: () -> Unit,
    onRefreshBonded: () -> Unit,
    onSelectPeer: (String) -> Unit,
    onConnectRfcomm: (PeerListItemUi) -> Unit,
    onDisconnectRfcomm: (PeerListItemUi) -> Unit,
    onCallPeer: (PeerListItemUi) -> Unit,
    onAcceptIncoming: () -> Unit,
    onRejectIncoming: () -> Unit,
    onHangUp: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeakerphone: () -> Unit,
    onOpenCallSafetyVerification: () -> Unit,
    onInspectPeerSafety: (PeerListItemUi) -> Unit,
    onSetPeerVerifiedFromDialog: (String, Boolean) -> Unit,
    onDismissSafetyDialog: () -> Unit,
    onSetRelayEnabled: (Boolean) -> Unit,
    onStopRelayImmediately: () -> Unit,
    onCopyDiagnosticReport: () -> Unit,
    onClearLogs: () -> Unit,
    onUpdateDisplayName: (String) -> Unit,
    onUpdateModemSoundEnabled: (Boolean) -> Unit,
    onUpdateModemVolume: (Float) -> Unit,
    onPreviewModemSequence: () -> Unit,
    onStopModemPreview: () -> Unit,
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
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = DialMeshColors.ObsidianBg,
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = {
            HardwareBottomNavBar(
                currentScreen = state.currentScreen,
                isCallActive = state.callUi.isCallActiveOrPending,
                isRelayEnabled = state.relayState.userConsentEnabled,
                onSelectScreen = onNavigate,
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // Global Incoming Call Banner visible from every screen except CallScreen itself
            if (state.callUi.isIncomingRinging && state.currentScreen != DialMeshScreen.CALL) {
                IncomingCallGlobalBanner(
                    callUi = state.callUi,
                    onAccept = onAcceptIncoming,
                    onReject = onRejectIncoming,
                )
            }

            // Transient Feedback Toast Bar
            state.transientBannerMessage?.let { msg ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(DialMeshColors.CyberCyanContainer)
                        .border(1.dp, DialMeshColors.CyberCyan, RoundedCornerShape(4.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = "> $msg",
                        style = MaterialTheme.typography.bodySmall,
                        color = DialMeshColors.CyberCyan,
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
                        onSelectPeer = onSelectPeer,
                        onCallPeer = onCallPeer,
                        onNavigateToDevices = { onNavigate(DialMeshScreen.DEVICES) },
                        onNavigateToCall = { onNavigate(DialMeshScreen.CALL) },
                        onNavigateToRelay = { onNavigate(DialMeshScreen.RELAY) },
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
                        onInspectSafetyNumber = onInspectPeerSafety,
                    )

                    DialMeshScreen.CALL -> CallScreen(
                        callUi = state.callUi,
                        onToggleMute = onToggleMute,
                        onToggleSpeakerphone = onToggleSpeakerphone,
                        onHangUp = onHangUp,
                        onAcceptIncoming = onAcceptIncoming,
                        onRejectIncoming = onRejectIncoming,
                        onOpenSafetyVerification = onOpenCallSafetyVerification,
                        onBrowsePeers = { onNavigate(DialMeshScreen.DEVICES) },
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
                        onUpdateModemSoundEnabled = onUpdateModemSoundEnabled,
                        onUpdateModemVolume = onUpdateModemVolume,
                        onPreviewModemSequence = onPreviewModemSequence,
                        onStopModemPreview = onStopModemPreview,
                        onUpdateAudioQuality = onUpdateAudioQuality,
                        onUpdateRelayModeEnabled = onSetRelayEnabled,
                        onUpdateMaxRelayConnections = onUpdateMaxRelayConnections,
                        onUpdatePrivacyPolicy = onUpdatePrivacyPolicy,
                        onTogglePeerVerified = onToggleTrustedPeerVerified,
                        onRemoveTrustedPeer = onRemoveTrustedPeer,
                        onUpdatePersistentNotifications = onUpdatePersistentNotifications,
                        onUpdateVerboseDiagnostics = onUpdateVerboseDiagnostics,
                        onResetDefaults = onResetDefaults,
                    )
                }
            }
        }

        state.safetyDialog?.let { dlg ->
            SafetyNumberVerificationDialog(
                dialogState = dlg,
                onSetVerified = { verified -> onSetPeerVerifiedFromDialog(dlg.nodeIdHex, verified) },
                onDismiss = onDismissSafetyDialog,
            )
        }
    }
}

@Composable
private fun HardwareBottomNavBar(
    currentScreen: DialMeshScreen,
    isCallActive: Boolean,
    isRelayEnabled: Boolean,
    onSelectScreen: (DialMeshScreen) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(DialMeshColors.CharcoalPanel)
            .border(width = 1.dp, color = DialMeshColors.BezelHighlight)
            .navigationBarsPadding()
            .padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DialMeshScreen.entries.forEach { screen ->
            val selected = screen == currentScreen
            val showLiveDot = (screen == DialMeshScreen.CALL && isCallActive) ||
                (screen == DialMeshScreen.RELAY && isRelayEnabled)

            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(
                        if (selected) DialMeshColors.PhosphorGreenContainer else DialMeshColors.RecessedWell
                    )
                    .border(
                        width = 1.dp,
                        color = if (selected) DialMeshColors.PhosphorGreen else DialMeshColors.BezelBorder,
                        shape = RoundedCornerShape(4.dp),
                    )
                    .clickable { onSelectScreen(screen) }
                    .padding(horizontal = 2.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                if (showLiveDot) {
                    LedIndicator(
                        litColor = if (screen == DialMeshScreen.CALL) {
                            DialMeshColors.PhosphorGreen
                        } else {
                            DialMeshColors.ModemAmber
                        },
                        isLit = true,
                        isBlinking = (screen == DialMeshScreen.CALL),
                    )
                }
                Text(
                    text = screen.shortTabLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) DialMeshColors.PhosphorGreen else DialMeshColors.MutedPhosphor,
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                )
            }
        }
    }
}
