package com.dialmesh.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.model.PeerConnectivityBadge
import com.dialmesh.app.model.PeerListItemUi
import com.dialmesh.app.ui.components.SettingsOverflowMenuButton
import com.dialmesh.app.ui.theme.AmoledPalette
import com.dialmesh.messaging.ChatMessage
import com.dialmesh.messaging.ConversationSummary
import com.dialmesh.messaging.MessageDeliveryStatus
import com.dialmesh.messaging.MessageDirection
import com.dialmesh.messaging.MessagingConstants
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun MessagesScreen(
    state: AppUiState,
    onOpenConversationById: (String) -> Unit,
    onOpenConversationWithPeer: (PeerListItemUi) -> Unit,
    onCloseActiveConversation: () -> Unit,
    onSendTextMessage: (String, String) -> Unit,
    onRetryMessage: (String) -> Unit,
    onDeleteMessage: (String) -> Unit,
    onDeleteConversation: (String) -> Unit,
    onToggleFavorite: (String, Boolean) -> Unit,
    onOpenNewPicker: () -> Unit,
    onDismissNewPicker: () -> Unit,
    onOpenConversationInfo: () -> Unit,
    onDismissConversationInfo: () -> Unit,
    onStartDiscovery: () -> Unit,
    onOpenSettings: () -> Unit = {},
) {
    val activeConvId = state.activeConversationIdHex
    val activeConv = activeConvId?.let { id ->
        state.messagingSnapshot.conversations.firstOrNull { it.conversationIdHex == id }
    }

    if (activeConvId != null && activeConv != null) {
        val messages = state.messagingSnapshot.messagesByConversation[activeConvId].orEmpty()
        val peerOnline = state.peers.any {
            it.nodeIdHex.equals(activeConvId, ignoreCase = true) &&
                (it.connectivity == PeerConnectivityBadge.DIRECT_CONNECTED || it.connectivity == PeerConnectivityBadge.REACHABLE_VIA_RELAY)
        }
        ConversationDetailView(
            conversation = activeConv,
            messages = messages,
            isPeerOnline = peerOnline,
            onBack = onCloseActiveConversation,
            onOpenInfo = onOpenConversationInfo,
            onSend = { text -> onSendTextMessage(activeConvId, text) },
            onRetry = onRetryMessage,
            onDeleteMessage = onDeleteMessage,
        )

        if (state.showConversationInfo) {
            val trusted = state.trustedPeers.firstOrNull { it.nodeIdHex.equals(activeConvId, ignoreCase = true) }
            ConversationInfoDialog(
                conversation = activeConv,
                safetyFingerprint = trusted?.safetyFingerprint,
                isVerified = trusted?.verifiedByUser == true,
                onToggleFavorite = { fav -> onToggleFavorite(activeConvId, fav) },
                onDeleteConversation = { onDeleteConversation(activeConvId) },
                onDismiss = onDismissConversationInfo,
            )
        }
    } else {
        ConversationListView(
            state = state,
            onOpenConversation = onOpenConversationById,
            onToggleFavorite = onToggleFavorite,
            onOpenNewPicker = onOpenNewPicker,
            onOpenSettings = onOpenSettings,
        )
    }

    if (state.showNewConversationPicker) {
        NewConversationPeerPickerDialog(
            peers = state.peers,
            isDiscovering = state.isDiscoveringBluetooth,
            onSelectPeer = onOpenConversationWithPeer,
            onStartDiscovery = onStartDiscovery,
            onDismiss = onDismissNewPicker,
        )
    }
}

