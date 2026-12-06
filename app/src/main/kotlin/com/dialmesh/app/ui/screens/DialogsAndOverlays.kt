package com.dialmesh.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dialmesh.app.model.CallScreenUiState
import com.dialmesh.app.model.SafetyVerificationDialogState
import com.dialmesh.app.ui.components.HardwareActionButton
import com.dialmesh.app.ui.components.HardwareButtonStyle
import com.dialmesh.app.ui.components.StatusPill
import com.dialmesh.app.ui.theme.DialMeshColors
import com.dialmesh.security.SecurityLevel

/**
 * High-priority incoming call banner shown across any screen so an incoming Bluetooth voice call
 * is NEVER auto-answered and always demands explicit user consent.
 */
@Composable
fun IncomingCallGlobalBanner(
    callUi: CallScreenUiState,
    onAccept: () -> Unit,
    onReject: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(DialMeshColors.ModemAmberContainer)
            .border(1.5.dp, DialMeshColors.ModemAmber, RoundedCornerShape(6.dp))
            .padding(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "APPEL VOCAL ENTRANT CHIFFRÉ",
                style = MaterialTheme.typography.titleSmall,
                color = DialMeshColors.ModemAmber,
            )
            StatusPill(
                text = when (callUi.securityLevel) {
                    SecurityLevel.VERIFIED_E2EE -> "E2EE VÉRIFIÉ"
                    SecurityLevel.TOFU_AUTHENTICATED_E2EE -> "E2EE TOFU"
                    else -> "E2EE"
                },
                accentColor = DialMeshColors.PhosphorGreen,
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "${callUi.peerDisplayName} (ID:${callUi.peerShortId})",
            style = MaterialTheme.typography.titleLarge,
            color = DialMeshColors.TerminalWhite,
        )
        callUi.safetyFingerprint?.let { fp ->
            Text(
                text = "Empreinte : $fp • ${if (callUi.relayHopCount == 0) "Liaison directe" else "Via ${callUi.relayHopCount} relais"}",
                style = MaterialTheme.typography.bodySmall,
                color = DialMeshColors.MutedPhosphor,
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            HardwareActionButton(
                label = "ACCEPTER",
                onClick = onAccept,
                style = HardwareButtonStyle.PRIMARY_GREEN,
                modifier = Modifier.weight(1f),
            )
            HardwareActionButton(
                label = "REFUSER",
                onClick = onReject,
                style = HardwareButtonStyle.DANGER_CRIMSON,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * 60-digit symmetric Safety Number verification modal so two users can visually or verbally
 * confirm zero Man-in-the-Middle across direct or relayed links.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SafetyNumberVerificationDialog(
    dialogState: SafetyVerificationDialogState,
    onSetVerified: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val lines = dialogState.numericCode60
        .split(" ")
        .filter { it.isNotBlank() }
        .chunked(4)
        .map { it.joinToString("   ") }

    BasicAlertDialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(DialMeshColors.CharcoalPanel)
                .border(1.5.dp, DialMeshColors.PhosphorGreen, RoundedCornerShape(8.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "[ CODE DE SÉCURITÉ E2EE — 60 CHIFFRES ]",
                style = MaterialTheme.typography.titleSmall,
                color = DialMeshColors.PhosphorGreen,
            )
            Text(
                text = "Comparez ce code avec ${dialogState.peerDisplayName}. S'il est identique sur les deux téléphones, aucun relais ni tiers n'intercepte vos clés X25519/Ed25519.",
                style = MaterialTheme.typography.bodyMedium,
                color = DialMeshColors.TerminalWhite,
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(4.dp))
                    .background(DialMeshColors.RecessedWell)
                    .border(1.dp, DialMeshColors.BezelBorder, RoundedCornerShape(4.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                lines.forEach { rowText ->
                    Text(
                        text = rowText,
                        style = MaterialTheme.typography.titleMedium,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = DialMeshColors.CyberCyan,
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Empreinte courte : ${dialogState.shortFingerprint}",
                    style = MaterialTheme.typography.bodySmall,
                    color = DialMeshColors.MutedPhosphor,
                )
            }

            HardwareActionButton(
                label = if (dialogState.isCurrentlyVerified) {
                    "RETIRER LE STATUT VÉRIFIÉ"
                } else {
                    "CONFIRMER : CODE VÉRIFIÉ AVEC LE PAIR"
                },
                onClick = {
                    onSetVerified(!dialogState.isCurrentlyVerified)
                    onDismiss()
                },
                style = if (dialogState.isCurrentlyVerified) {
                    HardwareButtonStyle.AMBER_WARNING
                } else {
                    HardwareButtonStyle.PRIMARY_GREEN
                },
                modifier = Modifier.fillMaxWidth(),
            )
            HardwareActionButton(
                label = "FERMER",
                onClick = onDismiss,
                style = HardwareButtonStyle.NEUTRAL_BEZEL,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
