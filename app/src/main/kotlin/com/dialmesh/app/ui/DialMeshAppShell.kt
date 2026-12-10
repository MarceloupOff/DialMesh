package com.dialmesh.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dialmesh.app.R
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.model.DialMeshScreen
import com.dialmesh.app.model.PeerFilterTab
import com.dialmesh.app.model.PeerListItemUi
import com.dialmesh.app.ui.components.rememberHapticClick
import com.dialmesh.app.ui.screens.BluetoothScreen
import com.dialmesh.app.ui.screens.CallScreen
import com.dialmesh.app.ui.screens.ContactsScreen
import com.dialmesh.app.ui.screens.HomeScreen
import com.dialmesh.app.ui.screens.IncomingCallGlobalBanner
import com.dialmesh.app.ui.screens.MessagesScreen
import com.dialmesh.app.ui.screens.RenamePeerAliasDialog
import com.dialmesh.app.ui.screens.SafetyNumberVerificationDialog
import com.dialmesh.app.ui.screens.SettingsScreen
import com.dialmesh.app.ui.theme.AmoledPalette
import com.dialmesh.app.ui.theme.DialMeshMotion
import com.dialmesh.app.ui.theme.LocalAnimationIntensity
import com.dialmesh.app.ui.theme.LocalReduceMotion
import com.dialmesh.app.ui.theme.tactilePressScale
import com.dialmesh.audio.AudioRouteType
import kotlin.math.abs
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
    onUpdateDisplayName: (String) -> Unit,
    onUpdateThemeMode: (ThemeMode) -> Unit,
    onUpdateReduceAnimations: (Boolean) -> Unit,
    onUpdateAnimationIntensity: (AnimationIntensity) -> Unit,
    onUpdateHapticFeedback: (Boolean) -> Unit,
    onUpdateSoundNotifications: (Boolean) -> Unit,
    onUpdateBleDiscovery: (Boolean) -> Unit,
    onUpdateAutoReconnect: (Boolean) -> Unit,
    onUpdateAudioQuality: (AudioQualityProfile) -> Unit,
    onUpdatePrivacyPolicy: (PrivacyAuthPolicy) -> Unit,
    onToggleTrustedPeerVerified: (TrustedPeerRecord) -> Unit,
    onRemoveTrustedPeer: (String) -> Unit,
    onUpdatePersistentNotifications: (Boolean) -> Unit,
    onUpdateMessagingReadReceipts: (Boolean) -> Unit = {},
    onOpenConversationById: (String) -> Unit = {},
    onOpenConversationWithPeer: (PeerListItemUi) -> Unit = {},
    onCloseActiveConversation: () -> Unit = {},
    onSendTextMessage: (String, String) -> Unit = { _, _ -> },
    onSendMediaChunks: (String, List<String>) -> Unit = { _, _ -> },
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
        enabled = state.currentScreen != DialMeshScreen.MESSAGES ||
            state.safetyDialog != null ||
            state.renamePeerDialog != null ||
            state.showNewConversationPicker ||
            state.showConversationInfo ||
            state.activeConversationIdHex != null,
    ) {
        onNavigateBack()
    }

    val navTabs = listOf(
        Triple(DialMeshScreen.MESSAGES, Icons.Rounded.ChatBubbleOutline, stringResource(R.string.nav_messages)),
        Triple(DialMeshScreen.CONTACTS, Icons.Rounded.Contacts, stringResource(R.string.nav_contacts)),
        Triple(DialMeshScreen.CALL, Icons.Rounded.Call, stringResource(R.string.nav_calls)),
    )

    var showOverflowMenu by remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()
    val latestScreen by rememberUpdatedState(state.currentScreen)

    val initialTabIndex = navTabs.indexOfFirst { it.first == state.currentScreen }.coerceAtLeast(0)
    val pagerState = rememberPagerState(initialPage = initialTabIndex, pageCount = { navTabs.size })

    LaunchedEffect(state.currentScreen) {
        val targetIdx = navTabs.indexOfFirst { it.first == state.currentScreen }
        if (targetIdx >= 0 && targetIdx != pagerState.currentPage && !pagerState.isScrollInProgress) {
            if (reduceMotion) {
                pagerState.scrollToPage(targetIdx)
            } else {
                pagerState.animateScrollToPage(
                    page = targetIdx,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
                )
            }
        }
    }

    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .collect { page ->
                val targetScreen = navTabs[page].first
                if (latestScreen.isPrimaryTab && latestScreen != targetScreen) {
                    onNavigate(targetScreen)
                }
            }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        AmoledPalette.AmbientGlow,
                        AmoledPalette.PureBlack,
                        AmoledPalette.PureBlack,
                    ),
                ),
            ),
    ) {
        val useNavRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                if (!useNavRail && state.currentScreen.isPrimaryTab) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 24.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(66.dp),
                            shape = RoundedCornerShape(33.dp),
                            color = Color.Transparent,
                            border = BorderStroke(
                                width = 0.9.dp,
                                brush = Brush.verticalGradient(
                                    colors = listOf(
                                        AmoledPalette.GlassBorderTop,
                                        AmoledPalette.GlassBorderBottom,
                                    ),
                                ),
                            ),
                            shadowElevation = 14.dp,
                        ) {
                            BoxWithConstraints(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        brush = Brush.verticalGradient(
                                            colors = listOf(
                                                AmoledPalette.GlassSurfaceTop.copy(alpha = 0.80f),
                                                AmoledPalette.GlassSurfaceBottom.copy(alpha = 0.86f),
                                            ),
                                        ),
                                    )
                                    .padding(5.dp),
                            ) {
                                val tabCount = navTabs.size
                                val slotWidthDp = maxWidth / tabCount
                                val slotWidthPx = constraints.maxWidth.toFloat() / tabCount

                                // Liquid Glass sliding lens indicator with subtle stretch during swipe
                                Box(
                                    modifier = Modifier
                                        .offset {
                                            val pos = (pagerState.currentPage + pagerState.currentPageOffsetFraction)
                                                .coerceIn(0f, (tabCount - 1).toFloat())
                                            IntOffset((slotWidthPx * pos).roundToInt(), 0)
                                        }
                                        .graphicsLayer {
                                            val stretch = abs(pagerState.currentPageOffsetFraction).coerceIn(0f, 0.5f)
                                            scaleX = 1f + stretch * 0.14f
                                            scaleY = 1f - stretch * 0.05f
                                        }
                                        .width(slotWidthDp)
                                        .fillMaxHeight()
                                        .clip(RoundedCornerShape(28.dp))
                                        .background(
                                            brush = Brush.verticalGradient(
                                                colors = listOf(
                                                    AmoledPalette.GlassPillTop,
                                                    AmoledPalette.GlassPillBottom,
                                                ),
                                            ),
                                        )
                                        .border(
                                            width = 0.85.dp,
                                            brush = Brush.verticalGradient(
                                                colors = listOf(
                                                    AmoledPalette.GlassPillBorder,
                                                    Color(0x18FFFFFF),
                                                ),
                                            ),
                                            shape = RoundedCornerShape(28.dp),
                                        ),
                                )

                                Row(
                                    modifier = Modifier.fillMaxSize(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    navTabs.forEachIndexed { index, (screen, icon, label) ->
                                        val selected = pagerState.currentPage == index
                                        val contentTint by animateColorAsState(
                                            targetValue = if (selected) Color.White else AmoledPalette.TextSecondary,
                                            animationSpec = tween(if (reduceMotion) 1 else 200),
                                            label = "navTabTint",
                                        )
                                        val iconScale by animateFloatAsState(
                                            targetValue = if (selected && !reduceMotion) 1.14f else 1.0f,
                                            animationSpec = if (reduceMotion) {
                                                tween(1)
                                            } else {
                                                spring(
                                                    dampingRatio = Spring.DampingRatioMediumBouncy,
                                                    stiffness = Spring.StiffnessMedium,
                                                )
                                            },
                                            label = "navIconScale",
                                        )
                                        val iconOffsetY by animateFloatAsState(
                                            targetValue = if (selected && !reduceMotion) -1.5f else 0f,
                                            animationSpec = if (reduceMotion) {
                                                tween(1)
                                            } else {
                                                spring(
                                                    dampingRatio = Spring.DampingRatioMediumBouncy,
                                                    stiffness = Spring.StiffnessMedium,
                                                )
                                            },
                                            label = "navIconOffsetY",
                                        )
                                        val interactionSource = remember { MutableInteractionSource() }
                                        val onClick = rememberHapticClick {
                                            onNavigate(screen)
                                            coroutineScope.launch {
                                                if (reduceMotion) {
                                                    pagerState.scrollToPage(index)
                                                } else {
                                                    pagerState.animateScrollToPage(
                                                        page = index,
                                                        animationSpec = spring(
                                                            dampingRatio = Spring.DampingRatioNoBouncy,
                                                            stiffness = Spring.StiffnessMediumLow,
                                                        ),
                                                    )
                                                }
                                            }
                                        }
                                        val showBadge = (screen == DialMeshScreen.CALL && state.callUi.isCallActiveOrPending) ||
                                            (screen == DialMeshScreen.MESSAGES && state.messagingSnapshot.totalUnreadCount > 0)

                                        Column(
                                            modifier = Modifier
                                                .weight(1f)
                                                .fillMaxHeight()
                                                .tactilePressScale(interactionSource)
                                                .clip(RoundedCornerShape(28.dp))
                                                .clickable(
                                                    interactionSource = interactionSource,
                                                    indication = null,
                                                    onClick = onClick,
                                                ),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                                        ) {
                                            BadgedBox(
                                                badge = {
                                                    if (showBadge) {
                                                        Badge(containerColor = AmoledPalette.Accent)
                                                    }
                                                },
                                            ) {
                                                val tabIcon = if (screen == DialMeshScreen.MESSAGES && selected) {
                                                    Icons.AutoMirrored.Rounded.Chat
                                                } else {
                                                    icon
                                                }
                                                Icon(
                                                    imageVector = tabIcon,
                                                    contentDescription = label,
                                                    tint = contentTint,
                                                    modifier = Modifier
                                                        .size(22.dp)
                                                        .graphicsLayer {
                                                            scaleX = iconScale
                                                            scaleY = iconScale
                                                            translationY = iconOffsetY
                                                        },
                                                )
                                            }
                                            Text(
                                                text = label,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                                ),
                                                color = contentTint,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
        ) { _ ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding(),
            ) {
                if (useNavRail && state.currentScreen.isPrimaryTab) {
                    NavigationRail(
                        containerColor = AmoledPalette.SecondaryBlack,
                        modifier = Modifier.fillMaxHeight(),
                    ) {
                        navTabs.forEach { (screen, icon, label) ->
                            val selected = state.currentScreen == screen ||
                                (screen == DialMeshScreen.CONTACTS && state.currentScreen == DialMeshScreen.BLUETOOTH)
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
                        when (state.currentScreen) {
                            DialMeshScreen.BLUETOOTH -> {
                                stateHolder.SaveableStateProvider(key = DialMeshScreen.BLUETOOTH.route) {
                                    BluetoothScreen(
                                        state = state,
                                        onNavigateBack = { onNavigateBack() },
                                        onRefreshHardware = onRefreshBluetoothHardware,
                                        onRequestPermissions = onRequestBluetoothPermissions,
                                    )
                                }
                            }

                            DialMeshScreen.SETTINGS -> {
                                Column(modifier = Modifier.fillMaxSize()) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        IconButton(onClick = rememberHapticClick { onNavigateBack() }) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                                contentDescription = stringResource(R.string.nav_back),
                                                tint = AmoledPalette.TextPrimary,
                                            )
                                        }
                                        Text(
                                            text = stringResource(R.string.nav_settings),
                                            style = MaterialTheme.typography.titleLarge,
                                            color = AmoledPalette.TextPrimary,
                                        )
                                    }
                                    Box(modifier = Modifier.weight(1f)) {
                                        stateHolder.SaveableStateProvider(key = DialMeshScreen.SETTINGS.route) {
                                            SettingsScreen(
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
                                                onUpdatePrivacyPolicy = onUpdatePrivacyPolicy,
                                                onToggleTrustedPeerVerified = onToggleTrustedPeerVerified,
                                                onRemoveTrustedPeer = onRemoveTrustedPeer,
                                                onUpdatePersistentNotifications = onUpdatePersistentNotifications,
                                                onUpdateMessagingReadReceipts = onUpdateMessagingReadReceipts,
                                                onResetDefaults = onResetDefaults,
                                            )
                                        }
                                    }
                                }
                            }

                            else -> {
                                HorizontalPager(
                                    state = pagerState,
                                    userScrollEnabled = state.activeConversationIdHex == null,
                                    beyondViewportPageCount = 1,
                                    modifier = Modifier.fillMaxSize(),
                                ) { page ->
                                    val targetScreen = navTabs[page].first
                                    stateHolder.SaveableStateProvider(key = targetScreen.route) {
                                        when (targetScreen) {
                                            DialMeshScreen.MESSAGES -> MessagesScreen(
                                                state = state,
                                                onOpenConversationById = onOpenConversationById,
                                                onOpenConversationWithPeer = onOpenConversationWithPeer,
                                                onCloseActiveConversation = onCloseActiveConversation,
                                                onSendTextMessage = onSendTextMessage,
                                                onSendMediaChunks = onSendMediaChunks,
                                                onRetryMessage = onRetryTextMessage,
                                                onDeleteMessage = onDeleteTextMessage,
                                                onDeleteConversation = onDeleteConversation,
                                                onToggleFavorite = onToggleConversationFavorite,
                                                onOpenNewPicker = onOpenNewConversationPicker,
                                                onDismissNewPicker = onDismissNewConversationPicker,
                                                onOpenConversationInfo = onOpenConversationInfo,
                                                onDismissConversationInfo = onDismissConversationInfo,
                                                onStartDiscovery = onStartDiscovery,
                                                onOpenSettings = { onNavigate(DialMeshScreen.SETTINGS) },
                                            )

                                            DialMeshScreen.CONTACTS -> ContactsScreen(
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
                                                onMessagePeer = onOpenConversationWithPeer,
                                                onInspectSafety = onInspectPeerSafety,
                                                onToggleFavorite = onTogglePeerFavorite,
                                                onRenamePeer = onOpenRenamePeer,
                                                onClearHistory = onClearConnectionHistory,
                                                onOpenSettings = { onNavigate(DialMeshScreen.SETTINGS) },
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
                                                onNavigateToContacts = { onNavigate(DialMeshScreen.CONTACTS) },
                                                onOpenSettings = { onNavigate(DialMeshScreen.SETTINGS) },
                                            )

                                            else -> Unit
                                        }
                                    }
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
