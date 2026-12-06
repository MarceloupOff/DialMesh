package com.dialmesh.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.model.PeerConnectivityBadge
import com.dialmesh.app.model.PeerListItemUi
import com.dialmesh.app.ui.components.HardwareActionButton
import com.dialmesh.app.ui.components.HardwareButtonStyle
import com.dialmesh.app.ui.components.LedIndicator
import com.dialmesh.app.ui.components.StatusPill
import com.dialmesh.app.ui.components.TerminalPanel
import com.dialmesh.app.ui.theme.DialMeshColors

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
    onInspectSafetyNumber: (PeerListItemUi) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            TerminalPanel(
                title = "EXPLORATION BLUETOOTH CLASSIC & NOEUDS",
                trailingHeader = {
                    LedIndicator(
                        litColor = DialMeshColors.ModemAmber,
                        isLit = state.isDiscoveringBluetooth,
                        isBlinking = state.isDiscoveringBluetooth,
                        label = if (state.isDiscoveringBluetooth) "SCAN…" else "VEILLE",
                    )
                },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HardwareActionButton(
                        label = if (state.isDiscoveringBluetooth) "STOP SCAN" else "SCANNER (12S)",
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
                HardwareActionButton(
                    label = "RAFRAÎCHIR LES APPAREILS APPAIRÉS",
                    onClick = onRefreshBonded,
                    style = HardwareButtonStyle.NEUTRAL_BEZEL,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        if (state.peers.isEmpty()) {
            item {
                TerminalPanel(title = "AUCUN APPAREIL À PORTÉE") {
                    Text(
                        text = "Aucun appareil Bluetooth Classic appairé ou détecté pour l'instant.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = DialMeshColors.TerminalWhite,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "1. Sur le second téléphone (ex: Galaxy S25), ouvrez DialMesh et appuyez sur DÉTECTABLE.\n" +
                            "2. Sur ce téléphone, appuyez sur SCANNER (12S), puis sur CONNECTER ou APPELER.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = DialMeshColors.MutedPhosphor,
                    )
                }
            }
        } else {
            items(items = state.peers, key = { it.key }) { peer ->
                PeerCard(
                    peer = peer,
                    onConnect = { onConnectRfcomm(peer) },
                    onDisconnect = { onDisconnectRfcomm(peer) },
                    onCall = { onCallPeer(peer) },
                    onInspectSafety = { onInspectSafetyNumber(peer) },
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
    val (statusLabel, statusColor) = when (peer.connectivity) {
        PeerConnectivityBadge.DIRECT_CONNECTED -> "CONNECTÉ DIRECT" to DialMeshColors.PhosphorGreen
        PeerConnectivityBadge.REACHABLE_VIA_RELAY -> "VIA RELAIS (${peer.hopCount ?: 2} SAUTS)" to DialMeshColors.CyberCyan
        PeerConnectivityBadge.CONNECTING -> "CONNEXION…" to DialMeshColors.ModemAmber
        PeerConnectivityBadge.PAIRED_OFFLINE -> "APPAIRÉ" to DialMeshColors.MutedPhosphor
        PeerConnectivityBadge.DISCOVERED_NEARBY -> "DÉTECTÉ PROCHE" to DialMeshColors.ModemAmber
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(DialMeshColors.CharcoalPanel)
            .border(1.dp, DialMeshColors.BezelBorder, RoundedCornerShape(6.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = peer.displayName,
                    style = MaterialTheme.typography.titleLarge,
                    color = DialMeshColors.TerminalWhite,
                )
                val idLine = buildList {
                    peer.shortNodeId?.let { add("Noeud:$it") }
                    peer.bluetoothAddress?.let { add("MAC:$it") }
                }.joinToString(" • ")
                if (idLine.isNotEmpty()) {
                    Text(
                        text = idLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = DialMeshColors.MutedPhosphor,
                    )
                }
            }
            StatusPill(text = statusLabel, accentColor = statusColor)
        }

        // Badges row: Relay capability + E2EE trust status + Link quality
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (peer.isRelayCapable) {
                StatusPill(text = "RELAIS DISPO", accentColor = DialMeshColors.ModemAmber)
            }
            if (peer.safetyFingerprint != null) {
                StatusPill(
                    text = if (peer.isVerifiedE2ee) "E2EE VÉRIFIÉ" else "E2EE TOFU",
                    accentColor = if (peer.isVerifiedE2ee) DialMeshColors.PhosphorGreen else DialMeshColors.CyberCyan,
                )
            }
            peer.rttMs?.let { rtt ->
                StatusPill(
                    text = "RTT ${rtt.toInt()}ms",
                    accentColor = if (rtt < 140.0) DialMeshColors.PhosphorGreen else DialMeshColors.ModemAmber,
                )
            }
            peer.rssiDbm?.let { rssi ->
                StatusPill(text = "${rssi}dBm", accentColor = DialMeshColors.MutedPhosphor)
            }
        }

        peer.routeSummary?.let { routeText ->
            Text(
                text = routeText,
                style = MaterialTheme.typography.bodySmall,
                color = DialMeshColors.CyberCyan,
            )
        }

        peer.routeScore?.let { score ->
            val lossStr = peer.packetLossPercent?.let { "${"%.1f".format(it)}% pertes" } ?: "0.0% pertes"
            Text(
                text = "Qualité de liaison estimée : score ${"%.1f".format(score)} • $lossStr",
                style = MaterialTheme.typography.bodySmall,
                color = DialMeshColors.MutedPhosphor,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (peer.connectivity) {
                PeerConnectivityBadge.DIRECT_CONNECTED -> {
                    HardwareActionButton(
                        label = "DÉCONNECTER",
                        onClick = onDisconnect,
                        style = HardwareButtonStyle.DANGER_CRIMSON,
                        modifier = Modifier.weight(1f),
                    )
                }
                PeerConnectivityBadge.PAIRED_OFFLINE,
                PeerConnectivityBadge.DISCOVERED_NEARBY,
                -> {
                    if (peer.bluetoothAddress != null) {
                        HardwareActionButton(
                            label = "CONNECTER",
                            onClick = onConnect,
                            style = HardwareButtonStyle.CYAN_ACTION,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                else -> {}
            }

            HardwareActionButton(
                label = "APPELER",
                onClick = onCall,
                enabled = peer.canInitiateCall,
                style = HardwareButtonStyle.PRIMARY_GREEN,
                modifier = Modifier.weight(1f),
            )
        }

        if (peer.nodeIdHex != null && peer.safetyFingerprint != null) {
            HardwareActionButton(
                label = "EMPREINTE E2EE : ${peer.safetyFingerprint}",
                onClick = onInspectSafety,
                style = HardwareButtonStyle.NEUTRAL_BEZEL,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
