package com.dialmesh.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dialmesh.app.model.CallScreenUiState
import com.dialmesh.app.model.RenamePeerDialogState
import com.dialmesh.app.model.SafetyVerificationDialogState
import com.dialmesh.app.ui.components.ModernSectionCard
import com.dialmesh.app.ui.components.PrimaryActionButton
import com.dialmesh.app.ui.components.SecondaryActionButton
import com.dialmesh.app.ui.theme.AmoledPalette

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
        containerColor = AmoledPalette.SecondarySurface,
        borderColor = AmoledPalette.TextPrimary,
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
                modifier = Modifier.weight(1f),
            )
            SecondaryActionButton(
                text = "Refuser",
                onClick = onReject,
                icon = Icons.Rounded.CallEnd,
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
        containerColor = AmoledPalette.CardBlack,
        titleContentColor = AmoledPalette.TextPrimary,
        textContentColor = AmoledPalette.TextLight,
        icon = {
            Icon(
                imageVector = Icons.Rounded.VerifiedUser,
                contentDescription = null,
                tint = AmoledPalette.TextPrimary,
            )
        },
        title = {
            Text("Vérification E2EE • ${dialog.peerDisplayName}")
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Comparez ce code de sécurité à 60 chiffres avec votre correspondant pour garantir l'absence d'interception :",
                    style = MaterialTheme.typography.bodySmall,
                    color = AmoledPalette.TextLight,
                )
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = AmoledPalette.SecondarySurface,
                    border = BorderStroke(1.dp, AmoledPalette.SubtleBorder),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = dialog.numericCode60,
                        style = MaterialTheme.typography.titleSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                        ),
                        color = AmoledPalette.TextPrimary,
                        modifier = Modifier.padding(12.dp),
                    )
                }
                Text(
                    text = "Empreinte courte : ${dialog.shortFingerprint}",
                    style = MaterialTheme.typography.labelSmall,
                    color = AmoledPalette.TextPrimary,
                )
            }
        },
        confirmButton = {
            PrimaryActionButton(
                text = if (dialog.isCurrentlyVerified) "Retirer validation" else "Marquer vérifié",
                onClick = { onSetVerified(!dialog.isCurrentlyVerified) },
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Fermer", color = AmoledPalette.TextSecondary)
            }
        },
    )
}

@Composable
fun RenamePeerAliasDialog(
    dialog: RenamePeerDialogState,
    onSaveAlias: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var draft by remember(dialog.profileKey) { mutableStateOf(dialog.currentAlias) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        containerColor = AmoledPalette.CardBlack,
        titleContentColor = AmoledPalette.TextPrimary,
        textContentColor = AmoledPalette.TextLight,
        icon = {
            Icon(
                imageVector = Icons.Rounded.Edit,
                contentDescription = null,
                tint = AmoledPalette.TextPrimary,
            )
        },
        title = { Text("Renommer localement") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Nom d'origine : ${dialog.originalName}. Laissez vide pour rétablir le nom Bluetooth d'origine.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AmoledPalette.TextSecondary,
                )
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it.take(32) },
                    label = { Text("Alias local") },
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
            }
        },
        confirmButton = {
            PrimaryActionButton(
                text = "Enregistrer",
                onClick = { onSaveAlias(draft) },
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Annuler", color = AmoledPalette.TextSecondary)
            }
        },
    )
}
