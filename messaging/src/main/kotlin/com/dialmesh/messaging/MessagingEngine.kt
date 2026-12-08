package com.dialmesh.messaging

import com.dialmesh.bluetooth.BluetoothConnectionManager
import com.dialmesh.bluetooth.BluetoothLinkEvent
import com.dialmesh.bluetooth.InboundPeerPacket
import com.dialmesh.diagnostics.DialMeshLogger
import com.dialmesh.diagnostics.NoOpLogger
import com.dialmesh.protocol.HopGuard
import com.dialmesh.protocol.NodeId
import com.dialmesh.protocol.PacketFlags
import com.dialmesh.protocol.PacketType
import com.dialmesh.protocol.ProtocolConstants
import com.dialmesh.protocol.WirePacket
import com.dialmesh.routing.MeshRouter
import com.dialmesh.security.DialMeshSecurityManager
import com.dialmesh.security.PeerTrustVerifier
import com.dialmesh.storage.SettingsRepository
import com.dialmesh.storage.TrustedPeerRecord
import com.dialmesh.storage.TrustedPeerStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.Closeable
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong

/**
 * End-to-end encrypted Bluetooth Classic RFCOMM Messaging Engine for DialMesh 3.1.
 *
 * STRICT GUARANTEES:
 * 1. **RFCOMM Transport Only**: Message payloads travel exclusively over Bluetooth Classic RFCOMM
 *    via [BluetoothConnectionManager]. BLE GATT is NEVER used to carry message content.
 * 2. **End-to-End Encryption**: Every message is encrypted and Ed25519-signed before entering the
 *    transport (`X25519` + `HKDF-SHA256` + `ChaCha20-Poly1305` + `Ed25519`).
 * 3. **Zero Plaintext Logging**: Plaintext bodies are NEVER written to [logger].
 * 4. **Honest Delivery Status**: `SENT_TO_TRANSPORT` != `DELIVERED` != `READ`. Delivery and read
 *    receipts require verified Ed25519-signed `MESSAGE_ACK` packets from the recipient.
 * 5. **Opt-In Store-and-Forward Relay**: Disabled by default (`relayModeEnabled && relayStoreAndForwardEnabled`).
 *    Relays store only opaque encrypted envelopes with bounded count/bytes and strict TTL expiry.
 * 6. **Voice Call Priority**: Paces outbound queue flushes when [isVoiceCallActive] returns `true`
 *    so real-time 20ms Opus voice frames remain uninterrupted.
 */
