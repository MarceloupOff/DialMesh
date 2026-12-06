package com.dialmesh.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material.icons.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.model.PeerListItemUi
import com.dialmesh.app.ui.components.MetricTile
import com.dialmesh.app.ui.components.ModernSectionCard
import com.dialmesh.app.ui.components.PrimaryActionButton
import com.dialmesh.app.ui.components.SecondaryActionButton
import com.dialmesh.app.ui.components.StatusChip
import com.dialmesh.app.ui.components.technologyStatusColor
import com.dialmesh.app.ui.theme.DialMeshPalette
import com.dialmesh.bluetooth.AdapterRadioState
import com.dialmesh.bluetooth.BluetoothTechnology
import com.dialmesh.bluetooth.TechnologyStatus

@Composable
fun HomeScreen(
    state: AppUiState,
    onRequestBluetoothPermissions: () -> Unit,
    onRequestEnableBluetooth: () -> Unit,
    onStartDiscovery: () -> Unit,
    onStopDiscovery: () -> Unit,
    onRequestDiscoverable: () -> Unit,
    onCallPeer: (PeerListItemUi) -> Unit,
    onNavigateToDevices: () -> Unit,
    onNavigateToBluetooth: () -> Unit,
    onNavigateToCall: () -> Unit,
    onNavigateToRelay: () -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    onNavigateToSettings: () -> Unit,
) {
    val hw = state.transportManagerState.hardwareProfile
    val rfcommStatus = hw.statusOf(BluetoothTechnology.RFCOMM)
    val bleStatus = hw.statusOf(BluetoothTechnology.BLE)
    val gattStatus = hw.statusOf(BluetoothTechnology.GATT_CLIENT)

    val avgRtt = state.peers.mapNotNull { it.rttMs }.takeIf { it.isNotEmpty() }?.average()
    val avgLoss = state.peers.mapNotNull { it.packetLossPercent }.takeIf { it.isNotEmpty() }?.average()
    val preferredDialPeer = state.peers.firstOrNull { it.key == state.selectedDialTargetKey && it.canInitiateCall }
        ?: state.peers.firstOrNull { it.canInitiateCall }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1. Modern Brand Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "DialMesh",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        text = "${state.localDisplayName} • ID ${state.localShortNodeId}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StatusChip(
                    label = when {
                        state.connectedDirectCount > 0 -> "RFCOMM actif (${state.connectedDirectCount})"
                        state.adapterState == AdapterRadioState.ON -> "Bluetooth prêt"
                        else -> "Bluetooth inactif"
                    },
                    color = when {
                        state.connectedDirectCount > 0 -> DialMeshPalette.SuccessGreen
                        state.adapterState == AdapterRadioState.ON -> DialMeshPalette.ElectricBlueLight
                        else -> DialMeshPalette.WarningAmber
                    },
                )
            }
        }

        // 2. Permissions / Radio Action Card (only when needed)
        if (!state.permissions.hasBluetoothCore || state.adapterState != AdapterRadioState.ON) {
            item {
                ModernSectionCard(
                    title = if (!state.permissions.hasBluetoothCore) "Autorisations Bluetooth requises" else "Activer le Bluetooth",
                    subtitle = "DialMesh fonctionne 100 % hors ligne par Bluetooth, sans Internet ni localisation.",
                    icon = Icons.Rounded.Bluetooth,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (!state.permissions.hasBluetoothCore) {
                            PrimaryActionButton(
                                text = "Autoriser Bluetooth",
                                onClick = onRequestBluetoothPermissions,
                                icon = Icons.Rounded.Bluetooth,
                                modifier = Modifier.weight(1f),
                            )
                        } else {
                            PrimaryActionButton(
                                text = "Activer la radio",
                                onClick = onRequestEnableBluetooth,
                                icon = Icons.Rounded.Bluetooth,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }

        // 3. Bluetooth & Multi-Transport Overview Card
        item {
            ModernSectionCard(
                title = "État des transports Bluetooth",
                subtitle = "Sélection intelligente Classic RFCOMM (voix) + BLE / GATT (découverte & contrôle)",
                icon = Icons.Rounded.BluetoothConnected,
                trailing = {
                    SecondaryActionButton(
                        text = "Détails",
                        onClick = onNavigateToBluetooth,
                    )
                },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatusChip(
                        label = "RFCOMM : ${rfcommStatus.frenchLabel}",
                        color = technologyStatusColor(rfcommStatus),
                        modifier = Modifier.weight(1f),
                    )
                    StatusChip(
                        label = "BLE : ${bleStatus.frenchLabel}",
                        color = technologyStatusColor(bleStatus),
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StatusChip(
                        label = "GATT : ${gattStatus.frenchLabel}",
                        color = technologyStatusColor(gattStatus),
                        modifier = Modifier.weight(1f),
                    )
                    StatusChip(
                        label = if (state.relayState.userConsentEnabled) "Relais : Actif" else "Relais : Inactif",
                        color = if (state.relayState.userConsentEnabled) DialMeshPalette.CyanAccent else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // 4. Network, Mesh & Audio Quality Metrics
        item {
            ModernSectionCard(
                title = "Réseau Mesh & Qualité mesurée",
                subtitle = "Communication autonome de proximité (~10–30 m par saut Bluetooth Classic)",
                icon = Icons.Rounded.Hub,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MetricTile(
                        label = "Nœuds disponibles",
                        value = "${state.peers.size}",
                        accent = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = "Connectés RFCOMM",
                        value = "${state.connectedDirectCount}",
                        accent = if (state.connectedDirectCount > 0) DialMeshPalette.SuccessGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MetricTile(
                        label = "Latence mesurée",
                        value = avgRtt?.let { "${it.toInt()} ms" } ?: "—",
                        accent = DialMeshPalette.CyanAccent,
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = "Audio / Codec",
                        value = if (state.callUi.isCallActiveOrPending) {
                            "${state.callUi.bitrateBps / 1000} kbps • ${state.callUi.activeAudioRoute.frenchLabel}"
                        } else {
                            "Opus ${state.settings.audioQuality.targetBitrateBps / 1000}k • Prêt"
                        },
                        accent = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (avgLoss != null) {
                    Text(
                        text = "Perte de paquets moyenne : ${"%.1f".format(avgLoss)} % • Nœuds joignables (Mesh) : ${state.reachableTotalCount}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // 5. Active Call / Connection Banner Card
        if (state.callUi.isCallActiveOrPending) {
            item {
                ModernSectionCard(
                    title = "Appel en cours • ${state.callUi.peerDisplayName}",
                    subtitle = "${state.callUi.phase.frenchLabel} • ${state.callUi.activeTransportLabel}",
                    icon = Icons.Rounded.GraphicEq,
                    containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                ) {
                    PrimaryActionButton(
                        text = "Ouvrir l'écran d'appel",
                        onClick = onNavigateToCall,
                        icon = Icons.Rounded.Call,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // 6. Primary Dashboard Actions
        item {
            ModernSectionCard(
                title = "Actions rapides",
                icon = Icons.Rounded.Router,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PrimaryActionButton(
                        text = if (state.isDiscoveringBluetooth || state.isBleScanning) "Arrêter scan" else "Scanner",
                        onClick = if (state.isDiscoveringBluetooth || state.isBleScanning) onStopDiscovery else onStartDiscovery,
                        icon = Icons.Rounded.BluetoothSearching,
                        modifier = Modifier.weight(1f),
                    )
                    PrimaryActionButton(
                        text = if (preferredDialPeer != null) "Appeler" else "Connecter",
                        onClick = {
                            if (preferredDialPeer != null) onCallPeer(preferredDialPeer) else onNavigateToDevices()
                        },
                        icon = Icons.Rounded.Call,
                        containerColor = DialMeshPalette.CyanAccent,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SecondaryActionButton(
                        text = "Voir le réseau",
                        onClick = onNavigateToDevices,
                        icon = Icons.Rounded.Hub,
                        modifier = Modifier.weight(1f),
                    )
                    SecondaryActionButton(
                        text = "Rendre visible",
                        onClick = onRequestDiscoverable,
                        icon = Icons.Rounded.Bluetooth,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SecondaryActionButton(
                        text = "Diagnostics",
                        onClick = onNavigateToDiagnostics,
                        icon = Icons.Rounded.MonitorHeart,
                        modifier = Modifier.weight(1f),
                    )
                    SecondaryActionButton(
                        text = "Paramètres",
                        onClick = onNavigateToSettings,
                        icon = Icons.Rounded.Settings,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // 7. Recent Events
        item {
            ModernSectionCard(
                title = "Derniers événements",
                subtitle = "Activité Bluetooth, routage et sécurité en temps réel",
                icon = Icons.Rounded.Timeline,
                trailing = {
                    SecondaryActionButton(text = "Relais", onClick = onNavigateToRelay)
                },
            ) {
                val events = state.recentLogs.takeLast(5).reversed()
                if (events.isEmpty()) {
                    Text(
                        text = "Aucun événement récent. Lancez un scan pour détecter les nœuds DialMesh à proximité.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    events.forEach { entry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = entry.tag,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = entry.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}
