package com.dialmesh.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.ui.components.ExpandableSectionCard
import com.dialmesh.app.ui.components.MetricTile
import com.dialmesh.app.ui.components.ModernSectionCard
import com.dialmesh.app.ui.components.MonochromeStatusBadge
import com.dialmesh.app.ui.components.MonochromeSwitch
import com.dialmesh.app.ui.components.MonochromeTone
import com.dialmesh.app.ui.components.PrimaryActionButton
import com.dialmesh.app.ui.components.RelayDataFlowIndicator
import com.dialmesh.app.ui.theme.AmoledPalette
import com.dialmesh.app.ui.theme.DialMeshMotion
import com.dialmesh.app.ui.theme.LocalReduceMotion

/**
 * DialMesh 2.1 AMOLED Monochrome Relay Screen with real-state transit animation.
 */
@Composable
fun RelayScreen(
    state: AppUiState,
    onSetRelayEnabled: (Boolean) -> Unit,
    onStopRelayImmediately: () -> Unit,
) {
    val reduceMotion = LocalReduceMotion.current
    val relay = state.relayState
    val totalDropped = relay.packetsDroppedConsent + relay.packetsDroppedLoopOrDup +
        relay.packetsDroppedTtl + relay.packetsDroppedRateLimit + relay.packetsDroppedNoRoute

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "relay_header") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Mode Relais Mesh",
                    style = MaterialTheme.typography.headlineMedium,
                    color = AmoledPalette.TextPrimary,
                )
                Text(
                    text = "Retransmission volontaire de paquets chiffrés entre appareils hors de portée directe",
                    style = MaterialTheme.typography.bodySmall,
                    color = AmoledPalette.TextSecondary,
                )
            }
        }

        // Explicit Opt-In Consent & Real Data Flow Indicator
        item(key = "relay_consent_card") {
            ModernSectionCard(
                title = "Participation au relais",
                subtitle = if (relay.userConsentEnabled) {
                    "Autorisé par vous"
                } else {
                    "Désactivé par défaut — consentement explicite requis"
                },
                icon = Icons.Rounded.Router,
                borderColor = if (relay.relayAdvertisingAvailable) AmoledPalette.TextPrimary else AmoledPalette.SubtleBorder,
                trailing = {
                    MonochromeSwitch(
                        checked = relay.userConsentEnabled,
                        onCheckedChange = onSetRelayEnabled,
                    )
                },
            ) {
                MonochromeStatusBadge(
                    label = when {
                        relay.relayAdvertisingAvailable -> "Relais opérationnel & annoncé"
                        relay.pausedForLowBattery -> "En pause (batterie critique)"
                        relay.userConsentEnabled -> "Activé (en attente de liaisons)"
                        else -> "Inactif"
                    },
                    tone = when {
                        relay.relayAdvertisingAvailable -> MonochromeTone.SOLID_WHITE
                        relay.pausedForLowBattery -> MonochromeTone.ALERT_MONOCHROME
                        relay.userConsentEnabled -> MonochromeTone.OUTLINED_WHITE
                        else -> MonochromeTone.MUTED_GRAY
                    },
                )

                RelayDataFlowIndicator(
                    isRelayActive = relay.relayAdvertisingAvailable,
                    packetsForwarded = relay.packetsForwarded,
                )

                AnimatedVisibility(
                    visible = relay.userConsentEnabled,
                    enter = DialMeshMotion.panelEnter(reduceMotion),
                    exit = DialMeshMotion.panelExit(reduceMotion),
                ) {
                    PrimaryActionButton(
                        text = "Arrêter immédiatement le relais",
                        onClick = onStopRelayImmediately,
                        icon = Icons.Rounded.PowerSettingsNew,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // Live Relay Telemetry & Battery
        item(key = "relay_metrics") {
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
                        emphasized = relay.activeConnectionsCount > 0,
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = "Batterie",
                        value = "${relay.batteryPercent}%${if (relay.isBatteryCharging) " ⚡" else ""}",
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MetricTile(
                        label = "Paquets relayés",
                        value = "${relay.packetsForwarded}",
                        emphasized = relay.packetsForwarded > 0,
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = "Bloqués / boucles",
                        value = "$totalDropped",
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    text = "Volume relayé : ${relay.bytesForwarded / 1024} Ko • Sessions en transit : ${relay.activeRelayedSessions.size}",
                    style = MaterialTheme.typography.bodySmall,
                    color = AmoledPalette.TextSecondary,
                )
            }
        }

        // Connected Peers List
        item(key = "relay_peers") {
            ModernSectionCard(
                title = "Appareils reliés (${state.connectedDirectCount})",
                icon = Icons.Rounded.Hub,
            ) {
                val directPeers = state.peers.filter { it.hopCount == 1 }
                if (directPeers.isEmpty()) {
                    Text(
                        text = "Aucun pair RFCOMM actuellement connecté à ce relais.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmoledPalette.TextSecondary,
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
                                color = AmoledPalette.TextPrimary,
                            )
                            Text(
                                text = p.rttMs?.let { "${it.toInt()} ms" } ?: "Actif",
                                style = MaterialTheme.typography.labelSmall,
                                color = AmoledPalette.TextSecondary,
                            )
                        }
                    }
                }
            }
        }

        // Expandable Security & E2EE Opacity Guarantees
        item(key = "relay_privacy") {
            ExpandableSectionCard(
                title = "Garanties E2EE & confidentialité",
                subtitle = "Opaque aux conversations, micro toujours coupé",
                icon = Icons.Rounded.Lock,
                initiallyExpanded = false,
            ) {
                Text(
                    text = "• Les appels transitent chiffrés de bout en bout (ChaCha20-Poly1305) : ce téléphone ne peut jamais déchiffrer ni écouter le contenu relayé.\n" +
                        "• Le microphone n'est jamais activé pour un appel relayé.\n" +
                        "• Les capacités matérielles Bluetooth et la batterie sont respectées automatiquement.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AmoledPalette.TextSecondary,
                )
            }
        }
    }
}
