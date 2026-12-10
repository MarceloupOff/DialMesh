package com.dialmesh.app.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import com.dialmesh.app.media.ImageAttachmentHelper
import com.dialmesh.app.media.MediaKind
import com.dialmesh.app.media.MediaMessageCodec
import com.dialmesh.app.media.ResolvedMediaAttachment
import com.dialmesh.app.media.VoiceNotePlayer
import com.dialmesh.app.media.VoiceNoteRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dialmesh.app.R
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.model.PeerConnectivityBadge
import com.dialmesh.app.model.PeerListItemUi
import com.dialmesh.app.ui.localizedLabel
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
    onSendMediaChunks: (String, List<String>) -> Unit = { _, _ -> },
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
            onSendMediaChunks = { chunks -> onSendMediaChunks(activeConvId, chunks) },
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
                    text = stringResource(R.string.nav_messages),
                    style = MaterialTheme.typography.headlineMedium,
                    color = AmoledPalette.TextPrimary,
                )
                Text(
                    text = stringResource(R.string.messages_subtitle),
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
                    Text(stringResource(R.string.messages_btn_new), style = MaterialTheme.typography.labelLarge)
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
                label = stringResource(R.string.messages_filter_all, snap.conversations.size),
                selected = !favoritesOnly,
                onClick = { favoritesOnly = false },
            )
            FilterChipMono(
                label = stringResource(R.string.messages_filter_favorites, snap.conversations.count { it.isFavorite }),
                selected = favoritesOnly,
                onClick = { favoritesOnly = true },
            )
            Spacer(Modifier.weight(1f))
            if (snap.pendingOutboundCount > 0) {
                Text(
                    text = stringResource(R.string.messages_pending_queue, snap.pendingOutboundCount),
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
                        text = stringResource(if (favoritesOnly) R.string.messages_empty_favorites else R.string.messages_empty_all),
                        style = MaterialTheme.typography.titleMedium,
                        color = AmoledPalette.TextPrimary,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.messages_empty_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = AmoledPalette.TextSecondary,
                    )
                    Spacer(Modifier.height(14.dp))
                    OutlinedButton(
                        onClick = onOpenNewPicker,
                        border = BorderStroke(1.dp, AmoledPalette.StrongBorder),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = AmoledPalette.TextPrimary),
                    ) {
                        Text(stringResource(R.string.messages_btn_pick_contact))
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
                    val prefix = if (conversation.lastMessageDirection == MessageDirection.OUTBOUND) {
                        stringResource(R.string.messages_prefix_you)
                    } else {
                        ""
                    }
                    val previewText = MediaMessageCodec.friendlyPreview(conversation.lastMessagePreview)
                    val openConvFallback = stringResource(R.string.messages_open_conversation, conversation.shortPeerId)
                    Text(
                        text = (prefix + previewText).ifBlank { openConvFallback },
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
                    contentDescription = stringResource(R.string.messages_favorite),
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
    onSendMediaChunks: (List<String>) -> Unit,
    onRetry: (String) -> Unit,
    onDeleteMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var draft by remember { mutableStateOf("") }
    var isRecording by remember { mutableStateOf(false) }
    var recordingSeconds by remember { mutableIntStateOf(0) }
    val recorder = remember { VoiceNoteRecorder(context) }
    val listState = rememberLazyListState()

    val resolvedMessages = remember(messages) {
        MediaMessageCodec.collapseAndResolve(context, messages)
    }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            coroutineScope.launch {
                val compressed = withContext(Dispatchers.IO) {
                    ImageAttachmentHelper.compressImageUri(context, uri)
                }
                if (compressed != null) {
                    val (bytes, meta) = compressed
                    val chunks = MediaMessageCodec.encodeToChunks(MediaKind.IMAGE, bytes, meta)
                    onSendMediaChunks(chunks)
                }
            }
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted && recorder.start()) {
            isRecording = true
            recordingSeconds = 0
        }
    }

    LaunchedEffect(isRecording) {
        if (isRecording) {
            while (isRecording && recordingSeconds < 20) {
                delay(1_000L)
                recordingSeconds += 1
            }
            if (isRecording && recordingSeconds >= 20) {
                val result = recorder.stopAndRead()
                isRecording = false
                if (result != null) {
                    val (bytes, secs) = result
                    val chunks = MediaMessageCodec.encodeToChunks(MediaKind.AUDIO, bytes, secs.toString())
                    onSendMediaChunks(chunks)
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            recorder.cancel()
            VoiceNotePlayer.stop()
        }
    }

    LaunchedEffect(resolvedMessages.size) {
        if (resolvedMessages.isNotEmpty()) {
            listState.animateScrollToItem(resolvedMessages.lastIndex)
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
                        contentDescription = stringResource(R.string.nav_back),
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
                        text = stringResource(if (isPeerOnline) R.string.messages_status_online else R.string.messages_status_offline),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isPeerOnline) AmoledPalette.TextLight else AmoledPalette.TextSecondary,
                    )
                }
                IconButton(onClick = onOpenInfo) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = stringResource(R.string.messages_info_cd),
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
                            text = stringResource(R.string.messages_e2ee_notice),
                            style = MaterialTheme.typography.bodySmall,
                            color = AmoledPalette.TextSecondary,
                        )
                    }
                }
            } else {
                items(resolvedMessages, key = { it.first.messageIdHex }) { (msg, media) ->
                    MessageBubbleRow(
                        message = msg,
                        media = media,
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
            if (isRecording) {
                IconButton(
                    onClick = {
                        recorder.cancel()
                        isRecording = false
                    },
                    modifier = Modifier.size(42.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.action_cancel),
                        tint = AmoledPalette.TextSecondary,
                    )
                }
                Text(
                    text = "🎤 0:%02d / 0:20".format(recordingSeconds),
                    style = MaterialTheme.typography.titleSmall,
                    color = AmoledPalette.Accent,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp),
                )
                IconButton(
                    onClick = {
                        val result = recorder.stopAndRead()
                        isRecording = false
                        if (result != null) {
                            val (bytes, secs) = result
                            val chunks = MediaMessageCodec.encodeToChunks(MediaKind.AUDIO, bytes, secs.toString())
                            onSendMediaChunks(chunks)
                        }
                    },
                    modifier = Modifier
                        .size(46.dp)
                        .clip(CircleShape)
                        .background(AmoledPalette.Accent),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Send,
                        contentDescription = stringResource(R.string.action_send),
                        tint = androidx.compose.ui.graphics.Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
            } else {
                IconButton(
                    onClick = {
                        photoPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        )
                    },
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Image,
                        contentDescription = "Photo",
                        tint = AmoledPalette.TextLight,
                        modifier = Modifier.size(22.dp),
                    )
                }
                OutlinedTextField(
                    value = draft,
                    onValueChange = { if (it.toByteArray(Charsets.UTF_8).size <= MessagingConstants.MAX_TEXT_UTF8_BYTES) draft = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text(stringResource(R.string.messages_input_placeholder), color = AmoledPalette.TextSecondary) },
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
                if (canSend) {
                    IconButton(
                        onClick = {
                            onSend(draft)
                            draft = ""
                        },
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(AmoledPalette.TextPrimary),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Send,
                            contentDescription = stringResource(R.string.action_send),
                            tint = AmoledPalette.PureBlack,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                } else {
                    IconButton(
                        onClick = {
                            val hasMic = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.RECORD_AUDIO,
                            ) == PackageManager.PERMISSION_GRANTED
                            if (hasMic) {
                                if (recorder.start()) {
                                    isRecording = true
                                    recordingSeconds = 0
                                }
                            } else {
                                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(AmoledPalette.SecondarySurface),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Mic,
                            contentDescription = stringResource(R.string.call_btn_mic),
                            tint = AmoledPalette.TextPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageBubbleRow(
    message: ChatMessage,
    media: ResolvedMediaAttachment?,
    onRetry: () -> Unit,
    onDelete: () -> Unit,
) {
    val isOutbound = message.direction == MessageDirection.OUTBOUND
    var playbackTick by remember { mutableIntStateOf(0) }
    var showFullImage by remember { mutableStateOf(false) }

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
                when {
                    media != null && media.kind == MediaKind.AUDIO -> {
                        val file = media.file
                        val playing = playbackTick >= 0 && file != null && VoiceNotePlayer.isPlaying(file.absolutePath)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            IconButton(
                                onClick = {
                                    if (file != null) {
                                        VoiceNotePlayer.toggle(file) { playbackTick += 1 }
                                    }
                                },
                                enabled = file != null,
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(AmoledPalette.Accent),
                            ) {
                                Icon(
                                    imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    tint = androidx.compose.ui.graphics.Color.White,
                                )
                            }
                            Column {
                                Text(
                                    text = "🎤 0:%02d".format(media.durationSeconds),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = AmoledPalette.TextPrimary,
                                )
                                if (!media.isComplete) {
                                    Text(
                                        text = "${media.receivedChunks}/${media.totalChunks}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = AmoledPalette.TextSecondary,
                                    )
                                }
                            }
                        }
                    }

                    media != null && media.kind == MediaKind.IMAGE -> {
                        val file = media.file
                        val bitmap = remember(file?.absolutePath, media.receivedChunks) {
                            if (file != null && file.exists()) BitmapFactory.decodeFile(file.absolutePath) else null
                        }
                        if (bitmap != null) {
                            Image(
                                bitmap = bitmap.asImageBitmap(),
                                contentDescription = "Photo",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .widthIn(min = 160.dp, max = 240.dp)
                                    .height(180.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { showFullImage = true },
                            )
                            if (showFullImage) {
                                AlertDialog(
                                    onDismissRequest = { showFullImage = false },
                                    containerColor = AmoledPalette.CardBlack,
                                    confirmButton = {
                                        TextButton(onClick = { showFullImage = false }) {
                                            Text(stringResource(R.string.action_close), color = AmoledPalette.TextPrimary)
                                        }
                                    },
                                    text = {
                                        Image(
                                            bitmap = bitmap.asImageBitmap(),
                                            contentDescription = "Photo",
                                            contentScale = ContentScale.Fit,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(360.dp)
                                                .clip(RoundedCornerShape(12.dp)),
                                        )
                                    },
                                )
                            }
                        } else {
                            Text(
                                text = "📷 ${media.receivedChunks}/${media.totalChunks}…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = AmoledPalette.TextSecondary,
                            )
                        }
                    }

                    else -> {
                        Text(
                            text = message.bodyText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = AmoledPalette.TextPrimary,
                        )
                    }
                }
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
                            text = stringResource(R.string.messages_relayed_tag),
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
                            contentDescription = stringResource(R.string.action_retry),
                            tint = AmoledPalette.TextLight,
                            modifier = Modifier
                                .size(16.dp)
                                .clickable(onClick = onRetry),
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = stringResource(R.string.action_delete),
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
    val statusLabel = status.localizedLabel()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Icon(icon, contentDescription = statusLabel, tint = tint, modifier = Modifier.size(13.dp))
        Text(text = statusLabel, style = MaterialTheme.typography.labelSmall, color = tint)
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
        title = { Text(stringResource(R.string.messages_new_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.messages_new_dialog_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = AmoledPalette.TextSecondary,
                )
                if (peers.isEmpty()) {
                    Text(
                        text = stringResource(R.string.messages_new_dialog_empty),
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
                                        text = if (usable) peer.connectivity.localizedLabel() else stringResource(R.string.messages_ble_only_rfcomm_required),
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
                Text(stringResource(if (isDiscovering) R.string.messages_scanning_active else R.string.messages_btn_scan), color = AmoledPalette.TextPrimary)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close), color = AmoledPalette.TextSecondary)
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
        title = { Text(stringResource(R.string.messages_info_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.messages_info_peer, conversation.peerDisplayName), color = AmoledPalette.TextPrimary)
                Text(stringResource(R.string.messages_info_node_id, conversation.shortPeerId), style = MaterialTheme.typography.bodySmall, color = AmoledPalette.TextSecondary)
                conversation.peerBluetoothAddress?.let {
                    Text(stringResource(R.string.messages_info_bt_address, it), style = MaterialTheme.typography.bodySmall, color = AmoledPalette.TextSecondary)
                }
                safetyFingerprint?.let {
                    val verLabel = stringResource(if (isVerified) R.string.messages_verified else R.string.messages_unverified)
                    Text(
                        stringResource(R.string.messages_info_fingerprint, it, verLabel),
                        style = MaterialTheme.typography.bodySmall,
                        color = AmoledPalette.TextLight,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.messages_favorite), color = AmoledPalette.TextPrimary)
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
                Text(stringResource(R.string.action_delete), color = AmoledPalette.TextPrimary)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_close), color = AmoledPalette.TextSecondary)
            }
        },
    )
}

private fun formatClockTime(epochMs: Long): String {
    if (epochMs <= 0L) return ""
    val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    return fmt.format(Date(epochMs))
}
