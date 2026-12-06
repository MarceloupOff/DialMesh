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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.ui.components.HardwareActionButton
import com.dialmesh.app.ui.components.HardwareButtonStyle
import com.dialmesh.app.ui.components.StatusPill
import com.dialmesh.app.ui.components.TerminalPanel
import com.dialmesh.app.ui.theme.DialMeshColors
import com.dialmesh.diagnostics.LogLevel

@Composable
fun DiagnosticsScreen(
    state: AppUiState,
    onCopyReport: () -> Unit,
    onClearLogs: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val snap = state.diagnosticsSnapshot

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Subsystem Health Summary
        TerminalPanel(
            title = "ÉTAT TECHNIQUE DES SOUS-SYSTÈMES",
            trailingHeader = {
                StatusPill(
                    text = "ERR:${snap.totalErrors}",
                    accentColor = if (snap.totalErrors == 0L) {
                        DialMeshColors.PhosphorGreen
                    } else {
                        DialMeshColors.ModemAmber
                    },
                )
            },
        ) {
            DiagKeyValue("Bluetooth RFCOMM", snap.bluetoothState)
            DiagKeyValue("Pipeline Audio / Opus", snap.audioPipelineState)
            DiagKeyValue("Machine d'état Appel", snap.callState)
            DiagKeyValue("Serveur RFCOMM entrant", if (state.isRfcommServerListening) "EN ÉCOUTE" else "ARRÊTÉ")
            DiagKeyValue("Temps actif (uptime)", "${snap.uptimeMs / 1000L} s")
        }

        // 2. Per-Peer Link Telemetry (RTT, Loss, Jitter, Hops)
        TerminalPanel(title = "MÉTRIQUES DE LIAISON PAR PAIR (${snap.activeLinks.size})") {
            if (snap.activeLinks.isEmpty()) {
                Text(
                    text = "Aucune liaison RFCOMM active à mesurer.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = DialMeshColors.MutedPhosphor,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    snap.activeLinks.values.forEach { link ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(4.dp))
                                .background(DialMeshColors.RecessedWell)
                                .border(1.dp, DialMeshColors.BezelBorder, RoundedCornerShape(4.dp))
                                .padding(8.dp),
                        ) {
                            Text(
                                text = "PAIR ${link.peerId.take(12)} • ${link.hops} saut(s)",
                                style = MaterialTheme.typography.titleSmall,
                                color = DialMeshColors.PhosphorGreen,
                            )
                            Text(
                                text = "RTT : ${"%.1f".format(link.rttMs)} ms • Pertes : ${"%.2f".format(link.packetLossRatio * 100.0)}% • Gigue : ${"%.1f".format(link.jitterMs)} ms",
                                style = MaterialTheme.typography.bodySmall,
                                color = DialMeshColors.TerminalWhite,
                            )
                            Text(
                                text = "TX : ${link.bytesSent} o • RX : ${link.bytesReceived} o",
                                style = MaterialTheme.typography.bodySmall,
                                color = DialMeshColors.MutedPhosphor,
                            )
                        }
                    }
                }
            }
        }

        // 3. Multi-Hop Routing Table
        TerminalPanel(title = "TABLE DE ROUTAGE MULTI-SAUTS (${snap.routes.size})") {
            if (snap.routes.isEmpty()) {
                Text(
                    text = "Table de routage vide.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = DialMeshColors.MutedPhosphor,
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    snap.routes.forEach { route ->
                        Text(
                            text = "DST ${route.destinationPeerId.take(8)} via ${route.nextHopPeerId.take(8)} • ${route.hopCount} saut(s) • ${if (route.isDirect) "DIRECT" else "RELAIS"} • score=${"%.1f".format(route.score)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (route.isDirect) DialMeshColors.PhosphorGreen else DialMeshColors.CyberCyan,
                        )
                    }
                }
            }
        }

        // 4. Sanitized Technical Event Log Console
        TerminalPanel(title = "JOURNAL TECHNIQUE EXPURGÉ (${state.recentLogs.size})") {
            Text(
                text = "Aucune donnée audio ni clé secrète n'est jamais enregistrée dans ce journal.",
                style = MaterialTheme.typography.bodySmall,
                color = DialMeshColors.MutedPhosphor,
            )
            Spacer(modifier = Modifier.height(8.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 140.dp, max = 280.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(DialMeshColors.RecessedWell)
                    .border(1.dp, DialMeshColors.BezelBorder, RoundedCornerShape(4.dp))
                    .verticalScroll(rememberScrollState())
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (state.recentLogs.isEmpty()) {
                    Text(
                        text = "-- Journal vide --",
                        style = MaterialTheme.typography.bodySmall,
                        color = DialMeshColors.MutedPhosphor,
                    )
                } else {
                    state.recentLogs.takeLast(80).asReversed().forEach { entry ->
                        val color = when (entry.level) {
                            LogLevel.ERROR -> DialMeshColors.CrimsonAlert
                            LogLevel.WARN -> DialMeshColors.ModemAmber
                            LogLevel.INFO -> DialMeshColors.PhosphorGreen
                            else -> DialMeshColors.TerminalWhite
                        }
                        Text(
                            text = "[${entry.level.name.first()}/${entry.tag}] ${entry.message}",
                            style = MaterialTheme.typography.bodySmall,
                            color = color,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HardwareActionButton(
                    label = "COPIER LE RAPPORT",
                    onClick = onCopyReport,
                    style = HardwareButtonStyle.CYAN_ACTION,
                    modifier = Modifier.weight(1f),
                )
                HardwareActionButton(
                    label = "EFFACER",
                    onClick = onClearLogs,
                    style = HardwareButtonStyle.NEUTRAL_BEZEL,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun DiagKeyValue(key: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = key,
            style = MaterialTheme.typography.bodyMedium,
            color = DialMeshColors.MutedPhosphor,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = DialMeshColors.TerminalWhite,
        )
    }
}
