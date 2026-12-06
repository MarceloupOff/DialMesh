package com.dialmesh.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import com.dialmesh.app.ui.components.MetricTile
import com.dialmesh.app.ui.components.ModernSectionCard
import com.dialmesh.app.ui.components.PrimaryActionButton
import com.dialmesh.app.ui.components.SecondaryActionButton
import com.dialmesh.app.ui.components.StatusChip
import com.dialmesh.app.ui.components.technologyStatusColor
import com.dialmesh.app.ui.theme.DialMeshPalette
import com.dialmesh.bluetooth.BluetoothTechnology
import com.dialmesh.diagnostics.LogLevel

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
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Diagnostics professionnels",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Text(
                    text = "Journaux anonymisés (zéro clé privée, zéro contenu audio) • Uptime ${diag.uptimeMs / 1000}s",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Export & Clear actions
        item {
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

        // Core System & Audio Health
        item {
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
                        accent = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = "Pipeline Audio",
                        value = diag.audioPipelineState,
                        accent = DialMeshPalette.CyanAccent,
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
                        accent = DialMeshPalette.SuccessGreen,
                        modifier = Modifier.weight(1f),
                    )
                    MetricTile(
                        label = "Erreurs totales",
                        value = "${diag.totalErrors}",
                        accent = if (diag.totalErrors > 0) DialMeshPalette.DangerRed else DialMeshPalette.SuccessGreen,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // Bluetooth Technologies Snapshot
        item {
            ModernSectionCard(
                title = "Transports & technologies détectées",
                subtitle = "${hw.deviceManufacturer} ${hw.deviceModel} • Android ${hw.androidVersionRelease} (API ${hw.androidSdkInt})",
                icon = Icons.Rounded.Bluetooth,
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
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        StatusChip(
                            label = status.frenchLabel,
                            color = technologyStatusColor(status),
                        )
                    }
                }
            }
        }

        // Active Links & Audio Quality Metrics
        item {
            ModernSectionCard(
                title = "Liaisons actives & qualité audio",
                subtitle = "Appareils découverts : ${state.peers.size} • Connectés RFCOMM : ${state.connectedDirectCount}",
                icon = Icons.Rounded.GraphicEq,
            ) {
                if (diag.activeLinks.isEmpty()) {
                    Text(
                        text = "Aucune liaison RFCOMM active mesurée pour le moment.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    diag.activeLinks.values.forEach { link ->
                        Text(
                            text = "• ${link.peerId.take(8)} : RTT ${link.rttMs.toInt()} ms | Jitter ${link.jitterMs.toInt()} ms | Perte ${"%.1f".format(link.packetLossRatio * 100)}% | ${link.hops} saut(s) | TX ${link.bytesSent / 1024} Ko / RX ${link.bytesReceived / 1024} Ko",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }

        // Routing Table
        item {
            ModernSectionCard(
                title = "Table de routage Mesh (${diag.routes.size})",
                icon = Icons.Rounded.Hub,
            ) {
                if (diag.routes.isEmpty()) {
                    Text(
                        text = "Aucune route Mesh enregistrée.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    diag.routes.forEach { r ->
                        Text(
                            text = "• Dest ${r.destinationPeerId.take(8)} via ${r.nextHopPeerId.take(8)} — ${r.hopCount} saut(s) (${if (r.isDirect) "Direct" else "Relais"}) • Score ${"%.1f".format(r.score)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }

        // Sanitized Technical Log Stream
        item {
            ModernSectionCard(
                title = "Journal technique anonymisé (${state.recentLogs.size})",
                icon = Icons.Rounded.Terminal,
            ) {
                if (state.recentLogs.isEmpty()) {
                    Text(
                        text = "Journal vide.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    state.recentLogs.takeLast(30).reversed().forEach { log ->
                        val lvlColor = when (log.level) {
                            LogLevel.ERROR -> DialMeshPalette.DangerRed
                            LogLevel.WARN -> DialMeshPalette.WarningAmber
                            LogLevel.INFO -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Text(
                            text = "[${log.level.name.first()}] ${log.tag}: ${log.message}",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = lvlColor,
                            fontWeight = if (log.level == LogLevel.ERROR) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
        }
    }
}
