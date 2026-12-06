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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.ui.components.HardwareActionButton
import com.dialmesh.app.ui.components.HardwareButtonStyle
import com.dialmesh.app.ui.components.TerminalPanel
import com.dialmesh.app.ui.theme.DialMeshColors
import com.dialmesh.storage.AudioQualityProfile
import com.dialmesh.storage.PrivacyAuthPolicy
import com.dialmesh.storage.TrustedPeerRecord
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    state: AppUiState,
    onUpdateDisplayName: (String) -> Unit,
    onUpdateModemSoundEnabled: (Boolean) -> Unit,
    onUpdateModemVolume: (Float) -> Unit,
    onPreviewModemSequence: () -> Unit,
    onStopModemPreview: () -> Unit,
    onUpdateAudioQuality: (AudioQualityProfile) -> Unit,
    onUpdateRelayModeEnabled: (Boolean) -> Unit,
    onUpdateMaxRelayConnections: (Int) -> Unit,
    onUpdatePrivacyPolicy: (PrivacyAuthPolicy) -> Unit,
    onTogglePeerVerified: (TrustedPeerRecord) -> Unit,
    onRemoveTrustedPeer: (String) -> Unit,
    onUpdatePersistentNotifications: (Boolean) -> Unit,
    onUpdateVerboseDiagnostics: (Boolean) -> Unit,
    onResetDefaults: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val settings = state.settings
    var nameDraft by remember(settings.displayName) { mutableStateOf(settings.displayName) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Local Node Identity & Display Name
        TerminalPanel(title = "IDENTITÉ DU NOEUD LOCAL (Ed25519)") {
            OutlinedTextField(
                value = nameDraft,
                onValueChange = { nameDraft = it.take(32) },
                label = { Text("Nom affiché aux pairs Bluetooth") },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = DialMeshColors.PhosphorGreen,
                    unfocusedBorderColor = DialMeshColors.BezelBorder,
                    focusedLabelColor = DialMeshColors.PhosphorGreen,
                    unfocusedLabelColor = DialMeshColors.MutedPhosphor,
                    focusedTextColor = DialMeshColors.TerminalWhite,
                    unfocusedTextColor = DialMeshColors.TerminalWhite,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(8.dp))
            HardwareActionButton(
                label = "ENREGISTRER LE NOM DU NOEUD",
                onClick = { onUpdateDisplayName(nameDraft) },
                enabled = nameDraft.trim().isNotEmpty() && nameDraft.trim() != settings.displayName,
                style = HardwareButtonStyle.PRIMARY_GREEN,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "NodeId (128 bits) : ${state.localNodeIdHex}",
                style = MaterialTheme.typography.bodySmall,
                color = DialMeshColors.MutedPhosphor,
            )
            Text(
                text = "Empreinte publique : ${state.localIdentityFingerprint}",
                style = MaterialTheme.typography.bodySmall,
                color = DialMeshColors.CyberCyan,
            )
        }

        // 2. 56K Modem Sound Synthesizer Settings
        TerminalPanel(title = "SYNTHÉTISEUR SONORE MODEM 56K") {
            SettingToggleRow(
                title = "Activer le son de négociation 56K",
                subtitle = "Synthèse PCM mathématique locale synchronisée sur les étapes réelles de connexion.",
                checked = settings.modemSoundEnabled,
                onCheckedChange = onUpdateModemSoundEnabled,
            )

            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Volume du modem : ${(settings.modemVolume * 100).roundToInt()} %",
                style = MaterialTheme.typography.bodyMedium,
                color = DialMeshColors.TerminalWhite,
            )
            Slider(
                value = settings.modemVolume,
                onValueChange = onUpdateModemVolume,
                valueRange = 0f..1f,
                enabled = settings.modemSoundEnabled,
                colors = SliderDefaults.colors(
                    thumbColor = DialMeshColors.PhosphorGreen,
                    activeTrackColor = DialMeshColors.PhosphorGreen,
                    inactiveTrackColor = DialMeshColors.DimLedOff,
                ),
            )

            HardwareActionButton(
                label = if (state.isModemPreviewPlaying) {
                    "ARRÊTER L'APERÇU SONORE LOCAL"
                } else {
                    "TESTER LE SON 56K (APERÇU LOCAL)"
                },
                onClick = if (state.isModemPreviewPlaying) onStopModemPreview else onPreviewModemSequence,
                enabled = settings.modemSoundEnabled && settings.modemVolume > 0.01f,
                style = if (state.isModemPreviewPlaying) {
                    HardwareButtonStyle.AMBER_WARNING
                } else {
                    HardwareButtonStyle.CYAN_ACTION
                },
                modifier = Modifier.fillMaxWidth(),
            )
        }

        // 3. Opus Audio Quality Mode
        TerminalPanel(title = "QUALITÉ AUDIO VOCALE (OPUS 1.5.2)") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AudioQualityProfile.entries.forEach { profile ->
                    val selected = settings.audioQuality == profile
                    HardwareActionButton(
                        label = (if (selected) "● " else "○ ") + state.formatAudioQualityLabel(profile),
                        onClick = { onUpdateAudioQuality(profile) },
                        style = if (selected) HardwareButtonStyle.PRIMARY_GREEN else HardwareButtonStyle.NEUTRAL_BEZEL,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // 4. Relay Mode & Piconet Connection Cap
        TerminalPanel(title = "RELAIS AUTOMATIQUE CONSENTEMENT") {
            SettingToggleRow(
                title = "Mode relais Bluetooth consenti",
                subtitle = "Relaie automatiquement les appels chiffrés entre pairs hors de portée directe.",
                checked = settings.relayModeEnabled,
                onCheckedChange = onUpdateRelayModeEnabled,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "Limite de connexions relais simultanées : ${settings.maxRelayConnections}",
                style = MaterialTheme.typography.bodyMedium,
                color = DialMeshColors.TerminalWhite,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(2, 3, 4).forEach { cap ->
                    val active = settings.maxRelayConnections == cap
                    HardwareActionButton(
                        label = "$cap LIAISONS",
                        onClick = { onUpdateMaxRelayConnections(cap) },
                        style = if (active) HardwareButtonStyle.CYAN_ACTION else HardwareButtonStyle.NEUTRAL_BEZEL,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // 5. Privacy & Cryptographic Trust Policy
        TerminalPanel(title = "CONFIDENTIALITÉ & POLITIQUE E2EE") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                PrivacyAuthPolicy.entries.forEach { policy ->
                    val active = settings.privacyPolicy == policy
                    HardwareActionButton(
                        label = (if (active) "● " else "○ ") + state.formatPrivacyPolicyLabel(policy),
                        onClick = { onUpdatePrivacyPolicy(policy) },
                        style = if (active) HardwareButtonStyle.PRIMARY_GREEN else HardwareButtonStyle.NEUTRAL_BEZEL,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            if (state.trustedPeers.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Pairs connus / épinglés (${state.trustedPeers.size}) :",
                    style = MaterialTheme.typography.titleSmall,
                    color = DialMeshColors.CyberCyan,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    state.trustedPeers.forEach { peer ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(4.dp))
                                .background(DialMeshColors.RecessedWell)
                                .border(1.dp, DialMeshColors.BezelBorder, RoundedCornerShape(4.dp))
                                .padding(8.dp),
                        ) {
                            Text(
                                text = "${peer.displayName} • ${peer.safetyFingerprint}",
                                style = MaterialTheme.typography.titleSmall,
                                color = DialMeshColors.TerminalWhite,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                HardwareActionButton(
                                    label = if (peer.verifiedByUser) "VÉRIFIÉ ✓" else "VÉRIFIER",
                                    onClick = { onTogglePeerVerified(peer) },
                                    style = if (peer.verifiedByUser) {
                                        HardwareButtonStyle.PRIMARY_GREEN
                                    } else {
                                        HardwareButtonStyle.CYAN_ACTION
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                                HardwareActionButton(
                                    label = "OUBLIER",
                                    onClick = { onRemoveTrustedPeer(peer.nodeIdHex) },
                                    style = HardwareButtonStyle.DANGER_CRIMSON,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 6. Notifications & Diagnostics Preferences
        TerminalPanel(title = "SYSTÈME & DIAGNOSTIC") {
            SettingToggleRow(
                title = "Notifications de session premier plan",
                subtitle = "Affiche l'état d'appel actif ou du relais Bluetooth avec boutons d'arrêt rapide.",
                checked = settings.persistentNotificationsEnabled,
                onCheckedChange = onUpdatePersistentNotifications,
            )
            Spacer(modifier = Modifier.height(8.dp))
            SettingToggleRow(
                title = "Journaux de diagnostic détaillés (verbose)",
                subtitle = "Active les traces détaillées expurgées de tout secret dans l'écran Diagnostic.",
                checked = settings.verboseDiagnosticsEnabled,
                onCheckedChange = onUpdateVerboseDiagnostics,
            )
            Spacer(modifier = Modifier.height(10.dp))
            HardwareActionButton(
                label = "RÉINITIALISER LES PARAMÈTRES PAR DÉFAUT",
                onClick = onResetDefaults,
                style = HardwareButtonStyle.NEUTRAL_BEZEL,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = DialMeshColors.TerminalWhite,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = DialMeshColors.MutedPhosphor,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = DialMeshColors.ObsidianBg,
                checkedTrackColor = DialMeshColors.PhosphorGreen,
                uncheckedThumbColor = DialMeshColors.MutedPhosphor,
                uncheckedTrackColor = DialMeshColors.RecessedWell,
            ),
        )
    }
}
