package com.dialmesh.messaging

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.dialmesh.diagnostics.DialMeshLogger
import com.dialmesh.diagnostics.NoOpLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable

/**
 * Persistent storage abstraction for DialMesh 3.1 messaging:
 * conversations, messages, outbound retry queue, anti-replay seen IDs, and opt-in relay spool.
 */
interface MessageStore : Closeable {
    val snapshot: StateFlow<MessagingSnapshot>

    suspend fun ensureConversation(
        conversationIdHex: String,
        peerDisplayName: String,
        peerBluetoothAddress: String? = null,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): ConversationSummary

    suspend fun setConversationFavorite(conversationIdHex: String, favorite: Boolean)

    suspend fun markConversationRead(conversationIdHex: String): List<String>

    suspend fun deleteConversation(conversationIdHex: String)

    suspend fun deleteMessage(messageIdHex: String)

    suspend fun saveMessage(message: ChatMessage, peerDisplayNameHint: String? = null, peerBtAddressHint: String? = null)

    suspend fun updateMessageStatus(
        messageIdHex: String,
        status: MessageDeliveryStatus,
        retryCount: Int? = null,
        lastError: String? = null,
    )

    suspend fun getMessage(messageIdHex: String): ChatMessage?

    suspend fun enqueueOutbound(item: QueuedOutboundMessage, maxQueueSize: Int): Boolean

    suspend fun updateOutboundAttempt(messageIdHex: String, attemptCount: Int, nextRetryAtEpochMs: Long)

    suspend fun removeOutbound(messageIdHex: String)

    suspend fun getDueOutboundMessages(nowEpochMs: Long, destinationFilterHex: String? = null): List<QueuedOutboundMessage>

    suspend fun hasSeenMessageId(messageIdHex: String): Boolean

    suspend fun markMessageIdSeen(messageIdHex: String, seenAtEpochMs: Long, expiresAtEpochMs: Long)

    suspend fun storeRelayEnvelope(
        envelope: RelaySpoolEnvelope,
        maxMessages: Int = MessagingConstants.MAX_RELAY_SPOOL_MESSAGES,
        maxBytes: Long = MessagingConstants.MAX_RELAY_SPOOL_BYTES,
    ): Boolean

    suspend fun getRelayEnvelopesForDestination(destinationNodeIdHex: String, nowEpochMs: Long): List<RelaySpoolEnvelope>

    suspend fun getAllActiveRelayEnvelopes(nowEpochMs: Long): List<RelaySpoolEnvelope>

    suspend fun removeRelayEnvelope(messageIdHex: String)

    suspend fun pruneExpired(nowEpochMs: Long): Int

    suspend fun recordCounters(
        sentDelta: Long = 0L,
        receivedDelta: Long = 0L,
        dupDelta: Long = 0L,
        expiredDelta: Long = 0L,
        lastError: String? = null,
    )
}

/**
 * Pure in-memory [MessageStore] for fast deterministic unit tests.
 */
class InMemoryMessageStore : MessageStore {
    private val mutex = Mutex()
    private val conversations = linkedMapOf<String, ConversationSummary>()
    private val messages = linkedMapOf<String, ChatMessage>()
    private val outboundQueue = linkedMapOf<String, QueuedOutboundMessage>()
    private val seenIds = linkedMapOf<String, Long>()
    private val relaySpool = linkedMapOf<String, RelaySpoolEnvelope>()

    private var sentCount = 0L
    private var receivedCount = 0L
    private var dupCount = 0L
    private var expiredCount = 0L
    private var lastTransportError: String? = null

    private val _snapshot = MutableStateFlow(MessagingSnapshot())
    override val snapshot: StateFlow<MessagingSnapshot> = _snapshot.asStateFlow()

    override suspend fun ensureConversation(
        conversationIdHex: String,
        peerDisplayName: String,
        peerBluetoothAddress: String?,
        nowEpochMs: Long,
    ): ConversationSummary = mutex.withLock {
        val key = MessagingConstants.normalizeNodeHex(conversationIdHex)
        val existing = conversations[key]
        val updated = if (existing != null) {
            existing.copy(
                peerDisplayName = peerDisplayName.ifBlank { existing.peerDisplayName },
                peerBluetoothAddress = peerBluetoothAddress ?: existing.peerBluetoothAddress,
            )
        } else {
            ConversationSummary(
                conversationIdHex = key,
                peerDisplayName = peerDisplayName.ifBlank { key.take(8).uppercase() },
                peerBluetoothAddress = peerBluetoothAddress,
                createdAtEpochMs = nowEpochMs,
            )
        }
        conversations[key] = updated
        publishLocked()
        updated
    }

    override suspend fun setConversationFavorite(conversationIdHex: String, favorite: Boolean) = mutex.withLock {
        val key = MessagingConstants.normalizeNodeHex(conversationIdHex)
        val existing = conversations[key] ?: return@withLock
        conversations[key] = existing.copy(isFavorite = favorite)
        publishLocked()
    }

    override suspend fun markConversationRead(conversationIdHex: String): List<String> = mutex.withLock {
        val key = MessagingConstants.normalizeNodeHex(conversationIdHex)
        val unreadInboundIds = messages.values
            .filter { it.conversationIdHex == key && it.direction == MessageDirection.INBOUND && it.status != MessageDeliveryStatus.READ }
            .map { it.messageIdHex }
        for (id in unreadInboundIds) {
            messages[id]?.let { messages[id] = it.copy(status = MessageDeliveryStatus.READ) }
        }
        conversations[key]?.let { conversations[key] = it.copy(unreadCount = 0) }
        publishLocked()
        unreadInboundIds
    }

