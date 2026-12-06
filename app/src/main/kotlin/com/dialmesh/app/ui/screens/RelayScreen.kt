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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.ui.components.HardwareActionButton
import com.dialmesh.app.ui.components.HardwareButtonStyle
import com.dialmesh.app.ui.components.StatusPill
import com.dialmesh.app.ui.components.TerminalPanel
import com.dialmesh.app.ui.theme.DialMeshColors

@Composable
fun RelayScreen(
    state: AppUiState,
    onSetRelayEnabled: (Boolean) -> Unit,
    onStopRelayImmediately: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val relay = state.relayState

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Explicit Consent Switch & Privacy Guarantee
        TerminalPanel(
            title = "CONSENTEMENT DU MODE RELAIS BLUETOOTH",
            accentColor = if (relay.userConsentEnabled) DialMeshColors.ModemAmber else DialMeshColors.BezelBorder,
            trailingHeader = {
                StatusPill(
                    text = when {
                        !relay.userConsentEnabled -> "DÉSACTIVÉ"
                        relay.pausedForLowBattery -> "PAUSE BATTERIE"
                        relay.relayAdvertisingAvailable -> "RELAIS DISPONIBLE"
                        else -> "SATURÉ / ATTENTE"
                    },
                    accentColor = when {
                        !relay.userConsentEnabled -> DialMeshColors.MutedPhosphor
                        relay.pausedForLowBattery -> DialMeshColors.CrimsonAlert
                        relay.relayAdvertisingAvailable -> DialMeshColors.PhosphorGreen
                        else -> DialMeshColors.ModemAmber
                    },
                )
            },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "Autoriser le relais multi-sauts",
                        style = MaterialTheme.typography.titleMedium,
                        color = DialMeshColors.TerminalWhite,
                    )
                    Text(
                        text = "Désactivé par défaut. Permet à deux autres téléphones hors de portée directe de communiquer à travers votre liaison Bluetooth.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = DialMeshColors.MutedPhosphor,
                    )
                }
                Switch(
                    checked = relay.userConsentEnabled,
                    onCheckedChange = onSetRelayEnabled,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = DialMeshColors.ObsidianBg,
                        checkedTrackColor = DialMeshColors.PhosphorGreen,
                        uncheckedThumbColor = DialMeshColors.MutedPhosphor,
                        uncheckedTrackColor = DialMeshColors.RecessedWell,
                    ),
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "Garantie de confidentialité : ce téléphone ne déchiffre jamais les paquets relayés (ChaCha20-Poly1305 opaque), n'active jamais votre microphone et ne déclenche jamais votre sonnerie pour les appels tiers.",
                style = MaterialTheme.typography.bodySmall,
                color = DialMeshColors.CyberCyan,
            )

            if (relay.userConsentEnabled) {
                Spacer(modifier = Modifier.height(12.dp))
                HardwareActionButton(
                    label = "ARRÊTER IMMÉDIATEMENT LE RELAIS",
                    onClick = onStopRelayImmediately,
                    style = HardwareButtonStyle.DANGER_CRIMSON,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // 2. Hardware Connections & Battery Health
        TerminalPanel(title = "CAPACITÉ RADIO PICONET & BATTERIE") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text(
                        text = "Liaisons RFCOMM actives",
                        style = MaterialTheme.typography.labelSmall,
                        color = DialMeshColors.MutedPhosphor,
                    )
                    Text(
                        text = "${relay.activeConnectionsCount} / ${relay.maxAllowedConnections} (max matériel : ${relay.hardwareMaxConnections})",
                        style = MaterialTheme.typography.titleMedium,
                        color = DialMeshColors.TerminalWhite,
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "Batterie",
                        style = MaterialTheme.typography.labelSmall,
                        color = DialMeshColors.MutedPhosphor,
                    )
                    Text(
                        text = "${relay.batteryPercent}% ${if (relay.isBatteryCharging) "(Charge)" else ""}",
                        style = MaterialTheme.typography.titleMedium,
                        color = if (relay.pausedForLowBattery) {
                            DialMeshColors.CrimsonAlert
                        } else {
                            DialMeshColors.PhosphorGreen
                        },
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = if (relay.connectedPeerIds.isEmpty()) {
                    "Voisins directs connectés : aucun"
                } else {
                    "Voisins directs connectés : ${relay.connectedPeerIds.joinToString(", ") { it.shortId() }}"
                },
                style = MaterialTheme.typography.bodySmall,
                color = DialMeshColors.MutedPhosphor,
            )
        }

        // 3. Active Relayed Sessions
        TerminalPanel(title = "SESSIONS TIERCES RELAYÉES (${relay.activeRelayedSessions.size})") {
            if (relay.activeRelayedSessions.isEmpty()) {
                Text(
                    text = "Aucun flux vocal tiers en transit actuellement.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = DialMeshColors.MutedPhosphor,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    relay.activeRelayedSessions.forEach { session ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(4.dp))
                                .background(DialMeshColors.RecessedWell)
                                .border(1.dp, DialMeshColors.BezelBorder, RoundedCornerShape(4.dp))
                                .padding(8.dp),
                        ) {
                            Text(
                                text = "${session.originNodeId.shortId()} ──▶ ${session.destinationNodeId.shortId()} (via ${session.nextHopNodeId.shortId()})",
                                style = MaterialTheme.typography.titleSmall,
                                color = DialMeshColors.PhosphorGreen,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = "${session.packetsForwarded} paquets • ${formatBytes(session.bytesForwarded)} transférés",
                                style = MaterialTheme.typography.bodySmall,
                                color = DialMeshColors.MutedPhosphor,
                            )
                        }
                    }
                }
            }
        }

        // 4. Technical Forwarding Statistics
        TerminalPanel(title = "COMPTEURS TECHNIQUES DU RELAIS") {
            StatRow("Paquets chiffrés transférés", relay.packetsForwarded.toString())
            StatRow("Volume binaire relayé", formatBytes(relay.bytesForwarded))
            StatRow("Bloqués (consentement inactif)", relay.packetsDroppedConsent.toString())
            StatRow("Boucles / doublons supprimés", relay.packetsDroppedLoopOrDup.toString())
            StatRow("TTL épuisés (> max sauts)", relay.packetsDroppedTtl.toString())
            StatRow("Limitateur de débit (anti-abus)", relay.packetsDroppedRateLimit.toString())
            StatRow("Sans route disponible", relay.packetsDroppedNoRoute.toString())
        }
    }
}

@Composable
private fun StatRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = DialMeshColors.MutedPhosphor,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = DialMeshColors.TerminalWhite,
        )
    }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1_048_576L -> "${"%.2f".format(bytes / 1_048_576.0)} Mio"
    bytes >= 1_024L -> "${"%.1f".format(bytes / 1_024.0)} Kio"
    else -> "$bytes o"
}
