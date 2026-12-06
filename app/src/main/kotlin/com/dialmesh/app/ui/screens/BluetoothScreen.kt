package com.dialmesh.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.ui.components.MetricTile
import com.dialmesh.app.ui.components.ModernSectionCard
import com.dialmesh.app.ui.components.SecondaryActionButton
import com.dialmesh.app.ui.components.StatusChip
import com.dialmesh.app.ui.components.technologyStatusColor
import com.dialmesh.app.ui.theme.DialMeshPalette
import com.dialmesh.bluetooth.BluetoothTechnology
import com.dialmesh.bluetooth.TechnologyStatus

/**
 * Dedicated DialMesh 2.0 Bluetooth Technologies screen (Section 7).
 *
 * Strictly distinguishes:
 * - Disponible / Non pris en charge / Désactivé / Autorisation manquante / Erreur / Connecté
 * - Never displays "Connecté" when a technology is merely "Disponible".
 */
@Composable
fun BluetoothScreen(
    state: AppUiState,
    onRefreshHardware: () -> Unit,
    onRequestPermissions: () -> Unit,
) {
    val tm = state.transportManagerState
    val hw = tm.hardwareProfile
    val orderedTechs = BluetoothTechnology.entries

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Technologies Bluetooth",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Text(
                        text = "Capacités matérielles et état réel de chaque couche radio",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                SecondaryActionButton(
                    text = "Actualiser",
                    onClick = onRefreshHardware,
                    icon = Icons.Rounded.Refresh,
                )
            }
        }

        // Hardware & Android Summary
        item {
            ModernSectionCard(
                title = "Matériel & système Android",
                subtitle = "${hw.deviceManufacturer.ifBlank { "Android" }} ${hw.deviceModel.ifBlank { "Appareil" }} • Android ${hw.androidVersionRelease.ifBlank { "?" }} (API ${hw.androidSdkInt})",
                icon = Icons.Rounded.Memory,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MetricTile(
                        label = "Liens voix (RFCOMM)",
                        value = "${tm.activeVoiceLinkCount}",
                        accent = if (tm.activeVoiceLinkCount > 0) DialMeshPalette.SuccessGreen else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = "Signalisation BLE GATT",
                        value = "${tm.activeSignalingOnlyLinkCount}",
                        accent = DialMeshPalette.CyanAccent,
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    text = buildString {
                        append("Multi-Adv BLE : ${if (hw.isMultipleAdvertisementSupported) "Oui" else "Non"}")
                        append(" • Extended Adv : ${if (hw.isExtendedAdvertisingSupported) "Oui" else "Non"}")
                        append(" • 2M PHY : ${if (hw.isLe2MPhySupported) "Oui" else "Non"}")
                        append(" • Coded PHY : ${if (hw.isLeCodedPhySupported) "Oui" else "Non"}")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Distinction Transport vs Audio Peripherals
        item {
            ModernSectionCard(
                title = "Séparation Transport vs Audio local",
                icon = Icons.Rounded.Headphones,
            ) {
                Text(
                    text = "• Transport réseau DialMesh : Bluetooth Classic RFCOMM transporte la voix Opus chiffrée E2EE et le Mesh multi-sauts. BLE & GATT servent à la découverte, l'échange de capacités et la signalisation — jamais annoncés comme lien vocal.\n" +
                        "• Périphériques audio locaux (A2DP, HFP, LE Audio / LC3) : utilisés uniquement pour écouter et parler localement sur l'appareil, sans confusion avec le transport inter-nœuds.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Complete Technology Matrix
        item {
            ModernSectionCard(
                title = "Matrice des technologies détectées",
                subtitle = "Statut vérifié en temps réel via les API Android",
                icon = Icons.Rounded.Bluetooth,
                trailing = if (!state.permissions.allBluetoothGranted) {
                    {
                        SecondaryActionButton(
                            text = "Permissions",
                            onClick = onRequestPermissions,
                        )
                    }
                } else null,
            ) {
                orderedTechs.forEachIndexed { index, tech ->
                    val detail = hw.technologies[tech]
                    val status = detail?.status ?: TechnologyStatus.UNSUPPORTED
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = tech.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = tech.category,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            StatusChip(
                                label = status.frenchLabel,
                                color = technologyStatusColor(status),
                            )
                        }
                        Text(
                            text = detail?.detail ?: "Non évalué",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (index < orderedTechs.lastIndex) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
                    }
                }
            }
        }

        // Intelligent Transport Selection History
        if (tm.selectionHistory.isNotEmpty()) {
            item {
                ModernSectionCard(
                    title = "Décisions du moteur de transport",
                    subtitle = "Historique des sélections BluetoothTransportManager",
                    icon = Icons.Rounded.SwapHoriz,
                ) {
                    tm.selectionHistory.take(8).forEach { dec ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = dec.peerName ?: dec.peerAddress,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                StatusChip(
                                    label = dec.selectedVoiceTransport?.shortLabel
                                        ?: dec.selectedSignalingTransport?.shortLabel
                                        ?: "Indisponible",
                                    color = if (dec.isVoiceReady) DialMeshPalette.SuccessGreen else DialMeshPalette.WarningAmber,
                                )
                            }
                            Text(
                                text = "${dec.peerMode.frenchLabel} • ${dec.reason}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        item {
            ModernSectionCard(
                title = "À propos de Bluetooth Mesh (SIG)",
                icon = Icons.Rounded.Info,
            ) {
                Text(
                    text = "Le standard Bluetooth Mesh (SIG) repose sur des messages courts en inondation BLE et n'est pas conçu pour le streaming audio temps réel. DialMesh n'embarque pas de pile SIG Mesh factice et utilise son propre routage Mesh E2EE multi-sauts sur Bluetooth Classic RFCOMM.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