@Composable
private fun ConversationListView(
    state: AppUiState,
    onOpenConversation: (String) -> Unit,
    onToggleFavorite: (String, Boolean) -> Unit,
    onOpenNewPicker: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    var favoritesOnly by remember { mutableStateOf(false) }
    val snap = state.messagingSnapshot
    val visibleConvs = remember(snap.conversations, favoritesOnly) {
        if (favoritesOnly) snap.conversations.filter { it.isFavorite } else snap.conversations
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Messages",
                    style = MaterialTheme.typography.headlineMedium,
                    color = AmoledPalette.TextPrimary,
                )
                Text(
                    text = "Discussions privées hors ligne",
                    style = MaterialTheme.typography.bodySmall,
                    color = AmoledPalette.TextSecondary,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onOpenNewPicker,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AmoledPalette.Accent,
                        contentColor = androidx.compose.ui.graphics.Color.White,
                    ),
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Nouveau", style = MaterialTheme.typography.labelLarge)
                }
                SettingsOverflowMenuButton(onOpenSettings = onOpenSettings)
            }
        }

        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilterChipMono(
                label = "Toutes (${snap.conversations.size})",
                selected = !favoritesOnly,
                onClick = { favoritesOnly = false },
            )
            FilterChipMono(
                label = "Favoris (${snap.conversations.count { it.isFavorite }})",
                selected = favoritesOnly,
                onClick = { favoritesOnly = true },
            )
            Spacer(Modifier.weight(1f))
            if (snap.pendingOutboundCount > 0) {
                Text(
                    text = "${snap.pendingOutboundCount} en file",
                    style = MaterialTheme.typography.labelSmall,
                    color = AmoledPalette.TextLight,
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        if (visibleConvs.isEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = AmoledPalette.CardBlack,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, AmoledPalette.SubtleBorder),
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = AmoledPalette.TextLight,
                        modifier = Modifier.size(28.dp),
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = if (favoritesOnly) "Aucune conversation favorite" else "Aucune conversation",
                        style = MaterialTheme.typography.titleMedium,
                        color = AmoledPalette.TextPrimary,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Sélectionnez un contact à proximité pour démarrer une discussion hors ligne.",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmoledPalette.TextSecondary,
                    )
                    Spacer(Modifier.height(14.dp))
                    OutlinedButton(
                        onClick = onOpenNewPicker,
                        border = BorderStroke(1.dp, AmoledPalette.StrongBorder),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = AmoledPalette.TextPrimary),
                    ) {
                        Text("Choisir un contact")
                    }
                }
            }
        } else {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                items(visibleConvs, key = { it.conversationIdHex }) { conv ->
                    ConversationRowCard(
                        conversation = conv,
                        onClick = { onOpenConversation(conv.conversationIdHex) },
                        onToggleFavorite = { onToggleFavorite(conv.conversationIdHex, !conv.isFavorite) },
                    )
                }
            }
        }
    }
}