    override suspend fun deleteConversation(conversationIdHex: String) = mutex.withLock {
        val key = MessagingConstants.normalizeNodeHex(conversationIdHex)
        conversations.remove(key)
        val toRemove = messages.values.filter { it.conversationIdHex == key }.map { it.messageIdHex }
        toRemove.forEach { id ->
            messages.remove(id)
            outboundQueue.remove(id)
        }
        publishLocked()
    }

    override suspend fun deleteMessage(messageIdHex: String) = mutex.withLock {
        val removed = messages.remove(messageIdHex) ?: return@withLock
        outboundQueue.remove(messageIdHex)
        refreshConversationPreviewLocked(removed.conversationIdHex)
        publishLocked()
    }

    override suspend fun saveMessage(
        message: ChatMessage,
        peerDisplayNameHint: String?,
        peerBtAddressHint: String?,
    ) = mutex.withLock {
        val convKey = MessagingConstants.normalizeNodeHex(message.conversationIdHex)
        val normalized = message.copy(conversationIdHex = convKey)
        messages[normalized.messageIdHex] = normalized
        val existing = conversations[convKey]
        val unreadInc = if (normalized.direction == MessageDirection.INBOUND && normalized.status != MessageDeliveryStatus.READ) 1 else 0
        conversations[convKey] = (existing ?: ConversationSummary(
            conversationIdHex = convKey,
            peerDisplayName = peerDisplayNameHint?.ifBlank { null } ?: convKey.take(8).uppercase(),
            peerBluetoothAddress = peerBtAddressHint,
            createdAtEpochMs = normalized.sentAtEpochMs,
        )).copy(
            peerDisplayName = peerDisplayNameHint?.ifBlank { null } ?: existing?.peerDisplayName ?: convKey.take(8).uppercase(),
            peerBluetoothAddress = peerBtAddressHint ?: existing?.peerBluetoothAddress,
            unreadCount = (existing?.unreadCount ?: 0) + unreadInc,
        )
        refreshConversationPreviewLocked(convKey)
        publishLocked()
    }

    override suspend fun updateMessageStatus(
        messageIdHex: String,
        status: MessageDeliveryStatus,
        retryCount: Int?,
        lastError: String?,
    ) = mutex.withLock {
        val existing = messages[messageIdHex] ?: return@withLock
        // Prevent status downgrade (e.g. READ -> DELIVERED or DELIVERED -> SENT_TO_TRANSPORT)
        if (existing.status == MessageDeliveryStatus.READ && status != MessageDeliveryStatus.READ) return@withLock
        if (existing.status == MessageDeliveryStatus.DELIVERED &&
            (status == MessageDeliveryStatus.SENT_TO_TRANSPORT || status == MessageDeliveryStatus.SENDING || status == MessageDeliveryStatus.PENDING)
        ) {
            return@withLock
        }
        messages[messageIdHex] = existing.copy(
            status = status,
            retryCount = retryCount ?: existing.retryCount,
            lastError = lastError,
        )
        refreshConversationPreviewLocked(existing.conversationIdHex)
        publishLocked()
    }

    override suspend fun getMessage(messageIdHex: String): ChatMessage? = mutex.withLock {
        messages[messageIdHex]
    }

    override suspend fun enqueueOutbound(item: QueuedOutboundMessage, maxQueueSize: Int): Boolean = mutex.withLock {
        if (!outboundQueue.containsKey(item.messageIdHex) && outboundQueue.size >= maxQueueSize) {
            return@withLock false
        }
        outboundQueue[item.messageIdHex] = item.copy(
            destinationNodeIdHex = MessagingConstants.normalizeNodeHex(item.destinationNodeIdHex),
        )
        publishLocked()
        true
    }

    override suspend fun updateOutboundAttempt(messageIdHex: String, attemptCount: Int, nextRetryAtEpochMs: Long) = mutex.withLock {
        val existing = outboundQueue[messageIdHex] ?: return@withLock
        outboundQueue[messageIdHex] = existing.copy(attemptCount = attemptCount, nextRetryAtEpochMs = nextRetryAtEpochMs)
        publishLocked()
    }

    override suspend fun removeOutbound(messageIdHex: String) = mutex.withLock {
        outboundQueue.remove(messageIdHex)
        publishLocked()
    }

    override suspend fun getDueOutboundMessages(nowEpochMs: Long, destinationFilterHex: String?): List<QueuedOutboundMessage> = mutex.withLock {
        val filter = destinationFilterHex?.let { MessagingConstants.normalizeNodeHex(it) }
        outboundQueue.values.filter { item ->
            (filter == null || item.destinationNodeIdHex == filter) &&
                item.nextRetryAtEpochMs <= nowEpochMs
        }.sortedBy { it.createdAtEpochMs }
    }

    override suspend fun hasSeenMessageId(messageIdHex: String): Boolean = mutex.withLock {
        seenIds.containsKey(messageIdHex)
    }

    override suspend fun markMessageIdSeen(messageIdHex: String, seenAtEpochMs: Long, expiresAtEpochMs: Long) = mutex.withLock {
        seenIds[messageIdHex] = expiresAtEpochMs
    }

    override suspend fun storeRelayEnvelope(
        envelope: RelaySpoolEnvelope,
        maxMessages: Int,
        maxBytes: Long,
    ): Boolean = mutex.withLock {
        if (relaySpool.containsKey(envelope.messageIdHex)) return@withLock false
        val currentBytes = relaySpool.values.sumOf { it.sizeBytes.toLong() }
        if (relaySpool.size >= maxMessages || (currentBytes + envelope.sizeBytes) > maxBytes) {
            return@withLock false
        }
        relaySpool[envelope.messageIdHex] = envelope.copy(
            originNodeIdHex = MessagingConstants.normalizeNodeHex(envelope.originNodeIdHex),
            destinationNodeIdHex = MessagingConstants.normalizeNodeHex(envelope.destinationNodeIdHex),
        )
        publishLocked()
        true
    }

