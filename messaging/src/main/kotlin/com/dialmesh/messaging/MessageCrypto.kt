package com.dialmesh.messaging

import com.dialmesh.protocol.NodeId
import com.dialmesh.protocol.ProtocolConstants
import com.dialmesh.security.CryptoPrimitives
import com.dialmesh.security.LocalIdentity
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.GeneralSecurityException

/**
 * Decrypted and cryptographically verified inbound text message.
 */
data class DecryptedTextMessage(
    val messageIdHex: String,
    val senderNodeId: NodeId,
    val senderSigningPublicKey: ByteArray,
    val sentAtEpochMs: Long,
    val expiresAtEpochMs: Long,
    val plaintext: String,
)

/**
 * Unencrypted outer metadata peeked from a [com.dialmesh.protocol.PacketType.TEXT_MESSAGE] payload
 * so an opt-in store-and-forward relay can enforce deduplication and TTL expiry WITHOUT EVER
 * decrypting or reading the ciphertext.
 */
data class OpaqueEnvelopeHeader(
    val version: Byte,
    val messageIdHex: String,
    val sentAtEpochMs: Long,
    val expiresAtEpochMs: Long,
)

/**
 * Cryptographically verified delivery or read receipt (`MESSAGE_ACK`).
 */
data class VerifiedMessageAck(
    val kind: MessageAckKind,
    val messageIdHex: String,
    val senderNodeId: NodeId,
    val senderSigningPublicKey: ByteArray,
    val ackTimestampEpochMs: Long,
)

/**
 * Cryptographically verified public key bundle (`MESSAGE_KEY_EXCHANGE`) enabling asynchronous E2EE
 * messaging with a peer. Contains ONLY public keys (`Ed25519` + static `X25519`) and an `Ed25519`
 * self-signature — NEVER private keys.
 */
data class VerifiedKeyExchangeBundle(
    val nodeId: NodeId,
    val signingPublicKey: ByteArray,
    val staticDhPublicKey: ByteArray,
    val displayName: String,
    val timestampEpochMs: Long,
)

/**
 * Standard, non-proprietary End-to-End Message Cryptography for DialMesh 3.1.
 *
 * Uses exclusively the audited primitives in `:security` ([CryptoPrimitives] + [LocalIdentity]):
 * - Key agreement: Ephemeral-Static RFC 7748 **X25519**
 * - Key derivation: RFC 5869 **HKDF-SHA256** bound to `(messageId, senderNodeId, recipientNodeId)`
 * - Authenticated encryption: RFC 8439 **ChaCha20-Poly1305** with 96-bit random nonce and 97-byte AAD
 * - Sender authentication: RFC 8032 **Ed25519** signature over the full domain-separated transcript
 *
 * Plaintext message content is NEVER logged anywhere.
 */
object MessageCrypto {

    private const val ENVELOPE_VERSION: Byte = 1
    private const val ACK_VERSION: Byte = 1
    private const val KEY_EXCHANGE_VERSION: Byte = 1

    private const val MESSAGE_ID_BYTES = 16
    private const val ENVELOPE_FIXED_HEADER_BYTES =
        1 + // version
            1 + // flags
            MESSAGE_ID_BYTES + // messageId
            8 + // sentAtEpochMs
            8 + // expiresAtEpochMs
            CryptoPrimitives.ED25519_PUBLIC_KEY_BYTES + // senderSigningPub (32)
            CryptoPrimitives.X25519_PUBLIC_KEY_BYTES + // senderEphemeralDhPub (32)
            CryptoPrimitives.AEAD_NONCE_BYTES + // nonce (12)
            CryptoPrimitives.ED25519_SIGNATURE_BYTES + // signature (64)
            2 // ciphertextLength (uint16)
    // Total fixed overhead = 176 bytes; leaves up to 1872 bytes inside MAX_PAYLOAD_BYTES (2048 B).

    private const val ACK_TOTAL_BYTES =
        1 + 1 + MESSAGE_ID_BYTES + 8 + CryptoPrimitives.ED25519_PUBLIC_KEY_BYTES + CryptoPrimitives.ED25519_SIGNATURE_BYTES
    // 122 bytes

