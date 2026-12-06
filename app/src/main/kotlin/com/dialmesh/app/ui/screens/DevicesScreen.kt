package com.dialmesh.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothSearching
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
import com.dialmesh.app.ui.components.ModernSectionCard
import com.dialmesh.app.ui.components.PrimaryActionButton
import com.dialmesh.app.ui.components.SecondaryActionButton
import com.dialmesh.app.ui.components.StatusChip
import com.dialmesh.app.ui.theme.DialMeshPalette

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
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Réseau & Appareils",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = "Découverte Dual Mode (Classic + BLE), nœuds appairés et routes Mesh multi-sauts",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PrimaryActionButton(
                    text = if (scanning) "Arrêter" else "Scanner",
                    onClick = if (scanning) onStopDiscovery else onStartDiscovery,
                    icon = Icons.Rounded.BluetoothSearching,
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

        if (state.peers.isEmpty()) {
            item {
                ModernSectionCard(
                    title = "Aucun appareil détecté",
                    subtitle = "Vérifiez que Bluetooth est activé sur les appareils à proximité (portée directe ~10–30 m) puis lancez un scan.",
                    icon = Icons.Rounded.BluetoothSearching,
                ) {
                    Text(
                        text = "Aucun appareil fictif n'est affiché. Seuls les appareils Bluetooth Classic, BLE ou Mesh réellement détectés apparaissent ici.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
) {
    val badgeColor = when (peer.connectivity) {
        PeerConnectivityBadge.DIRECT_CONNECTED -> DialMeshPalette.SuccessGreen
        PeerConnectivityBadge.REACHABLE_VIA_RELAY -> DialMeshPalette.CyanAccent
        PeerConnectivityBadge.CONNECTING -> DialMeshPalette.WarningAmber
        PeerConnectivityBadge.GATT_SIGNALING_ONLY -> DialMeshPalette.ElectricBlueLight
        PeerConnectivityBadge.DISCOVERED_NEARBY -> MaterialTheme.colorScheme.primary
        PeerConnectivityBadge.PAIRED_OFFLINE -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    ModernSectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = peer.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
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
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            StatusChip(label = peer.connectivity.frenchLabel, color = badgeColor)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusChip(
                label = peer.deviceMode.frenchLabel,
                color = MaterialTheme.colorScheme.primary,
            )
            if (peer.isRelayCapable) {
                StatusChip(label = "Relais prêt", color = DialMeshPalette.CyanAccent)
            }
            if (peer.isVerifiedE2ee) {
                StatusChip(label = "E2EE vérifié", color = DialMeshPalette.SuccessGreen)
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
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (peer.connectivity) {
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
                        tint = DialMeshPalette.DangerRed,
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
                        text = "Déconnecter",
                        onClick = onDisconnect,
                        icon = Icons.Rounded.LinkOff,
                    )
                }

                else -> {
                    PrimaryActionButton(
                        text = if (peer.isVoiceCapable) "Connecter" else "Signalisation GATT",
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
