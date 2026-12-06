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
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Info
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
import com.dialmesh.app.BuildConfig
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.ui.components.ModernSectionCard
import com.dialmesh.app.ui.components.MonochromeStatusBadge
import com.dialmesh.app.ui.components.MonochromeSwitch
import com.dialmesh.app.ui.components.MonochromeTone
import com.dialmesh.app.ui.components.PrimaryActionButton
import com.dialmesh.app.ui.components.SecondaryActionButton
import com.dialmesh.app.ui.components.rememberHapticClick
import com.dialmesh.app.ui.theme.AmoledPalette
import com.dialmesh.app.ui.theme.LocalReduceMotion
import com.dialmesh.storage.AnimationIntensity
import com.dialmesh.storage.AudioQualityProfile
import com.dialmesh.storage.PrivacyAuthPolicy
import com.dialmesh.storage.ThemeMode
import com.dialmesh.storage.TrustedPeerRecord
import kotlin.math.roundToInt

/**
 * DialMesh 3.0 Complete, Organized, 100%-Functional AMOLED Settings Screen (Section 12).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    state: AppUiState,
    onUpdateDisplayName: (String) -> Unit,
    @Suppress("UNUSED_PARAMETER") onUpdateThemeMode: (ThemeMode) -> Unit,
    onUpdateReduceAnimationsOverride: (Boolean) -> Unit,
    onUpdateAnimationIntensity: (AnimationIntensity) -> Unit,
    onUpdateHapticFeedback: (Boolean) -> Unit,
    onUpdateSoundNotifications: (Boolean) -> Unit,
    onUpdateBleDiscovery: (Boolean) -> Unit,
    onUpdateAutoReconnect: (Boolean) -> Unit,
    onUpdateAudioQuality: (AudioQualityProfile) -> Unit,
    onSetRelayEnabled: (Boolean) -> Unit,
    onUpdateMaxRelayConnections: (Int) -> Unit,
    onUpdatePrivacyPolicy: (PrivacyAuthPolicy) -> Unit,
    onToggleTrustedPeerVerified: (TrustedPeerRecord) -> Unit,
    onRemoveTrustedPeer: (String) -> Unit,
    onUpdatePersistentNotifications: (Boolean) -> Unit,
    onUpdateVerboseDiagnostics: (Boolean) -> Unit,
    onUpdateMessagingReadReceipts: (Boolean) -> Unit = {},
    onUpdateRelayStoreAndForward: (Boolean) -> Unit = {},
    onUpdateRelayMessageRetentionMinutes: (Int) -> Unit = {},
    onNavigateToDiagnostics: () -> Unit,
    onResetDefaults: () -> Unit,
) {
    val settings = state.settings
    val effectiveReduceMotion = LocalReduceMotion.current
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
                    text = "Apparence AMOLED, animations, Bluetooth, audio, relais & sécurité",
                    style = MaterialTheme.typography.bodySmall,
                    color = AmoledPalette.TextSecondary,
                )
            }
        }

        // 1. Node Identity
        item(key = "settings_identity") {
            ModernSectionCard(
                title = "Identité locale du nœud",
                subtitle = "ID ${state.localShortNodeId} • Ed25519 : ${state.localIdentityFingerprint}",
                icon = Icons.Rounded.Person,
            ) {
                OutlinedTextField(
                    value = draftName,
                    onValueChange = { draftName = it.take(32) },
                    label = { Text("Nom diffusé en Bluetooth") },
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

        // 2. AMOLED Appearance, Reduced Motion, Animation Intensity & Haptics
        item(key = "settings_appearance") {
            ModernSectionCard(
                title = "Apparence AMOLED & fluidité",
                subtitle = "Noir pur #000000 monochrome • 60 Hz / 120 Hz natif",
                icon = Icons.Rounded.Palette,
                trailing = {
                    MonochromeStatusBadge(label = "AMOLED Pur", tone = MonochromeTone.SOLID_WHITE)
                },
            ) {
                SettingToggleRow(
                    title = "Réduction des animations",
                    subtitle = if (effectiveReduceMotion && !settings.reduceAnimationsOverride) {
                        "Actif via les paramètres système Android."
                    } else {
                        "Désactive les transitions et animations continues."
                    },
                    checked = settings.reduceAnimationsOverride,
                    onCheckedChange = onUpdateReduceAnimationsOverride,
                )
                Text(
                    text = "Intensité des animations :",
                    style = MaterialTheme.typography.titleSmall,
                    color = AmoledPalette.TextPrimary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    AnimationIntensity.entries.forEach { level ->
                        MonochromeFilterChip(
                            selected = settings.animationIntensity == level,
                            label = state.formatAnimationIntensityLabel(level),
                            onClick = { onUpdateAnimationIntensity(level) },
                        )
                    }
                }
                SettingToggleRow(
                    title = "Retour haptique discret",
                    subtitle = "Confirmation tactile légère sur les actions.",
                    checked = settings.hapticFeedbackEnabled,
                    onCheckedChange = onUpdateHapticFeedback,
                )
            }
        }

        // 3. Notifications (Strict Silent Default)
        item(key = "settings_notifications") {
            ModernSectionCard(
                title = "Notifications & politique sonore",
                subtitle = "Silencieux par défaut • zéro son artificiel ni faux son Bluetooth",
                icon = Icons.Rounded.Notifications,
            ) {
                SettingToggleRow(
                    title = "Notifications sonores système",
                    subtitle = "Gérées par Android uniquement pour des appels réels confirmés.",
                    checked = settings.soundNotificationsEnabled,
                    onCheckedChange = onUpdateSoundNotifications,
                )
                SettingToggleRow(
                    title = "Notification persistante (arrière-plan)",
                    subtitle = "Maintient les appels actifs / relais avec boutons Raccrocher et Arrêter.",
                    checked = settings.persistentNotificationsEnabled,
                    onCheckedChange = onUpdatePersistentNotifications,
                )
            }
        }

        // 4. Audio Opus Settings
        item(key = "settings_audio") {
            ModernSectionCard(
                title = "Audio Opus 1.5.2",
                subtitle = "16 kHz mono • trames 20 ms • FEC + PLC + Jitter Buffer adaptatif",
                icon = Icons.Rounded.GraphicEq,
            ) {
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

        // 5. Bluetooth Preferences & Controlled Auto-Reconnect
        item(key = "settings_bluetooth") {
            ModernSectionCard(
                title = "Préférences Bluetooth",
                subtitle = "Classic RFCOMM (voix) + BLE Advertising & GATT (découverte / contrôle)",
                icon = Icons.Rounded.Bluetooth,
            ) {
                SettingToggleRow(
                    title = "Découverte & signalisation BLE",
                    subtitle = "Annonce publique 8 octets non sensible et scan BLE basse consommation.",
                    checked = settings.bleDiscoveryEnabled,
                    onCheckedChange = onUpdateBleDiscovery,
                )
                SettingToggleRow(
                    title = "Reconnexion automatique contrôlée",
                    subtitle = "Tente une reconnexion progressive (backoff 1s → 30s) après coupure RFCOMM.",
                    checked = settings.autoReconnectEnabled,
                    onCheckedChange = onUpdateAutoReconnect,
                )
            }
        }

        // 6. Relay Management
        item(key = "settings_relay") {
            ModernSectionCard(
                title = "Gestion des relais",
                icon = Icons.Rounded.Router,
            ) {
                SettingToggleRow(
                    title = "Autoriser le mode relais",
                    subtitle = "Intermédiaire opaque pour paquets E2EE avec votre consentement explicite.",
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

        // 7. Privacy & Cryptographic Identity Verification
        item(key = "settings_privacy") {
            ModernSectionCard(
                title = "Confidentialité & sécurité",
                subtitle = "Ed25519 + X25519 + ChaCha20-Poly1305 • Android Keystore",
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
                        text = "Pairs cryptographiques enregistrés (${state.trustedPeers.size}) :",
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

        // 8. Diagnostics & Reset
        item(key = "settings_diagnostics") {
            ModernSectionCard(
                title = "Diagnostics & réinitialisation",
                icon = Icons.Rounded.MonitorHeart,
            ) {
                SettingToggleRow(
                    title = "Journalisation détaillée (verbose)",
                    subtitle = "N'enregistre jamais d'audio ni de clés privées.",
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

        // 8b. Messaging & Store-and-Forward (DialMesh 3.1)
        item(key = "settings_messaging") {
            ModernSectionCard(
                title = "Messagerie & Relais différé",
                subtitle = "Bluetooth Classic RFCOMM uniquement • Chiffrement E2EE",
                icon = Icons.Rounded.ChatBubbleOutline,
            ) {
                SettingToggleRow(
                    title = "Accusés de lecture (Lu)",
                    subtitle = "Envoie un accusé signé Ed25519 lorsque vous ouvrez une conversation.",
                    checked = settings.messagingReadReceiptsEnabled,
                    onCheckedChange = onUpdateMessagingReadReceipts,
                )
                SettingToggleRow(
                    title = "Relais différé (Store-and-Forward)",
                    subtitle = "Requiert le Mode Relais actif. Conserve temporairement des enveloppes E2EE opaques sans jamais les déchiffrer.",
                    checked = settings.relayStoreAndForwardEnabled,
                    onCheckedChange = onUpdateRelayStoreAndForward,
                )
                Text(
                    text = "Durée maximale de conservation relais : ${settings.relayMessageRetentionMinutes} min",
                    style = MaterialTheme.typography.bodySmall,
                    color = AmoledPalette.TextLight,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(15 to "15 min", 60 to "1 h", 360 to "6 h", 1440 to "24 h").forEach { (mins, label) ->
                        MonochromeFilterChip(
                            selected = settings.relayMessageRetentionMinutes == mins,
                            label = label,
                            onClick = { onUpdateRelayMessageRetentionMinutes(mins) },
                        )
                    }
                }
            }
        }

        // 9. About DialMesh 3.1
        item(key = "settings_about") {
            ModernSectionCard(
                title = "À propos de DialMesh",
                subtitle = "Version ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})",
                icon = Icons.Rounded.Info,
            ) {
                Text(
                    text = "Communication vocale et messagerie texte autonomes 100 % hors ligne sur Bluetooth Classic RFCOMM, découverte/signalisation BLE GATT, audio Opus 1.5.2 natif (16 Ko), chiffrement de bout en bout Ed25519 / X25519 / ChaCha20-Poly1305 et relais applicatif opt-in.\nZéro Internet • Zéro serveur • Zéro localisation.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AmoledPalette.TextSecondary,
                )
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
        onClick = rememberHapticClick(onClick),
        label = { Text(label) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = AmoledPalette.TextPrimary,
            selectedLabelColor = AmoledPalette.PureBlack,
            containerColor = AmoledPalette.SecondarySurface,
            labelColor = AmoledPalette.TextLight,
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
