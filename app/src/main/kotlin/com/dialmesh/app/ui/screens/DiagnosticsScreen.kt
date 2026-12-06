package com.dialmesh.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.ui.components.ExpandableSectionCard
import com.dialmesh.app.ui.components.MetricTile
import com.dialmesh.app.ui.components.ModernSectionCard
import com.dialmesh.app.ui.components.MonochromeStatusBadge
import com.dialmesh.app.ui.components.PrimaryActionButton
import com.dialmesh.app.ui.components.SecondaryActionButton
import com.dialmesh.app.ui.components.technologyStatusTone
import com.dialmesh.app.ui.theme.AmoledPalette
import com.dialmesh.bluetooth.BluetoothTechnology
import com.dialmesh.diagnostics.LogLevel

/**
 * DialMesh 2.1 AMOLED Monochrome Professional Diagnostics screen.
 */
@Composable
fun DiagnosticsScreen(
    state: AppUiState,
    onCopyReport: () -> Unit,
    onClearLogs: () -> Unit,
) {
    val diag = state.diagnosticsSnapshot
    val tm = state.transportManagerState
    val hw = tm.hardwareProfile

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(key = "diag_header") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Diagnostics",
                    style = MaterialTheme.typography.headlineMedium,
                    color = AmoledPalette.TextPrimary,
                )
                Text(
                    text = "Journaux anonymisés (zéro clé privée, zéro audio) • Uptime ${diag.uptimeMs / 1000}s",
                    style = MaterialTheme.typography.bodySmall,
                    color = AmoledPalette.TextSecondary,
                )
            }
        }

        item(key = "diag_actions") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PrimaryActionButton(
                    text = "Exporter rapport anonymisé",
                    onClick = onCopyReport,
                    icon = Icons.Rounded.ContentCopy,
                    modifier = Modifier.weight(1f),
                )
                SecondaryActionButton(
                    text = "Effacer",
                    onClick = onClearLogs,
                    icon = Icons.Rounded.DeleteOutline,
                )
            }
        }

        item(key = "diag_subsystems") {
            ModernSectionCard(
                title = "État des sous-systèmes",
                icon = Icons.Rounded.MonitorHeart,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MetricTile(
                        label = "Bluetooth",
                        value = diag.bluetoothState,
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = "Pipeline Audio",
                        value = diag.audioPipelineState,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MetricTile(
                        label = "Batterie / Relais",
                        value = "${state.relayState.batteryPercent}% • ${if (state.relayState.userConsentEnabled) "ON" else "OFF"}",
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = "Erreurs",
                        value = "${diag.totalErrors}",
                        emphasized = diag.totalErrors > 0,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        item(key = "diag_bt_techs") {
            ExpandableSectionCard(
                title = "Technologies Bluetooth détectées",
                subtitle = "${hw.deviceManufacturer} ${hw.deviceModel} • Android ${hw.androidVersionRelease} (API ${hw.androidSdkInt})",
                icon = Icons.Rounded.Bluetooth,
                initiallyExpanded = true,
            ) {
                BluetoothTechnology.entries.forEach { tech ->
                    val status = hw.statusOf(tech)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = tech.displayName,
                            style = MaterialTheme.typography.bodySmall,
                            color = AmoledPalette.TextPrimary,
                        )
                        MonochromeStatusBadge(
                            label = status.frenchLabel,
                            tone = technologyStatusTone(status),
                        )
                    }
                }
            }
        }

        item(key = "diag_links") {
            ModernSectionCard(
                title = "Liaisons actives & qualité audio",
                subtitle = "Découverts : ${state.peers.size} • Connectés RFCOMM : ${state.connectedDirectCount}",
                icon = Icons.Rounded.GraphicEq,
            ) {
                if (diag.activeLinks.isEmpty()) {
                    Text(
                        text = "Aucune liaison RFCOMM active mesurée.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmoledPalette.TextSecondary,
                    )
                } else {
                    diag.activeLinks.values.forEach { link ->
                        Text(
                            text = "• ${link.peerId.take(8)} : RTT ${link.rttMs.toInt()} ms | Jitter ${link.jitterMs.toInt()} ms | Perte ${"%.1f".format(link.packetLossRatio * 100)}% | ${link.hops} saut(s)",
                            style = MaterialTheme.typography.bodySmall,
                            color = AmoledPalette.TextPrimary,
                        )
                    }
                }
            }
        }

        item(key = "diag_routes") {
            ExpandableSectionCard(
                title = "Table de routage Mesh (${diag.routes.size})",
                icon = Icons.Rounded.Hub,
                initiallyExpanded = false,
            ) {
                if (diag.routes.isEmpty()) {
                    Text(
                        text = "Aucune route Mesh enregistrée.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmoledPalette.TextSecondary,
                    )
                } else {
                    diag.routes.forEach { r ->
                        Text(
                            text = "• Dest ${r.destinationPeerId.take(8)} via ${r.nextHopPeerId.take(8)} — ${r.hopCount} saut(s) (${if (r.isDirect) "Direct" else "Relais"}) • Score ${"%.1f".format(r.score)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = AmoledPalette.TextPrimary,
                        )
                    }
                }
            }
        }

        item(key = "diag_logs") {
            ExpandableSectionCard(
                title = "Journal technique (${state.recentLogs.size})",
                subtitle = "Monochrome haute lisibilité • sans secret ni audio",
                icon = Icons.Rounded.Terminal,
                initiallyExpanded = true,
            ) {
                if (state.recentLogs.isEmpty()) {
                    Text(
                        text = "Journal vide.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmoledPalette.TextSecondary,
                    )
                } else {
                    state.recentLogs.takeLast(30).reversed().forEach { log ->
                        val textColor = when (log.level) {
                            LogLevel.ERROR -> AmoledPalette.TextPrimary
                            LogLevel.WARN -> AmoledPalette.TextPrimary.copy(alpha = 0.88f)
                            LogLevel.INFO -> AmoledPalette.TextSecondary
                            else -> AmoledPalette.TextMuted
                        }
                        Text(
                            text = "[${log.level.name.first()}] ${log.tag}: ${log.message}",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = textColor,
                            fontWeight = if (log.level == LogLevel.ERROR) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
        }
    }
}
