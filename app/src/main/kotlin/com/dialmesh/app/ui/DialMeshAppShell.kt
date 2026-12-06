package com.dialmesh.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dialmesh.app.diagnostics.DiagnosticTestType
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.model.DialMeshScreen
import com.dialmesh.app.model.PeerFilterTab
import com.dialmesh.app.model.PeerListItemUi
import com.dialmesh.app.ui.components.rememberHapticClick
import com.dialmesh.app.ui.screens.BluetoothScreen
import com.dialmesh.app.ui.screens.CallScreen
import com.dialmesh.app.ui.screens.DevicesScreen
import com.dialmesh.app.ui.screens.DiagnosticsScreen
import com.dialmesh.app.ui.screens.HomeScreen
import com.dialmesh.app.ui.screens.IncomingCallGlobalBanner
import com.dialmesh.app.ui.screens.MessagesScreen
import com.dialmesh.app.ui.screens.RelayScreen
import com.dialmesh.app.ui.screens.RenamePeerAliasDialog
import com.dialmesh.app.ui.screens.SafetyNumberVerificationDialog
import com.dialmesh.app.ui.screens.SettingsScreen
import com.dialmesh.app.ui.theme.AmoledPalette
import com.dialmesh.app.ui.theme.DialMeshMotion
import com.dialmesh.app.ui.theme.LocalAnimationIntensity
import com.dialmesh.app.ui.theme.LocalReduceMotion
import com.dialmesh.audio.AudioRouteType
import com.dialmesh.storage.AnimationIntensity
import com.dialmesh.storage.AudioQualityProfile
import com.dialmesh.storage.PrivacyAuthPolicy
import com.dialmesh.storage.ThemeMode
import com.dialmesh.storage.TrustedPeerRecord

/**
 * DialMesh 3.0 Root AMOLED Monochrome Navigation Shell (Section 4).
 *
 * - Exact 6 primary sections: Accueil, Appareils, Appels, Relais, Diagnostics, Paramètres.
 * - Adaptive layout: persistent bottom NavigationBar on phones, NavigationRail on >= 600dp screens.
 * - Preserves scroll/UI state across tabs via [rememberSaveableStateHolder].
 * - Coherent Android system Back navigation via [BackHandler].
 */
