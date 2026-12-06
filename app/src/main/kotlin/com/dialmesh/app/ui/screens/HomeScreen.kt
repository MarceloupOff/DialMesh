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
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Router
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
import com.dialmesh.app.ui.components.MeasuredTrafficPulseIndicator
import com.dialmesh.app.ui.components.MetricTile
import com.dialmesh.app.ui.components.ModernSectionCard
import com.dialmesh.app.ui.components.MonochromeStatusBadge
import com.dialmesh.app.ui.components.MonochromeSwitch
import com.dialmesh.app.ui.components.MonochromeTone
import com.dialmesh.app.ui.components.PrimaryActionButton
import com.dialmesh.app.ui.components.SecondaryActionButton
import com.dialmesh.app.ui.components.technologyStatusTone
import com.dialmesh.app.ui.theme.AmoledPalette
import com.dialmesh.app.ui.theme.DialMeshMotion
import com.dialmesh.app.ui.theme.LocalAnimationIntensity
import com.dialmesh.app.ui.theme.LocalReduceMotion
import com.dialmesh.bluetooth.AdapterRadioState
import com.dialmesh.bluetooth.BluetoothTechnology

/**
 * DialMesh 3.0 AMOLED Monochrome Dashboard (Section 5).
 * Displays strictly verified live state, elegant empty states, and instant shortcuts.
 */
