package com.dialmesh.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.model.CallVisualPhase
import com.dialmesh.app.model.PeerConnectivityBadge
import com.dialmesh.app.model.PeerListItemUi
import com.dialmesh.app.ui.components.DialMesh56kConsoleHeader
import com.dialmesh.app.ui.components.HardwareActionButton
import com.dialmesh.app.ui.components.HardwareButtonStyle
import com.dialmesh.app.ui.components.LedIndicator
import com.dialmesh.app.ui.components.StatusPill
import com.dialmesh.app.ui.components.TerminalPanel
import com.dialmesh.app.ui.theme.DialMeshColors
import com.dialmesh.bluetooth.AdapterRadioState

@Composable
fun HomeScreen(
    state: AppUiState,
    onRequestBluetoothPermissions: () -> Unit,
    onRequestEnableBluetooth: () -> Unit,
    onStartDiscovery: () -> Unit,
    onStopDiscovery: () -> Unit,
    onRequestDiscoverable: () -> Unit,
    onSelectPeer: (String) -> Unit,
    onCallPeer: (PeerListItemUi) -> Unit,
    onNavigateToDevices: () -> Unit,
    onNavigateToCall: () -> Unit,
    onNavigateToRelay: () -> Unit,
    onNavigateToSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val btOn = state.adapterState == AdapterRadioState.ON
    val carrierActive = state.callUi.phase == CallVisualPhase.ACTIVE_ENCRYPTED

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DialMesh56kConsoleHeader(
            localDisplayName = state.localDisplayName,
            shortNodeId = state.localShortNodeId,
            btActive = btOn,
            isDiscovering = state.isDiscoveringBluetooth,
            carrierLocked = carrierActive,
            relayActive = state.relayState.userConsentEnabled,
            e2eeReady = state.localNodeIdHex.isNotEmpty(),
        )

        // Active call return banner if user navigated away mid-call
        if (state.callUi.isCallActiveOrPending) {
            TerminalPanel(
                title = "SESSION VOCALE EN COURS",
                accentColor = DialMeshColors.PhosphorGreen,
                trailingHeader = {
                    StatusPill(
                        text = state.callUi.phase.modemBaudLabel,
                        accentColor = DialMeshColors.PhosphorGreen,
                    )
                },
            ) {
                Text(
                    text = "Correspondant : ${state.callUi.peerDisplayName} (${state.callUi.peerShortId})",
                    style = MaterialTheme.typography.bodyMedium,
                    color = DialMeshColors.TerminalWhite,
                )
                Spacer(modifier = Modifier.height(8.dp))
                HardwareActionButton(
                    label = "REVENIR À L'ÉCRAN D'APPEL",
                    onClick = onNavigateToCall,
                    style = HardwareButtonStyle.PRIMARY_GREEN,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // Runtime Bluetooth permission rationale card (Android 12+)
        if (!state.permissions.hasBluetoothCore) {
            TerminalPanel(
                title = "AUTORISATIONS BLUETOOTH REQUISES",
                accentColor = DialMeshColors.ModemAmber,
            ) {
                Text(
                    text = "DialMesh utilise uniquement le Bluetooth Classic RFCOMM local (sans GPS, sans localisation et sans Internet) pour détecter et appeler les téléphones proches.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = DialMeshColors.TerminalWhite,
                )
                Spacer(modifier = Modifier.height(8.dp))
                HardwareActionButton(
                    label = "AUTORISER BLUETOOTH (SANS GPS)",
                    onClick = onRequestBluetoothPermissions,
                    style = HardwareButtonStyle.AMBER_WARNING,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // Radio & Mesh Network Status Panel
        TerminalPanel(
            title = "STATUT BLUETOOTH & MAILLAGE RFCOMM",
            trailingHeader = {
                StatusPill(
                    text = when (state.adapterState) {
                        AdapterRadioState.ON -> if (state.isRfcommServerListening) "RFCOMM PRÊT" else "RADIO ON"
                        AdapterRadioState.TURNING_ON -> "ACTIVATION…"
                        AdapterRadioState.UNAVAILABLE -> "INDISPONIBLE"
                        else -> "RADIO COUPÉE"
                    },
                    accentColor = when (state.adapterState) {
                        AdapterRadioState.ON -> DialMeshColors.PhosphorGreen
                        AdapterRadioState.TURNING_ON -> DialMeshColors.ModemAmber
                        else -> DialMeshColors.CrimsonAlert
                    },
                )
            },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Liaisons directes : ${state.connectedDirectCount} / ${state.relayState.hardwareMaxConnections}",
                        style = MaterialTheme.typography.titleMedium,
                        color = DialMeshColors.TerminalWhite,
                    )
                    Text(
                        text = "Noeuds accessibles (direct + relais) : ${state.reachableTotalCount}",
                        style = MaterialTheme.typography.bodySmall,
                        color = DialMeshColors.MutedPhosphor,
                    )
                }

                StatusPill(
                    text = if (state.relayState.userConsentEnabled) "RELAIS ACTIF" else "RELAIS OFF",
                    accentColor = if (state.relayState.userConsentEnabled) {
                        DialMeshColors.ModemAmber
                    } else {
                        DialMeshColors.MutedPhosphor
                    },
                    modifier = Modifier.clickable { onNavigateToRelay() },
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Portée directe ~10–30 m par saut Bluetooth. Au-delà, une chaîne physique continue de téléphones ayant activé le Mode Relais est indispensable (aucun serveur distant).",
                style = MaterialTheme.typography.bodyMedium,
                color = DialMeshColors.MutedPhosphor,
            )

            if (state.isBluetoothSupported && !btOn) {
                Spacer(modifier = Modifier.height(10.dp))
                HardwareActionButton(
                    label = "ACTIVER LA RADIO BLUETOOTH",
                    onClick = onRequestEnableBluetooth,
                    style = HardwareButtonStyle.AMBER_WARNING,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // Primary Action Console
        TerminalPanel(title = "COMMANDES OPÉRATEUR 56K") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HardwareActionButton(
                    label = if (state.isDiscoveringBluetooth) "STOP SCAN" else "RECHERCHER",
                    onClick = if (state.isDiscoveringBluetooth) onStopDiscovery else onStartDiscovery,
                    style = if (state.isDiscoveringBluetooth) {
                        HardwareButtonStyle.AMBER_WARNING
                    } else {
                        HardwareButtonStyle.CYAN_ACTION
                    },
                    modifier = Modifier.weight(1f),
                )
                HardwareActionButton(
                    label = "DÉTECTABLE",
                    onClick = onRequestDiscoverable,
                    style = HardwareButtonStyle.NEUTRAL_BEZEL,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val selectedPeer = state.peers.firstOrNull { it.key == state.selectedDialTargetKey }
                    ?: state.peers.firstOrNull {
                        it.connectivity == PeerConnectivityBadge.DIRECT_CONNECTED ||
                            it.connectivity == PeerConnectivityBadge.REACHABLE_VIA_RELAY
                    }
                HardwareActionButton(
                    label = if (selectedPeer != null) "APPELER ${selectedPeer.displayName.take(10)}" else "APPELER…",
                    onClick = {
                        if (selectedPeer != null) {
                            onCallPeer(selectedPeer)
                        } else {
                            onNavigateToDevices()
                        }
                    },
                    style = HardwareButtonStyle.PRIMARY_GREEN,
                    modifier = Modifier.weight(1f),
                )
                HardwareActionButton(
                    label = "PARAMÈTRES",
                    onClick = onNavigateToSettings,
                    style = HardwareButtonStyle.NEUTRAL_BEZEL,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // Accessible Peers Quick-Dial List
        TerminalPanel(
            title = "CORRESPONDANTS ACCESSIBLES (${state.peers.size})",
            trailingHeader = {
                Text(
                    text = "VOIR TOUT >",
                    style = MaterialTheme.typography.labelSmall,
                    color = DialMeshColors.CyberCyan,
                    modifier = Modifier.clickable { onNavigateToDevices() },
                )
            },
        ) {
            if (state.peers.isEmpty()) {
                Text(
                    text = "Aucun appareil détecté à portée Bluetooth.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = DialMeshColors.TerminalWhite,
                    fontWeight = FontWeight.Medium,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Appuyez sur RECHERCHER et assurez-vous que l'autre téléphone exécute DialMesh ou est en mode détectable à proximité.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = DialMeshColors.MutedPhosphor,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.peers.take(5).forEach { peer ->
                        val isSelected = peer.key == state.selectedDialTargetKey
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(4.dp))
                                .background(
                                    if (isSelected) DialMeshColors.PhosphorGreenContainer else DialMeshColors.RecessedWell
                                )
                                .border(
                                    width = 1.dp,
                                    color = if (isSelected) DialMeshColors.PhosphorGreen else DialMeshColors.BezelBorder,
                                    shape = RoundedCornerShape(4.dp),
                                )
                                .clickable { onSelectPeer(peer.key) }
                                .padding(10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    LedIndicator(
                                        litColor = when (peer.connectivity) {
                                            PeerConnectivityBadge.DIRECT_CONNECTED -> DialMeshColors.PhosphorGreen
                                            PeerConnectivityBadge.REACHABLE_VIA_RELAY -> DialMeshColors.CyberCyan
                                            PeerConnectivityBadge.CONNECTING -> DialMeshColors.ModemAmber
                                            else -> DialMeshColors.MutedPhosphor
                                        },
                                        isLit = peer.connectivity != PeerConnectivityBadge.PAIRED_OFFLINE,
                                    )
                                    Text(
                                        text = peer.displayName,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = DialMeshColors.TerminalWhite,
                                    )
                                }
                                val sub = buildString {
                                    peer.shortNodeId?.let { append("ID:$it ") }
                                    peer.hopCount?.let { append("• ${it} saut(s) ") }
                                    peer.rttMs?.let { append("• ${it.toInt()} ms") }
                                    if (isEmpty() && peer.bluetoothAddress != null) {
                                        append(peer.bluetoothAddress)
                                    }
                                }
                                Text(
                                    text = sub,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = DialMeshColors.MutedPhosphor,
                                )
                            }
                            HardwareActionButton(
                                label = "APPELER",
                                onClick = { onCallPeer(peer) },
                                enabled = peer.canInitiateCall,
                                style = HardwareButtonStyle.PRIMARY_GREEN,
                            )
                        }
                    }
                }
            }
        }
    }
}
