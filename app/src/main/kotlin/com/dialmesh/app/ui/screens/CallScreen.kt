package com.dialmesh.app.ui.screens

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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dialmesh.app.model.CallScreenUiState
import com.dialmesh.app.model.CallVisualPhase
import com.dialmesh.app.ui.components.HardwareActionButton
import com.dialmesh.app.ui.components.HardwareButtonStyle
import com.dialmesh.app.ui.components.MeshRouteVisualizer
import com.dialmesh.app.ui.components.ModemPhaseStepper
import com.dialmesh.app.ui.components.SegmentedVuMeter
import com.dialmesh.app.ui.components.StatusPill
import com.dialmesh.app.ui.components.TerminalPanel
import com.dialmesh.app.ui.theme.DialMeshColors
import com.dialmesh.security.SecurityLevel

@Composable
fun CallScreen(
    callUi: CallScreenUiState,
    onToggleMute: () -> Unit,
    onToggleSpeakerphone: () -> Unit,
    onHangUp: () -> Unit,
    onAcceptIncoming: () -> Unit,
    onRejectIncoming: () -> Unit,
    onOpenSafetyVerification: () -> Unit,
    onBrowsePeers: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Correspondent & Cryptographic Session Header
        TerminalPanel(
            title = "CONSOLE D'APPEL VOCAL CHIFFRÉ",
            accentColor = if (callUi.phase == CallVisualPhase.ACTIVE_ENCRYPTED) {
                DialMeshColors.PhosphorGreen
            } else {
                DialMeshColors.BezelHighlight
            },
            trailingHeader = {
                Text(
                    text = formatDurationMmSs(callUi.durationSeconds),
                    style = MaterialTheme.typography.titleLarge,
                    color = if (callUi.phase == CallVisualPhase.ACTIVE_ENCRYPTED) {
                        DialMeshColors.PhosphorGreen
                    } else {
                        DialMeshColors.ModemAmber
                    },
                )
            },
        ) {
            Text(
                text = callUi.peerDisplayName,
                style = MaterialTheme.typography.headlineMedium,
                color = DialMeshColors.TerminalWhite,
            )
            Text(
                text = if (callUi.peerNodeIdHex.isNotEmpty()) {
                    "Noeud E2EE : ${callUi.peerShortId} (${callUi.peerNodeIdHex.take(16)}…)"
                } else {
                    callUi.peerBluetoothAddress?.let { "Adresse Bluetooth : $it" } ?: "Aucune cible active"
                },
                style = MaterialTheme.typography.bodySmall,
                color = DialMeshColors.MutedPhosphor,
            )

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val (secText, secColor) = when (callUi.securityLevel) {
                    SecurityLevel.VERIFIED_E2EE -> "E2EE VÉRIFIÉ (Ed25519)" to DialMeshColors.PhosphorGreen
                    SecurityLevel.TOFU_AUTHENTICATED_E2EE -> "E2EE AUTHENTIFIÉ (TOFU)" to DialMeshColors.CyberCyan
                    SecurityLevel.UNVERIFIED_REJECTED -> "CLÉ REJETÉE / ALERTE" to DialMeshColors.CrimsonAlert
                    null -> "ATTENTE HANDSHAKE E2EE" to DialMeshColors.ModemAmber
                }
                StatusPill(text = secText, accentColor = secColor)

                callUi.safetyFingerprint?.let { fp ->
                    StatusPill(
                        text = "CODE $fp",
                        accentColor = DialMeshColors.TerminalWhite,
                        modifier = Modifier.clickable { onOpenSafetyVerification() },
                    )
                }
            }

            callUi.statusDetailMessage?.let { msg ->
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = msg,
                    style = MaterialTheme.typography.bodyMedium,
                    color = DialMeshColors.ModemAmber,
                )
            }
        }

        // 2. 56K Modem & Protocol Negotiation Stepper
        TerminalPanel(title = "SYNCHRONISATION MODEM 56K & PROTOCOLE") {
            ModemPhaseStepper(phase = callUi.phase)
        }

        // 3. Active Route & Multi-Hop Topology
        TerminalPanel(title = "ITINÉRAIRE BLUETOOTH & RELAIS") {
            MeshRouteVisualizer(
                routeLabels = callUi.routePathLabels,
                relayCount = callUi.relayHopCount,
            )
        }

        // 4. Opus Voice Telemetry & VU Meters
        TerminalPanel(
            title = "PIPELINE OPUS 1.5.2 & NIVEAUX AUDIO",
            trailingHeader = {
                StatusPill(
                    text = "${callUi.bitrateBps / 1000} kbps • ${callUi.sampleRateHz / 1000} kHz",
                    accentColor = DialMeshColors.CyberCyan,
                )
            },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Latence est. : ~${callUi.estimatedLatencyMs} ms",
                    style = MaterialTheme.typography.bodySmall,
                    color = DialMeshColors.TerminalWhite,
                )
                Text(
                    text = "Pertes : ${"%.1f".format(callUi.packetLossPercent)}% • Gigue : ${callUi.jitterMs.toInt()} ms",
                    style = MaterialTheme.typography.bodySmall,
                    color = DialMeshColors.MutedPhosphor,
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            SegmentedVuMeter(
                label = "TX MICROPHONE LOCAL",
                levelNormalized = callUi.txMicLevelNormalized,
                isMuted = callUi.isMicMuted,
            )
            Spacer(modifier = Modifier.height(8.dp))
            SegmentedVuMeter(
                label = "RX VOIX DÉCHIFFRÉE",
                levelNormalized = callUi.rxSpeakerLevelNormalized,
                isMuted = false,
            )
        }

        // 5. Call Action Controls
        if (callUi.isIncomingRinging) {
            TerminalPanel(
                title = "APPEL ENTRANT — ACTION REQUISE",
                accentColor = DialMeshColors.ModemAmber,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    HardwareActionButton(
                        label = "ACCEPTER L'APPEL",
                        onClick = onAcceptIncoming,
                        style = HardwareButtonStyle.PRIMARY_GREEN,
                        modifier = Modifier.weight(1f),
                    )
                    HardwareActionButton(
                        label = "REFUSER",
                        onClick = onRejectIncoming,
                        style = HardwareButtonStyle.DANGER_CRIMSON,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        } else if (callUi.isCallActiveOrPending) {
            TerminalPanel(title = "COMMANDES AUDIO EN APPEL") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HardwareActionButton(
                        label = if (callUi.isMicMuted) "MICRO : MUET" else "MICRO : ACTIF",
                        onClick = onToggleMute,
                        style = if (callUi.isMicMuted) {
                            HardwareButtonStyle.AMBER_WARNING
                        } else {
                            HardwareButtonStyle.CYAN_ACTION
                        },
                        modifier = Modifier.weight(1f),
                    )
                    HardwareActionButton(
                        label = if (callUi.isSpeakerphoneOn) "HAUT-PARLEUR" else "ÉCOUTEUR",
                        onClick = onToggleSpeakerphone,
                        style = if (callUi.isSpeakerphoneOn) {
                            HardwareButtonStyle.PRIMARY_GREEN
                        } else {
                            HardwareButtonStyle.NEUTRAL_BEZEL
                        },
                        modifier = Modifier.weight(1f),
                    )
                }

                if (callUi.safetyFingerprint != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    HardwareActionButton(
                        label = if (callUi.isPeerVerified) {
                            "EMPREINTE VÉRIFIÉE (${callUi.safetyFingerprint})"
                        } else {
                            "VÉRIFIER LES 60 CHIFFRES DE SÉCURITÉ"
                        },
                        onClick = onOpenSafetyVerification,
                        style = HardwareButtonStyle.NEUTRAL_BEZEL,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))
                HardwareActionButton(
                    label = "RACCROCHER LA LIAISON",
                    onClick = onHangUp,
                    style = HardwareButtonStyle.DANGER_CRIMSON,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        } else {
            TerminalPanel(title = "AUCUNE COMMUNICATION ACTIVE") {
                Text(
                    text = "Le microphone matériel est strictement fermé hors appel. Sélectionnez un pair connecté ou détecté pour initier une session vocale chiffrée.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = DialMeshColors.MutedPhosphor,
                )
                Spacer(modifier = Modifier.height(10.dp))
                HardwareActionButton(
                    label = "CHOISIR UN CORRESPONDANT",
                    onClick = onBrowsePeers,
                    style = HardwareButtonStyle.PRIMARY_GREEN,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

private fun formatDurationMmSs(totalSeconds: Long): String {
    val mins = (totalSeconds / 60L).coerceAtLeast(0L)
    val secs = (totalSeconds % 60L).coerceAtLeast(0L)
    return "%02d:%02d".format(mins, secs)
}
