package com.dialmesh.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dialmesh.app.model.CallScreenUiState
import com.dialmesh.app.model.SafetyVerificationDialogState
import com.dialmesh.app.ui.components.ModernSectionCard
import com.dialmesh.app.ui.components.PrimaryActionButton
import com.dialmesh.app.ui.theme.DialMeshPalette

@Composable
fun IncomingCallGlobalBanner(
    callUi: CallScreenUiState,
    onAccept: () -> Unit,
    onReject: () -> Unit,
) {
    ModernSectionCard(
        title = "Appel entrant chiffré • ${callUi.peerDisplayName}",
        subtitle = "Empreinte ${callUi.safetyFingerprint ?: "E2EE"} • Acceptation manuelle requise",
        icon = Icons.Rounded.Call,
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PrimaryActionButton(
                text = "Accepter",
                onClick = onAccept,
                icon = Icons.Rounded.Call,
                containerColor = DialMeshPalette.SuccessGreen,
                modifier = Modifier.weight(1f),
            )
            PrimaryActionButton(
                text = "Refuser",
                onClick = onReject,
                icon = Icons.Rounded.CallEnd,
                containerColor = DialMeshPalette.DangerRed,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
fun SafetyNumberVerificationDialog(
    dialog: SafetyVerificationDialogState,
    onSetVerified: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        icon = {
            androidx.compose.material3.Icon(
                imageVector = Icons.Rounded.VerifiedUser,
                contentDescription = null,
                tint = if (dialog.isCurrentlyVerified) DialMeshPalette.SuccessGreen else MaterialTheme.colorScheme.primary,
            )
        },
        title = {
            Text("Vérification E2EE • ${dialog.peerDisplayName}")
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Comparez ce code de sécurité à 60 chiffres avec votre correspondant (de vive voix ou en personne) pour garantir l'absence d'interception :",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = dialog.numericCode60,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(12.dp),
                    )
                }
                Text(
                    text = "Empreinte courte : ${dialog.shortFingerprint}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        },
        confirmButton = {
            PrimaryActionButton(
                text = if (dialog.isCurrentlyVerified) "Retirer validation" else "Marquer comme vérifié",
                onClick = { onSetVerified(!dialog.isCurrentlyVerified) },
                containerColor = if (dialog.isCurrentlyVerified) DialMeshPalette.WarningAmber else DialMeshPalette.SuccessGreen,
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Fermer")
            }
        },
    )
}