    override suspend fun getRelayEnvelopesForDestination(destinationNodeIdHex: String, nowEpochMs: Long): List<RelaySpoolEnvelope> = mutex.withLock {
        val dest = MessagingConstants.normalizeNodeHex(destinationNodeIdHex)
        relaySpool.values.filter { it.destinationNodeIdHex == dest && it.expiresAtEpochMs > nowEpochMs }
    }

    override suspend fun getAllActiveRelayEnvelopes(nowEpochMs: Long): List<RelaySpoolEnvelope> = mutex.withLock {
        relaySpool.values.filter { it.expiresAtEpochMs > nowEpochMs }
    }

    override suspend fun removeRelayEnvelope(messageIdHex: String) = mutex.withLock {
        relaySpool.remove(messageIdHex)
        publishLocked()
    }

    override suspend fun pruneExpired(nowEpochMs: Long): Int = mutex.withLock {
        var pruned = 0
        val expiredRelay = relaySpool.values.filter { it.expiresAtEpochMs <= nowEpochMs }.map { it.messageIdHex }
        expiredRelay.forEach {
            relaySpool.remove(it)
            pruned++
        }
        val expiredOut = outboundQueue.values.filter { it.expiresAtEpochMs <= nowEpochMs }.map { it.messageIdHex }
        expiredOut.forEach { id ->
            outboundQueue.remove(id)
            messages[id]?.let { msg ->
                if (msg.status == MessageDeliveryStatus.PENDING || msg.status == MessageDeliveryStatus.SENDING) {
                    messages[id] = msg.copy(status = MessageDeliveryStatus.FAILED, lastError = "Message expiré avant transmission")
                    refreshConversationPreviewLocked(msg.conversationIdHex)
                }
            }
            pruned++
        }
        val expiredSeen = seenIds.entries.filter { it.value <= nowEpochMs }.map { it.key }
        expiredSeen.forEach { seenIds.remove(it) }
        if (pruned > 0) {
            expiredCount += pruned
            publishLocked()
        }
        pruned
    }

    override suspend fun recordCounters(
        sentDelta: Long,
        receivedDelta: Long,
        dupDelta: Long,
        expiredDelta: Long,
        lastError: String?,
    ) = mutex.withLock {
        sentCount += sentDelta
        receivedCount += receivedDelta
        dupCount += dupDelta
        expiredCount += expiredDelta
        if (lastError != null) lastTransportError = lastError
        publishLocked()
    }

    override fun close() = Unit

    private fun refreshConversationPreviewLocked(convKey: String) {
        val existing = conversations[convKey] ?: return
        val latest = messages.values
            .filter { it.conversationIdHex == convKey }
            .maxByOrNull { it.sentAtEpochMs }
        conversations[convKey] = if (latest != null) {
            existing.copy(
                lastMessagePreview = latest.bodyText.take(80),
                lastMessageDirection = latest.direction,
                lastMessageStatus = latest.status,
                lastMessageAtEpochMs = latest.sentAtEpochMs,
            )
        } else {
            existing.copy(
                lastMessagePreview = "",
                lastMessageDirection = null,
                lastMessageStatus = null,
                lastMessageAtEpochMs = 0L,
            )
        }
    }

    private fun publishLocked() {
        val grouped = messages.values
            .groupBy { it.conversationIdHex }
            .mapValues { (_, list) -> list.sortedBy { it.sentAtEpochMs } }
        val sortedConvs = conversations.values.sortedWith(
            compareByDescending<ConversationSummary> { it.isFavorite }
                .thenByDescending { it.lastMessageAtEpochMs }
                .thenBy { it.peerDisplayName.lowercase() },
        )
        _snapshot.value = MessagingSnapshot(
            conversations = sortedConvs,
            messagesByConversation = grouped,
            pendingOutboundCount = outboundQueue.size,
            relaySpoolCount = relaySpool.size,
            relaySpoolBytes = relaySpool.values.sumOf { it.sizeBytes.toLong() },
            totalMessagesSent = sentCount,
            totalMessagesReceived = receivedCount,
            totalDuplicatesRejected = dupCount,
            totalExpiredDropped = expiredCount,
            lastTransportError = lastTransportError,
        )
    }
}

/**
 * Production SQLite-backed [MessageStore] using Android's built-in [SQLiteOpenHelper] with
 * explicit schema versioning and forward migrations (`v1 -> v2`).
 *
 * Persists conversations, messages, outbound retry queue, anti-replay seen IDs, and opt-in
 * E2EE-opaque relay spool across app restarts and upgrades with zero external DB dependencies.
 */
