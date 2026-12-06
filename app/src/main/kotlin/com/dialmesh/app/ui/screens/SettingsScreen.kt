package com.dialmesh.app.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.ui.components.ModernSectionCard
import com.dialmesh.app.ui.components.MonochromeStatusBadge
import com.dialmesh.app.ui.components.MonochromeSwitch
import com.dialmesh.app.ui.components.MonochromeTone
import com.dialmesh.app.ui.components.PrimaryActionButton
import com.dialmesh.app.ui.components.SecondaryActionButton
import com.dialmesh.app.ui.theme.AmoledPalette
import com.dialmesh.app.ui.theme.LocalReduceMotion
import com.dialmesh.storage.AudioQualityProfile
import com.dialmesh.storage.PrivacyAuthPolicy
import com.dialmesh.storage.ThemeMode
import com.dialmesh.storage.TrustedPeerRecord
import kotlin.math.roundToInt

/**
 * DialMesh 2.1 AMOLED Monochrome Settings Screen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    state: AppUiState,
    onUpdateDisplayName: (String) -> Unit,
    @Suppress("UNUSED_PARAMETER") onUpdateThemeMode: (ThemeMode) -> Unit,
    onUpdateHapticFeedback: (Boolean) -> Unit,
    onUpdateSoundNotifications: (Boolean) -> Unit,
    onUpdateBleDiscovery: (Boolean) -> Unit,
    onUpdateAudioQuality: (AudioQualityProfile) -> Unit,
    onSetRelayEnabled: (Boolean) -> Unit,
    onUpdateMaxRelayConnections: (Int) -> Unit,
    onUpdatePrivacyPolicy: (PrivacyAuthPolicy) -> Unit,
    onToggleTrustedPeerVerified: (TrustedPeerRecord) -> Unit,
    onRemoveTrustedPeer: (String) -> Unit,
    onUpdatePersistentNotifications: (Boolean) -> Unit,
    onUpdateVerboseDiagnostics: (Boolean) -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    onResetDefaults: () -> Unit,
) {
    val settings = state.settings
    val reduceMotion = LocalReduceMotion.current
    var draftName by remember(settings.displayName) { mutableStateOf(settings.displayName) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "settings_header") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Paramètres",
                    style = MaterialTheme.typography.headlineMedium,
                    color = AmoledPalette.TextPrimary,
                )
                Text(
                    text = "DialMesh 2.1 • AMOLED Monochrome, Bluetooth, Opus & Sécurité",
                    style = MaterialTheme.typography.bodySmall,
                    color = AmoledPalette.TextSecondary,
                )
            }
        }

        // 1. Identity
        item(key = "settings_identity") {
            ModernSectionCard(
                title = "Identité locale",
                subtitle = "ID ${state.localShortNodeId} • Ed25519 : ${state.localIdentityFingerprint}",
                icon = Icons.Rounded.Person,
            ) {
                OutlinedTextField(
                    value = draftName,
                    onValueChange = { draftName = it.take(32) },
                    label = { Text("Nom du nœud Bluetooth") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = AmoledPalette.TextPrimary,
                        unfocusedTextColor = AmoledPalette.TextPrimary,
                        focusedBorderColor = AmoledPalette.TextPrimary,
                        unfocusedBorderColor = AmoledPalette.SubtleBorder,
                        focusedLabelColor = AmoledPalette.TextPrimary,
                        unfocusedLabelColor = AmoledPalette.TextSecondary,
                        cursorColor = AmoledPalette.TextPrimary,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                PrimaryActionButton(
                    text = "Enregistrer le nom",
                    onClick = { onUpdateDisplayName(draftName) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // 2. AMOLED Display, Animations & Haptics
        item(key = "settings_appearance") {
            ModernSectionCard(
                title = "Affichage AMOLED & animations",
                subtitle = "Noir pur #000000 monochrome • zéro accent coloré",
                icon = Icons.Rounded.Palette,
                trailing = {
                    MonochromeStatusBadge(
                        label = "AMOLED Pur",
                        tone = MonochromeTone.SOLID_WHITE,
                    )
                },
            ) {
                SettingToggleRow(
                    title = "Retour haptique discret",
                    subtitle = "Confirmation tactile légère sur les actions et boutons.",
                    checked = settings.hapticFeedbackEnabled,
                    onCheckedChange = onUpdateHapticFeedback,
                )
                Text(
                    text = if (reduceMotion) {
                        "Animations réduites : actif (réglage système Android respecté)."
                    } else {
                        "Animations fluides natives Compose actives (arrêtées automatiquement en veille)."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = AmoledPalette.TextSecondary,
                )
            }
        }

        // 3. Sound Policy & Notifications
        item(key = "settings_sound") {
            ModernSectionCard(
                title = "Sons & notifications",
                subtitle = "Silencieux par défaut • zéro son artificiel ni modem 56K",
                icon = Icons.Rounded.Notifications,
            ) {
                SettingToggleRow(
                    title = "Notifications sonores système",
                    subtitle = "Désactivé par défaut. Uniquement pour des événements d'appel réels confirmés.",
                    checked = settings.soundNotificationsEnabled,
                    onCheckedChange = onUpdateSoundNotifications,
                )
                SettingToggleRow(
                    title = "Notification persistante",
                    subtitle = "Contrôles rapides Raccrocher / Arrêter relais en service actif.",
                    checked = settings.persistentNotificationsEnabled,
                    onCheckedChange = onUpdatePersistentNotifications,
                )
            }
        }

        // 4. Bluetooth & Opus Audio Quality
        item(key = "settings_bt_audio") {
            ModernSectionCard(
                title = "Bluetooth & audio Opus",
                icon = Icons.Rounded.Bluetooth,
            ) {
                SettingToggleRow(
                    title = "Découverte & signalisation BLE",
                    subtitle = "Scan/advertising BLE basse consommation (8 octets non sensibles) en complément de RFCOMM.",
                    checked = settings.bleDiscoveryEnabled,
                    onCheckedChange = onUpdateBleDiscovery,
                )
                Text(
                    text = "Profil Opus 1.5.2 (VoIP 16 kHz, FEC + PLC) :",
                    style = MaterialTheme.typography.titleSmall,
                    color = AmoledPalette.TextPrimary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AudioQualityProfile.entries.forEach { profile ->
                        MonochromeFilterChip(
                            selected = settings.audioQuality == profile,
                            label = state.formatAudioQualityLabel(profile),
                            onClick = { onUpdateAudioQuality(profile) },
                        )
                    }
                }
            }
        }

        // 5. Relay Mode
        item(key = "settings_relay") {
            ModernSectionCard(
                title = "Mode Relais Mesh",
                icon = Icons.Rounded.Router,
            ) {
                SettingToggleRow(
                    title = "Autoriser le mode relais",
                    subtitle = "Relaye uniquement des paquets chiffrés E2EE avec votre consentement.",
                    checked = settings.relayModeEnabled,
                    onCheckedChange = onSetRelayEnabled,
                )
                Text(
                    text = "Liaisons RFCOMM simultanées max : ${settings.maxRelayConnections}",
                    style = MaterialTheme.typography.bodySmall,
                    color = AmoledPalette.TextSecondary,
                )
                Slider(
                    value = settings.maxRelayConnections.toFloat(),
                    onValueChange = { onUpdateMaxRelayConnections(it.roundToInt()) },
                    valueRange = 2f..4f,
                    steps = 1,
                    colors = SliderDefaults.colors(
                        thumbColor = AmoledPalette.TextPrimary,
                        activeTrackColor = AmoledPalette.TextPrimary,
                        inactiveTrackColor = AmoledPalette.SubtleBorder,
                        activeTickColor = AmoledPalette.PureBlack,
                        inactiveTickColor = AmoledPalette.TextMuted,
                    ),
                )
            }
        }

        // 6. Security & Trusted Peers
        item(key = "settings_security") {
            ModernSectionCard(
                title = "Sécurité & confidentialité E2EE",
                subtitle = "Ed25519 + X25519 + ChaCha20-Poly1305 • zéro clé diffusée en BLE",
                icon = Icons.Rounded.Security,
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PrivacyAuthPolicy.entries.forEach { policy ->
                        MonochromeFilterChip(
                            selected = settings.privacyPolicy == policy,
                            label = state.formatPrivacyPolicyLabel(policy),
                            onClick = { onUpdatePrivacyPolicy(policy) },
                        )
                    }
                }
                if (state.trustedPeers.isNotEmpty()) {
                    Text(
                        text = "Pairs enregistrés (${state.trustedPeers.size}) :",
                        style = MaterialTheme.typography.titleSmall,
                        color = AmoledPalette.TextPrimary,
                    )
                    state.trustedPeers.forEach { peer ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = peer.displayName.ifBlank { peer.nodeIdHex.take(8) },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = AmoledPalette.TextPrimary,
                                )
                                Text(
                                    text = if (peer.verifiedByUser) "Empreinte vérifiée" else "Épinglé (TOFU)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AmoledPalette.TextSecondary,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                SecondaryActionButton(
                                    text = if (peer.verifiedByUser) "Retirer" else "Vérifier",
                                    onClick = { onToggleTrustedPeerVerified(peer) },
                                )
                                SecondaryActionButton(
                                    text = "Suppr.",
                                    onClick = { onRemoveTrustedPeer(peer.nodeIdHex) },
                                )
                            }
                        }
                    }
                }
            }
        }

        // 7. Diagnostics & Reset
        item(key = "settings_diagnostics") {
            ModernSectionCard(
                title = "Diagnostics & maintenance",
                icon = Icons.Rounded.MonitorHeart,
            ) {
                SettingToggleRow(
                    title = "Journaux détaillés (verbose)",
                    subtitle = "N'enregistre jamais d'audio ni de clés secrètes.",
                    checked = settings.verboseDiagnosticsEnabled,
                    onCheckedChange = onUpdateVerboseDiagnostics,
                )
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
                        text = "Réinitialiser",
                        onClick = onResetDefaults,
                        icon = Icons.Rounded.RestartAlt,
                    )
                }
            }
        }
    }
}

@Composable
private fun MonochromeFilterChip(
    selected: Boolean,
    label: String,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = AmoledPalette.TextPrimary,
            selectedLabelColor = AmoledPalette.PureBlack,
            containerColor = AmoledPalette.SecondarySurface,
            labelColor = AmoledPalette.TextSecondary,
        ),
        border = BorderStroke(
            1.dp,
            if (selected) AmoledPalette.TextPrimary else AmoledPalette.SubtleBorder,
        ),
    )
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
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = AmoledPalette.TextPrimary,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = AmoledPalette.TextSecondary,
            )
        }
        MonochromeSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