class MessagingEngine(
    private val securityManager: DialMeshSecurityManager,
    private val trustedPeerStore: TrustedPeerStore,
    private val settingsRepository: SettingsRepository,
    private val connectionManager: BluetoothConnectionManager,
    private val meshRouter: MeshRouter,
    val store: MessageStore,
    private val isVoiceCallActive: () -> Boolean = { false },
    private val logger: DialMeshLogger = NoOpLogger,
    private val clockMs: () -> Long = System::currentTimeMillis,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : Closeable {

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val sequenceGen = AtomicLong(1L)

    val snapshot: StateFlow<MessagingSnapshot> = store.snapshot

    private val localNodeId: NodeId
        get() = NodeId(securityManager.localIdentity.nodeIdBytes)

    private val localNodeHex: String
        get() = securityManager.localIdentity.nodeIdHex.lowercase()

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            connectionManager.inboundPackets.collect { inbound ->
                handleInboundPacket(inbound)
            }
        }

        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            connectionManager.linkEvents.collect { event ->
                if (event is BluetoothLinkEvent.PeerConnected) {
                    onPeerConnected(event.peer.nodeId, event.peer.displayName, event.peer.bluetoothAddress)
                }
            }
        }

        // Periodic bounded retry & expiration maintenance loop
        scope.launch {
            while (isActive) {
                delay(MAINTENANCE_INTERVAL_MS)
                runCatching {
                    val now = clockMs()
                    store.pruneExpired(now)
                    flushOutboundQueue(destinationFilterHex = null)
                }
            }
        }
    }

    /**
     * Opens or creates a local conversation record for [peerNodeIdHex] and sends a signed
     * public key exchange if the peer is currently connected over RFCOMM.
     */
    suspend fun openConversation(
        peerNodeIdHex: String,
        peerDisplayName: String,
        peerBluetoothAddress: String? = null,
    ): ConversationSummary {
        val normalized = MessagingConstants.normalizeNodeHex(peerNodeIdHex)
        val summary = store.ensureConversation(
            conversationIdHex = normalized,
            peerDisplayName = peerDisplayName,
            peerBluetoothAddress = peerBluetoothAddress,
            nowEpochMs = clockMs(),
        )
        val peerNodeId = runCatching { NodeId.fromHex(normalized) }.getOrNull()
        if (peerNodeId != null && isDirectlyConnected(peerNodeId)) {
            sendSignedKeyExchangeTo(peerNodeId)
        }
        return summary
    }

    /**
     * Encrypts, persists, and queues/sends a text message to [recipientNodeIdHex] over RFCOMM.
     *
     * Never fakes delivery: if the recipient's X25519 public key is unknown, fails honestly
     * (and attempts a key exchange if connected); if the peer is offline, keeps the encrypted
     * envelope in the persistent outbound queue (`PENDING`) for automatic retry upon reconnection.
     */
    suspend fun sendTextMessage(
        recipientNodeIdHex: String,
        text: String,
        peerDisplayNameHint: String? = null,
        peerBtAddressHint: String? = null,
    ): Result<ChatMessage> {
        val cleanText = text.trim()
        if (cleanText.isEmpty()) {
            return Result.failure(IllegalArgumentException("Le message ne peut pas être vide."))
        }
        val utf8Bytes = cleanText.toByteArray(Charsets.UTF_8)
        if (utf8Bytes.size > MessagingConstants.MAX_TEXT_UTF8_BYTES) {
            return Result.failure(
                IllegalArgumentException("Message trop long (${utf8Bytes.size} octets, max ${MessagingConstants.MAX_TEXT_UTF8_BYTES})."),
            )
        }

        val destHex = MessagingConstants.normalizeNodeHex(recipientNodeIdHex)
        val destNodeId = runCatching { NodeId.fromHex(destHex) }.getOrElse {
            return Result.failure(IllegalArgumentException("Identifiant de destinataire invalide."))
        }
        if (destHex == localNodeHex) {
            return Result.failure(IllegalArgumentException("Impossible d'envoyer un message à soi-même."))
        }

        val peerRecord = trustedPeerStore.getPeer(destHex)
        val recipientDhPub = peerRecord?.dhPublicKeyBase64?.takeIf { it.isNotBlank() }?.let { b64 ->
            runCatching { Base64.getDecoder().decode(b64) }.getOrNull()
        }
        if (recipientDhPub == null || recipientDhPub.size != 32) {
            if (isDirectlyConnected(destNodeId)) {
                sendSignedKeyExchangeTo(destNodeId)
            }
            val errMsg = "Clé publique E2EE du correspondant introuvable (connectez-vous en RFCOMM pour échanger les clés)."
            store.recordCounters(lastError = errMsg)
            return Result.failure(IllegalStateException(errMsg))
        }

        val now = clockMs()
        val expiresAt = now + MessagingConstants.DEFAULT_MESSAGE_TTL_MS
        val msgIdBytes = MessageCrypto.generateMessageIdBytes()
        val msgIdHex = MessageCrypto.bytesToHex(msgIdBytes)

        val encryptedPayload = runCatching {
            MessageCrypto.encryptEnvelope(
                senderIdentity = securityManager.localIdentity,
                recipientNodeId = destNodeId,
                recipientStaticDhPublicKey = recipientDhPub,
                plaintext = cleanText,
                messageIdBytes = msgIdBytes,
                sentAtEpochMs = now,
                expiresAtEpochMs = expiresAt,
            )
        }.getOrElse { err ->
            store.recordCounters(lastError = "Échec chiffrement E2EE : ${err.message}")
            return Result.failure(err)
        }

        val wireSeq = sequenceGen.getAndIncrement()
        val initialMessage = ChatMessage(
            messageIdHex = msgIdHex,
            conversationIdHex = destHex,
            direction = MessageDirection.OUTBOUND,
            bodyText = cleanText,
            sentAtEpochMs = now,
            expiresAtEpochMs = expiresAt,
            status = MessageDeliveryStatus.PENDING,
        )
        store.saveMessage(
            message = initialMessage,
            peerDisplayNameHint = peerDisplayNameHint ?: peerRecord.displayName,
            peerBtAddressHint = peerBtAddressHint ?: peerRecord.bluetoothAddress,
        )

        val maxQueue = settingsRepository.settings.value.maxQueuedMessages
        val queued = store.enqueueOutbound(
            QueuedOutboundMessage(
                messageIdHex = msgIdHex,
                destinationNodeIdHex = destHex,
                encryptedPayload = encryptedPayload,
                wireSequenceNumber = wireSeq,
                expiresAtEpochMs = expiresAt,
                attemptCount = 0,
                nextRetryAtEpochMs = now,
                createdAtEpochMs = now,
            ),
            maxQueueSize = maxQueue,
        )
        if (!queued) {
            val err = "File d'attente pleine (limite $maxQueue messages)."
            store.updateMessageStatus(msgIdHex, MessageDeliveryStatus.FAILED, lastError = err)
            store.recordCounters(lastError = err)
            return Result.failure(IllegalStateException(err))
        }

        // Attempt immediate transmission over RFCOMM if a direct link or route is available
        attemptSendQueuedItem(
            QueuedOutboundMessage(
                messageIdHex = msgIdHex,
                destinationNodeIdHex = destHex,
                encryptedPayload = encryptedPayload,
                wireSequenceNumber = wireSeq,
                expiresAtEpochMs = expiresAt,
                attemptCount = 0,
                nextRetryAtEpochMs = now,
                createdAtEpochMs = now,
            ),
        )

        val latest = store.getMessage(msgIdHex) ?: initialMessage
        return Result.success(latest)
    }

    /**
     * Retries a pending or failed outbound message manually.
     */
    suspend fun retryMessage(messageIdHex: String): Boolean {
        val msg = store.getMessage(messageIdHex) ?: return false
        if (msg.direction != MessageDirection.OUTBOUND) return false
        if (msg.status == MessageDeliveryStatus.DELIVERED || msg.status == MessageDeliveryStatus.READ) return false

        val due = store.getDueOutboundMessages(Long.MAX_VALUE, msg.conversationIdHex)
            .firstOrNull { it.messageIdHex == messageIdHex }
        if (due != null) {
            store.updateOutboundAttempt(messageIdHex, 0, clockMs())
            return attemptSendQueuedItem(due.copy(attemptCount = 0, nextRetryAtEpochMs = clockMs()))
        }

        // Re-encrypt if the message had been evicted from the outbound queue after failure
        val res = sendTextMessage(
            recipientNodeIdHex = msg.conversationIdHex,
            text = msg.bodyText,
        )
        if (res.isSuccess) {
            store.deleteMessage(messageIdHex)
        }
        return res.isSuccess
    }

    /**
     * Marks all inbound messages in [conversationIdHex] as read locally and, if
     * `messagingReadReceiptsEnabled` is active, sends authenticated `MESSAGE_ACK(READ)` packets
     * over RFCOMM to the sender.
     */
    suspend fun markConversationRead(conversationIdHex: String) {
        val convKey = MessagingConstants.normalizeNodeHex(conversationIdHex)
        val unreadIds = store.markConversationRead(convKey)
        if (unreadIds.isEmpty()) return
        if (!settingsRepository.settings.value.messagingReadReceiptsEnabled) return

        val peerNodeId = runCatching { NodeId.fromHex(convKey) }.getOrNull() ?: return
        for (msgId in unreadIds) {
            sendSignedAck(peerNodeId, MessageAckKind.READ, msgId)
        }
    }

    suspend fun toggleConversationFavorite(conversationIdHex: String, favorite: Boolean) {
        store.setConversationFavorite(conversationIdHex, favorite)
    }

    suspend fun deleteConversation(conversationIdHex: String) {
        store.deleteConversation(conversationIdHex)
    }

    suspend fun deleteMessage(messageIdHex: String) {
        store.deleteMessage(messageIdHex)
    }

    /**
     * Flushes due outbound messages (all or for a specific peer) over RFCOMM.
     * Respects voice call priority by pacing sends gently when a call is active.
     */
    suspend fun flushOutboundQueue(
        destinationFilterHex: String? = null,
        ignoreBackoff: Boolean = false,
    ): Int {
        val now = clockMs()
        val due = store.getDueOutboundMessages(
            nowEpochMs = if (ignoreBackoff) Long.MAX_VALUE else now,
            destinationFilterHex = destinationFilterHex,
        )
        var sentCount = 0
        for (item in due) {
            if (isVoiceCallActive()) {
                delay(VOICE_COEXISTENCE_PACING_MS)
            }
            if (attemptSendQueuedItem(item)) {
                sentCount++
            }
        }
        return sentCount
    }

    /**
     * Flushes opt-in store-and-forward relay envelopes whenever a matching destination or next hop
     * connects over RFCOMM. Strictly gated by explicit user consent (`relayModeEnabled && relayStoreAndForwardEnabled`).
     */
    suspend fun flushRelaySpoolForPeer(connectedPeerId: NodeId): Int {
        val settings = settingsRepository.settings.value
        if (!settings.relayModeEnabled || !settings.relayStoreAndForwardEnabled) return 0

        val now = clockMs()
        val peerHex = MessagingConstants.nodeIdToHex(connectedPeerId)
        val directEnvelopes = store.getRelayEnvelopesForDestination(peerHex, now)
        var forwarded = 0

        for (env in directEnvelopes) {
            if (isVoiceCallActive()) {
                delay(VOICE_COEXISTENCE_PACING_MS)
            }
            val originId = runCatching { NodeId.fromHex(env.originNodeIdHex) }.getOrNull() ?: continue
            val destId = runCatching { NodeId.fromHex(env.destinationNodeIdHex) }.getOrNull() ?: continue
            val packet = WirePacket.create(
                type = PacketType.TEXT_MESSAGE,
                origin = originId,
                destination = destId,
                sequenceNumber = env.wireSequenceNumber,
                payload = env.encryptedPayload,
                ttl = env.ttl,
                flags = (PacketFlags.ENCRYPTED.toInt() or PacketFlags.RELAYED.toInt()).toByte(),
            )
            val sendRes = connectionManager.sendToNeighbor(connectedPeerId, packet)
            if (sendRes.isSuccess) {
                store.removeRelayEnvelope(env.messageIdHex)
                forwarded++
                logger.d(TAG, "Store-and-forward delivered opaque envelope id=${env.messageIdHex.take(8)} to ${connectedPeerId.shortId()}")
            }
        }
        return forwarded
    }

    private suspend fun onPeerConnected(peerNodeId: NodeId, displayName: String, btAddress: String) {
        val peerHex = MessagingConstants.nodeIdToHex(peerNodeId)
        // 1. Exchange signed public keys so E2EE messaging is immediately ready
        sendSignedKeyExchangeTo(peerNodeId)
        // 2. Flush any queued outbound messages for this peer immediately (bypassing offline backoff!)
        flushOutboundQueue(destinationFilterHex = peerHex, ignoreBackoff = true)
        // 3. Flush opt-in store-and-forward relay spool if this peer is the destination
        flushRelaySpoolForPeer(peerNodeId)
        logger.d(TAG, "Peer connected for messaging: ${peerNodeId.shortId()} ($displayName / $btAddress)")
    }

    private suspend fun handleInboundPacket(inbound: InboundPeerPacket) {
        val packet = inbound.packet
        when (packet.header.type) {
            PacketType.MESSAGE_KEY_EXCHANGE -> handleKeyExchangePacket(inbound)
            PacketType.TEXT_MESSAGE -> handleTextMessagePacket(inbound)
            PacketType.MESSAGE_ACK -> handleMessageAckPacket(inbound)
            else -> Unit
        }
    }

    private suspend fun handleKeyExchangePacket(inbound: InboundPeerPacket) {
        val packet = inbound.packet
        val bundle = runCatching {
            MessageCrypto.verifySignedKeyExchange(packet.header.origin, packet.payload)
        }.getOrElse { err ->
            logger.w(TAG, "Rejected invalid MESSAGE_KEY_EXCHANGE from ${packet.header.origin.shortId()}: ${err.message}")
            return
        }

        val nodeHex = MessagingConstants.nodeIdToHex(bundle.nodeId)
        val existing = trustedPeerStore.getPeer(nodeHex)
        val safety = securityManager.computeSafetyNumber(bundle.signingPublicKey)
        val signB64 = Base64.getEncoder().encodeToString(bundle.signingPublicKey)
        val dhB64 = Base64.getEncoder().encodeToString(bundle.staticDhPublicKey)

        // TOFU key-pinning check: never silently overwrite a previously pinned signing key!
        if (existing != null && existing.signingPublicKeyBase64.isNotBlank() && existing.signingPublicKeyBase64 != signB64) {
            logger.w(TAG, "Signing key mismatch in MESSAGE_KEY_EXCHANGE for ${bundle.nodeId.shortId()} — rejected!")
            store.recordCounters(lastError = "Alerte sécurité : changement de clé d'identité détecté pour ${bundle.nodeId.shortId()}.")
            return
        }

        val now = clockMs()
        trustedPeerStore.upsertPeer(
            TrustedPeerRecord(
                nodeIdHex = nodeHex,
                displayName = bundle.displayName.ifBlank { existing?.displayName ?: bundle.nodeId.shortId() },
                signingPublicKeyBase64 = signB64,
                dhPublicKeyBase64 = dhB64,
                safetyFingerprint = safety.shortHexFingerprint,
                verifiedByUser = existing?.verifiedByUser ?: false,
                firstSeenEpochMs = existing?.firstSeenEpochMs ?: now,
                lastSeenEpochMs = now,
                bluetoothAddress = inbound.bluetoothAddress.ifBlank { existing?.bluetoothAddress },
            ),
        )
        logger.d(TAG, "Verified public key bundle stored for ${bundle.nodeId.shortId()}")
    }

    private suspend fun handleTextMessagePacket(inbound: InboundPeerPacket) {
        val packet = inbound.packet
        val destHex = MessagingConstants.nodeIdToHex(packet.header.destination)

        if (destHex != localNodeHex) {
            // Transit packet for another node -> evaluate strict opt-in store-and-forward relay spool
            handleTransitStoreAndForward(packet)
            return
        }

        val now = clockMs()
        val decrypted = try {
            MessageCrypto.decryptEnvelope(
                recipientIdentity = securityManager.localIdentity,
                claimedOrigin = packet.header.origin,
                claimedDestination = packet.header.destination,
                payload = packet.payload,
                nowEpochMs = now,
            )
        } catch (expired: MessageExpiredException) {
            store.recordCounters(expiredDelta = 1L)
            logger.w(TAG, "Dropped expired inbound message from ${packet.header.origin.shortId()}")
            return
        } catch (err: SecurityException) {
            store.recordCounters(lastError = "Message entrant rejeté (signature/intégrité invalide).")
            logger.w(TAG, "Rejected tampered/unauthenticated message from ${packet.header.origin.shortId()}: ${err.message}")
            return
        }

        // Persistent anti-replay & deduplication check
        if (store.hasSeenMessageId(decrypted.messageIdHex)) {
            store.recordCounters(dupDelta = 1L)
            // Re-send DELIVERED ACK in case the original ACK was lost
            sendSignedAck(decrypted.senderNodeId, MessageAckKind.DELIVERED, decrypted.messageIdHex)
            return
        }

        store.markMessageIdSeen(
            messageIdHex = decrypted.messageIdHex,
            seenAtEpochMs = now,
            expiresAtEpochMs = now + MessagingConstants.SEEN_DEDUP_RETENTION_MS,
        )

        val senderHex = MessagingConstants.nodeIdToHex(decrypted.senderNodeId)
        val knownPeer = trustedPeerStore.getPeer(senderHex)
        val peerName = knownPeer?.displayName
            ?: connectionManager.state.value.connectedPeers[decrypted.senderNodeId]?.displayName
            ?: decrypted.senderNodeId.shortId()

        val inboundMsg = ChatMessage(
            messageIdHex = decrypted.messageIdHex,
            conversationIdHex = senderHex,
            direction = MessageDirection.INBOUND,
            bodyText = decrypted.plaintext,
            sentAtEpochMs = decrypted.sentAtEpochMs,
            receivedAtEpochMs = now,
            expiresAtEpochMs = decrypted.expiresAtEpochMs,
            status = MessageDeliveryStatus.DELIVERED,
            isRelayed = packet.header.isRelayed,
        )
        store.saveMessage(
            message = inboundMsg,
            peerDisplayNameHint = peerName,
            peerBtAddressHint = inbound.bluetoothAddress.ifBlank { knownPeer?.bluetoothAddress },
        )
        store.recordCounters(receivedDelta = 1L)
        logger.d(TAG, "Received verified E2EE message id=${decrypted.messageIdHex.take(8)} from ${decrypted.senderNodeId.shortId()} (relayed=${packet.header.isRelayed})")

        // Send authenticated DELIVERED receipt back to sender over RFCOMM
        sendSignedAck(decrypted.senderNodeId, MessageAckKind.DELIVERED, decrypted.messageIdHex)
    }

    private suspend fun handleMessageAckPacket(inbound: InboundPeerPacket) {
        val packet = inbound.packet
        if (MessagingConstants.nodeIdToHex(packet.header.destination) != localNodeHex) return

        val verified = runCatching {
            MessageCrypto.verifySignedAck(
                claimedOrigin = packet.header.origin,
                claimedDestination = packet.header.destination,
                payload = packet.payload,
            )
        }.getOrElse { err ->
            logger.w(TAG, "Rejected invalid MESSAGE_ACK from ${packet.header.origin.shortId()}: ${err.message}")
            return
        }

        val existing = store.getMessage(verified.messageIdHex) ?: return
        val expectedPeerHex = MessagingConstants.nodeIdToHex(verified.senderNodeId)
        if (existing.direction != MessageDirection.OUTBOUND || existing.conversationIdHex != expectedPeerHex) {
            return
        }

        val nextStatus = when (verified.kind) {
            MessageAckKind.DELIVERED -> MessageDeliveryStatus.DELIVERED
            MessageAckKind.READ -> MessageDeliveryStatus.READ
        }
        store.updateMessageStatus(verified.messageIdHex, nextStatus, lastError = null)
        store.removeOutbound(verified.messageIdHex)
        logger.d(TAG, "Verified ${verified.kind} receipt for message id=${verified.messageIdHex.take(8)} from ${verified.senderNodeId.shortId()}")
    }

    /**
     * Handles an opaque transit [PacketType.TEXT_MESSAGE] for a third-party destination when
     * no live route exists immediately and the user explicitly enabled Relay Mode + Store-and-Forward.
     */
    private suspend fun handleTransitStoreAndForward(packet: WirePacket) {
        val settings = settingsRepository.settings.value
        if (!settings.relayModeEnabled || !settings.relayStoreAndForwardEnabled) return

        val decremented = HopGuard.decrementOrDrop(packet, localNodeId) ?: return
        val opaqueHeader = runCatching { MessageCrypto.peekOpaqueHeader(packet.payload) }.getOrNull() ?: return
        val now = clockMs()
        if (opaqueHeader.expiresAtEpochMs <= now) {
            store.recordCounters(expiredDelta = 1L)
            return
        }

        // If a direct link to destination is already live, RelayEngine forwards immediately;
        // only spool when destination is not currently reachable!
        val nextHop = resolveNextHop(packet.header.destination)
        if (nextHop != null) return

        val retentionLimitMs = now + (settings.relayMessageRetentionMinutes.toLong() * 60_000L)
        val effectiveExpiry = minOf(opaqueHeader.expiresAtEpochMs, retentionLimitMs)

        val stored = store.storeRelayEnvelope(
            RelaySpoolEnvelope(
                messageIdHex = opaqueHeader.messageIdHex,
                originNodeIdHex = MessagingConstants.nodeIdToHex(packet.header.origin),
                destinationNodeIdHex = MessagingConstants.nodeIdToHex(packet.header.destination),
                encryptedPayload = packet.payload,
                wireSequenceNumber = packet.header.sequenceNumber,
                ttl = decremented.header.ttl,
                storedAtEpochMs = now,
                expiresAtEpochMs = effectiveExpiry,
            ),
        )
        if (stored) {
            logger.d(
                TAG,
                "Spooled opaque E2EE envelope id=${opaqueHeader.messageIdHex.take(8)} for ${packet.header.destination.shortId()} (ttl=${decremented.header.ttl})",
            )
        }
    }

    private suspend fun attemptSendQueuedItem(item: QueuedOutboundMessage): Boolean {
        val now = clockMs()
        if (item.expiresAtEpochMs <= now) {
            store.removeOutbound(item.messageIdHex)
            store.updateMessageStatus(item.messageIdHex, MessageDeliveryStatus.FAILED, lastError = "Message expiré")
            store.recordCounters(expiredDelta = 1L)
            return false
        }

        val destNodeId = runCatching { NodeId.fromHex(item.destinationNodeIdHex) }.getOrNull() ?: return false
        val nextHop = resolveNextHop(destNodeId)
        if (nextHop == null) {
            // Peer offline / unreachable: keep PENDING in queue with controlled backoff
            val nextAttempts = item.attemptCount + 1
            if (nextAttempts >= MessagingConstants.MAX_RETRY_ATTEMPTS) {
                store.updateMessageStatus(
                    item.messageIdHex,
                    MessageDeliveryStatus.PENDING,
                    retryCount = nextAttempts,
                    lastError = "Destinataire hors ligne — en attente de reconnexion RFCOMM",
                )
            }
            val backoff = computeBackoffMs(nextAttempts)
            store.updateOutboundAttempt(item.messageIdHex, nextAttempts, now + backoff)
            return false
        }

        store.updateMessageStatus(item.messageIdHex, MessageDeliveryStatus.SENDING)
        val packet = WirePacket.create(
            type = PacketType.TEXT_MESSAGE,
            origin = localNodeId,
            destination = destNodeId,
            sequenceNumber = item.wireSequenceNumber,
            payload = item.encryptedPayload,
            ttl = ProtocolConstants.DEFAULT_TTL_HOPS,
            flags = (PacketFlags.ENCRYPTED.toInt() or PacketFlags.ACK_REQUESTED.toInt()).toByte(),
        )
        val res = connectionManager.sendToNeighbor(nextHop, packet)
        return if (res.isSuccess) {
            store.updateMessageStatus(item.messageIdHex, MessageDeliveryStatus.SENT_TO_TRANSPORT, retryCount = item.attemptCount + 1, lastError = null)
            // Keep in retry queue with longer backoff until signed DELIVERED ACK arrives
            val nextAttempts = item.attemptCount + 1
            store.updateOutboundAttempt(item.messageIdHex, nextAttempts, now + computeBackoffMs(nextAttempts + 1))
            store.recordCounters(sentDelta = 1L)
            true
        } else {
            val nextAttempts = item.attemptCount + 1
            val errMsg = res.exceptionOrNull()?.message ?: "Échec d'écriture RFCOMM"
            val nextStatus = if (nextAttempts >= MessagingConstants.MAX_RETRY_ATTEMPTS) {
                store.removeOutbound(item.messageIdHex)
                MessageDeliveryStatus.FAILED
            } else {
                store.updateOutboundAttempt(item.messageIdHex, nextAttempts, now + computeBackoffMs(nextAttempts))
                MessageDeliveryStatus.PENDING
            }
            store.updateMessageStatus(item.messageIdHex, nextStatus, retryCount = nextAttempts, lastError = errMsg)
            store.recordCounters(lastError = errMsg)
            false
        }
    }

    private fun sendSignedKeyExchangeTo(peerNodeId: NodeId) {
        val displayName = settingsRepository.settings.value.displayName
        val payload = MessageCrypto.encodeSignedKeyExchange(
            localIdentity = securityManager.localIdentity,
            displayName = displayName,
            timestampEpochMs = clockMs(),
        )
        val packet = WirePacket.create(
            type = PacketType.MESSAGE_KEY_EXCHANGE,
            origin = localNodeId,
            destination = peerNodeId,
            sequenceNumber = sequenceGen.getAndIncrement(),
            payload = payload,
            ttl = 1,
            flags = PacketFlags.NONE,
        )
        connectionManager.sendToNeighbor(peerNodeId, packet)
    }

    private fun sendSignedAck(destinationNodeId: NodeId, kind: MessageAckKind, messageIdHex: String) {
        val nextHop = resolveNextHop(destinationNodeId) ?: return
        val payload = MessageCrypto.encodeSignedAck(
            localIdentity = securityManager.localIdentity,
            destinationNodeId = destinationNodeId,
            kind = kind,
            messageIdHex = messageIdHex,
            ackTimestampEpochMs = clockMs(),
        )
        val packet = WirePacket.create(
            type = PacketType.MESSAGE_ACK,
            origin = localNodeId,
            destination = destinationNodeId,
            sequenceNumber = sequenceGen.getAndIncrement(),
            payload = payload,
            ttl = ProtocolConstants.DEFAULT_TTL_HOPS,
            flags = PacketFlags.NONE,
        )
        connectionManager.sendToNeighbor(nextHop, packet)
    }

    private fun isDirectlyConnected(nodeId: NodeId): Boolean =
        connectionManager.state.value.connectedPeers.containsKey(nodeId)

    private fun resolveNextHop(destination: NodeId): NodeId? {
        if (isDirectlyConnected(destination)) return destination
        val nextHop = meshRouter.selectNextHop(destination)
        if (nextHop != null && isDirectlyConnected(nextHop)) {
            return nextHop
        }
        return null
    }

    private fun computeBackoffMs(attempt: Int): Long {
        val shift = (attempt - 1).coerceIn(0, 5)
        return (MessagingConstants.BASE_RETRY_BACKOFF_MS shl shift).coerceAtMost(MessagingConstants.MAX_RETRY_BACKOFF_MS)
    }

    override fun close() {
        scope.cancel()
        store.close()
    }

    companion object {
        private const val TAG = "MessagingEngine"
        private const val MAINTENANCE_INTERVAL_MS = 5_000L
        private const val VOICE_COEXISTENCE_PACING_MS = 35L
    }
}
