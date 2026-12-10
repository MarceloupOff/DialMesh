package com.dialmesh.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dialmesh.app.R
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.ui.localizedLabel
import com.dialmesh.app.ui.components.ExpandableSectionCard
import com.dialmesh.app.ui.components.MetricTile
import com.dialmesh.app.ui.components.ModernSectionCard
import com.dialmesh.app.ui.components.MonochromeStatusBadge
import com.dialmesh.app.ui.components.MonochromeTone
import com.dialmesh.app.ui.components.SecondaryActionButton
import com.dialmesh.app.ui.components.technologyStatusTone
import com.dialmesh.app.ui.theme.AmoledPalette
import com.dialmesh.bluetooth.BluetoothTechnology
import com.dialmesh.bluetooth.TechnologyStatus

/**
 * DialMesh 2.1 AMOLED Monochrome Bluetooth Technologies screen.
 * Strictly displays real inspected hardware & OS status (zero fabricated states).
 */
@Composable
fun BluetoothScreen(
    state: AppUiState,
    onNavigateBack: () -> Unit,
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
        item(key = "bt_header") {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SecondaryActionButton(
                        text = stringResource(R.string.nav_back),
                        onClick = onNavigateBack,
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    )
                    SecondaryActionButton(
                        text = stringResource(R.string.action_refresh),
                        onClick = onRefreshHardware,
                        icon = Icons.Rounded.Refresh,
                    )
                }
                Column {
                    Text(
                        text = stringResource(R.string.bt_tech_title),
                        style = MaterialTheme.typography.headlineMedium,
                        color = AmoledPalette.TextPrimary,
                    )
                    Text(
                        text = stringResource(R.string.bt_tech_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = AmoledPalette.TextSecondary,
                    )
                }
            }
        }

        // Hardware & Android Summary
        item(key = "bt_hardware") {
            val deviceFallback = stringResource(R.string.bt_tech_device_fallback)
            val yesLabel = stringResource(R.string.common_yes)
            val noLabel = stringResource(R.string.common_no)
            ModernSectionCard(
                title = stringResource(R.string.bt_tech_hardware_title),
                subtitle = "${hw.deviceManufacturer.ifBlank { "Android" }} ${hw.deviceModel.ifBlank { deviceFallback }} • Android ${hw.androidVersionRelease.ifBlank { "?" }} (API ${hw.androidSdkInt})",
                icon = Icons.Rounded.Memory,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MetricTile(
                        label = stringResource(R.string.bt_tech_metric_rfcomm),
                        value = "${tm.activeVoiceLinkCount}",
                        emphasized = tm.activeVoiceLinkCount > 0,
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = stringResource(R.string.bt_tech_metric_gatt),
                        value = "${tm.activeSignalingOnlyLinkCount}",
                        emphasized = tm.activeSignalingOnlyLinkCount > 0,
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    text = buildString {
                        append("Multi-Adv BLE : ${if (hw.isMultipleAdvertisementSupported) yesLabel else noLabel}")
                        append(" • Extended Adv : ${if (hw.isExtendedAdvertisingSupported) yesLabel else noLabel}")
                        append(" • 2M PHY : ${if (hw.isLe2MPhySupported) yesLabel else noLabel}")
                        append(" • Coded PHY : ${if (hw.isLeCodedPhySupported) yesLabel else noLabel}")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = AmoledPalette.TextSecondary,
                )
            }
        }

        // Full Inspected Technology Matrix
        item(key = "bt_matrix") {
            ModernSectionCard(
                title = stringResource(R.string.bt_tech_matrix_title),
                subtitle = stringResource(R.string.bt_tech_matrix_subtitle),
                icon = Icons.Rounded.Bluetooth,
                trailing = if (!state.permissions.allBluetoothGranted) {
                    {
                        SecondaryActionButton(
                            text = stringResource(R.string.bt_tech_btn_permissions),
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
                                    color = AmoledPalette.TextPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = tech.category,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AmoledPalette.TextMuted,
                                )
                            }
                            MonochromeStatusBadge(
                                label = status.localizedLabel(),
                                tone = technologyStatusTone(status),
                            )
                        }
                        Text(
                            text = detail?.detail ?: stringResource(R.string.bt_tech_not_evaluated),
                            style = MaterialTheme.typography.bodySmall,
                            color = AmoledPalette.TextSecondary,
                        )
                    }
                    if (index < orderedTechs.lastIndex) {
                        HorizontalDivider(color = AmoledPalette.SubtleBorder)
                    }
                }
            }
        }

        // Expandable Transport Selection History
        if (tm.selectionHistory.isNotEmpty()) {
            item(key = "bt_selection_history") {
                ExpandableSectionCard(
                    title = stringResource(R.string.bt_tech_decisions_title),
                    subtitle = stringResource(R.string.bt_tech_decisions_subtitle, tm.selectionHistory.size),
                    icon = Icons.Rounded.SwapHoriz,
                    initiallyExpanded = true,
                ) {
                    tm.selectionHistory.take(8).forEach { dec ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = dec.peerName ?: dec.peerAddress,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = AmoledPalette.TextPrimary,
                                )
                                MonochromeStatusBadge(
                                    label = dec.selectedVoiceTransport?.shortLabel
                                        ?: dec.selectedSignalingTransport?.shortLabel
                                        ?: stringResource(R.string.bt_tech_unavailable),
                                    tone = if (dec.isVoiceReady) MonochromeTone.SOLID_WHITE else MonochromeTone.OUTLINED_WHITE,
                                )
                            }
                            Text(
                                text = "${dec.peerMode.localizedLabel()} • ${dec.reason}",
                                style = MaterialTheme.typography.bodySmall,
                                color = AmoledPalette.TextSecondary,
                            )
                        }
                    }
                }
            }
        }

        // Expandable Technical Notes
        item(key = "bt_notes") {
            ExpandableSectionCard(
                title = stringResource(R.string.bt_tech_notes_title),
                subtitle = stringResource(R.string.bt_tech_notes_subtitle),
                icon = Icons.Rounded.Headphones,
                initiallyExpanded = false,
            ) {
                Text(
                    text = stringResource(R.string.bt_tech_notes_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = AmoledPalette.TextSecondary,
                )
            }
        }
    }
}