class SqliteMessageStore(
    context: Context,
    dbName: String = DEFAULT_DB_NAME,
    private val logger: DialMeshLogger = NoOpLogger,
) : MessageStore {

    private val mutex = Mutex()
    private val dbHelper = DialMeshMessagingDbHelper(context.applicationContext, dbName)
    private val _snapshot = MutableStateFlow(MessagingSnapshot())
    override val snapshot: StateFlow<MessagingSnapshot> = _snapshot.asStateFlow()

    @Volatile private var sentCount = 0L
    @Volatile private var receivedCount = 0L
    @Volatile private var dupCount = 0L
    @Volatile private var expiredCount = 0L
    @Volatile private var lastTransportError: String? = null

    init {
        refreshSnapshotSync()
    }

    override suspend fun ensureConversation(
        conversationIdHex: String,
        peerDisplayName: String,
        peerBluetoothAddress: String?,
        nowEpochMs: Long,
    ): ConversationSummary = withContext(Dispatchers.IO) {
        mutex.withLock {
            val key = MessagingConstants.normalizeNodeHex(conversationIdHex)
            val db = dbHelper.writableDatabase
            val existing = queryConversationLocked(db, key)
            val cleanName = peerDisplayName.ifBlank { existing?.peerDisplayName ?: key.take(8).uppercase() }
            val values = ContentValues().apply {
                put("conversation_id", key)
                put("peer_display_name", cleanName)
                put("peer_bt_address", peerBluetoothAddress ?: existing?.peerBluetoothAddress)
                put("is_favorite", if (existing?.isFavorite == true) 1 else 0)
                put("unread_count", existing?.unreadCount ?: 0)
                put("last_message_preview", existing?.lastMessagePreview ?: "")
                put("last_message_direction", existing?.lastMessageDirection?.name)
                put("last_message_status", existing?.lastMessageStatus?.name)
                put("last_message_at_ms", existing?.lastMessageAtEpochMs ?: 0L)
                put("created_at_ms", existing?.createdAtEpochMs ?: nowEpochMs)
            }
            db.insertWithOnConflict(TBL_CONVERSATIONS, null, values, SQLiteDatabase.CONFLICT_REPLACE)
            refreshSnapshotSync()
            queryConversationLocked(db, key)!!
        }
    }

    override suspend fun setConversationFavorite(conversationIdHex: String, favorite: Boolean) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val key = MessagingConstants.normalizeNodeHex(conversationIdHex)
            val values = ContentValues().apply { put("is_favorite", if (favorite) 1 else 0) }
            dbHelper.writableDatabase.update(TBL_CONVERSATIONS, values, "conversation_id = ?", arrayOf(key))
            refreshSnapshotSync()
        }
    }

    override suspend fun markConversationRead(conversationIdHex: String): List<String> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val key = MessagingConstants.normalizeNodeHex(conversationIdHex)
            val db = dbHelper.writableDatabase
            val unreadIds = mutableListOf<String>()
            db.rawQuery(
                "SELECT message_id FROM $TBL_MESSAGES WHERE conversation_id = ? AND direction = ? AND status != ?",
                arrayOf(key, MessageDirection.INBOUND.name, MessageDeliveryStatus.READ.name),
            ).use { cursor ->
                while (cursor.moveToNext()) unreadIds.add(cursor.getString(0))
            }
            db.beginTransaction()
            try {
                if (unreadIds.isNotEmpty()) {
                    val msgValues = ContentValues().apply { put("status", MessageDeliveryStatus.READ.name) }
                    db.update(
                        TBL_MESSAGES,
                        msgValues,
                        "conversation_id = ? AND direction = ? AND status != ?",
                        arrayOf(key, MessageDirection.INBOUND.name, MessageDeliveryStatus.READ.name),
                    )
                }
                val convValues = ContentValues().apply { put("unread_count", 0) }
                db.update(TBL_CONVERSATIONS, convValues, "conversation_id = ?", arrayOf(key))
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            refreshSnapshotSync()
            unreadIds
        }
    }

    override suspend fun deleteConversation(conversationIdHex: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val key = MessagingConstants.normalizeNodeHex(conversationIdHex)
            val db = dbHelper.writableDatabase
            db.beginTransaction()
            try {
                db.delete(TBL_OUTBOUND_QUEUE, "destination_node_id = ?", arrayOf(key))
                db.delete(TBL_MESSAGES, "conversation_id = ?", arrayOf(key))
                db.delete(TBL_CONVERSATIONS, "conversation_id = ?", arrayOf(key))
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            refreshSnapshotSync()
        }
    }

    override suspend fun deleteMessage(messageIdHex: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val db = dbHelper.writableDatabase
            var convId: String? = null
            db.rawQuery("SELECT conversation_id FROM $TBL_MESSAGES WHERE message_id = ?", arrayOf(messageIdHex)).use { c ->
                if (c.moveToFirst()) convId = c.getString(0)
            }
            db.beginTransaction()
            try {
                db.delete(TBL_OUTBOUND_QUEUE, "message_id = ?", arrayOf(messageIdHex))
                db.delete(TBL_MESSAGES, "message_id = ?", arrayOf(messageIdHex))
                convId?.let { recomputeConversationPreviewLocked(db, it) }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            refreshSnapshotSync()
        }
    }

    override suspend fun saveMessage(
        message: ChatMessage,
        peerDisplayNameHint: String?,
        peerBtAddressHint: String?,
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val convKey = MessagingConstants.normalizeNodeHex(message.conversationIdHex)
            val db = dbHelper.writableDatabase
            db.beginTransaction()
            try {
                val existingConv = queryConversationLocked(db, convKey)
                val unreadInc = if (message.direction == MessageDirection.INBOUND && message.status != MessageDeliveryStatus.READ) 1 else 0
                val convValues = ContentValues().apply {
                    put("conversation_id", convKey)
                    put("peer_display_name", peerDisplayNameHint?.ifBlank { null } ?: existingConv?.peerDisplayName ?: convKey.take(8).uppercase())
                    put("peer_bt_address", peerBtAddressHint ?: existingConv?.peerBluetoothAddress)
                    put("is_favorite", if (existingConv?.isFavorite == true) 1 else 0)
                    put("unread_count", (existingConv?.unreadCount ?: 0) + unreadInc)
                    put("last_message_preview", message.bodyText.take(80))
                    put("last_message_direction", message.direction.name)
                    put("last_message_status", message.status.name)
                    put("last_message_at_ms", maxOf(existingConv?.lastMessageAtEpochMs ?: 0L, message.sentAtEpochMs))
                    put("created_at_ms", existingConv?.createdAtEpochMs ?: message.sentAtEpochMs)
                }
                db.insertWithOnConflict(TBL_CONVERSATIONS, null, convValues, SQLiteDatabase.CONFLICT_REPLACE)

                val msgValues = ContentValues().apply {
                    put("message_id", message.messageIdHex)
                    put("conversation_id", convKey)
                    put("direction", message.direction.name)
                    put("body_text", message.bodyText)
                    put("sent_at_ms", message.sentAtEpochMs)
                    if (message.receivedAtEpochMs != null) put("received_at_ms", message.receivedAtEpochMs) else putNull("received_at_ms")
                    put("expires_at_ms", message.expiresAtEpochMs)
                    put("status", message.status.name)
                    put("retry_count", message.retryCount)
                    put("last_error", message.lastError)
                    put("is_relayed", if (message.isRelayed) 1 else 0)
                }
                db.insertWithOnConflict(TBL_MESSAGES, null, msgValues, SQLiteDatabase.CONFLICT_REPLACE)
                recomputeConversationPreviewLocked(db, convKey)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            refreshSnapshotSync()
        }
    }

    override suspend fun updateMessageStatus(
        messageIdHex: String,
        status: MessageDeliveryStatus,
        retryCount: Int?,
        lastError: String?,
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val db = dbHelper.writableDatabase
            val current = queryMessageLocked(db, messageIdHex) ?: return@withLock
            if (current.status == MessageDeliveryStatus.READ && status != MessageDeliveryStatus.READ) return@withLock
            if (current.status == MessageDeliveryStatus.DELIVERED &&
                (status == MessageDeliveryStatus.SENT_TO_TRANSPORT || status == MessageDeliveryStatus.SENDING || status == MessageDeliveryStatus.PENDING)
            ) {
                return@withLock
            }
            val values = ContentValues().apply {
                put("status", status.name)
                if (retryCount != null) put("retry_count", retryCount)
                put("last_error", lastError)
            }
            db.update(TBL_MESSAGES, values, "message_id = ?", arrayOf(messageIdHex))
            recomputeConversationPreviewLocked(db, current.conversationIdHex)
            refreshSnapshotSync()
        }
    }

    override suspend fun getMessage(messageIdHex: String): ChatMessage? = withContext(Dispatchers.IO) {
        mutex.withLock { queryMessageLocked(dbHelper.readableDatabase, messageIdHex) }
    }

    override suspend fun enqueueOutbound(item: QueuedOutboundMessage, maxQueueSize: Int): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val db = dbHelper.writableDatabase
            val count = querySingleLongLocked(db, "SELECT COUNT(*) FROM $TBL_OUTBOUND_QUEUE")
            val exists = querySingleLongLocked(db, "SELECT COUNT(*) FROM $TBL_OUTBOUND_QUEUE WHERE message_id = ?", arrayOf(item.messageIdHex)) > 0
            if (!exists && count >= maxQueueSize) return@withLock false

            val values = ContentValues().apply {
                put("message_id", item.messageIdHex)
                put("destination_node_id", MessagingConstants.normalizeNodeHex(item.destinationNodeIdHex))
                put("encrypted_payload", item.encryptedPayload)
                put("wire_seq", item.wireSequenceNumber)
                put("expires_at_ms", item.expiresAtEpochMs)
                put("attempt_count", item.attemptCount)
                put("next_retry_at_ms", item.nextRetryAtEpochMs)
                put("created_at_ms", item.createdAtEpochMs)
            }
            db.insertWithOnConflict(TBL_OUTBOUND_QUEUE, null, values, SQLiteDatabase.CONFLICT_REPLACE)
            refreshSnapshotSync()
            true
        }
    }

    override suspend fun updateOutboundAttempt(messageIdHex: String, attemptCount: Int, nextRetryAtEpochMs: Long) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val values = ContentValues().apply {
                put("attempt_count", attemptCount)
                put("next_retry_at_ms", nextRetryAtEpochMs)
            }
            dbHelper.writableDatabase.update(TBL_OUTBOUND_QUEUE, values, "message_id = ?", arrayOf(messageIdHex))
            refreshSnapshotSync()
        }
    }

    override suspend fun removeOutbound(messageIdHex: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            dbHelper.writableDatabase.delete(TBL_OUTBOUND_QUEUE, "message_id = ?", arrayOf(messageIdHex))
            refreshSnapshotSync()
        }
    }

    override suspend fun getDueOutboundMessages(nowEpochMs: Long, destinationFilterHex: String?): List<QueuedOutboundMessage> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val db = dbHelper.readableDatabase
            val list = mutableListOf<QueuedOutboundMessage>()
            val sql = if (destinationFilterHex != null) {
                "SELECT message_id, destination_node_id, encrypted_payload, wire_seq, expires_at_ms, attempt_count, next_retry_at_ms, created_at_ms " +
                    "FROM $TBL_OUTBOUND_QUEUE WHERE destination_node_id = ? AND next_retry_at_ms <= ? ORDER BY created_at_ms ASC"
            } else {
                "SELECT message_id, destination_node_id, encrypted_payload, wire_seq, expires_at_ms, attempt_count, next_retry_at_ms, created_at_ms " +
                    "FROM $TBL_OUTBOUND_QUEUE WHERE next_retry_at_ms <= ? ORDER BY created_at_ms ASC"
            }
            val args = if (destinationFilterHex != null) {
                arrayOf(MessagingConstants.normalizeNodeHex(destinationFilterHex), nowEpochMs.toString())
            } else {
                arrayOf(nowEpochMs.toString())
            }
            db.rawQuery(sql, args).use { c ->
                while (c.moveToNext()) {
                    list.add(
                        QueuedOutboundMessage(
                            messageIdHex = c.getString(0),
                            destinationNodeIdHex = c.getString(1),
                            encryptedPayload = c.getBlob(2),
                            wireSequenceNumber = c.getLong(3),
                            expiresAtEpochMs = c.getLong(4),
                            attemptCount = c.getInt(5),
                            nextRetryAtEpochMs = c.getLong(6),
                            createdAtEpochMs = c.getLong(7),
                        ),
                    )
                }
            }
            list
        }
    }

    override suspend fun hasSeenMessageId(messageIdHex: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            querySingleLongLocked(
                dbHelper.readableDatabase,
                "SELECT COUNT(*) FROM $TBL_SEEN_IDS WHERE message_id = ?",
                arrayOf(messageIdHex),
            ) > 0L
        }
    }

    override suspend fun markMessageIdSeen(messageIdHex: String, seenAtEpochMs: Long, expiresAtEpochMs: Long): Unit = withContext(Dispatchers.IO) {
        mutex.withLock {
            val values = ContentValues().apply {
                put("message_id", messageIdHex)
                put("seen_at_ms", seenAtEpochMs)
                put("expires_at_ms", expiresAtEpochMs)
            }
            dbHelper.writableDatabase.insertWithOnConflict(TBL_SEEN_IDS, null, values, SQLiteDatabase.CONFLICT_REPLACE)
            Unit
        }
    }

    override suspend fun storeRelayEnvelope(
        envelope: RelaySpoolEnvelope,
        maxMessages: Int,
        maxBytes: Long,
    ): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val db = dbHelper.writableDatabase
            val exists = querySingleLongLocked(db, "SELECT COUNT(*) FROM $TBL_RELAY_SPOOL WHERE message_id = ?", arrayOf(envelope.messageIdHex)) > 0
            if (exists) return@withLock false
            val count = querySingleLongLocked(db, "SELECT COUNT(*) FROM $TBL_RELAY_SPOOL")
            val totalBytes = querySingleLongLocked(db, "SELECT COALESCE(SUM(LENGTH(encrypted_payload)), 0) FROM $TBL_RELAY_SPOOL")
            if (count >= maxMessages || (totalBytes + envelope.sizeBytes) > maxBytes) return@withLock false

            val values = ContentValues().apply {
                put("message_id", envelope.messageIdHex)
                put("origin_node_id", MessagingConstants.normalizeNodeHex(envelope.originNodeIdHex))
                put("destination_node_id", MessagingConstants.normalizeNodeHex(envelope.destinationNodeIdHex))
                put("encrypted_payload", envelope.encryptedPayload)
                put("wire_seq", envelope.wireSequenceNumber)
                put("ttl", envelope.ttl)
                put("stored_at_ms", envelope.storedAtEpochMs)
                put("expires_at_ms", envelope.expiresAtEpochMs)
            }
            db.insertWithOnConflict(TBL_RELAY_SPOOL, null, values, SQLiteDatabase.CONFLICT_IGNORE)
            refreshSnapshotSync()
            true
        }
    }

    override suspend fun getRelayEnvelopesForDestination(destinationNodeIdHex: String, nowEpochMs: Long): List<RelaySpoolEnvelope> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val dest = MessagingConstants.normalizeNodeHex(destinationNodeIdHex)
            queryRelayEnvelopesLocked(
                dbHelper.readableDatabase,
                "destination_node_id = ? AND expires_at_ms > ?",
                arrayOf(dest, nowEpochMs.toString()),
            )
        }
    }

    override suspend fun getAllActiveRelayEnvelopes(nowEpochMs: Long): List<RelaySpoolEnvelope> = withContext(Dispatchers.IO) {
        mutex.withLock {
            queryRelayEnvelopesLocked(
                dbHelper.readableDatabase,
                "expires_at_ms > ?",
                arrayOf(nowEpochMs.toString()),
            )
        }
    }

    override suspend fun removeRelayEnvelope(messageIdHex: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            dbHelper.writableDatabase.delete(TBL_RELAY_SPOOL, "message_id = ?", arrayOf(messageIdHex))
            refreshSnapshotSync()
        }
    }

    override suspend fun pruneExpired(nowEpochMs: Long): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            val db = dbHelper.writableDatabase
            var pruned = 0
            db.beginTransaction()
            try {
                pruned += db.delete(TBL_RELAY_SPOOL, "expires_at_ms <= ?", arrayOf(nowEpochMs.toString()))
                val expiredOutIds = mutableListOf<String>()
                db.rawQuery(
                    "SELECT message_id FROM $TBL_OUTBOUND_QUEUE WHERE expires_at_ms <= ?",
                    arrayOf(nowEpochMs.toString()),
                ).use { c ->
                    while (c.moveToNext()) expiredOutIds.add(c.getString(0))
                }
                for (id in expiredOutIds) {
                    db.delete(TBL_OUTBOUND_QUEUE, "message_id = ?", arrayOf(id))
                    val msg = queryMessageLocked(db, id)
                    if (msg != null && (msg.status == MessageDeliveryStatus.PENDING || msg.status == MessageDeliveryStatus.SENDING)) {
                        val v = ContentValues().apply {
                            put("status", MessageDeliveryStatus.FAILED.name)
                            put("last_error", "Message expiré avant transmission")
                        }
                        db.update(TBL_MESSAGES, v, "message_id = ?", arrayOf(id))
                        recomputeConversationPreviewLocked(db, msg.conversationIdHex)
                    }
                    pruned++
                }
                db.delete(TBL_SEEN_IDS, "expires_at_ms <= ?", arrayOf(nowEpochMs.toString()))
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            if (pruned > 0) {
                expiredCount += pruned
                refreshSnapshotSync()
            }
            pruned
        }
    }

    override suspend fun recordCounters(
        sentDelta: Long,
        receivedDelta: Long,
        dupDelta: Long,
        expiredDelta: Long,
        lastError: String?,
    ) {
        sentCount += sentDelta
        receivedCount += receivedDelta
        dupCount += dupDelta
        expiredCount += expiredDelta
        if (lastError != null) lastTransportError = lastError
        withContext(Dispatchers.IO) {
            mutex.withLock { refreshSnapshotSync() }
        }
    }

    override fun close() {
        runCatching { dbHelper.close() }.onFailure { logger.w(TAG, "Error closing messaging SQLite DB: ${it.message}") }
    }

    private fun refreshSnapshotSync() {
        val db = dbHelper.readableDatabase
        val convs = mutableListOf<ConversationSummary>()
        db.rawQuery(
            "SELECT conversation_id, peer_display_name, peer_bt_address, is_favorite, unread_count, " +
                "last_message_preview, last_message_direction, last_message_status, last_message_at_ms, created_at_ms " +
                "FROM $TBL_CONVERSATIONS ORDER BY is_favorite DESC, last_message_at_ms DESC, LOWER(peer_display_name) ASC",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                convs.add(
                    ConversationSummary(
                        conversationIdHex = c.getString(0),
                        peerDisplayName = c.getString(1),
                        peerBluetoothAddress = c.getString(2),
                        isFavorite = c.getInt(3) != 0,
                        unreadCount = c.getInt(4),
                        lastMessagePreview = c.getString(5) ?: "",
                        lastMessageDirection = c.getString(6)?.let { runCatching { MessageDirection.valueOf(it) }.getOrNull() },
                        lastMessageStatus = c.getString(7)?.let { runCatching { MessageDeliveryStatus.valueOf(it) }.getOrNull() },
                        lastMessageAtEpochMs = c.getLong(8),
                        createdAtEpochMs = c.getLong(9),
                    ),
                )
            }
        }

        val grouped = linkedMapOf<String, MutableList<ChatMessage>>()
        db.rawQuery(
            "SELECT message_id, conversation_id, direction, body_text, sent_at_ms, received_at_ms, " +
                "expires_at_ms, status, retry_count, last_error, is_relayed " +
                "FROM $TBL_MESSAGES ORDER BY sent_at_ms ASC",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val msg = ChatMessage(
                    messageIdHex = c.getString(0),
                    conversationIdHex = c.getString(1),
                    direction = MessageDirection.valueOf(c.getString(2)),
                    bodyText = c.getString(3),
                    sentAtEpochMs = c.getLong(4),
                    receivedAtEpochMs = if (c.isNull(5)) null else c.getLong(5),
                    expiresAtEpochMs = c.getLong(6),
                    status = MessageDeliveryStatus.valueOf(c.getString(7)),
                    retryCount = c.getInt(8),
                    lastError = c.getString(9),
                    isRelayed = c.getInt(10) != 0,
                )
                grouped.getOrPut(msg.conversationIdHex) { mutableListOf() }.add(msg)
            }
        }

        val pendingCount = querySingleLongLocked(db, "SELECT COUNT(*) FROM $TBL_OUTBOUND_QUEUE").toInt()
        val relayCount = querySingleLongLocked(db, "SELECT COUNT(*) FROM $TBL_RELAY_SPOOL").toInt()
        val relayBytes = querySingleLongLocked(db, "SELECT COALESCE(SUM(LENGTH(encrypted_payload)), 0) FROM $TBL_RELAY_SPOOL")

        _snapshot.value = MessagingSnapshot(
            conversations = convs,
            messagesByConversation = grouped,
            pendingOutboundCount = pendingCount,
            relaySpoolCount = relayCount,
            relaySpoolBytes = relayBytes,
            totalMessagesSent = sentCount,
            totalMessagesReceived = receivedCount,
            totalDuplicatesRejected = dupCount,
            totalExpiredDropped = expiredCount,
            lastTransportError = lastTransportError,
        )
    }

    private fun queryConversationLocked(db: SQLiteDatabase, convId: String): ConversationSummary? {
        db.rawQuery(
            "SELECT conversation_id, peer_display_name, peer_bt_address, is_favorite, unread_count, " +
                "last_message_preview, last_message_direction, last_message_status, last_message_at_ms, created_at_ms " +
                "FROM $TBL_CONVERSATIONS WHERE conversation_id = ?",
            arrayOf(convId),
        ).use { c ->
            if (!c.moveToFirst()) return null
            return ConversationSummary(
                conversationIdHex = c.getString(0),
                peerDisplayName = c.getString(1),
                peerBluetoothAddress = c.getString(2),
                isFavorite = c.getInt(3) != 0,
                unreadCount = c.getInt(4),
                lastMessagePreview = c.getString(5) ?: "",
                lastMessageDirection = c.getString(6)?.let { runCatching { MessageDirection.valueOf(it) }.getOrNull() },
                lastMessageStatus = c.getString(7)?.let { runCatching { MessageDeliveryStatus.valueOf(it) }.getOrNull() },
                lastMessageAtEpochMs = c.getLong(8),
                createdAtEpochMs = c.getLong(9),
            )
        }
    }

    private fun queryMessageLocked(db: SQLiteDatabase, messageId: String): ChatMessage? {
        db.rawQuery(
            "SELECT message_id, conversation_id, direction, body_text, sent_at_ms, received_at_ms, " +
                "expires_at_ms, status, retry_count, last_error, is_relayed " +
                "FROM $TBL_MESSAGES WHERE message_id = ?",
            arrayOf(messageId),
        ).use { c ->
            if (!c.moveToFirst()) return null
            return ChatMessage(
                messageIdHex = c.getString(0),
                conversationIdHex = c.getString(1),
                direction = MessageDirection.valueOf(c.getString(2)),
                bodyText = c.getString(3),
                sentAtEpochMs = c.getLong(4),
                receivedAtEpochMs = if (c.isNull(5)) null else c.getLong(5),
                expiresAtEpochMs = c.getLong(6),
                status = MessageDeliveryStatus.valueOf(c.getString(7)),
                retryCount = c.getInt(8),
                lastError = c.getString(9),
                isRelayed = c.getInt(10) != 0,
            )
        }
    }

    private fun queryRelayEnvelopesLocked(db: SQLiteDatabase, where: String, args: Array<String>): List<RelaySpoolEnvelope> {
        val list = mutableListOf<RelaySpoolEnvelope>()
        db.rawQuery(
            "SELECT message_id, origin_node_id, destination_node_id, encrypted_payload, wire_seq, ttl, stored_at_ms, expires_at_ms " +
                "FROM $TBL_RELAY_SPOOL WHERE $where ORDER BY stored_at_ms ASC",
            args,
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    RelaySpoolEnvelope(
                        messageIdHex = c.getString(0),
                        originNodeIdHex = c.getString(1),
                        destinationNodeIdHex = c.getString(2),
                        encryptedPayload = c.getBlob(3),
                        wireSequenceNumber = c.getLong(4),
                        ttl = c.getInt(5),
                        storedAtEpochMs = c.getLong(6),
                        expiresAtEpochMs = c.getLong(7),
                    ),
                )
            }
        }
        return list
    }

    private fun recomputeConversationPreviewLocked(db: SQLiteDatabase, convId: String) {
        db.rawQuery(
            "SELECT body_text, direction, status, sent_at_ms FROM $TBL_MESSAGES WHERE conversation_id = ? ORDER BY sent_at_ms DESC LIMIT 1",
            arrayOf(convId),
        ).use { c ->
            val v = ContentValues()
            if (c.moveToFirst()) {
                v.put("last_message_preview", c.getString(0).take(80))
                v.put("last_message_direction", c.getString(1))
                v.put("last_message_status", c.getString(2))
                v.put("last_message_at_ms", c.getLong(3))
            } else {
                v.put("last_message_preview", "")
                v.putNull("last_message_direction")
                v.putNull("last_message_status")
                v.put("last_message_at_ms", 0L)
            }
            db.update(TBL_CONVERSATIONS, v, "conversation_id = ?", arrayOf(convId))
        }
    }

    private fun querySingleLongLocked(db: SQLiteDatabase, sql: String, args: Array<String>? = null): Long {
        db.rawQuery(sql, args).use { c ->
            return if (c.moveToFirst()) c.getLong(0) else 0L
        }
    }

    companion object {
        private const val TAG = "SqliteMsgStore"
        const val DEFAULT_DB_NAME = "dialmesh_messaging.db"
        const val SCHEMA_VERSION = 2

        const val TBL_CONVERSATIONS = "conversations"
        const val TBL_MESSAGES = "messages"
        const val TBL_OUTBOUND_QUEUE = "outbound_queue"
        const val TBL_SEEN_IDS = "seen_message_ids"
        const val TBL_RELAY_SPOOL = "relay_spool"
    }
}