@Composable
private fun FilterChipMono(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        color = if (selected) AmoledPalette.TextPrimary else AmoledPalette.CardBlack,
        border = BorderStroke(1.dp, if (selected) AmoledPalette.TextPrimary else AmoledPalette.SubtleBorder),
        shape = RoundedCornerShape(10.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) AmoledPalette.PureBlack else AmoledPalette.TextLight,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun ConversationRowCard(
    conversation: ConversationSummary,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        color = AmoledPalette.CardBlack,
        border = BorderStroke(1.dp, AmoledPalette.SubtleBorder),
        shape = RoundedCornerShape(14.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(AmoledPalette.SecondarySurface),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = conversation.peerDisplayName.take(2).uppercase(Locale.ROOT),
                    style = MaterialTheme.typography.titleSmall,
                    color = AmoledPalette.TextPrimary,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = conversation.peerDisplayName,
                        style = MaterialTheme.typography.titleMedium,
                        color = AmoledPalette.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (conversation.lastMessageAtEpochMs > 0L) {
                        Text(
                            text = formatClockTime(conversation.lastMessageAtEpochMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = AmoledPalette.TextSecondary,
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val prefix = if (conversation.lastMessageDirection == MessageDirection.OUTBOUND) "Vous : " else ""
                    Text(
                        text = (prefix + conversation.lastMessagePreview).ifBlank { "Conversation ouverte (${conversation.shortPeerId})" },
                        style = MaterialTheme.typography.bodySmall,
                        color = AmoledPalette.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (conversation.unreadCount > 0) {
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(AmoledPalette.TextPrimary)
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = conversation.unreadCount.toString(),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = AmoledPalette.PureBlack,
                            )
                        }
                    }
                }
            }
            IconButton(onClick = onToggleFavorite, modifier = Modifier.size(34.dp)) {
                Icon(
                    imageVector = if (conversation.isFavorite) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                    contentDescription = "Favori",
                    tint = if (conversation.isFavorite) AmoledPalette.TextPrimary else AmoledPalette.TextSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun ConversationDetailView(
    conversation: ConversationSummary,
    messages: List<ChatMessage>,
    isPeerOnline: Boolean,
    onBack: () -> Unit,
    onOpenInfo: () -> Unit,
    onSend: (String) -> Unit,
    onRetry: (String) -> Unit,
    onDeleteMessage: (String) -> Unit,
) {
    var draft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
    ) {
        // Header
        Surface(
            color = AmoledPalette.SecondaryBlack,
            border = BorderStroke(1.dp, AmoledPalette.SubtleBorder),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Retour",
                        tint = AmoledPalette.TextPrimary,
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = conversation.peerDisplayName,
                        style = MaterialTheme.typography.titleMedium,
                        color = AmoledPalette.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (isPeerOnline) "RFCOMM connecté • E2EE" else "Hors ligne • Envoi différé en file d'attente",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isPeerOnline) AmoledPalette.TextLight else AmoledPalette.TextSecondary,
                    )
                }
                IconButton(onClick = onOpenInfo) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = "Informations conversation",
                        tint = AmoledPalette.TextLight,
                    )
                }
            }
        }

        // Messages list
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(vertical = 12.dp),
        ) {
            if (messages.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "Messages chiffrés de bout en bout (X25519 + ChaCha20-Poly1305 + Ed25519).",
                            style = MaterialTheme.typography.bodySmall,
                            color = AmoledPalette.TextSecondary,
                        )
                    }
                }
            } else {
                items(messages, key = { it.messageIdHex }) { msg ->
                    MessageBubbleRow(
                        message = msg,
                        onRetry = { onRetry(msg.messageIdHex) },
                        onDelete = { onDeleteMessage(msg.messageIdHex) },
                    )
                }
            }
        }

        // Input bar
        HorizontalDivider(color = AmoledPalette.SubtleBorder)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(AmoledPalette.SecondaryBlack)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val utf8Len = draft.toByteArray(Charsets.UTF_8).size
            val canSend = draft.trim().isNotEmpty() && utf8Len <= MessagingConstants.MAX_TEXT_UTF8_BYTES
            OutlinedTextField(
                value = draft,
                onValueChange = { if (it.toByteArray(Charsets.UTF_8).size <= MessagingConstants.MAX_TEXT_UTF8_BYTES) draft = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Message chiffré…", color = AmoledPalette.TextSecondary) },
                singleLine = false,
                maxLines = 4,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AmoledPalette.TextPrimary,
                    unfocusedBorderColor = AmoledPalette.SubtleBorder,
                    focusedTextColor = AmoledPalette.TextPrimary,
                    unfocusedTextColor = AmoledPalette.TextPrimary,
                    cursorColor = AmoledPalette.TextPrimary,
                    focusedContainerColor = AmoledPalette.CardBlack,
                    unfocusedContainerColor = AmoledPalette.CardBlack,
                ),
                shape = RoundedCornerShape(14.dp),
            )
            Spacer(Modifier.width(8.dp))
            IconButton(
                onClick = {
                    if (canSend) {
                        onSend(draft)
                        draft = ""
                    }
                },
                enabled = canSend,
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(if (canSend) AmoledPalette.TextPrimary else AmoledPalette.DisabledSurface),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Send,
                    contentDescription = "Envoyer",
                    tint = if (canSend) AmoledPalette.PureBlack else AmoledPalette.DisabledContent,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun MessageBubbleRow(
    message: ChatMessage,
    onRetry: () -> Unit,
    onDelete: () -> Unit,
) {
    val isOutbound = message.direction == MessageDirection.OUTBOUND
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isOutbound) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 310.dp),
            color = if (isOutbound) AmoledPalette.SecondarySurface else AmoledPalette.CardBlack,
            border = BorderStroke(1.dp, AmoledPalette.SubtleBorder),
            shape = RoundedCornerShape(
                topStart = 16.dp,
                topEnd = 16.dp,
                bottomStart = if (isOutbound) 16.dp else 4.dp,
                bottomEnd = if (isOutbound) 4.dp else 16.dp,
            ),
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text(
                    text = message.bodyText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = AmoledPalette.TextPrimary,
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = formatClockTime(message.sentAtEpochMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = AmoledPalette.TextSecondary,
                    )
                    if (message.isRelayed) {
                        Text(
                            text = "• Relais",
                            style = MaterialTheme.typography.labelSmall,
                            color = AmoledPalette.TextLight,
                        )
                    }
                    if (isOutbound) {
                        StatusIconAndLabel(message.status)
                    }
                    Spacer(Modifier.weight(1f, fill = false))
                    if (isOutbound && (message.status == MessageDeliveryStatus.FAILED || message.status == MessageDeliveryStatus.PENDING)) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Réessayer",
                            tint = AmoledPalette.TextLight,
                            modifier = Modifier
                                .size(16.dp)
                                .clickable(onClick = onRetry),
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "Supprimer",
                        tint = AmoledPalette.TextSecondary,
                        modifier = Modifier
                            .size(15.dp)
                            .clickable(onClick = onDelete),
                    )
                }
                if (!message.lastError.isNullOrBlank() && message.status == MessageDeliveryStatus.FAILED) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = message.lastError!!,
                        style = MaterialTheme.typography.labelSmall,
                        color = AmoledPalette.TextLight,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusIconAndLabel(status: MessageDeliveryStatus) {
    val icon = when (status) {
        MessageDeliveryStatus.PENDING, MessageDeliveryStatus.SENDING -> Icons.Rounded.Schedule
        MessageDeliveryStatus.SENT_TO_TRANSPORT -> Icons.Rounded.Check
        MessageDeliveryStatus.DELIVERED, MessageDeliveryStatus.READ -> Icons.Rounded.DoneAll
        MessageDeliveryStatus.FAILED -> Icons.Rounded.ErrorOutline
    }
    val tint = when (status) {
        MessageDeliveryStatus.READ -> AmoledPalette.TextPrimary
        MessageDeliveryStatus.DELIVERED -> AmoledPalette.TextLight
        else -> AmoledPalette.TextSecondary
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Icon(icon, contentDescription = status.frenchLabel, tint = tint, modifier = Modifier.size(13.dp))
        Text(text = status.frenchLabel, style = MaterialTheme.typography.labelSmall, color = tint)
    }
}