    private val HKDF_INFO_MSG = "DialMesh-Msg-v1-ChaCha20Poly1305".toByteArray(StandardCharsets.UTF_8)
    private val SIG_DOMAIN_MSG = "DialMesh-Msg-Sig-v1".toByteArray(StandardCharsets.UTF_8)
    private val SIG_DOMAIN_ACK = "DialMesh-Ack-Sig-v1".toByteArray(StandardCharsets.UTF_8)
    private val SIG_DOMAIN_KEY_EXCHANGE = "DialMesh-KeyEx-Sig-v1".toByteArray(StandardCharsets.UTF_8)

    fun generateMessageIdBytes(): ByteArray = CryptoPrimitives.randomBytes(MESSAGE_ID_BYTES)

    fun bytesToHex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (b in bytes) {
            append(HEX_DIGITS[(b.toInt() ushr 4) and 0x0F])
            append(HEX_DIGITS[b.toInt() and 0x0F])
        }
    }

    fun hexToBytes(hex: String, expectedLength: Int): ByteArray {
        val clean = hex.trim()
        require(clean.length == expectedLength * 2) {
            "Expected ${expectedLength * 2} hex chars, got ${clean.length}"
        }
        return ByteArray(expectedLength) { idx ->
            val hi = Character.digit(clean[idx * 2], 16)
            val lo = Character.digit(clean[idx * 2 + 1], 16)
            require(hi >= 0 && lo >= 0) { "Invalid hex character in identifier" }
            ((hi shl 4) or lo).toByte()
        }
    }

    /**
     * Encrypts and signs [plaintext] from [senderIdentity] to [recipientNodeId] using
     * [recipientStaticDhPublicKey], producing a wire-ready opaque payload `<= ProtocolConstants.MAX_PAYLOAD_BYTES`.
     */
    fun encryptEnvelope(
        senderIdentity: LocalIdentity,
        recipientNodeId: NodeId,
        recipientStaticDhPublicKey: ByteArray,
        plaintext: String,
        messageIdBytes: ByteArray = generateMessageIdBytes(),
        sentAtEpochMs: Long = System.currentTimeMillis(),
        expiresAtEpochMs: Long = sentAtEpochMs + MessagingConstants.DEFAULT_MESSAGE_TTL_MS,
    ): ByteArray {
        require(messageIdBytes.size == MESSAGE_ID_BYTES) { "messageId must be $MESSAGE_ID_BYTES bytes" }
        require(recipientStaticDhPublicKey.size == CryptoPrimitives.X25519_PUBLIC_KEY_BYTES) {
            "Recipient X25519 public key must be 32 bytes"
        }
        require(expiresAtEpochMs > sentAtEpochMs) { "expiresAtEpochMs must be after sentAtEpochMs" }

        val plaintextBytes = plaintext.toByteArray(StandardCharsets.UTF_8)
        require(plaintextBytes.isNotEmpty()) { "Message text cannot be empty" }
        require(plaintextBytes.size <= MessagingConstants.MAX_TEXT_UTF8_BYTES) {
            "Message exceeds maximum ${MessagingConstants.MAX_TEXT_UTF8_BYTES} UTF-8 bytes"
        }

        val senderNodeBytes = senderIdentity.nodeIdBytes
        val senderSigningPub = senderIdentity.signingPublicKeyBytes
        val ephKeyPair = CryptoPrimitives.generateX25519KeyPair()
        val nonce = CryptoPrimitives.randomBytes(CryptoPrimitives.AEAD_NONCE_BYTES)
        var sharedSecret: ByteArray? = null
        var aeadKey: ByteArray? = null

        try {
            sharedSecret = CryptoPrimitives.x25519SharedSecret(
                ephKeyPair.privateKeyBytes,
                recipientStaticDhPublicKey,
            )
            val salt = concat(messageIdBytes, senderNodeBytes, recipientNodeId.bytes)
            aeadKey = CryptoPrimitives.hkdfSha256(
                ikm = sharedSecret,
                salt = salt,
                info = HKDF_INFO_MSG,
                outputLength = CryptoPrimitives.AEAD_KEY_BYTES,
            )

            val aad = buildMessageAad(
                version = ENVELOPE_VERSION,
                messageIdBytes = messageIdBytes,
                senderNodeBytes = senderNodeBytes,
                recipientNodeBytes = recipientNodeId.bytes,
                sentAtEpochMs = sentAtEpochMs,
                expiresAtEpochMs = expiresAtEpochMs,
                ephemeralPublicKey = ephKeyPair.publicKeyBytes,
            )

            val ciphertext = CryptoPrimitives.aeadEncrypt(
                key = aeadKey,
                nonce12 = nonce,
                plaintext = plaintextBytes,
                aad = aad,
                suite = CryptoPrimitives.AeadCipherSuite.CHACHA20_POLY1305,
            )

            val totalBytes = ENVELOPE_FIXED_HEADER_BYTES + ciphertext.size
            require(totalBytes <= ProtocolConstants.MAX_PAYLOAD_BYTES) {
                "Encrypted envelope ($totalBytes B) exceeds MAX_PAYLOAD_BYTES (${ProtocolConstants.MAX_PAYLOAD_BYTES} B)"
            }

            val sigTranscript = CryptoPrimitives.sha256(SIG_DOMAIN_MSG, aad, nonce, ciphertext)
            val signature = senderIdentity.sign(sigTranscript)

            val out = ByteBuffer.allocate(totalBytes).order(ByteOrder.BIG_ENDIAN)
            out.put(ENVELOPE_VERSION)
            out.put(0.toByte()) // flags reserved
            out.put(messageIdBytes)
            out.putLong(sentAtEpochMs)
            out.putLong(expiresAtEpochMs)
            out.put(senderSigningPub)
            out.put(ephKeyPair.publicKeyBytes)
            out.put(nonce)
            out.put(signature)
            out.putShort(ciphertext.size.toShort())
            out.put(ciphertext)
            return out.array()
        } finally {
            ephKeyPair.destroy()
            CryptoPrimitives.zeroize(sharedSecret, aeadKey, plaintextBytes)
        }
    }

    /**
     * Reads ONLY the unencrypted outer metadata (`messageId`, `sentAt`, `expiresAt`) from an opaque
     * envelope so a store-and-forward relay can deduplicate and expire packets without decrypting.
     */
    fun peekOpaqueHeader(payload: ByteArray): OpaqueEnvelopeHeader {
        if (payload.size < ENVELOPE_FIXED_HEADER_BYTES + CryptoPrimitives.AEAD_TAG_BYTES) {
            throw SecurityException("Message envelope truncated (${payload.size} B)")
        }
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN)
        val version = buf.get()
        if (version != ENVELOPE_VERSION) {
            throw SecurityException("Unsupported message envelope version: $version")
        }
        buf.get() // flags
        val msgId = ByteArray(MESSAGE_ID_BYTES).also { buf.get(it) }
        val sentAt = buf.long
        val expiresAt = buf.long
        return OpaqueEnvelopeHeader(
            version = version,
            messageIdHex = bytesToHex(msgId),
            sentAtEpochMs = sentAt,
            expiresAtEpochMs = expiresAt,
        )
    }

    /**
     * Authenticates and decrypts an inbound [payload] addressed to [recipientIdentity].
     *
     * Verification order (fail-closed):
     * 1. Frame structure & version check.
     * 2. Constant-time NodeId binding (`SHA-256(senderSigningPub)[0..15] == claimedOrigin`).
     * 3. Ed25519 signature verification BEFORE decryption.
     * 4. Expiration check (`nowEpochMs <= expiresAtEpochMs`).
     * 5. X25519 + HKDF-SHA256 + ChaCha20-Poly1305 AEAD decryption with AAD verification.
     */
    fun decryptEnvelope(
        recipientIdentity: LocalIdentity,
        claimedOrigin: NodeId,
        claimedDestination: NodeId,
        payload: ByteArray,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): DecryptedTextMessage {
        if (payload.size < ENVELOPE_FIXED_HEADER_BYTES + CryptoPrimitives.AEAD_TAG_BYTES) {
            throw SecurityException("Message envelope truncated (${payload.size} B)")
        }
        if (!CryptoPrimitives.constantTimeEquals(claimedDestination.bytes, recipientIdentity.nodeIdBytes)) {
            throw SecurityException("Message destination does not match local identity")
        }

        val buf = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN)
        val version = buf.get()
        if (version != ENVELOPE_VERSION) {
            throw SecurityException("Unsupported message envelope version: $version")
        }
        buf.get() // flags reserved
        val messageIdBytes = ByteArray(MESSAGE_ID_BYTES).also { buf.get(it) }
        val sentAtEpochMs = buf.long
        val expiresAtEpochMs = buf.long
        val senderSigningPub = ByteArray(CryptoPrimitives.ED25519_PUBLIC_KEY_BYTES).also { buf.get(it) }
        val senderEphPub = ByteArray(CryptoPrimitives.X25519_PUBLIC_KEY_BYTES).also { buf.get(it) }
        val nonce = ByteArray(CryptoPrimitives.AEAD_NONCE_BYTES).also { buf.get(it) }
        val signature = ByteArray(CryptoPrimitives.ED25519_SIGNATURE_BYTES).also { buf.get(it) }
        val ctLen = buf.short.toInt() and 0xFFFF
        if (ctLen < CryptoPrimitives.AEAD_TAG_BYTES || buf.remaining() != ctLen) {
            throw SecurityException("Invalid ciphertext length in envelope: $ctLen (remaining=${buf.remaining()})")
        }
        val ciphertext = ByteArray(ctLen).also { buf.get(it) }

        if (!CryptoPrimitives.verifyNodeIdBinding(claimedOrigin.bytes, senderSigningPub)) {
            throw SecurityException("Sender NodeId does not match Ed25519 public key")
        }

        val aad = buildMessageAad(
            version = version,
            messageIdBytes = messageIdBytes,
            senderNodeBytes = claimedOrigin.bytes,
            recipientNodeBytes = recipientIdentity.nodeIdBytes,
            sentAtEpochMs = sentAtEpochMs,
            expiresAtEpochMs = expiresAtEpochMs,
            ephemeralPublicKey = senderEphPub,
        )

        val sigTranscript = CryptoPrimitives.sha256(SIG_DOMAIN_MSG, aad, nonce, ciphertext)
        if (!CryptoPrimitives.ed25519Verify(senderSigningPub, sigTranscript, signature)) {
            throw SecurityException("Invalid Ed25519 signature on message envelope")
        }

        if (nowEpochMs > expiresAtEpochMs) {
            throw MessageExpiredException("Message envelope expired at $expiresAtEpochMs (now=$nowEpochMs)")
        }

        var sharedSecret: ByteArray? = null
        var aeadKey: ByteArray? = null
        var plaintextBytes: ByteArray? = null
        try {
            sharedSecret = recipientIdentity.computeStaticDhSharedSecret(senderEphPub)
            val salt = concat(messageIdBytes, claimedOrigin.bytes, recipientIdentity.nodeIdBytes)
            aeadKey = CryptoPrimitives.hkdfSha256(
                ikm = sharedSecret,
                salt = salt,
                info = HKDF_INFO_MSG,
                outputLength = CryptoPrimitives.AEAD_KEY_BYTES,
            )
            plaintextBytes = try {
                CryptoPrimitives.aeadDecrypt(
                    key = aeadKey,
                    nonce12 = nonce,
                    ciphertextWithTag = ciphertext,
                    aad = aad,
                    suite = CryptoPrimitives.AeadCipherSuite.CHACHA20_POLY1305,
                )
            } catch (err: GeneralSecurityException) {
                throw SecurityException("AEAD authentication/decryption failed on message envelope", err)
            }
            return DecryptedTextMessage(
                messageIdHex = bytesToHex(messageIdBytes),
                senderNodeId = claimedOrigin,
                senderSigningPublicKey = senderSigningPub,
                sentAtEpochMs = sentAtEpochMs,
                expiresAtEpochMs = expiresAtEpochMs,
                plaintext = String(plaintextBytes, StandardCharsets.UTF_8),
            )
        } finally {
            CryptoPrimitives.zeroize(sharedSecret, aeadKey, plaintextBytes)
        }
    }

    /** Encodes an Ed25519-signed delivery or read receipt (`MESSAGE_ACK`). */
    fun encodeSignedAck(
        localIdentity: LocalIdentity,
        destinationNodeId: NodeId,
        kind: MessageAckKind,
        messageIdHex: String,
        ackTimestampEpochMs: Long = System.currentTimeMillis(),
    ): ByteArray {
        val msgIdBytes = hexToBytes(messageIdHex, MESSAGE_ID_BYTES)
        val pubKey = localIdentity.signingPublicKeyBytes
        val transcript = buildAckTranscript(
            version = ACK_VERSION,
            kind = kind,
            messageIdBytes = msgIdBytes,
            originNodeBytes = localIdentity.nodeIdBytes,
            destinationNodeBytes = destinationNodeId.bytes,
            ackTimestampEpochMs = ackTimestampEpochMs,
            signingPublicKey = pubKey,
        )
        val sig = localIdentity.sign(transcript)

        val buf = ByteBuffer.allocate(ACK_TOTAL_BYTES).order(ByteOrder.BIG_ENDIAN)
        buf.put(ACK_VERSION)
        buf.put(kind.wireCode)
        buf.put(msgIdBytes)
        buf.putLong(ackTimestampEpochMs)
        buf.put(pubKey)
        buf.put(sig)
        return buf.array()
    }

    /** Decodes and verifies an Ed25519-signed delivery or read receipt (`MESSAGE_ACK`). */
    fun verifySignedAck(
        claimedOrigin: NodeId,
        claimedDestination: NodeId,
        payload: ByteArray,
    ): VerifiedMessageAck {
        if (payload.size != ACK_TOTAL_BYTES) {
            throw SecurityException("Invalid MESSAGE_ACK size: ${payload.size}")
        }
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN)
        val version = buf.get()
        if (version != ACK_VERSION) {
            throw SecurityException("Unsupported MESSAGE_ACK version: $version")
        }
        val kind = MessageAckKind.fromWireCode(buf.get())
            ?: throw SecurityException("Unknown MESSAGE_ACK kind")
        val msgIdBytes = ByteArray(MESSAGE_ID_BYTES).also { buf.get(it) }
        val ackTs = buf.long
        val pubKey = ByteArray(CryptoPrimitives.ED25519_PUBLIC_KEY_BYTES).also { buf.get(it) }
        val sig = ByteArray(CryptoPrimitives.ED25519_SIGNATURE_BYTES).also { buf.get(it) }

        if (!CryptoPrimitives.verifyNodeIdBinding(claimedOrigin.bytes, pubKey)) {
            throw SecurityException("MESSAGE_ACK origin NodeId does not match public key")
        }
        val transcript = buildAckTranscript(
            version = version,
            kind = kind,
            messageIdBytes = msgIdBytes,
            originNodeBytes = claimedOrigin.bytes,
            destinationNodeBytes = claimedDestination.bytes,
            ackTimestampEpochMs = ackTs,
            signingPublicKey = pubKey,
        )
        if (!CryptoPrimitives.ed25519Verify(pubKey, transcript, sig)) {
            throw SecurityException("Invalid Ed25519 signature on MESSAGE_ACK")
        }
        return VerifiedMessageAck(
            kind = kind,
            messageIdHex = bytesToHex(msgIdBytes),
            senderNodeId = claimedOrigin,
            senderSigningPublicKey = pubKey,
            ackTimestampEpochMs = ackTs,
        )
    }

    /**
     * Encodes an Ed25519-signed public key bundle (`MESSAGE_KEY_EXCHANGE`) containing ONLY
     * public keys (`Ed25519` + static `X25519`) and display name.
     */
    fun encodeSignedKeyExchange(
        localIdentity: LocalIdentity,
        displayName: String,
        timestampEpochMs: Long = System.currentTimeMillis(),
    ): ByteArray {
        val cleanNameBytes = displayName.trim().take(32).toByteArray(StandardCharsets.UTF_8)
        val signPub = localIdentity.signingPublicKeyBytes
        val dhPub = localIdentity.staticDhPublicKeyBytes
        val transcript = buildKeyExchangeTranscript(
            version = KEY_EXCHANGE_VERSION,
            nodeIdBytes = localIdentity.nodeIdBytes,
            signPub = signPub,
            dhPub = dhPub,
            timestampEpochMs = timestampEpochMs,
            displayNameBytes = cleanNameBytes,
        )
        val sig = localIdentity.sign(transcript)

        val total = 1 + 8 + 32 + 32 + 1 + cleanNameBytes.size + 64
        val buf = ByteBuffer.allocate(total).order(ByteOrder.BIG_ENDIAN)
        buf.put(KEY_EXCHANGE_VERSION)
        buf.putLong(timestampEpochMs)
        buf.put(signPub)
        buf.put(dhPub)
        buf.put(cleanNameBytes.size.toByte())
        buf.put(cleanNameBytes)
        buf.put(sig)
        return buf.array()
    }

    /** Verifies an inbound signed public key bundle (`MESSAGE_KEY_EXCHANGE`). */
    fun verifySignedKeyExchange(
        claimedOrigin: NodeId,
        payload: ByteArray,
    ): VerifiedKeyExchangeBundle {
        val minSize = 1 + 8 + 32 + 32 + 1 + 64
        if (payload.size < minSize) {
            throw SecurityException("MESSAGE_KEY_EXCHANGE truncated (${payload.size} B)")
        }
        val buf = ByteBuffer.wrap(payload).order(ByteOrder.BIG_ENDIAN)
        val version = buf.get()
        if (version != KEY_EXCHANGE_VERSION) {
            throw SecurityException("Unsupported MESSAGE_KEY_EXCHANGE version: $version")
        }
        val ts = buf.long
        val signPub = ByteArray(32).also { buf.get(it) }
        val dhPub = ByteArray(32).also { buf.get(it) }
        val nameLen = buf.get().toInt() and 0xFF
        if (nameLen > 96 || buf.remaining() != nameLen + 64) {
            throw SecurityException("Malformed MESSAGE_KEY_EXCHANGE name length: $nameLen")
        }
        val nameBytes = ByteArray(nameLen).also { buf.get(it) }
        val sig = ByteArray(64).also { buf.get(it) }

        if (!CryptoPrimitives.verifyNodeIdBinding(claimedOrigin.bytes, signPub)) {
            throw SecurityException("MESSAGE_KEY_EXCHANGE NodeId binding mismatch")
        }
        val transcript = buildKeyExchangeTranscript(
            version = version,
            nodeIdBytes = claimedOrigin.bytes,
            signPub = signPub,
            dhPub = dhPub,
            timestampEpochMs = ts,
            displayNameBytes = nameBytes,
        )
        if (!CryptoPrimitives.ed25519Verify(signPub, transcript, sig)) {
            throw SecurityException("Invalid Ed25519 signature on MESSAGE_KEY_EXCHANGE")
        }
        return VerifiedKeyExchangeBundle(
            nodeId = claimedOrigin,
            signingPublicKey = signPub,
            staticDhPublicKey = dhPub,
            displayName = String(nameBytes, StandardCharsets.UTF_8).trim(),
            timestampEpochMs = ts,
        )
    }

    private fun buildMessageAad(
        version: Byte,
        messageIdBytes: ByteArray,
        senderNodeBytes: ByteArray,
        recipientNodeBytes: ByteArray,
        sentAtEpochMs: Long,
        expiresAtEpochMs: Long,
        ephemeralPublicKey: ByteArray,
    ): ByteArray {
        val buf = ByteBuffer.allocate(1 + 16 + 16 + 16 + 8 + 8 + 32).order(ByteOrder.BIG_ENDIAN)
        buf.put(version)
        buf.put(messageIdBytes)
        buf.put(senderNodeBytes)
        buf.put(recipientNodeBytes)
        buf.putLong(sentAtEpochMs)
        buf.putLong(expiresAtEpochMs)
        buf.put(ephemeralPublicKey)
        return buf.array()
    }

    private fun buildAckTranscript(
        version: Byte,
        kind: MessageAckKind,
        messageIdBytes: ByteArray,
        originNodeBytes: ByteArray,
        destinationNodeBytes: ByteArray,
        ackTimestampEpochMs: Long,
        signingPublicKey: ByteArray,
    ): ByteArray {
        val header = ByteBuffer.allocate(1 + 1 + 16 + 16 + 16 + 8).order(ByteOrder.BIG_ENDIAN)
            .put(version)
            .put(kind.wireCode)
            .put(messageIdBytes)
            .put(originNodeBytes)
            .put(destinationNodeBytes)
            .putLong(ackTimestampEpochMs)
            .array()
        return CryptoPrimitives.sha256(SIG_DOMAIN_ACK, header, signingPublicKey)
    }

    private fun buildKeyExchangeTranscript(
        version: Byte,
        nodeIdBytes: ByteArray,
        signPub: ByteArray,
        dhPub: ByteArray,
        timestampEpochMs: Long,
        displayNameBytes: ByteArray,
    ): ByteArray {
        val meta = ByteBuffer.allocate(1 + 8).order(ByteOrder.BIG_ENDIAN)
            .put(version)
            .putLong(timestampEpochMs)
            .array()
        return CryptoPrimitives.sha256(SIG_DOMAIN_KEY_EXCHANGE, meta, nodeIdBytes, signPub, dhPub, displayNameBytes)
    }

    private fun concat(vararg parts: ByteArray): ByteArray {
        val total = parts.sumOf { it.size }
        val out = ByteArray(total)
        var offset = 0
        for (p in parts) {
            System.arraycopy(p, 0, out, offset, p.size)
            offset += p.size
        }
        return out
    }

    private const val HEX_DIGITS = "0123456789abcdef"
}

class MessageExpiredException(message: String) : SecurityException(message)
