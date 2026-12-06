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
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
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
import com.dialmesh.app.ui.components.PrimaryActionButton
import com.dialmesh.app.ui.components.SecondaryActionButton
import com.dialmesh.app.ui.theme.DialMeshPalette
import com.dialmesh.storage.AudioQualityProfile
import com.dialmesh.storage.PrivacyAuthPolicy
import com.dialmesh.storage.ThemeMode
import com.dialmesh.storage.TrustedPeerRecord
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    state: AppUiState,
    onUpdateDisplayName: (String) -> Unit,
    onUpdateThemeMode: (ThemeMode) -> Unit,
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
    var draftName by remember(settings.displayName) { mutableStateOf(settings.displayName) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Paramètres",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = "DialMesh 2.0 • Identité locale, apparence, Bluetooth, audio et sécurité",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // 1. Identity
        item {
            ModernSectionCard(
                title = "Identité locale du nœud",
                subtitle = "ID ${state.localShortNodeId} • Empreinte Ed25519 : ${state.localIdentityFingerprint}",
                icon = Icons.Rounded.Person,
            ) {
                OutlinedTextField(
                    value = draftName,
                    onValueChange = { draftName = it.take(32) },
                    label = { Text("Nom affiché sur le réseau Bluetooth") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                PrimaryActionButton(
                    text = "Enregistrer le nom",
                    onClick = { onUpdateDisplayName(draftName) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        // 2. Appearance & Haptics
        item {
            ModernSectionCard(
                title = "Apparence & ergonomie",
                subtitle = "Material 3 / One UI — Mode sombre, clair ou système",
                icon = Icons.Rounded.Palette,
            ) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ThemeMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.themeMode == mode,
                            onClick = { onUpdateThemeMode(mode) },
                            label = { Text(state.formatThemeModeLabel(mode)) },
                        )
                    }
                }
                SettingToggleRow(
                    title = "Retour haptique discret",
                    subtitle = "Confirmation tactile légère sur les actions",
                    checked = settings.hapticFeedbackEnabled,
                    onCheckedChange = onUpdateHapticFeedback,
                )
            }
        }

        // 3. Sound Policy & Notifications
        item {
            ModernSectionCard(
                title = "Sons & notifications",
                subtitle = "Silencieux par défaut • Zéro son de modem 56K ni faux bip Bluetooth",
                icon = Icons.Rounded.Notifications,
            ) {
                SettingToggleRow(
                    title = "Notifications sonores système",
                    subtitle = "Désactivé par défaut. Si activé, uniquement pour des événements d'appel confirmés (gérés par Android).",
                    checked = settings.soundNotificationsEnabled,
                    onCheckedChange = onUpdateSoundNotifications,
                )
                SettingToggleRow(
                    title = "Notification persistante (service actif)",
                    subtitle = "Affiche un contrôle rapide pour raccrocher ou arrêter le relais.",
                    checked = settings.persistentNotificationsEnabled,
                    onCheckedChange = onUpdatePersistentNotifications,
                )
            }
        }

        // 4. Bluetooth & Audio Opus
        item {
            ModernSectionCard(
                title = "Bluetooth & qualité audio Opus",
                icon = Icons.Rounded.Bluetooth,
            ) {
                SettingToggleRow(
                    title = "Découverte & signalisation BLE",
                    subtitle = "Active le scan/advertising BLE basse consommation (8 octets non sensibles) en complément de Classic RFCOMM.",
                    checked = settings.bleDiscoveryEnabled,
                    onCheckedChange = onUpdateBleDiscovery,
                )
                Text(
                    text = "Profil audio Opus 1.5.2 (VoIP 16 kHz, FEC + PLC) :",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AudioQualityProfile.entries.forEach { profile ->
                        FilterChip(
                            selected = settings.audioQuality == profile,
                            onClick = { onUpdateAudioQuality(profile) },
                            label = { Text(state.formatAudioQualityLabel(profile)) },
                        )
                    }
                }
            }
        }

        // 5. Relay Mode
        item {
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
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Slider(
                    value = settings.maxRelayConnections.toFloat(),
                    onValueChange = { onUpdateMaxRelayConnections(it.roundToInt()) },
                    valueRange = 2f..4f,
                    steps = 1,
                )
            }
        }

        // 6. Security & Trusted Peers
        item {
            ModernSectionCard(
                title = "Sécurité & confidentialité E2EE",
                subtitle = "Ed25519 + X25519 + ChaCha20-Poly1305 • Aucune clé diffusée en BLE",
                icon = Icons.Rounded.Security,
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PrivacyAuthPolicy.entries.forEach { policy ->
                        FilterChip(
                            selected = settings.privacyPolicy == policy,
                            onClick = { onUpdatePrivacyPolicy(policy) },
                            label = { Text(state.formatPrivacyPolicyLabel(policy)) },
                        )
                    }
                }
                if (state.trustedPeers.isNotEmpty()) {
                    Text(
                        text = "Pairs enregistrés (${state.trustedPeers.size}) :",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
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
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = if (peer.verifiedByUser) "Empreinte vérifiée" else "Épinglé (TOFU)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (peer.verifiedByUser) DialMeshPalette.SuccessGreen else MaterialTheme.colorScheme.onSurfaceVariant,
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
                                    tint = DialMeshPalette.DangerRed,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 7. Diagnostics & Reset
        item {
            ModernSectionCard(
                title = "Diagnostics & maintenance",
                icon = Icons.Rounded.MonitorHeart,
            ) {
                SettingToggleRow(
                    title = "Journaux techniques détaillés (verbose)",
                    subtitle = "N'enregistre jamais d'audio ni de clés secrètes.",
                    checked = settings.verboseDiagnosticsEnabled,
                    onCheckedChange = onUpdateVerboseDiagnostics,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SecondaryActionButton(
                        text = "Ouvrir Diagnostics",
                        onClick = onNavigateToDiagnostics,
                        icon = Icons.Rounded.MonitorHeart,
                        modifier = Modifier.weight(1f),
                    )
                    SecondaryActionButton(
                        text = "Réinitialiser",
                        onClick = onResetDefaults,
                        icon = Icons.Rounded.RestartAlt,
                        tint = DialMeshPalette.DangerRed,
                    )
                }
            }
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
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
