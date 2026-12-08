package com.dialmesh.app.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.model.PeerConnectivityBadge
import com.dialmesh.app.model.PeerFilterTab
import com.dialmesh.app.model.PeerListItemUi
import com.dialmesh.app.ui.components.BluetoothScanRadarIndicator
import com.dialmesh.app.ui.components.ConnectingArcIndicator
import com.dialmesh.app.ui.components.ExpandableSectionCard
import com.dialmesh.app.ui.components.ModernSectionCard
import com.dialmesh.app.ui.components.MonochromeStatusBadge
import com.dialmesh.app.ui.components.MonochromeTone
import com.dialmesh.app.ui.components.PrimaryActionButton
import com.dialmesh.app.ui.components.SecondaryActionButton
import com.dialmesh.app.ui.components.SettingsOverflowMenuButton
import com.dialmesh.app.ui.components.rememberHapticClick
import com.dialmesh.app.ui.theme.AmoledPalette
import com.dialmesh.app.ui.theme.DialMeshMotion
import com.dialmesh.app.ui.theme.LocalReduceMotion
import com.dialmesh.app.ui.theme.staggeredEntrance
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * DialMesh AMOLED Contacts & Bluetooth Discovery Screen.
 * Includes: Classic + BLE discovery, Favorites, Local renaming, Technical link info,
 * Connection history, direct Message/Call actions, and access to Bluetooth Technologies.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ContactsScreen(
    state: AppUiState,
    onStartDiscovery: () -> Unit,
    onStopDiscovery: () -> Unit,
    onRefreshBonded: () -> Unit,
    onRequestDiscoverable: () -> Unit,
    onSelectFilter: (PeerFilterTab) -> Unit,
    onOpenBluetoothTech: () -> Unit,
    onConnectRfcomm: (PeerListItemUi) -> Unit,
    onDisconnectRfcomm: (PeerListItemUi) -> Unit,
    onCallPeer: (PeerListItemUi) -> Unit,
    onMessagePeer: (PeerListItemUi) -> Unit,
    onInspectSafety: (PeerListItemUi) -> Unit,
    onToggleFavorite: (PeerListItemUi) -> Unit,
    onRenamePeer: (PeerListItemUi) -> Unit,
    onClearHistory: () -> Unit,
    onOpenSettings: () -> Unit = {},
) {
    val scanning = state.isDiscoveringBluetooth || state.isBleScanning
    val visiblePeers = state.filteredPeers

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "contacts_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Contacts",
                        style = MaterialTheme.typography.headlineMedium,
                        color = AmoledPalette.TextPrimary,
                    )
                    Text(
                        text = "Contacts à proximité, favoris et historique",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmoledPalette.TextSecondary,
                    )
                }
                SettingsOverflowMenuButton(onOpenSettings = onOpenSettings)
            }
        }

        // Bluetooth Scanner Card with circular monochrome radar
        item(key = "contacts_scanner_card") {
            ModernSectionCard(
                modifier = Modifier.staggeredEntrance(1),
                borderColor = if (scanning) AmoledPalette.TextPrimary else AmoledPalette.SubtleBorder,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    BluetoothScanRadarIndicator(isScanning = scanning, size = 68.dp)
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = if (scanning) "Recherche en cours" else "Recherche en veille",
                            style = MaterialTheme.typography.titleMedium,
                            color = AmoledPalette.TextPrimary,
                        )
                        Text(
                            text = if (scanning) {
                                "Détection des contacts à proximité…"
                            } else {
                                "${state.peers.size} connu(s) • ${state.connectedDirectCount} connecté(s)"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = AmoledPalette.TextSecondary,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PrimaryActionButton(
                        text = if (scanning) "Arrêter" else "Scanner",
                        onClick = if (scanning) onStopDiscovery else onStartDiscovery,
                        icon = Icons.AutoMirrored.Rounded.BluetoothSearching,
                        modifier = Modifier.weight(1f),
                    )
                    SecondaryActionButton(
                        text = "Associés",
                        onClick = onRefreshBonded,
                        icon = Icons.Rounded.Refresh,
                        modifier = Modifier.weight(1f),
                    )
                    SecondaryActionButton(
                        text = "Visible",
                        onClick = onRequestDiscoverable,
                        icon = Icons.Rounded.Bluetooth,
                    )
                }
            }
        }

        // Single-line compact Liquid Glass filter pills (Tous / Favoris / Connectés / Détectés)
        item(key = "contacts_filters") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .staggeredEntrance(2),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PeerFilterTab.entries.forEach { tab ->
                    val selected = state.activePeerFilter == tab
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clip(CircleShape)
                            .clickable(onClick = rememberHapticClick { onSelectFilter(tab) }),
                        shape = CircleShape,
                        color = if (selected) AmoledPalette.AccentSubtle else AmoledPalette.CardBlack,
                        border = BorderStroke(
                            width = 0.85.dp,
                            color = if (selected) AmoledPalette.GlassPillBorder else AmoledPalette.SubtleBorder,
                        ),
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 9.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = tab.frenchLabel,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                                color = if (selected) AmoledPalette.Accent else AmoledPalette.TextLight,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        if (visiblePeers.isEmpty()) {
            item(key = "contacts_empty") {
                ModernSectionCard(
                    title = when (state.activePeerFilter) {
                        PeerFilterTab.FAVORITES -> "Aucun favori enregistré"
                        PeerFilterTab.CONNECTED -> "Aucune connexion active"
                        PeerFilterTab.DISCOVERED -> "Aucun contact détecté lors du scan"
                        PeerFilterTab.ALL -> "Aucun contact disponible"
                    },
                    subtitle = "Appuyez sur Rechercher pour trouver des contacts autour de vous",
                    icon = Icons.AutoMirrored.Rounded.BluetoothSearching,
                ) {
                    Text(
                        text = "Les contacts détectés ou associés à proximité apparaîtront ici.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmoledPalette.TextSecondary,
                    )
                }
            }
        } else {
            items(visiblePeers, key = { it.key }) { peer ->
                ContactCard(
                    peer = peer,
                    onConnect = { onConnectRfcomm(peer) },
                    onDisconnect = { onDisconnectRfcomm(peer) },
                    onCall = { onCallPeer(peer) },
                    onMessage = { onMessagePeer(peer) },
                    onInspectSafety = { onInspectSafety(peer) },
                    onToggleFavorite = { onToggleFavorite(peer) },
                    onRename = { onRenamePeer(peer) },
                    modifier = Modifier.animateItem(),
                )
            }
        }

        // Persisted Connection History Panel
        item(key = "contacts_history") {
            ExpandableSectionCard(
                modifier = Modifier.staggeredEntrance(3),
                title = "Historique (${state.connectionHistory.size})",
                subtitle = "Connexions récentes sur cet appareil",
                icon = Icons.Rounded.History,
                initiallyExpanded = false,
            ) {
                if (state.connectionHistory.isEmpty()) {
                    Text(
                        text = "Aucune connexion enregistrée pour le moment.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmoledPalette.TextSecondary,
                    )
                } else {
                    state.connectionHistory.take(15).forEach { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${item.peerName} • ${item.eventType.frenchLabel}",
                                style = MaterialTheme.typography.bodySmall,
                                color = AmoledPalette.TextPrimary,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = formatShortTime(item.timestampMs),
                                style = MaterialTheme.typography.labelSmall,
                                color = AmoledPalette.TextMuted,
                            )
                        }
                    }
                    SecondaryActionButton(
                        text = "Effacer l'historique",
                        onClick = onClearHistory,
                        icon = Icons.Rounded.DeleteOutline,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun ContactCard(
    peer: PeerListItemUi,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onCall: () -> Unit,
    onMessage: () -> Unit,
    onInspectSafety: () -> Unit,
    onToggleFavorite: () -> Unit,
    onRename: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = LocalReduceMotion.current
    val isConnected = peer.connectivity == PeerConnectivityBadge.DIRECT_CONNECTED
    val isConnecting = peer.connectivity == PeerConnectivityBadge.CONNECTING

    val badgeTone = when (peer.connectivity) {
        PeerConnectivityBadge.DIRECT_CONNECTED -> MonochromeTone.SOLID_WHITE
        PeerConnectivityBadge.REACHABLE_VIA_RELAY,
        PeerConnectivityBadge.CONNECTING,
        PeerConnectivityBadge.GATT_SIGNALING_ONLY,
        -> MonochromeTone.OUTLINED_WHITE
        PeerConnectivityBadge.DISCONNECTED,
        PeerConnectivityBadge.UNAVAILABLE,
        -> MonochromeTone.ALERT_MONOCHROME
        PeerConnectivityBadge.DISCOVERED_NEARBY,
        PeerConnectivityBadge.PAIRED_OFFLINE,
        -> MonochromeTone.MUTED_GRAY
    }

    ModernSectionCard(
        modifier = modifier,
        containerColor = if (isConnected) AmoledPalette.SecondarySurface else AmoledPalette.CardBlack,
        borderColor = if (isConnected) AmoledPalette.TextPrimary else AmoledPalette.SubtleBorder,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = peer.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    color = AmoledPalette.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                )
                if (peer.customAlias != null) {
                    Text(
                        text = peer.originalName,
                        style = MaterialTheme.typography.bodySmall,
                        color = AmoledPalette.TextSecondary,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (peer.nodeIdHex != null) {
                    IconButton(onClick = rememberHapticClick(onMessage)) {
                        Icon(
                            imageVector = Icons.Rounded.ChatBubbleOutline,
                            contentDescription = "Envoyer un message",
                            tint = AmoledPalette.TextSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                val favScale by animateFloatAsState(
                    targetValue = if (peer.isFavorite && !reduceMotion) 1.18f else 1.0f,
                    animationSpec = if (reduceMotion) {
                        tween(1)
                    } else {
                        spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessMedium,
                        )
                    },
                    label = "favStarScale",
                )
                IconButton(onClick = rememberHapticClick(onToggleFavorite)) {
                    Icon(
                        imageVector = if (peer.isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                        contentDescription = if (peer.isFavorite) "Retirer des favoris" else "Ajouter aux favoris",
                        tint = if (peer.isFavorite) AmoledPalette.TextPrimary else AmoledPalette.TextSecondary,
                        modifier = Modifier
                            .size(20.dp)
                            .scale(favScale),
                    )
                }
                IconButton(onClick = rememberHapticClick(onRename)) {
                    Icon(
                        imageVector = Icons.Rounded.Edit,
                        contentDescription = "Renommer",
                        tint = AmoledPalette.TextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ConnectingArcIndicator(isConnecting = isConnecting, size = 16.dp)
            MonochromeStatusBadge(label = peer.connectivity.frenchLabel, tone = badgeTone)
            peer.lastConnectedEpochMs?.let { ts ->
                Text(
                    text = "Vu à ${formatShortTime(ts)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = AmoledPalette.TextSecondary,
                )
            }
        }

        AnimatedContent(
            targetState = peer.connectivity,
            transitionSpec = {
                fadeIn(tween(if (reduceMotion) 1 else DialMeshMotion.FAST_MS)) togetherWith
                    fadeOut(tween(if (reduceMotion) 1 else DialMeshMotion.FAST_MS))
            },
            label = "contactActionsTransition",
        ) { connectivity ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (connectivity) {
                    PeerConnectivityBadge.DIRECT_CONNECTED -> {
                        PrimaryActionButton(
                            text = "Appeler",
                            onClick = onCall,
                            icon = Icons.Rounded.Call,
                            modifier = Modifier.weight(1f),
                        )
                        SecondaryActionButton(
                            text = "Déconnecter",
                            onClick = onDisconnect,
                            icon = Icons.Rounded.LinkOff,
                        )
                    }

                    PeerConnectivityBadge.GATT_SIGNALING_ONLY -> {
                        SecondaryActionButton(
                            text = "Appels indisponibles",
                            onClick = onCall,
                            enabled = false,
                            modifier = Modifier.weight(1f),
                        )
                        SecondaryActionButton(
                            text = "Fermer",
                            onClick = onDisconnect,
                            icon = Icons.Rounded.LinkOff,
                        )
                    }

                    PeerConnectivityBadge.CONNECTING -> {
                        SecondaryActionButton(
                            text = "Connexion en cours…",
                            onClick = {},
                            enabled = false,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    PeerConnectivityBadge.UNAVAILABLE -> {
                        SecondaryActionButton(
                            text = "Indisponible (Bluetooth off)",
                            onClick = {},
                            enabled = false,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    else -> {
                        PrimaryActionButton(
                            text = if (peer.connectivity == PeerConnectivityBadge.DISCONNECTED) {
                                "Reconnecter"
                            } else {
                                "Connecter"
                            },
                            onClick = onConnect,
                            icon = Icons.Rounded.Link,
                            modifier = Modifier.weight(1f),
                        )
                        if (peer.canInitiateCall) {
                            SecondaryActionButton(
                                text = "Appeler",
                                onClick = onCall,
                                icon = Icons.Rounded.Call,
                            )
                        }
                    }
                }
                if (peer.safetyFingerprint != null) {
                    SecondaryActionButton(
                        text = "Sécurité",
                        onClick = onInspectSafety,
                        icon = Icons.Rounded.VerifiedUser,
                    )
                }
            }
        }
    }
}

private fun formatShortTime(epochMs: Long): String = runCatching {
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(epochMs))
}.getOrDefault("—")
