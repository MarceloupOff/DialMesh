package com.dialmesh.messaging

import com.dialmesh.protocol.NodeId
import java.util.Locale

enum class MessageDirection {
    OUTBOUND,
    INBOUND,
}

/**
 * Distinct, strictly truthful message lifecycle states.
 *
 * CRITICAL GUARANTEE:
 * - [SENT_TO_TRANSPORT] means the encrypted frame was written to an RFCOMM socket; it NEVER implies delivery.
 * - [DELIVERED] is set ONLY upon receiving a verified Ed25519-signed `MESSAGE_ACK(DELIVERED)` from the recipient.
 * - [READ] is set ONLY upon receiving a verified Ed25519-signed `MESSAGE_ACK(READ)` from the recipient.
 */
enum class MessageDeliveryStatus(val frenchLabel: String) {
    PENDING("En attente"),
    SENDING("En cours d'envoi"),
    SENT_TO_TRANSPORT("Envoyé"),
    DELIVERED("Reçu"),
    READ("Lu"),
    FAILED("Échec"),
}

enum class MessageAckKind(val wireCode: Byte) {
    DELIVERED(1),
    READ(2),
    ;

    companion object {
        fun fromWireCode(code: Byte): MessageAckKind? = entries.firstOrNull { it.wireCode == code }
    }
}

data class ChatMessage(
    val messageIdHex: String,
    val conversationIdHex: String,
    val direction: MessageDirection,
    val bodyText: String,
    val sentAtEpochMs: Long,
    val receivedAtEpochMs: Long? = null,
    val expiresAtEpochMs: Long,
    val status: MessageDeliveryStatus,
    val retryCount: Int = 0,
    val lastError: String? = null,
    val isRelayed: Boolean = false,
)

data class ConversationSummary(
    val conversationIdHex: String,
    val peerDisplayName: String,
    val peerBluetoothAddress: String? = null,
    val isFavorite: Boolean = false,
    val unreadCount: Int = 0,
    val lastMessagePreview: String = "",
    val lastMessageDirection: MessageDirection? = null,
    val lastMessageStatus: MessageDeliveryStatus? = null,
    val lastMessageAtEpochMs: Long = 0L,
    val createdAtEpochMs: Long = 0L,
) {
    val shortPeerId: String
        get() = conversationIdHex.take(8).uppercase(Locale.ROOT)
}

data class QueuedOutboundMessage(
    val messageIdHex: String,
    val destinationNodeIdHex: String,
    val encryptedPayload: ByteArray,
    val wireSequenceNumber: Long,
    val expiresAtEpochMs: Long,
    val attemptCount: Int = 0,
    val nextRetryAtEpochMs: Long = 0L,
    val createdAtEpochMs: Long = 0L,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is QueuedOutboundMessage) return false
        return messageIdHex == other.messageIdHex &&
            destinationNodeIdHex == other.destinationNodeIdHex &&
            encryptedPayload.contentEquals(other.encryptedPayload) &&
            wireSequenceNumber == other.wireSequenceNumber &&
            expiresAtEpochMs == other.expiresAtEpochMs &&
            attemptCount == other.attemptCount &&
            nextRetryAtEpochMs == other.nextRetryAtEpochMs &&
            createdAtEpochMs == other.createdAtEpochMs
    }

    override fun hashCode(): Int {
        var result = messageIdHex.hashCode()
        result = 31 * result + destinationNodeIdHex.hashCode()
        result = 31 * result + encryptedPayload.contentHashCode()
        result = 31 * result + wireSequenceNumber.hashCode()
        return result
    }
}

/**
 * E2EE-opaque store-and-forward envelope held temporarily by a consenting relay node.
 * The relay NEVER holds private keys and NEVER decrypts [encryptedPayload].
 */
data class RelaySpoolEnvelope(
    val messageIdHex: String,
    val originNodeIdHex: String,
    val destinationNodeIdHex: String,
    val encryptedPayload: ByteArray,
    val wireSequenceNumber: Long,
    val ttl: Int,
    val storedAtEpochMs: Long,
    val expiresAtEpochMs: Long,
) {
    val sizeBytes: Int get() = encryptedPayload.size

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RelaySpoolEnvelope) return false
        return messageIdHex == other.messageIdHex &&
            originNodeIdHex == other.originNodeIdHex &&
            destinationNodeIdHex == other.destinationNodeIdHex &&
            encryptedPayload.contentEquals(other.encryptedPayload) &&
            wireSequenceNumber == other.wireSequenceNumber &&
            ttl == other.ttl &&
            storedAtEpochMs == other.storedAtEpochMs &&
            expiresAtEpochMs == other.expiresAtEpochMs
    }

    override fun hashCode(): Int {
        var result = messageIdHex.hashCode()
        result = 31 * result + destinationNodeIdHex.hashCode()
        result = 31 * result + encryptedPayload.contentHashCode()
        return result
    }
}

data class MessagingSnapshot(
    val conversations: List<ConversationSummary> = emptyList(),
    val messagesByConversation: Map<String, List<ChatMessage>> = emptyMap(),
    val pendingOutboundCount: Int = 0,
    val relaySpoolCount: Int = 0,
    val relaySpoolBytes: Long = 0L,
    val totalMessagesSent: Long = 0L,
    val totalMessagesReceived: Long = 0L,
    val totalDuplicatesRejected: Long = 0L,
    val totalExpiredDropped: Long = 0L,
    val lastTransportError: String? = null,
) {
    val totalUnreadCount: Int
        get() = conversations.sumOf { it.unreadCount }
}

object MessagingConstants {
    const val MAX_TEXT_UTF8_BYTES: Int = 1_200
    const val DEFAULT_MESSAGE_TTL_MS: Long = 24L * 60L * 60L * 1_000L // 24 hours
    const val MAX_RELAY_SPOOL_MESSAGES: Int = 64
    const val MAX_RELAY_SPOOL_BYTES: Long = 256L * 1_024L // 256 KB
    const val MAX_RETRY_ATTEMPTS: Int = 8
    const val BASE_RETRY_BACKOFF_MS: Long = 3_000L
    const val MAX_RETRY_BACKOFF_MS: Long = 60_000L
    const val SEEN_DEDUP_RETENTION_MS: Long = 7L * 24L * 60L * 60L * 1_000L // 7 days

    fun normalizeNodeHex(hex: String): String = hex.trim().lowercase(Locale.ROOT)
    fun nodeIdToHex(nodeId: NodeId): String = nodeId.toHex().lowercase(Locale.ROOT)
}
