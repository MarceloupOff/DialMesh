package com.dialmesh.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothConnected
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
import com.dialmesh.app.ui.components.BluetoothScanRadarIndicator
import com.dialmesh.app.ui.components.DialMeshMonochromeLogo
import com.dialmesh.app.ui.components.ExpandableSectionCard
import com.dialmesh.app.ui.components.MetricTile
import com.dialmesh.app.ui.components.ModernSectionCard
import com.dialmesh.app.ui.components.MonochromeStatusBadge
import com.dialmesh.app.ui.components.MonochromeTone
import com.dialmesh.app.ui.components.PrimaryActionButton
import com.dialmesh.app.ui.components.SecondaryActionButton
import com.dialmesh.app.ui.components.technologyStatusTone
import com.dialmesh.app.ui.theme.AmoledPalette
import com.dialmesh.app.ui.theme.DialMeshMotion
import com.dialmesh.app.ui.theme.LocalReduceMotion
import com.dialmesh.bluetooth.AdapterRadioState
import com.dialmesh.bluetooth.BluetoothTechnology

/**
 * DialMesh 2.1 Minimalist AMOLED Monochrome Home Dashboard.
 */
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
    val reduceMotion = LocalReduceMotion.current
    val hw = state.transportManagerState.hardwareProfile
    val rfcommStatus = hw.statusOf(BluetoothTechnology.RFCOMM)
    val bleStatus = hw.statusOf(BluetoothTechnology.BLE)
    val gattStatus = hw.statusOf(BluetoothTechnology.GATT_CLIENT)
    val isScanning = state.isDiscoveringBluetooth || state.isBleScanning

    val avgRtt = state.peers.mapNotNull { it.rttMs }.takeIf { it.isNotEmpty() }?.average()
    val preferredDialPeer = state.peers.firstOrNull { it.key == state.selectedDialTargetKey && it.canInitiateCall }
        ?: state.peers.firstOrNull { it.canInitiateCall }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1. Minimalist Monochrome Brand Header
        item(key = "home_header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    DialMeshMonochromeLogo(size = 40.dp)
                    Column {
                        Text(
                            text = "DialMesh",
                            style = MaterialTheme.typography.headlineMedium,
                            color = AmoledPalette.TextPrimary,
                        )
                        Text(
                            text = "${state.localDisplayName} • ${state.localShortNodeId}",
                            style = MaterialTheme.typography.bodySmall,
                            color = AmoledPalette.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                MonochromeStatusBadge(
                    label = when {
                        state.connectedDirectCount > 0 -> "RFCOMM (${state.connectedDirectCount})"
                        state.adapterState == AdapterRadioState.ON -> "Bluetooth prêt"
                        else -> "Hors ligne"
                    },
                    tone = when {
                        state.connectedDirectCount > 0 -> MonochromeTone.SOLID_WHITE
                        state.adapterState == AdapterRadioState.ON -> MonochromeTone.OUTLINED_WHITE
                        else -> MonochromeTone.MUTED_GRAY
                    },
                )
            }
        }

        // 2. Permissions / Radio Prompt (Animated visibility)
        item(key = "home_perm_card") {
            AnimatedVisibility(
                visible = !state.permissions.hasBluetoothCore || state.adapterState != AdapterRadioState.ON,
                enter = DialMeshMotion.panelEnter(reduceMotion),
                exit = DialMeshMotion.panelExit(reduceMotion),
            ) {
                ModernSectionCard(
                    title = if (!state.permissions.hasBluetoothCore) "Autorisations Bluetooth" else "Bluetooth désactivé",
                    subtitle = "100 % hors ligne par Bluetooth • sans Internet ni localisation.",
                    icon = Icons.Rounded.Bluetooth,
                    borderColor = AmoledPalette.StrongBorder,
                ) {
                    if (!state.permissions.hasBluetoothCore) {
                        PrimaryActionButton(
                            text = "Autoriser Bluetooth",
                            onClick = onRequestBluetoothPermissions,
                            icon = Icons.Rounded.Bluetooth,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        PrimaryActionButton(
                            text = "Activer la radio Bluetooth",
                            onClick = onRequestEnableBluetooth,
                            icon = Icons.Rounded.Bluetooth,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        // 3. Active Call Live Card (only when a genuine call is active/pending)
        item(key = "home_active_call") {
            AnimatedVisibility(
                visible = state.callUi.isCallActiveOrPending,
                enter = DialMeshMotion.panelEnter(reduceMotion),
                exit = DialMeshMotion.panelExit(reduceMotion),
            ) {
                ModernSectionCard(
                    title = "Appel actif • ${state.callUi.peerDisplayName}",
                    subtitle = "${state.callUi.phase.frenchLabel} • ${state.callUi.activeTransportLabel}",
                    icon = Icons.Rounded.GraphicEq,
                    containerColor = AmoledPalette.SecondarySurface,
                    borderColor = AmoledPalette.TextPrimary,
                ) {
                    PrimaryActionButton(
                        text = "Ouvrir l'appel",
                        onClick = onNavigateToCall,
                        icon = Icons.Rounded.Call,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // 4. Minimalist Network & Mesh Status Card
        item(key = "home_mesh_overview") {
            ModernSectionCard(
                title = "Réseau Mesh & nœuds",
                subtitle = "Proximité Bluetooth directe (~10–30 m par saut)",
                icon = Icons.Rounded.Hub,
                trailing = {
                    BluetoothScanRadarIndicator(
                        isScanning = isScanning,
                        size = 44.dp,
                    )
                },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MetricTile(
                        label = "Disponibles",
                        value = "${state.peers.size}",
                        emphasized = state.peers.isNotEmpty(),
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = "Connectés",
                        value = "${state.connectedDirectCount}",
                        emphasized = state.connectedDirectCount > 0,
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = "Latence",
                        value = avgRtt?.let { "${it.toInt()} ms" } ?: "—",
                        modifier = Modifier.weight(1f),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MonochromeStatusBadge(
                        label = "RFCOMM : ${rfcommStatus.frenchLabel}",
                        tone = technologyStatusTone(rfcommStatus),
                        modifier = Modifier.weight(1f),
                    )
                    MonochromeStatusBadge(
                        label = "BLE : ${bleStatus.frenchLabel}",
                        tone = technologyStatusTone(bleStatus),
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MonochromeStatusBadge(
                        label = "GATT : ${gattStatus.frenchLabel}",
                        tone = technologyStatusTone(gattStatus),
                        modifier = Modifier.weight(1f),
                    )
                    MonochromeStatusBadge(
                        label = if (state.relayState.userConsentEnabled) "Relais : Actif" else "Relais : Inactif",
                        tone = if (state.relayState.relayAdvertisingAvailable) MonochromeTone.SOLID_WHITE else MonochromeTone.MUTED_GRAY,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // 5. Quick Access Actions (Calls, Devices, Relay, Scan)
        item(key = "home_actions") {
            ModernSectionCard(
                title = "Accès rapide",
                icon = Icons.Rounded.BluetoothConnected,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PrimaryActionButton(
                        text = if (isScanning) "Arrêter scan" else "Scanner",
                        onClick = if (isScanning) onStopDiscovery else onStartDiscovery,
                        icon = Icons.AutoMirrored.Rounded.BluetoothSearching,
                        modifier = Modifier.weight(1f),
                    )
                    SecondaryActionButton(
                        text = if (preferredDialPeer != null) "Appeler" else "Appareils",
                        onClick = {
                            if (preferredDialPeer != null) onCallPeer(preferredDialPeer) else onNavigateToDevices()
                        },
                        icon = Icons.Rounded.Call,
                        highContrastBorder = preferredDialPeer != null,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SecondaryActionButton(
                        text = "Appareils",
                        onClick = onNavigateToDevices,
                        icon = Icons.Rounded.Hub,
                        modifier = Modifier.weight(1f),
                    )
                    SecondaryActionButton(
                        text = "Relais",
                        onClick = onNavigateToRelay,
                        icon = Icons.Rounded.Router,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SecondaryActionButton(
                        text = "Technologies",
                        onClick = onNavigateToBluetooth,
                        icon = Icons.Rounded.Bluetooth,
                        modifier = Modifier.weight(1f),
                    )
                    SecondaryActionButton(
                        text = "Rendre visible",
                        onClick = onRequestDiscoverable,
                        icon = Icons.Rounded.BluetoothConnected,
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

        // 6. Collapsible Recent System Events
        item(key = "home_events") {
            ExpandableSectionCard(
                title = "Activité récente",
                subtitle = "${state.recentLogs.size} événement(s) anonymisé(s)",
                icon = Icons.Rounded.Timeline,
                initiallyExpanded = false,
            ) {
                val events = state.recentLogs.takeLast(6).reversed()
                if (events.isEmpty()) {
                    Text(
                        text = "Aucune activité récente. Lancez un scan Bluetooth pour découvrir les nœuds proches.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmoledPalette.TextSecondary,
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
                                color = AmoledPalette.TextPrimary,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = entry.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = AmoledPalette.TextSecondary,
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