@Composable
private fun NewConversationPeerPickerDialog(
    peers: List<PeerListItemUi>,
    isDiscovering: Boolean,
    onSelectPeer: (PeerListItemUi) -> Unit,
    onStartDiscovery: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AmoledPalette.CardBlack,
        titleContentColor = AmoledPalette.TextPrimary,
        textContentColor = AmoledPalette.TextLight,
        title = { Text("Nouvelle conversation") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Sélectionnez un appareil Bluetooth Classic RFCOMM (BLE GATT ne transporte jamais les messages).",
                    style = MaterialTheme.typography.bodySmall,
                    color = AmoledPalette.TextSecondary,
                )
                if (peers.isEmpty()) {
                    Text(
                        text = "Aucun appareil détecté. Lancez un scan Bluetooth.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AmoledPalette.TextLight,
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.height(220.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(peers, key = { it.key }) { peer ->
                            val usable = peer.isVoiceCapable // Classic RFCOMM capable
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(enabled = usable) { onSelectPeer(peer) },
                                color = if (usable) AmoledPalette.SecondarySurface else AmoledPalette.DisabledSurface,
                                border = BorderStroke(1.dp, AmoledPalette.SubtleBorder),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(
                                        text = peer.displayName,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = if (usable) AmoledPalette.TextPrimary else AmoledPalette.DisabledContent,
                                    )
                                    Text(
                                        text = if (usable) peer.connectivity.frenchLabel else "BLE uniquement — RFCOMM requis",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = AmoledPalette.TextSecondary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onStartDiscovery) {
                Text(if (isDiscovering) "Scan actif…" else "Scanner", color = AmoledPalette.TextPrimary)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Fermer", color = AmoledPalette.TextSecondary)
            }
        },
    )
}

@Composable
private fun ConversationInfoDialog(
    conversation: ConversationSummary,
    safetyFingerprint: String?,
    isVerified: Boolean,
    onToggleFavorite: (Boolean) -> Unit,
    onDeleteConversation: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AmoledPalette.CardBlack,
        titleContentColor = AmoledPalette.TextPrimary,
        textContentColor = AmoledPalette.TextLight,
        title = { Text("Infos conversation") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Correspondant : ${conversation.peerDisplayName}", color = AmoledPalette.TextPrimary)
                Text("NodeId : ${conversation.shortPeerId}", style = MaterialTheme.typography.bodySmall, color = AmoledPalette.TextSecondary)
                conversation.peerBluetoothAddress?.let {
                    Text("Adresse BT : $it", style = MaterialTheme.typography.bodySmall, color = AmoledPalette.TextSecondary)
                }
                safetyFingerprint?.let {
                    Text(
                        "Empreinte E2EE : $it (${if (isVerified) "Vérifiée" else "Non vérifiée"})",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmoledPalette.TextLight,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Favori", color = AmoledPalette.TextPrimary)
                    Switch(
                        checked = conversation.isFavorite,
                        onCheckedChange = onToggleFavorite,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = AmoledPalette.PureBlack,
                            checkedTrackColor = AmoledPalette.TextPrimary,
                            uncheckedThumbColor = AmoledPalette.TextSecondary,
                            uncheckedTrackColor = AmoledPalette.SecondarySurface,
                        ),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDeleteConversation) {
                Text("Supprimer", color = AmoledPalette.TextPrimary)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Fermer", color = AmoledPalette.TextSecondary)
            }
        },
    )
}

private fun formatClockTime(epochMs: Long): String {
    if (epochMs <= 0L) return ""
    val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    return fmt.format(Date(epochMs))
}