/**
 * Versioned SQLite schema helper with explicit forward migration support (`v1 -> v2`).
 */
class DialMeshMessagingDbHelper(
    context: Context,
    dbName: String = SqliteMessageStore.DEFAULT_DB_NAME,
) : SQLiteOpenHelper(context, dbName, null, SqliteMessageStore.SCHEMA_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        createV1Tables(db)
        applyMigrationV1ToV2(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2 && newVersion >= 2) {
            applyMigrationV1ToV2(db)
        }
    }

    companion object {
        fun createV1Tables(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS ${SqliteMessageStore.TBL_CONVERSATIONS} (
                    conversation_id TEXT PRIMARY KEY NOT NULL,
                    peer_display_name TEXT NOT NULL,
                    peer_bt_address TEXT,
                    is_favorite INTEGER NOT NULL DEFAULT 0,
                    unread_count INTEGER NOT NULL DEFAULT 0,
                    last_message_preview TEXT NOT NULL DEFAULT '',
                    last_message_direction TEXT,
                    last_message_status TEXT,
                    last_message_at_ms INTEGER NOT NULL DEFAULT 0,
                    created_at_ms INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS ${SqliteMessageStore.TBL_MESSAGES} (
                    message_id TEXT PRIMARY KEY NOT NULL,
                    conversation_id TEXT NOT NULL,
                    direction TEXT NOT NULL,
                    body_text TEXT NOT NULL,
                    sent_at_ms INTEGER NOT NULL,
                    received_at_ms INTEGER,
                    expires_at_ms INTEGER NOT NULL,
                    status TEXT NOT NULL,
                    retry_count INTEGER NOT NULL DEFAULT 0,
                    last_error TEXT,
                    is_relayed INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_messages_conv_time ON ${SqliteMessageStore.TBL_MESSAGES}(conversation_id, sent_at_ms)")
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS ${SqliteMessageStore.TBL_OUTBOUND_QUEUE} (
                    message_id TEXT PRIMARY KEY NOT NULL,
                    destination_node_id TEXT NOT NULL,
                    encrypted_payload BLOB NOT NULL,
                    wire_seq INTEGER NOT NULL,
                    expires_at_ms INTEGER NOT NULL,
                    attempt_count INTEGER NOT NULL DEFAULT 0,
                    next_retry_at_ms INTEGER NOT NULL DEFAULT 0,
                    created_at_ms INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS ${SqliteMessageStore.TBL_SEEN_IDS} (
                    message_id TEXT PRIMARY KEY NOT NULL,
                    seen_at_ms INTEGER NOT NULL,
                    expires_at_ms INTEGER NOT NULL
                )
                """.trimIndent(),
            )
        }

        fun applyMigrationV1ToV2(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS ${SqliteMessageStore.TBL_RELAY_SPOOL} (
                    message_id TEXT PRIMARY KEY NOT NULL,
                    origin_node_id TEXT NOT NULL,
                    destination_node_id TEXT NOT NULL,
                    encrypted_payload BLOB NOT NULL,
                    wire_seq INTEGER NOT NULL,
                    ttl INTEGER NOT NULL,
                    stored_at_ms INTEGER NOT NULL,
                    expires_at_ms INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_relay_spool_dest ON ${SqliteMessageStore.TBL_RELAY_SPOOL}(destination_node_id, expires_at_ms)")
        }
    }
}
