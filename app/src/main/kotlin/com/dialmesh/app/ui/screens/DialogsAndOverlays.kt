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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.dialmesh.app.R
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
        title = stringResource(R.string.incoming_banner_title, callUi.peerDisplayName),
        subtitle = stringResource(R.string.incoming_banner_subtitle, callUi.safetyFingerprint ?: "E2EE"),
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
                text = stringResource(R.string.call_btn_accept),
                onClick = onAccept,
                icon = Icons.Rounded.Call,
                modifier = Modifier.weight(1f),
            )
            SecondaryActionButton(
                text = stringResource(R.string.call_btn_reject),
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
            Text(stringResource(R.string.safety_dialog_title, dialog.peerDisplayName))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.safety_dialog_desc),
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
                    text = stringResource(R.string.safety_dialog_short_fp, dialog.shortFingerprint),
                    style = MaterialTheme.typography.labelSmall,
                    color = AmoledPalette.TextPrimary,
                )
            }
        },
        confirmButton = {
            PrimaryActionButton(
                text = stringResource(if (dialog.isCurrentlyVerified) R.string.safety_btn_unverify else R.string.safety_btn_verify),
                onClick = { onSetVerified(!dialog.isCurrentlyVerified) },
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close), color = AmoledPalette.TextSecondary)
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
        title = { Text(stringResource(R.string.rename_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.rename_dialog_desc, dialog.originalName),
                    style = MaterialTheme.typography.bodySmall,
                    color = AmoledPalette.TextSecondary,
                )
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it.take(32) },
                    label = { Text(stringResource(R.string.rename_dialog_label)) },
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
                text = stringResource(R.string.action_save),
                onClick = { onSaveAlias(draft) },
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel), color = AmoledPalette.TextSecondary)
            }
        },
    )
}
