package com.dialmesh.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.ui.components.MetricTile
import com.dialmesh.app.ui.components.ModernSectionCard
import com.dialmesh.app.ui.components.PrimaryActionButton
import com.dialmesh.app.ui.components.StatusChip
import com.dialmesh.app.ui.theme.DialMeshPalette

@Composable
fun RelayScreen(
    state: AppUiState,
    onSetRelayEnabled: (Boolean) -> Unit,
    onStopRelayImmediately: () -> Unit,
) {
    val relay = state.relayState

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Mode Relais Mesh",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = "Retransmission volontaire de paquets chiffrés entre appareils hors de portée directe",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Explicit Opt-In Consent Card
        item {
            ModernSectionCard(
                title = "Participation au réseau de relais",
                subtitle = if (relay.userConsentEnabled) {
                    "Relais autorisé par vous"
                } else {
                    "Désactivé par défaut — consentement explicite requis"
                },
                icon = Icons.Rounded.Router,
                trailing = {
                    Switch(
                        checked = relay.userConsentEnabled,
                        onCheckedChange = onSetRelayEnabled,
                    )
                },
            ) {
                StatusChip(
                    label = when {
                        relay.relayAdvertisingAvailable -> "Relais opérationnel & annoncé"
                        relay.pausedForLowBattery -> "En pause (batterie critique)"
                        relay.userConsentEnabled -> "Activé (en attente de liaisons)"
                        else -> "Inactif"
                    },
                    color = when {
                        relay.relayAdvertisingAvailable -> DialMeshPalette.SuccessGreen
                        relay.userConsentEnabled -> DialMeshPalette.WarningAmber
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                if (relay.userConsentEnabled) {
                    PrimaryActionButton(
                        text = "Arrêter immédiatement le relais",
                        onClick = onStopRelayImmediately,
                        icon = Icons.Rounded.PowerSettingsNew,
                        containerColor = DialMeshPalette.DangerRed,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // Security & Privacy Guarantees
        item {
            ModernSectionCard(
                title = "Confidentialité & sécurité du relais",
                icon = Icons.Rounded.Lock,
            ) {
                Text(
                    text = "• Les conversations transitent chiffrées de bout en bout (ChaCha20-Poly1305) : ce téléphone ne peut jamais déchiffrer ni écouter les appels relayés.\n" +
                        "• Le microphone de cet appareil n'est jamais activé pour un appel relayé.\n" +
                        "• Les capacités matérielles Bluetooth (nombre max de liaisons RFCOMM) et le niveau de batterie sont respectés automatiquement.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Live Relay Telemetry & Battery
        item {
            ModernSectionCard(
                title = "Ressources & statistiques",
                icon = Icons.Rounded.BatteryChargingFull,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MetricTile(
                        label = "Liaisons RFCOMM",
                        value = "${relay.activeConnectionsCount} / ${relay.maxAllowedConnections}",
                        accent = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = "Batterie",
                        value = "${relay.batteryPercent}%${if (relay.isBatteryCharging) " ⚡" else ""}",
                        accent = if (relay.batteryPercent <= 15 && !relay.isBatteryCharging) DialMeshPalette.DangerRed else DialMeshPalette.SuccessGreen,
                        modifier = Modifier.weight(1f),
                    )
                }
                val totalDropped = relay.packetsDroppedConsent + relay.packetsDroppedLoopOrDup +
                    relay.packetsDroppedTtl + relay.packetsDroppedRateLimit + relay.packetsDroppedNoRoute
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MetricTile(
                        label = "Paquets relayés",
                        value = "${relay.packetsForwarded}",
                        accent = DialMeshPalette.CyanAccent,
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = "Bloqués / boucles",
                        value = "$totalDropped",
                        accent = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    text = "Volume relayé : ${relay.bytesForwarded / 1024} Ko • Sessions en transit : ${relay.activeRelayedSessions.size}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Connected Peers List
        item {
            ModernSectionCard(
                title = "Appareils reliés (${state.connectedDirectCount})",
                icon = Icons.Rounded.Hub,
            ) {
                val directPeers = state.peers.filter { it.hopCount == 1 }
                if (directPeers.isEmpty()) {
                    Text(
                        text = "Aucun pair RFCOMM actuellement connecté à ce relais.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    directPeers.forEach { p ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${p.displayName} (${p.shortNodeId ?: p.bluetoothAddress.orEmpty()})",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = p.rttMs?.let { "${it.toInt()} ms" } ?: "Actif",
                                style = MaterialTheme.typography.labelSmall,
                                color = DialMeshPalette.SuccessGreen,
                            )
                        }
                    }
                }
            }
        }
    }
}