@Composable
fun DialMeshAppShell(
    state: AppUiState,
    onNavigate: (DialMeshScreen) -> Unit,
    onNavigateBack: () -> Boolean,
    onRequestBluetoothPermissions: () -> Unit,
    onRequestEnableBluetooth: () -> Unit,
    onRequestDiscoverable: () -> Unit,
    onRefreshBluetoothHardware: () -> Unit,
    onStartDiscovery: () -> Unit,
    onStopDiscovery: () -> Unit,
    onRefreshBonded: () -> Unit,
    onSelectPeerFilter: (PeerFilterTab) -> Unit,
    onConnectRfcomm: (PeerListItemUi) -> Unit,
    onDisconnectRfcomm: (PeerListItemUi) -> Unit,
    onTogglePeerFavorite: (PeerListItemUi) -> Unit,
    onOpenRenamePeer: (PeerListItemUi) -> Unit,
    onSavePeerAlias: (String, String) -> Unit,
    onDismissRenamePeer: () -> Unit,
    onClearConnectionHistory: () -> Unit,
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
    onRunAllDiagnosticTests: () -> Unit,
    onRunSingleDiagnosticTest: (DiagnosticTestType) -> Unit,
    onCopyDiagnosticReport: () -> Unit,
    onClearLogs: () -> Unit,
    onUpdateDisplayName: (String) -> Unit,
    onUpdateThemeMode: (ThemeMode) -> Unit,
    onUpdateReduceAnimations: (Boolean) -> Unit,
    onUpdateAnimationIntensity: (AnimationIntensity) -> Unit,
    onUpdateHapticFeedback: (Boolean) -> Unit,
    onUpdateSoundNotifications: (Boolean) -> Unit,
    onUpdateBleDiscovery: (Boolean) -> Unit,
    onUpdateAutoReconnect: (Boolean) -> Unit,
    onUpdateAudioQuality: (AudioQualityProfile) -> Unit,
    onUpdateMaxRelayConnections: (Int) -> Unit,
    onUpdatePrivacyPolicy: (PrivacyAuthPolicy) -> Unit,
    onToggleTrustedPeerVerified: (TrustedPeerRecord) -> Unit,
    onRemoveTrustedPeer: (String) -> Unit,
    onUpdatePersistentNotifications: (Boolean) -> Unit,
    onUpdateVerboseDiagnostics: (Boolean) -> Unit,
    onUpdateMessagingReadReceipts: (Boolean) -> Unit = {},
    onUpdateRelayStoreAndForward: (Boolean) -> Unit = {},
    onUpdateRelayMessageRetentionMinutes: (Int) -> Unit = {},
    onOpenConversationById: (String) -> Unit = {},
    onOpenConversationWithPeer: (PeerListItemUi) -> Unit = {},
    onCloseActiveConversation: () -> Unit = {},
    onSendTextMessage: (String, String) -> Unit = { _, _ -> },
    onRetryTextMessage: (String) -> Unit = {},
    onDeleteTextMessage: (String) -> Unit = {},
    onDeleteConversation: (String) -> Unit = {},
    onToggleConversationFavorite: (String, Boolean) -> Unit = { _, _ -> },
    onOpenNewConversationPicker: () -> Unit = {},
    onDismissNewConversationPicker: () -> Unit = {},
    onOpenConversationInfo: () -> Unit = {},
    onDismissConversationInfo: () -> Unit = {},
    onResetDefaults: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = LocalReduceMotion.current
    val intensity = LocalAnimationIntensity.current
    val stateHolder = rememberSaveableStateHolder()

    BackHandler(
        enabled = state.currentScreen != DialMeshScreen.HOME ||
            state.safetyDialog != null ||
            state.renamePeerDialog != null ||
            state.showNewConversationPicker ||
            state.showConversationInfo ||
            state.activeConversationIdHex != null,
    ) {
        onNavigateBack()
    }

    val navTabs = listOf(
        Triple(DialMeshScreen.HOME, Icons.Rounded.Dashboard, "Accueil"),
        Triple(DialMeshScreen.MESSAGES, Icons.Rounded.ChatBubbleOutline, "Messages"),
        Triple(DialMeshScreen.DEVICES, Icons.Rounded.Hub, "Appareils"),
        Triple(DialMeshScreen.CALL, Icons.Rounded.Call, "Appels"),
        Triple(DialMeshScreen.RELAY, Icons.Rounded.Router, "Relais"),
        Triple(DialMeshScreen.DIAGNOSTICS, Icons.Rounded.MonitorHeart, "Diag"),
        Triple(DialMeshScreen.SETTINGS, Icons.Rounded.Settings, "Réglages"),
    )

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = AmoledPalette.PureBlack,
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                if (!useNavRail) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        HorizontalDivider(color = AmoledPalette.SubtleBorder, thickness = 1.dp)
                        NavigationBar(
                            containerColor = AmoledPalette.SecondaryBlack,
                            tonalElevation = 0.dp,
                        ) {
                            navTabs.forEach { (screen, icon, label) ->
                                val selected = state.currentScreen == screen ||
                                    (screen == DialMeshScreen.DEVICES && state.currentScreen == DialMeshScreen.BLUETOOTH)
                                val iconScale by animateFloatAsState(
                                    targetValue = if (selected && !reduceMotion) 1.08f else 1.0f,
                                    animationSpec = tween(DialMeshMotion.scaledMs(DialMeshMotion.FAST_MS, reduceMotion, intensity)),
                                    label = "navIconScale",
                                )
                                val onClick = rememberHapticClick { onNavigate(screen) }
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = onClick,
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = AmoledPalette.TextPrimary,
                                        selectedTextColor = AmoledPalette.TextPrimary,
                                        indicatorColor = AmoledPalette.SecondarySurface,
                                        unselectedIconColor = AmoledPalette.TextSecondary,
                                        unselectedTextColor = AmoledPalette.TextSecondary,
                                    ),
                                    icon = {
                                        BadgedBox(
                                            badge = {
                                                val showBadge = (screen == DialMeshScreen.CALL && state.callUi.isCallActiveOrPending) ||
                                                    (screen == DialMeshScreen.MESSAGES && state.messagingSnapshot.totalUnreadCount > 0) ||
                                                    (screen == DialMeshScreen.RELAY && state.relayState.userConsentEnabled)
                                                if (showBadge) {
                                                    Badge(containerColor = AmoledPalette.TextPrimary)
                                                }
                                            },
                                        ) {
                                            Icon(
                                                imageVector = icon,
                                                contentDescription = label,
                                                modifier = Modifier.scale(iconScale),
                                            )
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
                    }
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (useNavRail) {
                    NavigationRail(
                        containerColor = AmoledPalette.SecondaryBlack,
                        modifier = Modifier.fillMaxHeight(),
                    ) {
                        navTabs.forEach { (screen, icon, label) ->
                            val selected = state.currentScreen == screen ||
                                (screen == DialMeshScreen.DEVICES && state.currentScreen == DialMeshScreen.BLUETOOTH)
                            NavigationRailItem(
                                selected = selected,
                                onClick = rememberHapticClick { onNavigate(screen) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = AmoledPalette.TextPrimary,
                                    selectedTextColor = AmoledPalette.TextPrimary,
                                    indicatorColor = AmoledPalette.SecondarySurface,
                                    unselectedIconColor = AmoledPalette.TextSecondary,
                                    unselectedTextColor = AmoledPalette.TextSecondary,
                                ),
                                icon = { Icon(icon, contentDescription = label) },
                                label = { Text(label, maxLines = 1, style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                    VerticalDivider(color = AmoledPalette.SubtleBorder, thickness = 1.dp)
                }

                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    AnimatedVisibility(
                        visible = state.callUi.isIncomingRinging && state.currentScreen != DialMeshScreen.CALL,
                        enter = DialMeshMotion.bannerEnter(reduceMotion, intensity),
                        exit = DialMeshMotion.bannerExit(reduceMotion, intensity),
                    ) {
                        IncomingCallGlobalBanner(
                            callUi = state.callUi,
                            onAccept = onAcceptIncoming,
                            onReject = onRejectIncoming,
                        )
                    }

                    AnimatedVisibility(
                        visible = state.transientBannerMessage != null,
                        enter = DialMeshMotion.bannerEnter(reduceMotion, intensity),
                        exit = DialMeshMotion.bannerExit(reduceMotion, intensity),
                    ) {
                        state.transientBannerMessage?.let { msg ->
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 6.dp),
                                shape = RoundedCornerShape(14.dp),
                                color = AmoledPalette.SecondarySurface,
                                border = BorderStroke(1.dp, AmoledPalette.StrongBorder),
                            ) {
                                Text(
                                    text = msg,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AmoledPalette.TextPrimary,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                )
                            }
                        }
                    }

                    Box(modifier = Modifier.weight(1f)) {
                        AnimatedContent(
                            targetState = state.currentScreen,
                            transitionSpec = { DialMeshMotion.screenTransition(reduceMotion, intensity) },
                            label = "screenTransition",
                        ) { targetScreen ->
                            stateHolder.SaveableStateProvider(key = targetScreen.route) {
                                when (targetScreen) {
                                    DialMeshScreen.HOME -> HomeScreen(
                                        state = state,
                                        onRequestBluetoothPermissions = onRequestBluetoothPermissions,
                                        onRequestEnableBluetooth = onRequestEnableBluetooth,
                                        onStartDiscovery = onStartDiscovery,
                                        onStopDiscovery = onStopDiscovery,
                                        onRequestDiscoverable = onRequestDiscoverable,
                                        onSetRelayEnabled = onSetRelayEnabled,
                                        onCallPeer = onCallPeer,
                                        onNavigateToDevices = { onNavigate(DialMeshScreen.DEVICES) },
                                        onNavigateToBluetooth = { onNavigate(DialMeshScreen.BLUETOOTH) },
                                        onNavigateToCall = { onNavigate(DialMeshScreen.CALL) },
                                        onNavigateToRelay = { onNavigate(DialMeshScreen.RELAY) },
                                        onNavigateToDiagnostics = { onNavigate(DialMeshScreen.DIAGNOSTICS) },
                                    )

                                    DialMeshScreen.MESSAGES -> MessagesScreen(
                                        state = state,
                                        onOpenConversationById = onOpenConversationById,
                                        onOpenConversationWithPeer = onOpenConversationWithPeer,
                                        onCloseActiveConversation = onCloseActiveConversation,
                                        onSendTextMessage = onSendTextMessage,
                                        onRetryMessage = onRetryTextMessage,
                                        onDeleteMessage = onDeleteTextMessage,
                                        onDeleteConversation = onDeleteConversation,
                                        onToggleFavorite = onToggleConversationFavorite,
                                        onOpenNewPicker = onOpenNewConversationPicker,
                                        onDismissNewPicker = onDismissNewConversationPicker,
                                        onOpenConversationInfo = onOpenConversationInfo,
                                        onDismissConversationInfo = onDismissConversationInfo,
                                        onStartDiscovery = onStartDiscovery,
                                    )

                                    DialMeshScreen.DEVICES -> DevicesScreen(
                                        state = state,
                                        onStartDiscovery = onStartDiscovery,
                                        onStopDiscovery = onStopDiscovery,
                                        onRefreshBonded = onRefreshBonded,
                                        onRequestDiscoverable = onRequestDiscoverable,
                                        onSelectFilter = onSelectPeerFilter,
                                        onOpenBluetoothTech = { onNavigate(DialMeshScreen.BLUETOOTH) },
                                        onConnectRfcomm = onConnectRfcomm,
                                        onDisconnectRfcomm = onDisconnectRfcomm,
                                        onCallPeer = onCallPeer,
                                        onInspectSafety = onInspectPeerSafety,
                                        onToggleFavorite = onTogglePeerFavorite,
                                        onRenamePeer = onOpenRenamePeer,
                                        onClearHistory = onClearConnectionHistory,
                                    )

                                    DialMeshScreen.BLUETOOTH -> BluetoothScreen(
                                        state = state,
                                        onNavigateBack = { onNavigateBack() },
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
                                        onRunAllTests = onRunAllDiagnosticTests,
                                        onRunSingleTest = onRunSingleDiagnosticTest,
                                        onCopyReport = onCopyDiagnosticReport,
                                        onClearLogs = onClearLogs,
                                        onOpenBluetoothTech = { onNavigate(DialMeshScreen.BLUETOOTH) },
                                    )

                                    DialMeshScreen.SETTINGS -> SettingsScreen(
                                        state = state,
                                        onUpdateDisplayName = onUpdateDisplayName,
                                        onUpdateThemeMode = onUpdateThemeMode,
                                        onUpdateReduceAnimationsOverride = onUpdateReduceAnimations,
                                        onUpdateAnimationIntensity = onUpdateAnimationIntensity,
                                        onUpdateHapticFeedback = onUpdateHapticFeedback,
                                        onUpdateSoundNotifications = onUpdateSoundNotifications,
                                        onUpdateBleDiscovery = onUpdateBleDiscovery,
                                        onUpdateAutoReconnect = onUpdateAutoReconnect,
                                        onUpdateAudioQuality = onUpdateAudioQuality,
                                        onSetRelayEnabled = onSetRelayEnabled,
                                        onUpdateMaxRelayConnections = onUpdateMaxRelayConnections,
                                        onUpdatePrivacyPolicy = onUpdatePrivacyPolicy,
                                        onToggleTrustedPeerVerified = onToggleTrustedPeerVerified,
                                        onRemoveTrustedPeer = onRemoveTrustedPeer,
                                        onUpdatePersistentNotifications = onUpdatePersistentNotifications,
                                        onUpdateVerboseDiagnostics = onUpdateVerboseDiagnostics,
                                        onUpdateMessagingReadReceipts = onUpdateMessagingReadReceipts,
                                        onUpdateRelayStoreAndForward = onUpdateRelayStoreAndForward,
                                        onUpdateRelayMessageRetentionMinutes = onUpdateRelayMessageRetentionMinutes,
                                        onNavigateToDiagnostics = { onNavigate(DialMeshScreen.DIAGNOSTICS) },
                                        onResetDefaults = onResetDefaults,
                                    )
                                }
                            }
                        }
                    }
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

    state.renamePeerDialog?.let { dialog ->
        RenamePeerAliasDialog(
            dialog = dialog,
            onSaveAlias = { alias -> onSavePeerAlias(dialog.profileKey, alias) },
            onDismiss = onDismissRenamePeer,
        )
    }
}
