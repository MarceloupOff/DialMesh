package com.dialmesh.app.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.model.PeerConnectivityBadge
import com.dialmesh.app.model.PeerListItemUi
import com.dialmesh.app.ui.components.BluetoothScanRadarIndicator
import com.dialmesh.app.ui.components.ConnectingArcIndicator
import com.dialmesh.app.ui.components.ModernSectionCard
import com.dialmesh.app.ui.components.MonochromeStatusBadge
import com.dialmesh.app.ui.components.MonochromeTone
import com.dialmesh.app.ui.components.PrimaryActionButton
import com.dialmesh.app.ui.components.SecondaryActionButton
import com.dialmesh.app.ui.theme.AmoledPalette
import com.dialmesh.app.ui.theme.DialMeshMotion
import com.dialmesh.app.ui.theme.LocalReduceMotion

/**
 * DialMesh 2.1 AMOLED Monochrome Devices & Bluetooth Scanner screen.
 * Features real-state circular monochrome scan sweep, progressive peer card entry (`animateItem`),
 * live connecting arc indicator, and clean Connected <-> Offline transitions.
 */
@Composable
fun DevicesScreen(
    state: AppUiState,
    onStartDiscovery: () -> Unit,
    onStopDiscovery: () -> Unit,
    onRefreshBonded: () -> Unit,
    onRequestDiscoverable: () -> Unit,
    onConnectRfcomm: (PeerListItemUi) -> Unit,
    onDisconnectRfcomm: (PeerListItemUi) -> Unit,
    onCallPeer: (PeerListItemUi) -> Unit,
    onInspectSafety: (PeerListItemUi) -> Unit,
) {
    val scanning = state.isDiscoveringBluetooth || state.isBleScanning

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "devices_header") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Appareils & Scanner",
                    style = MaterialTheme.typography.headlineMedium,
                    color = AmoledPalette.TextPrimary,
                )
                Text(
                    text = "Bluetooth Classic RFCOMM, découverte BLE Dual Mode et routes Mesh",
                    style = MaterialTheme.typography.bodySmall,
                    color = AmoledPalette.TextSecondary,
                )
            }
        }

        // Dedicated Monochrome Circular Bluetooth Scanner Card
        item(key = "devices_scanner_card") {
            ModernSectionCard(
                borderColor = if (scanning) AmoledPalette.TextPrimary else AmoledPalette.SubtleBorder,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    BluetoothScanRadarIndicator(
                        isScanning = scanning,
                        size = 72.dp,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = if (scanning) "Balayage Bluetooth actif" else "Scanner en veille",
                            style = MaterialTheme.typography.titleMedium,
                            color = AmoledPalette.TextPrimary,
                        )
                        Text(
                            text = if (scanning) {
                                "Recherche Classic BR/EDR et BLE DialMesh à proximité…"
                            } else {
                                "${state.peers.size} appareil(s) répertorié(s) • ${state.connectedDirectCount} connecté(s)"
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
                        text = "Appairés",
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

        if (state.peers.isEmpty()) {
            item(key = "devices_empty") {
                ModernSectionCard(
                    title = "Aucun appareil détecté",
                    subtitle = "Portée directe Bluetooth ~10–30 m. Activez le Bluetooth sur l'autre appareil puis lancez le scan.",
                    icon = Icons.AutoMirrored.Rounded.BluetoothSearching,
                ) {
                    Text(
                        text = "Aucune connexion fictive n'est affichée. Seuls les appareils réellement découverts ou appairés apparaissent ici.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmoledPalette.TextSecondary,
                    )
                }
            }
        } else {
            items(state.peers, key = { it.key }) { peer ->
                PeerCard(
                    peer = peer,
                    onConnect = { onConnectRfcomm(peer) },
                    onDisconnect = { onDisconnectRfcomm(peer) },
                    onCall = { onCallPeer(peer) },
                    onInspectSafety = { onInspectSafety(peer) },
                    modifier = Modifier.animateItem(),
                )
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ConnectingArcIndicator(isConnecting = isConnecting, size = 16.dp)
                MonochromeStatusBadge(label = peer.connectivity.frenchLabel, tone = badgeTone)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MonochromeStatusBadge(
                label = peer.deviceMode.frenchLabel,
                tone = MonochromeTone.MUTED_GRAY,
            )
            if (peer.isRelayCapable) {
                MonochromeStatusBadge(label = "Relais", tone = MonochromeTone.OUTLINED_WHITE)
            }
            if (peer.isVerifiedE2ee) {
                MonochromeStatusBadge(label = "E2EE vérifié", tone = MonochromeTone.OUTLINED_WHITE)
            }
        }

        val metricsLine = buildString {
            peer.routeSummary?.let { append(it) }
            peer.rttMs?.let { append(" • RTT ${it.toInt()} ms") }
            peer.rssiDbm?.let { append(" • RSSI $it dBm") }
        }
        if (metricsLine.isNotBlank()) {
            Text(
                text = metricsLine,
                style = MaterialTheme.typography.bodySmall,
                color = AmoledPalette.TextSecondary,
            )
        }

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

                    else -> {
                        PrimaryActionButton(
                            text = if (peer.isVoiceCapable) "Connecter" else "GATT Signalisation",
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
