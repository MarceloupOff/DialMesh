package com.dialmesh.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.SpeakerPhone
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.model.CallVisualPhase
import com.dialmesh.app.ui.components.AudioLevelBar
import com.dialmesh.app.ui.components.MetricTile
import com.dialmesh.app.ui.components.ModernSectionCard
import com.dialmesh.app.ui.components.PrimaryActionButton
import com.dialmesh.app.ui.components.SecondaryActionButton
import com.dialmesh.app.ui.components.StatusChip
import com.dialmesh.app.ui.theme.DialMeshPalette
import com.dialmesh.audio.AudioRouteType
import com.dialmesh.security.SecurityLevel

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CallScreen(
    state: AppUiState,
    onAcceptIncoming: () -> Unit,
    onRejectIncoming: () -> Unit,
    onHangUp: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeakerphone: () -> Unit,
    onSelectAudioRoute: (AudioRouteType) -> Unit,
    onOpenSafetyVerification: () -> Unit,
    onNavigateToDevices: () -> Unit,
) {
    val call = state.callUi
    val mm = call.durationSeconds / 60
    val ss = call.durationSeconds % 60
    val formattedDuration = "%02d:%02d".format(mm, ss)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Appel vocal E2EE",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = "${call.activeTransportLabel} • ${call.codecName}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Correspondent & Session Header Card
        item {
            ModernSectionCard(
                title = call.peerDisplayName,
                subtitle = if (call.isCallActiveOrPending) {
                    "${call.phase.frenchLabel} • Durée $formattedDuration"
                } else {
                    call.statusDetailMessage ?: "Sélectionnez un nœud dans l'onglet Réseau pour appeler."
                },
                icon = Icons.Rounded.Call,
                trailing = {
                    StatusChip(
                        label = when (call.phase) {
                            CallVisualPhase.ACTIVE_ENCRYPTED -> "Actif"
                            CallVisualPhase.INCOMING_RINGING -> "Entrant"
                            CallVisualPhase.RECONNECTING -> "Reconnexion"
                            CallVisualPhase.IDLE -> "Veille"
                            else -> "En cours"
                        },
                        color = when (call.phase) {
                            CallVisualPhase.ACTIVE_ENCRYPTED -> DialMeshPalette.SuccessGreen
                            CallVisualPhase.INCOMING_RINGING -> DialMeshPalette.CyanAccent
                            CallVisualPhase.RECONNECTING -> DialMeshPalette.WarningAmber
                            else -> MaterialTheme.colorScheme.primary
                        },
                    )
                },
            ) {
                if (call.securityLevel != null || call.safetyFingerprint != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusChip(
                            label = when (call.securityLevel) {
                                SecurityLevel.VERIFIED_E2EE -> "E2EE vérifié"
                                SecurityLevel.TOFU_AUTHENTICATED_E2EE -> "E2EE actif (TOFU)"
                                else -> "Chiffrement E2EE"
                            },
                            color = if (call.isPeerVerified) DialMeshPalette.SuccessGreen else DialMeshPalette.ElectricBlueLight,
                        )
                        if (call.safetyFingerprint != null) {
                            SecondaryActionButton(
                                text = "Vérifier (${call.safetyFingerprint.take(9)})",
                                onClick = onOpenSafetyVerification,
                                icon = Icons.Rounded.VerifiedUser,
                            )
                        }
                    }
                }

                if (!call.isCallActiveOrPending) {
                    PrimaryActionButton(
                        text = "Choisir un appareil à appeler",
                        onClick = onNavigateToDevices,
                        icon = Icons.Rounded.Hub,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // Incoming Call Explicit Consent Controls
        if (call.isIncomingRinging) {
            item {
                ModernSectionCard(
                    title = "Appel entrant de ${call.peerDisplayName}",
                    subtitle = "DialMesh ne décroche jamais automatiquement et n'active le micro qu'après votre acceptation.",
                    icon = Icons.Rounded.Lock,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        PrimaryActionButton(
                            text = "Accepter",
                            onClick = onAcceptIncoming,
                            icon = Icons.Rounded.Call,
                            containerColor = DialMeshPalette.SuccessGreen,
                            modifier = Modifier.weight(1f),
                        )
                        PrimaryActionButton(
                            text = "Refuser",
                            onClick = onRejectIncoming,
                            icon = Icons.Rounded.CallEnd,
                            containerColor = DialMeshPalette.DangerRed,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }

        // Live Audio & Network Telemetry
        if (call.isCallActiveOrPending) {
            item {
                ModernSectionCard(
                    title = "Qualité audio & réseau",
                    subtitle = "Opus ${call.sampleRateHz / 1000} kHz • ${if (call.codecFecEnabled) "FEC + PLC actifs" else "PLC actif"}",
                    icon = Icons.Rounded.GraphicEq,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        MetricTile(
                            label = "Débit Opus",
                            value = "${call.bitrateBps / 1000} kbps",
                            accent = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        MetricTile(
                            label = "Latence estimée",
                            value = "${call.estimatedLatencyMs} ms",
                            accent = DialMeshPalette.CyanAccent,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        MetricTile(
                            label = "Gigue (Jitter)",
                            value = "${call.jitterMs.toInt()} ms",
                            accent = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        MetricTile(
                            label = "Pertes paquets",
                            value = "${"%.1f".format(call.packetLossPercent)} %",
                            accent = if (call.packetLossPercent > 5.0) DialMeshPalette.WarningAmber else DialMeshPalette.SuccessGreen,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    AudioLevelBar(
                        label = if (call.isMicMuted) "Microphone (Muet)" else "Microphone (TX)",
                        levelNormalized = if (call.isMicMuted) 0f else call.txMicLevelNormalized,
                        color = if (call.isMicMuted) MaterialTheme.colorScheme.onSurfaceVariant else DialMeshPalette.ElectricBlueLight,
                    )
                    AudioLevelBar(
                        label = "Réception vocale (RX)",
                        levelNormalized = call.rxSpeakerLevelNormalized,
                        color = DialMeshPalette.CyanAccent,
                    )
                }
            }

            // Active Route & Relays
            item {
                ModernSectionCard(
                    title = "Chemin réseau Mesh",
                    subtitle = if (call.relayHopCount == 0) {
                        "Connexion Bluetooth Classic directe (0 relais)"
                    } else {
                        "Chemin chiffré via ${call.relayHopCount} relais intermédiaire(s)"
                    },
                    icon = Icons.Rounded.Hub,
                ) {
                    Text(
                        text = if (call.routePathLabels.isNotEmpty()) {
                            call.routePathLabels.joinToString("  →  ")
                        } else {
                            "VOUS  →  ${call.peerDisplayName}"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            // Local Audio Peripheral Selector (distinct from RFCOMM transport)
            item {
                ModernSectionCard(
                    title = "Périphérique audio local",
                    subtitle = "Actif : ${call.activeAudioRoute.frenchLabel}",
                    icon = Icons.Rounded.Headphones,
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        call.availableAudioRoutes.forEach { route ->
                            FilterChip(
                                selected = call.activeAudioRoute == route,
                                onClick = { onSelectAudioRoute(route) },
                                label = { Text(route.frenchLabel) },
                            )
                        }
                    }
                }
            }

            // Primary Call Controls
            item {
                ModernSectionCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        SecondaryActionButton(
                            text = if (call.isMicMuted) "Réactiver micro" else "Couper micro",
                            onClick = onToggleMute,
                            icon = if (call.isMicMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                            tint = if (call.isMicMuted) DialMeshPalette.WarningAmber else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        SecondaryActionButton(
                            text = if (call.isSpeakerphoneOn) "Écouteur" else "Haut-parleur",
                            onClick = onToggleSpeakerphone,
                            icon = Icons.Rounded.SpeakerPhone,
                            tint = if (call.isSpeakerphoneOn) DialMeshPalette.CyanAccent else MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    PrimaryActionButton(
                        text = "Raccrocher",
                        onClick = onHangUp,
                        icon = Icons.Rounded.CallEnd,
                        containerColor = DialMeshPalette.DangerRed,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}