@Composable
fun HomeScreen(
    state: AppUiState,
    onRequestBluetoothPermissions: () -> Unit,
    onRequestEnableBluetooth: () -> Unit,
    onStartDiscovery: () -> Unit,
    onStopDiscovery: () -> Unit,
    onRequestDiscoverable: () -> Unit,
    onSetRelayEnabled: (Boolean) -> Unit,
    onCallPeer: (PeerListItemUi) -> Unit,
    onNavigateToDevices: () -> Unit,
    onNavigateToBluetooth: () -> Unit,
    onNavigateToCall: () -> Unit,
    onNavigateToRelay: () -> Unit,
    onNavigateToDiagnostics: () -> Unit,
) {
    val reduceMotion = LocalReduceMotion.current
    val intensity = LocalAnimationIntensity.current
    val hw = state.transportManagerState.hardwareProfile
    val rfcommStatus = hw.statusOf(BluetoothTechnology.RFCOMM)
    val bleStatus = hw.statusOf(BluetoothTechnology.BLE)
    val isScanning = state.isDiscoveringBluetooth || state.isBleScanning
    val lastEvent = state.recentLogs.lastOrNull()

    val preferredDialPeer = state.peers.firstOrNull { it.key == state.selectedDialTargetKey && it.canInitiateCall }
        ?: state.peers.firstOrNull { it.isFavorite && it.canInitiateCall }
        ?: state.peers.firstOrNull { it.canInitiateCall }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1. Brand & Global DialMesh State Header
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
                    DialMeshMonochromeLogo(size = 42.dp)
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
                        state.callUi.isCallActiveOrPending -> "En appel"
                        state.connectedDirectCount > 0 -> "Actif (${state.connectedDirectCount})"
                        state.adapterState == AdapterRadioState.ON -> "Prêt"
                        else -> "Bluetooth off"
                    },
                    tone = when {
                        state.callUi.isCallActiveOrPending || state.connectedDirectCount > 0 -> MonochromeTone.SOLID_WHITE
                        state.adapterState == AdapterRadioState.ON -> MonochromeTone.OUTLINED_WHITE
                        else -> MonochromeTone.MUTED_GRAY
                    },
                )
            }
        }

        // 2. Permissions / Radio Action Card (only when needed)
        item(key = "home_perm_card") {
            AnimatedVisibility(
                visible = !state.permissions.hasBluetoothCore || state.adapterState != AdapterRadioState.ON,
                enter = DialMeshMotion.panelEnter(reduceMotion, intensity),
                exit = DialMeshMotion.panelExit(reduceMotion, intensity),
            ) {
                ModernSectionCard(
                    title = if (!state.permissions.hasBluetoothCore) "Autorisations Bluetooth requises" else "Activer Bluetooth",
                    subtitle = "100 % autonome par Bluetooth — sans Internet ni localisation.",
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

        // 3. Active Call Banner Card
        item(key = "home_active_call") {
            AnimatedVisibility(
                visible = state.callUi.isCallActiveOrPending,
                enter = DialMeshMotion.panelEnter(reduceMotion, intensity),
                exit = DialMeshMotion.panelExit(reduceMotion, intensity),
            ) {
                ModernSectionCard(
                    title = "Appel actif • ${state.callUi.peerDisplayName}",
                    subtitle = "${state.callUi.phase.frenchLabel} • ${state.callUi.activeTransportLabel}",
                    icon = Icons.Rounded.GraphicEq,
                    containerColor = AmoledPalette.SecondarySurface,
                    borderColor = AmoledPalette.TextPrimary,
                ) {
                    PrimaryActionButton(
                        text = "Revenir à l'appel",
                        onClick = onNavigateToCall,
                        icon = Icons.Rounded.Call,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // 4. Real-Time Dashboard Metrics
        item(key = "home_dashboard_metrics") {
            ModernSectionCard(
                title = "Tableau de bord",
                subtitle = if (state.adapterState == AdapterRadioState.ON) {
                    "Bluetooth actif • ${if (state.isRfcommServerListening) "écoute RFCOMM" else "RFCOMM en attente"}"
                } else {
                    "Radio Bluetooth désactivée"
                },
                icon = Icons.Rounded.Hub,
                trailing = {
                    BluetoothScanRadarIndicator(isScanning = isScanning, size = 44.dp)
                },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MetricTile("Détectés", "${state.peers.size}", emphasized = state.peers.isNotEmpty(), modifier = Modifier.weight(1f))
                    MetricTile("Actifs", "${state.connectedDirectCount}", emphasized = state.connectedDirectCount > 0, modifier = Modifier.weight(1f))
                    MetricTile("Mesh", "${state.reachableTotalCount}", emphasized = state.reachableTotalCount > 0, modifier = Modifier.weight(1f))
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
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
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Moteur audio : ${state.diagnosticsSnapshot.audioPipelineState} • Opus ${state.settings.audioQuality.targetBitrateBps / 1000}k",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmoledPalette.TextLight,
                        modifier = Modifier.weight(1f),
                    )
                    MeasuredTrafficPulseIndicator(
                        isTrafficActive = state.isTrafficActive,
                        totalBytes = state.totalMeasuredTrafficBytes,
                    )
                }
            }
        }

        // 5. Direct Relay Shortcut Card
        item(key = "home_relay_toggle") {
            ModernSectionCard(
                title = "Relais Mesh",
                subtitle = when {
                    state.relayState.relayAdvertisingAvailable -> "Actif • ${state.relayState.packetsForwarded} paquets relayés"
                    state.relayState.userConsentEnabled -> "Autorisé • en attente de liaisons"
                    else -> "Désactivé — activez pour relayer entre appareils hors portée"
                },
                icon = Icons.Rounded.Router,
                trailing = {
                    MonochromeSwitch(
                        checked = state.relayState.userConsentEnabled,
                        onCheckedChange = onSetRelayEnabled,
                    )
                },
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
                        text = "Diagnostics",
                        onClick = onNavigateToDiagnostics,
                        icon = Icons.Rounded.MonitorHeart,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SecondaryActionButton(
                        text = "Technologies BT",
                        onClick = onNavigateToBluetooth,
                        icon = Icons.Rounded.Bluetooth,
                        modifier = Modifier.weight(1f),
                    )
                    SecondaryActionButton(
                        text = "Rendre visible",
                        onClick = onRequestDiscoverable,
                        icon = Icons.Rounded.Router,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // 6. Elegant Empty State when no devices are nearby
        if (state.peers.isEmpty()) {
            item(key = "home_empty_peers") {
                ModernSectionCard(
                    title = "Aucun appareil à proximité",
                    subtitle = "Portée directe Bluetooth ~10–30 m",
                    icon = Icons.AutoMirrored.Rounded.BluetoothSearching,
                ) {
                    Text(
                        text = "Pour démarrer, rendez le second appareil visible dans DialMesh puis appuyez sur Scanner. Aucun appareil fictif n'est affiché.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmoledPalette.TextSecondary,
                    )
                }
            }
        }

        // 7. Last Activity (collapsible)
        item(key = "home_last_activity") {
            ExpandableSectionCard(
                title = "Dernière activité",
                subtitle = lastEvent?.let { "${it.tag} : ${it.message}" } ?: "Aucune activité enregistrée",
                icon = Icons.Rounded.Timeline,
                initiallyExpanded = false,
            ) {
                val events = state.recentLogs.takeLast(6).reversed()
                if (events.isEmpty()) {
                    Text(
                        text = "Aucun événement technique pour le moment.",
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
