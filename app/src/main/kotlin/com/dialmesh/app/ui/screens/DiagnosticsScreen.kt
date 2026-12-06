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
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dialmesh.app.BuildConfig
import com.dialmesh.app.diagnostics.DiagnosticTestStatus
import com.dialmesh.app.diagnostics.DiagnosticTestType
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.ui.components.ConnectingArcIndicator
import com.dialmesh.app.ui.components.ExpandableSectionCard
import com.dialmesh.app.ui.components.MetricTile
import com.dialmesh.app.ui.components.ModernSectionCard
import com.dialmesh.app.ui.components.MonochromeStatusBadge
import com.dialmesh.app.ui.components.MonochromeTone
import com.dialmesh.app.ui.components.PrimaryActionButton
import com.dialmesh.app.ui.components.SecondaryActionButton
import com.dialmesh.app.ui.components.technologyStatusTone
import com.dialmesh.app.ui.theme.AmoledPalette
import com.dialmesh.bluetooth.BluetoothTechnology
import com.dialmesh.diagnostics.LogLevel

/**
 * DialMesh 3.0 Professional Diagnostics Screen (Section 11).
 * Includes full system/permission/crypto/routing/audio status, interactive 7-test real self-test
 * runner (never fakes success), and anonymized diagnostic report export.
 */
@Composable
fun DiagnosticsScreen(
    state: AppUiState,
    onRunAllTests: () -> Unit,
    onRunSingleTest: (DiagnosticTestType) -> Unit,
    onCopyReport: () -> Unit,
    onClearLogs: () -> Unit,
    onOpenBluetoothTech: () -> Unit,
) {
    val diag = state.diagnosticsSnapshot
    val tm = state.transportManagerState
    val hw = tm.hardwareProfile
    val perms = state.permissions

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
                    text = "DialMesh ${BuildConfig.VERSION_NAME} • Uptime ${diag.uptimeMs / 1000}s • Zéro secret enregistré",
                    style = MaterialTheme.typography.bodySmall,
                    color = AmoledPalette.TextSecondary,
                )
            }
        }

        // System, Android & Permissions Summary
        item(key = "diag_system_info") {
            ModernSectionCard(
                title = "Système & permissions",
                subtitle = "${hw.deviceManufacturer.ifBlank { "Android" }} ${hw.deviceModel.ifBlank { "Appareil" }} • Android ${hw.androidVersionRelease.ifBlank { "?" }} (API ${hw.androidSdkInt})",
                icon = Icons.Rounded.Memory,
                trailing = {
                    SecondaryActionButton(text = "Tech BT", onClick = onOpenBluetoothTech)
                },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MetricTile("Version", "v${BuildConfig.VERSION_NAME}", modifier = Modifier.weight(1f))
                    MetricTile("Bluetooth", diag.bluetoothState, modifier = Modifier.weight(1f))
                    MetricTile("Audio", diag.audioPipelineState, modifier = Modifier.weight(1f))
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MetricTile("E2EE", "Ed25519 / ChaCha20", modifier = Modifier.weight(1f))
                    MetricTile("Erreurs", "${diag.totalErrors}", emphasized = diag.totalErrors > 0, modifier = Modifier.weight(1f))
                }
                Text(
                    text = buildString {
                        append("Permissions : ")
                        append("SCAN=${if (perms.bluetoothScanGranted) "OK" else "NON"}")
                        append(" • CONNECT=${if (perms.bluetoothConnectGranted) "OK" else "NON"}")
                        append(" • ADV=${if (perms.bluetoothAdvertiseGranted) "OK" else "NON"}")
                        append(" • MICRO=${if (perms.recordAudioGranted) "OK" else "À la demande"}")
                        append(" • NOTIF=${if (perms.postNotificationsGranted) "OK" else "NON"}")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = AmoledPalette.TextSecondary,
                )
            }
        }

        // Interactive 7-Test Real Diagnostic Suite
        item(key = "diag_self_tests") {
            ModernSectionCard(
                title = "Suite de tests réels (7 vérifications)",
                subtitle = "Chaque test s'exécute réellement — aucun succès simulé",
                icon = Icons.Rounded.Science,
                trailing = {
                    ConnectingArcIndicator(isConnecting = state.isRunningDiagnostics, size = 18.dp)
                },
            ) {
                PrimaryActionButton(
                    text = if (state.isRunningDiagnostics) "Exécution en cours…" else "Lancer tous les tests",
                    onClick = onRunAllTests,
                    icon = Icons.Rounded.PlayArrow,
                    enabled = !state.isRunningDiagnostics,
                    modifier = Modifier.fillMaxWidth(),
                )

                DiagnosticTestType.entries.forEachIndexed { idx, testType ->
                    val res = state.diagnosticTestResults[testType]
                    val status = res?.status ?: DiagnosticTestStatus.NOT_TESTED
                    val tone = when (status) {
                        DiagnosticTestStatus.PASSED -> MonochromeTone.SOLID_WHITE
                        DiagnosticTestStatus.FAILED -> MonochromeTone.ALERT_MONOCHROME
                        DiagnosticTestStatus.NOT_TESTED -> MonochromeTone.MUTED_GRAY
                        DiagnosticTestStatus.UNSUPPORTED -> MonochromeTone.OUTLINED_WHITE
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = testType.frenchTitle,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = AmoledPalette.TextPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = res?.summary ?: testType.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AmoledPalette.TextSecondary,
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                MonochromeStatusBadge(label = status.frenchLabel, tone = tone)
                                SecondaryActionButton(
                                    text = "Tester",
                                    onClick = { onRunSingleTest(testType) },
                                    enabled = !state.isRunningDiagnostics,
                                )
                            }
                        }
                        if (res != null) {
                            Text(
                                text = "Durée d'exécution réelle : ${res.durationMs} ms",
                                style = MaterialTheme.typography.labelSmall,
                                color = AmoledPalette.TextMuted,
                            )
                        }
                    }
                    if (idx < DiagnosticTestType.entries.lastIndex) {
                        HorizontalDivider(color = AmoledPalette.SubtleBorder)
                    }
                }
            }
        }

        // Export & Clear Actions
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

        // Bluetooth Technologies Snapshot
        item(key = "diag_bt_techs") {
            ExpandableSectionCard(
                title = "Transports & compatibilité Bluetooth",
                subtitle = "${tm.activeVoiceLinkCount} lien(s) voix RFCOMM • ${tm.activeSignalingOnlyLinkCount} signalisation GATT",
                icon = Icons.Rounded.Bluetooth,
                initiallyExpanded = false,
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

        // Active Links & Routing
        item(key = "diag_links_routes") {
            ExpandableSectionCard(
                title = "Connexions actives (${diag.activeLinks.size}) & routage (${diag.routes.size})",
                icon = Icons.Rounded.Hub,
                initiallyExpanded = false,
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
                if (diag.routes.isNotEmpty()) {
                    HorizontalDivider(color = AmoledPalette.SubtleBorder)
                    diag.routes.forEach { r ->
                        Text(
                            text = "• Route ${r.destinationPeerId.take(8)} via ${r.nextHopPeerId.take(8)} (${r.hopCount} saut(s), score ${"%.1f".format(r.score)})",
                            style = MaterialTheme.typography.bodySmall,
                            color = AmoledPalette.TextLight,
                        )
                    }
                }
            }
        }

        // Sanitized Technical Logs
        item(key = "diag_logs") {
            ExpandableSectionCard(
                title = "Journal technique anonymisé (${state.recentLogs.size})",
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
                            LogLevel.WARN -> AmoledPalette.TextLight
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
