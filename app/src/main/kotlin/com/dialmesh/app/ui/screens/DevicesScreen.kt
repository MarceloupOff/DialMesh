package com.dialmesh.app.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Call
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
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
import com.dialmesh.app.ui.components.rememberHapticClick
import com.dialmesh.app.ui.theme.AmoledPalette
import com.dialmesh.app.ui.theme.DialMeshMotion
import com.dialmesh.app.ui.theme.LocalReduceMotion
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * DialMesh 3.0 Advanced AMOLED Devices & Bluetooth Scanner Screen (Section 6).
 * Includes: Classic + BLE discovery, Favorites, Local renaming, Technical link info,
 * Connection history, 6-state differentiation, and direct access to Bluetooth Technologies.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DevicesScreen(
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
    onInspectSafety: (PeerListItemUi) -> Unit,
    onToggleFavorite: (PeerListItemUi) -> Unit,
    onRenamePeer: (PeerListItemUi) -> Unit,
    onClearHistory: () -> Unit,
) {
    val scanning = state.isDiscoveringBluetooth || state.isBleScanning
    val visiblePeers = state.filteredPeers

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "devices_header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Appareils",
                        style = MaterialTheme.typography.headlineMedium,
                        color = AmoledPalette.TextPrimary,
                    )
                    Text(
                        text = "Classic RFCOMM, BLE Dual Mode, favoris & historique",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmoledPalette.TextSecondary,
                    )
                }
                SecondaryActionButton(
                    text = "Tech BT",
                    onClick = onOpenBluetoothTech,
                    icon = Icons.Rounded.Bluetooth,
                )
            }
        }

        // Bluetooth Scanner Card with circular monochrome radar
        item(key = "devices_scanner_card") {
            ModernSectionCard(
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
                            text = if (scanning) "Recherche Bluetooth active" else "Scanner en veille",
                            style = MaterialTheme.typography.titleMedium,
                            color = AmoledPalette.TextPrimary,
                        )
                        Text(
                            text = if (scanning) {
                                "Classic BR/EDR + BLE DialMesh en cours…"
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

        // Filter Chips (Tous / Favoris / Connectés / Détectés)
        item(key = "devices_filters") {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PeerFilterTab.entries.forEach { tab ->
                    val selected = state.activePeerFilter == tab
                    FilterChip(
                        selected = selected,
                        onClick = rememberHapticClick { onSelectFilter(tab) },
                        label = { Text(tab.frenchLabel) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = AmoledPalette.TextPrimary,
                            selectedLabelColor = AmoledPalette.PureBlack,
                            containerColor = AmoledPalette.SecondarySurface,
                            labelColor = AmoledPalette.TextLight,
                        ),
                        border = BorderStroke(1.dp, if (selected) AmoledPalette.TextPrimary else AmoledPalette.SubtleBorder),
                    )
                }
            }
        }

        if (visiblePeers.isEmpty()) {
            item(key = "devices_empty") {
                ModernSectionCard(
                    title = when (state.activePeerFilter) {
                        PeerFilterTab.FAVORITES -> "Aucun favori enregistré"
                        PeerFilterTab.CONNECTED -> "Aucune connexion active"
                        PeerFilterTab.DISCOVERED -> "Aucun appareil détecté lors du scan"
                        PeerFilterTab.ALL -> "Aucun appareil disponible"
                    },
                    subtitle = "Portée directe Bluetooth ~10–30 m",
                    icon = Icons.AutoMirrored.Rounded.BluetoothSearching,
                ) {
                    Text(
                        text = "Seuls les appareils Bluetooth Classic, BLE ou Mesh réellement détectés ou associés sont affichés.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmoledPalette.TextSecondary,
                    )
                }
            }
        } else {
            items(visiblePeers, key = { it.key }) { peer ->
                PeerCard(
                    peer = peer,
                    onConnect = { onConnectRfcomm(peer) },
                    onDisconnect = { onDisconnectRfcomm(peer) },
                    onCall = { onCallPeer(peer) },
                    onInspectSafety = { onInspectSafety(peer) },
                    onToggleFavorite = { onToggleFavorite(peer) },
                    onRename = { onRenamePeer(peer) },
                    modifier = Modifier.animateItem(),
                )
            }
        }

        // Persisted Connection History Panel
        item(key = "devices_history") {
            ExpandableSectionCard(
                title = "Historique des connexions (${state.connectionHistory.size})",
                subtitle = "Événements RFCOMM réellement observés sur cet appareil",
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
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${item.peerName} • ${item.eventType.frenchLabel}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AmoledPalette.TextPrimary,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = "${item.transportLabel} • ${item.detail}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AmoledPalette.TextSecondary,
                                )
                            }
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
private fun PeerCard(
    peer: PeerListItemUi,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onCall: () -> Unit,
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
                Text(
                    text = buildString {
                        if (peer.customAlias != null) append("${peer.originalName} • ")
                        peer.shortNodeId?.let { append("ID $it") }
                        peer.bluetoothAddress?.let {
                            if (isNotEmpty()) append(" • ")
                            append(it)
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = AmoledPalette.TextSecondary,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = rememberHapticClick(onToggleFavorite)) {
                    Icon(
                        imageVector = if (peer.isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                        contentDescription = if (peer.isFavorite) "Retirer des favoris" else "Ajouter aux favoris",
                        tint = if (peer.isFavorite) AmoledPalette.TextPrimary else AmoledPalette.TextSecondary,
                        modifier = Modifier.size(20.dp),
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
            MonochromeStatusBadge(label = peer.deviceMode.frenchLabel, tone = MonochromeTone.MUTED_GRAY)
            if (peer.isRelayCapable) {
                MonochromeStatusBadge(label = "Relais", tone = MonochromeTone.OUTLINED_WHITE)
            }
        }

        // Honest technical telemetry line (never fabricates signal quality when unavailable!)
        val telemetry = buildString {
            peer.routeSummary?.let { append(it) }
            if (peer.rttMs != null) {
                append(" • RTT ${peer.rttMs.toInt()} ms")
            }
            if (peer.packetLossPercent != null) {
                append(" • Perte ${"%.1f".format(peer.packetLossPercent)}%")
            }
            if (peer.rssiDbm != null) {
                append(" • RSSI ${peer.rssiDbm} dBm")
            } else if (peer.rttMs == null) {
                append(" • Qualité non mesurée")
            }
            peer.lastConnectedEpochMs?.let { ts ->
                append(" • Dernière co. ${formatShortTime(ts)}")
            }
        }
        Text(
            text = telemetry,
            style = MaterialTheme.typography.bodySmall,
            color = AmoledPalette.TextSecondary,
        )

        AnimatedContent(
            targetState = peer.connectivity,
            transitionSpec = {
                fadeIn(tween(if (reduceMotion) 1 else DialMeshMotion.FAST_MS)) togetherWith
                    fadeOut(tween(if (reduceMotion) 1 else DialMeshMotion.FAST_MS))
            },
            label = "peerActionsTransition",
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

                    PeerConnectivityBadge.REACHABLE_VIA_RELAY -> {
                        PrimaryActionButton(
                            text = "Appeler via relais",
                            onClick = onCall,
                            icon = Icons.Rounded.Call,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    PeerConnectivityBadge.GATT_SIGNALING_ONLY -> {
                        SecondaryActionButton(
                            text = "Voix indisponible (BLE)",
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
                            } else if (peer.isVoiceCapable) {
                                "Connecter"
                            } else {
                                "GATT Signalisation"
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
                        text = "E2EE",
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
