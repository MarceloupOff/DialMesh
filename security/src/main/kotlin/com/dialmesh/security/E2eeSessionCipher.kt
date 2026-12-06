package com.dialmesh.security

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Header routing context bound into every E2EE packet's Associated Authenticated Data (AAD).
 *
 * Binding `(protocolVersion, packetTypeCode, sessionIdBytes, originNodeIdBytes, destinationNodeIdBytes, sequenceNumber)`
 * into the AEAD tag guarantees that an intermediate multi-hop relay (Phone B):
 * - CAN inspect outer unencrypted routing headers (`destination`, `ttl`) to forward packets,
 * - CANNOT read or modify encrypted voice Opus frames or call control signaling,
 * - CANNOT spoof `originNodeId`, redirect `destinationNodeId`, swap `packetTypeCode`, cross-inject into
 *   another `sessionId`, or alter `sequenceNumber` without AEAD tag verification immediately failing at Phone C!
 */
data class PacketAadContext(
    val protocolVersion: Byte,
    val packetTypeCode: Byte,
    val sessionIdBytes: ByteArray,
    val originNodeIdBytes: ByteArray,
    val destinationNodeIdBytes: ByteArray,
    val sequenceNumber: Long,
) {
    init {
        require(sessionIdBytes.size == SESSION_ID_BYTES) {
            "sessionIdBytes must be $SESSION_ID_BYTES bytes, got ${sessionIdBytes.size}"
        }
        require(originNodeIdBytes.size == CryptoPrimitives.NODE_ID_BYTES) {
            "originNodeIdBytes must be ${CryptoPrimitives.NODE_ID_BYTES} bytes"
        }
        require(destinationNodeIdBytes.size == CryptoPrimitives.NODE_ID_BYTES) {
            "destinationNodeIdBytes must be ${CryptoPrimitives.NODE_ID_BYTES} bytes"
        }
        require(sequenceNumber >= 0L) {
            "sequenceNumber must be non-negative: $sequenceNumber"
        }
    }

    /**
     * Canonical 58-byte deterministic binary AAD representation matching `PacketHeader.toAadBytes()` in `:protocol`:
     * `(protocolVersion: 1B, packetTypeCode: 1B, sessionId: 16B, originNodeId: 16B, destinationNodeId: 16B, sequenceNumber: 8B)`.
     * Intentionally omits hop-mutable fields (`ttl` and `FLAG_RELAYED`) so multi-hop relays can forward
     * packets without breaking endpoint AEAD tag verification.
     */
    fun toCanonicalBytes(): ByteArray {
        val buf = ByteBuffer.allocate(CANONICAL_AAD_BYTES).order(ByteOrder.BIG_ENDIAN)
        buf.put(protocolVersion)
        buf.put(packetTypeCode)
        buf.put(sessionIdBytes)
        buf.put(originNodeIdBytes)
        buf.put(destinationNodeIdBytes)
        buf.putLong(sequenceNumber)
        return buf.array()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PacketAadContext) return false
        return protocolVersion == other.protocolVersion &&
            packetTypeCode == other.packetTypeCode &&
            sessionIdBytes.contentEquals(other.sessionIdBytes) &&
            originNodeIdBytes.contentEquals(other.originNodeIdBytes) &&
            destinationNodeIdBytes.contentEquals(other.destinationNodeIdBytes) &&
            sequenceNumber == other.sequenceNumber
    }

    override fun hashCode(): Int {
        var result = protocolVersion.toInt()
        result = 31 * result + packetTypeCode
        result = 31 * result + sessionIdBytes.contentHashCode()
        result = 31 * result + originNodeIdBytes.contentHashCode()
        result = 31 * result + destinationNodeIdBytes.contentHashCode()
        result = 31 * result + sequenceNumber.hashCode()
        return result
    }

    companion object {
        const val SESSION_ID_BYTES = 16
        const val CANONICAL_AAD_BYTES = 1 + 1 + 16 + 16 + 16 + 8 // 58 bytes
    }
}

/**
 * Wire envelope for an E2EE-protected payload carried inside `WirePacket.payload`:
 * `[keyEpoch: Int32 BE (4 bytes)] || [AEAD Ciphertext + 128-bit Poly1305/GCM Auth Tag]`.
 *
 * The 96-bit AEAD nonce is NEVER transmitted redundantly if deterministic, and is reconstructed as
 * `(keyEpoch: 32-bit BE, header.sequenceNumber: 64-bit BE)`. Including the 4-byte `keyEpoch` prefix
 * lets the receiver seamlessly decrypt across symmetric HKDF key-rotation boundaries even when
 * packets arrive out-of-order!
 */
class E2eeSessionCipher(
    val sessionIdBytes: ByteArray,
    val localNodeIdBytes: ByteArray,
    val peerNodeIdBytes: ByteArray,
    val securityLevel: SecurityLevel,
    val safetyNumber: SafetyNumber,
    initialTxChainKey: ByteArray,
    initialRxChainKey: ByteArray,
    val cipherSuite: CryptoPrimitives.AeadCipherSuite = CryptoPrimitives.AeadCipherSuite.CHACHA20_POLY1305,
    val autoRekeyIntervalPackets: Long = DEFAULT_REKEY_INTERVAL_PACKETS,
    val previousEpochGracePackets: Long = DEFAULT_PREVIOUS_EPOCH_GRACE_PACKETS,
    val previousEpochGraceDurationMs: Long = DEFAULT_PREVIOUS_EPOCH_GRACE_MS,
    replayWindowSize: Int = ReplayWindow.DEFAULT_WINDOW_SIZE,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) : AutoCloseable {

    private class EpochKeyState(
        val epoch: Int,
        val chainKey: ByteArray,
        val aeadKey: ByteArray,
        val replayWindow: ReplayWindow,
    ) {
        var zeroized: Boolean = false
            private set

        fun destroySecrets() {
            zeroized = true
            CryptoPrimitives.zeroize(chainKey, aeadKey)
            replayWindow.reset()
        }
    }

    private val txLock = Any()
    private val rxLock = Any()
    private val replayWindowSizeInternal = replayWindowSize

    // Transmit ratchet state
    private var txEpoch: Int = 0
    private var txChainKey: ByteArray = initialTxChainKey.copyOf()
    private var txAeadKey: ByteArray = deriveTrafficKey(txChainKey, txEpoch)
    private var txNextSequence: Long = 0L
    private var txPacketsInCurrentEpoch: Long = 0L

    // Receive ratchet state (supports current rxEpoch, seamless advance to epoch+1, and bounded grace window for epoch-1)
    private var currentRxState: EpochKeyState
    private var previousRxState: EpochKeyState? = null
    private var previousEpochActivatedAtMs: Long = 0L
    private var packetsAcceptedInNewRxEpoch: Long = 0L

    @Volatile
    private var closed: Boolean = false

    init {
        require(sessionIdBytes.size == PacketAadContext.SESSION_ID_BYTES)
        require(localNodeIdBytes.size == CryptoPrimitives.NODE_ID_BYTES)
        require(peerNodeIdBytes.size == CryptoPrimitives.NODE_ID_BYTES)
        require(initialTxChainKey.size == CryptoPrimitives.AEAD_KEY_BYTES)
        require(initialRxChainKey.size == CryptoPrimitives.AEAD_KEY_BYTES)
        require(autoRekeyIntervalPackets > 0L) { "autoRekeyIntervalPackets must be > 0" }
        require(securityLevel != SecurityLevel.UNVERIFIED_REJECTED) {
            "Cannot construct active E2eeSessionCipher with UNVERIFIED_REJECTED level"
        }

        val rxCkCopy = initialRxChainKey.copyOf()
        currentRxState = EpochKeyState(
            epoch = 0,
            chainKey = rxCkCopy,
            aeadKey = deriveTrafficKey(rxCkCopy, 0),
            replayWindow = ReplayWindow(replayWindowSizeInternal),
        )
    }

    val currentTxEpoch: Int
        get() = synchronized(txLock) { txEpoch }

    val currentRxEpoch: Int
        get() = synchronized(rxLock) { currentRxState.epoch }

    val nextOutboundSequenceNumber: Long
        get() = synchronized(txLock) { txNextSequence }

    val hasRetainedPreviousRxEpochKey: Boolean
        get() = synchronized(rxLock) { previousRxState != null }

    val isClosed: Boolean
        get() = closed

    /**
     * Allocates the next monotonic 64-bit packet sequence number and encrypts [plaintext]
     * binding the routing header into AEAD AAD.
     *
     * Automatically triggers HKDF key ratcheting every [autoRekeyIntervalPackets] frames!
     */
    fun encryptNextPacket(
        protocolVersion: Byte,
        packetTypeCode: Byte,
        plaintext: ByteArray,
    ): EncryptedPacketOut = synchronized(txLock) {
        check(!closed) { "E2eeSessionCipher is closed" }

        if (txPacketsInCurrentEpoch >= autoRekeyIntervalPackets) {
            advanceTxEpochLocked()
        }

        val seq = txNextSequence
        txNextSequence = Math.addExact(txNextSequence, 1L)
        txPacketsInCurrentEpoch++

        val aadContext = PacketAadContext(
            protocolVersion = protocolVersion,
            packetTypeCode = packetTypeCode,
            sessionIdBytes = sessionIdBytes,
            originNodeIdBytes = localNodeIdBytes,
            destinationNodeIdBytes = peerNodeIdBytes,
            sequenceNumber = seq,
        )
        val payload = encryptWithExplicitSequenceLocked(aadContext, plaintext)
        EncryptedPacketOut(
            sequenceNumber = seq,
            keyEpoch = txEpoch,
            encryptedPayload = payload,
        )
    }

    /**
     * Encrypts [plaintext] using caller-supplied [aadContext] (must originate from `localNodeIdBytes`
     * to `peerNodeIdBytes` for this `sessionIdBytes` and use a strictly increasing sequence number).
     */
    fun encryptWithContext(
        aadContext: PacketAadContext,
        plaintext: ByteArray,
    ): ByteArray = synchronized(txLock) {
        check(!closed) { "E2eeSessionCipher is closed" }
        validateOutboundAad(aadContext)

        if (aadContext.sequenceNumber < txNextSequence) {
            throw SecurityException(
                "Nonce reuse prevention: sequence ${aadContext.sequenceNumber} < expected $txNextSequence",
            )
        }
        if (txPacketsInCurrentEpoch >= autoRekeyIntervalPackets) {
            advanceTxEpochLocked()
        }
        txNextSequence = Math.addExact(aadContext.sequenceNumber, 1L)
        txPacketsInCurrentEpoch++

        encryptWithExplicitSequenceLocked(aadContext, plaintext)
    }

    /**
     * Explicitly ratchets the outbound transmit chain key via `HKDF-SHA256(currentChainKey, "DialMesh-v1-Rekey")`
     * and securely zeroes the old outbound chain key & AEAD key immediately!
     */
    fun rekey(): Int = synchronized(txLock) {
        check(!closed) { "E2eeSessionCipher is closed" }
        advanceTxEpochLocked()
        txEpoch
    }

    /**
     * Verifies anti-replay eligibility, AAD header binding, and AEAD authentication tag, returning
     * the decrypted plaintext ONLY if every cryptographic check passes.
     *
     * Supports seamless receive key-ratchet rollover with a bounded previous-epoch grace window
     * for in-flight out-of-order packets before securely zeroing the previous epoch's key bytes!
     */
    fun decryptPacket(
        aadContext: PacketAadContext,
        encryptedPayload: ByteArray,
    ): ByteArray = synchronized(rxLock) {
        check(!closed) { "E2eeSessionCipher is closed" }
        validateInboundAad(aadContext)

        if (encryptedPayload.size < EPOCH_HEADER_BYTES + CryptoPrimitives.AEAD_TAG_BYTES) {
            throw SecurityException("Encrypted E2EE payload too short: ${encryptedPayload.size} bytes")
        }

        maybeExpirePreviousRxEpochLocked()

        val buf = ByteBuffer.wrap(encryptedPayload).order(ByteOrder.BIG_ENDIAN)
        val packetEpoch = buf.int
        if (packetEpoch < 0) {
            throw SecurityException("Negative key epoch in encrypted payload: $packetEpoch")
        }
        val ciphertextWithTag = ByteArray(buf.remaining()).also { buf.get(it) }

        val curEpoch = currentRxState.epoch
        return when {
            packetEpoch == curEpoch -> {
                val plain = verifyAndDecryptInEpoch(currentRxState, aadContext, ciphertextWithTag)
                if (previousRxState != null) {
                    packetsAcceptedInNewRxEpoch++
                    maybeExpirePreviousRxEpochLocked()
                }
                plain
            }

            packetEpoch == curEpoch - 1 -> {
                val prev = previousRxState
                    ?: throw SecurityException("Rejected expired/zeroized key epoch $packetEpoch (current=$curEpoch)")
                verifyAndDecryptInEpoch(prev, aadContext, ciphertextWithTag)
            }

            packetEpoch > curEpoch && (packetEpoch - curEpoch) <= MAX_EPOCH_SKIP -> {
                // Derive candidate future epoch state WITHOUT committing or zeroing current keys until AEAD verifies!
                // This prevents an unauthenticated attacker from forging packetEpoch = curEpoch + 1 to DoS our keys.
                var steps = packetEpoch - curEpoch
                var tempChainKey = currentRxState.chainKey.copyOf()
                var candidateEpoch = curEpoch
                try {
                    while (steps > 0) {
                        val nextCk = ratchetChainKey(tempChainKey, candidateEpoch + 1)
                        CryptoPrimitives.zeroize(tempChainKey)
                        tempChainKey = nextCk
                        candidateEpoch++
                        steps--
                    }
                    val candidateAeadKey = deriveTrafficKey(tempChainKey, candidateEpoch)
                    val candidateWindow = ReplayWindow(replayWindowSizeInternal)
                    val candidateState = EpochKeyState(
                        epoch = candidateEpoch,
                        chainKey = tempChainKey.copyOf(),
                        aeadKey = candidateAeadKey,
                        replayWindow = candidateWindow,
                    )

                    val plaintext = try {
                        verifyAndDecryptInEpoch(candidateState, aadContext, ciphertextWithTag)
                    } catch (e: Exception) {
                        candidateState.destroySecrets()
                        throw e
                    }

                    // AEAD verified! Commit epoch transition and retire old previousRxState.
                    previousRxState?.destroySecrets()
                    // Note: if peer skipped >1 epoch at once, currentRxState was curEpoch; only epoch-1 or curEpoch can be kept
                    if (packetEpoch == curEpoch + 1) {
                        // Zeroize currentRxState's chainKey (no longer needed to ratchet further), keep only its aeadKey for grace window
                        CryptoPrimitives.zeroize(currentRxState.chainKey)
                        previousRxState = currentRxState
                        previousEpochActivatedAtMs = clockMs()
                        packetsAcceptedInNewRxEpoch = 1L
                    } else {
                        currentRxState.destroySecrets()
                        previousRxState = null
                        packetsAcceptedInNewRxEpoch = 0L
                    }
                    currentRxState = candidateState
                    plaintext
                } finally {
                    CryptoPrimitives.zeroize(tempChainKey)
                }
            }

            else -> {
                throw SecurityException("Unacceptable key epoch $packetEpoch (current=$curEpoch)")
            }
        }
    }

    /** Forces immediate check & zeroization of any expired previous-epoch grace key. */
    fun purgeExpiredGraceKeys() = synchronized(rxLock) {
        maybeExpirePreviousRxEpochLocked()
    }

    override fun close() {
        closed = true
        synchronized(txLock) {
            CryptoPrimitives.zeroize(txChainKey, txAeadKey)
        }
        synchronized(rxLock) {
            currentRxState.destroySecrets()
            previousRxState?.destroySecrets()
            previousRxState = null
        }
    }

    private fun encryptWithExplicitSequenceLocked(
        aadContext: PacketAadContext,
        plaintext: ByteArray,
    ): ByteArray {
        val nonce = CryptoPrimitives.buildDeterministicNonce96(txEpoch, aadContext.sequenceNumber)
        val aadBytes = aadContext.toCanonicalBytes()
        val ciphertext = CryptoPrimitives.aeadEncrypt(
            key = txAeadKey,
            nonce12 = nonce,
            plaintext = plaintext,
            aad = aadBytes,
            suite = cipherSuite,
        )
        val out = ByteBuffer.allocate(EPOCH_HEADER_BYTES + ciphertext.size).order(ByteOrder.BIG_ENDIAN)
        out.putInt(txEpoch)
        out.put(ciphertext)
        return out.array()
    }

    private fun advanceTxEpochLocked() {
        val nextEpoch = Math.addExact(txEpoch, 1)
        val nextChainKey = ratchetChainKey(txChainKey, nextEpoch)
        val nextAeadKey = deriveTrafficKey(nextChainKey, nextEpoch)

        // Securely zeroize old transmit chain & traffic keys immediately
        CryptoPrimitives.zeroize(txChainKey, txAeadKey)

        txEpoch = nextEpoch
        txChainKey = nextChainKey
        txAeadKey = nextAeadKey
        txPacketsInCurrentEpoch = 0L
    }

    private fun verifyAndDecryptInEpoch(
        state: EpochKeyState,
        aadContext: PacketAadContext,
        ciphertextWithTag: ByteArray,
    ): ByteArray {
        // 1. Pre-check anti-replay window WITHOUT advancing it
        when (val replayCheck = state.replayWindow.canAccept(aadContext.sequenceNumber)) {
            is ReplayCheckResult.Acceptable -> Unit
            is ReplayCheckResult.DuplicateReplay ->
                throw SecurityException("Replay attack blocked: duplicate seq=${replayCheck.sequenceNumber}")
            is ReplayCheckResult.AncientSequence ->
                throw SecurityException(
                    "Replay attack blocked: ancient seq=${replayCheck.sequenceNumber} (highest=${replayCheck.highestSeq})",
                )
            ReplayCheckResult.InvalidNegativeSequence ->
                throw SecurityException("Invalid negative sequence=${aadContext.sequenceNumber}")
        }

        // 2. Verify AEAD authentication tag over (ciphertext, AAD)
        val nonce = CryptoPrimitives.buildDeterministicNonce96(state.epoch, aadContext.sequenceNumber)
        val aadBytes = aadContext.toCanonicalBytes()
        val plaintext = CryptoPrimitives.aeadDecrypt(
            key = state.aeadKey,
            nonce12 = nonce,
            ciphertextWithTag = ciphertextWithTag,
            aad = aadBytes,
            suite = cipherSuite,
        )

        // 3. Commit sequence to sliding window ONLY AFTER AEAD verification succeeded!
        state.replayWindow.commitVerified(aadContext.sequenceNumber)
        return plaintext
    }

    private fun maybeExpirePreviousRxEpochLocked() {
        val prev = previousRxState ?: return
        val ageMs = clockMs() - previousEpochActivatedAtMs
        if (packetsAcceptedInNewRxEpoch >= previousEpochGracePackets || ageMs >= previousEpochGraceDurationMs) {
            prev.destroySecrets()
            previousRxState = null
        }
    }

    private fun validateOutboundAad(aad: PacketAadContext) {
        if (!CryptoPrimitives.constantTimeEquals(aad.sessionIdBytes, sessionIdBytes)) {
            throw SecurityException("Outbound AAD sessionId mismatch")
        }
        if (!CryptoPrimitives.constantTimeEquals(aad.originNodeIdBytes, localNodeIdBytes)) {
            throw SecurityException("Outbound AAD originNodeId does not match localNodeId")
        }
        if (!CryptoPrimitives.constantTimeEquals(aad.destinationNodeIdBytes, peerNodeIdBytes)) {
            throw SecurityException("Outbound AAD destinationNodeId does not match peerNodeId")
        }
    }

    private fun validateInboundAad(aad: PacketAadContext) {
        if (!CryptoPrimitives.constantTimeEquals(aad.sessionIdBytes, sessionIdBytes)) {
            throw SecurityException("Inbound packet sessionId mismatch")
        }
        if (!CryptoPrimitives.constantTimeEquals(aad.originNodeIdBytes, peerNodeIdBytes)) {
            throw SecurityException("Inbound packet originNodeId does not match authenticated peerNodeId")
        }
        if (!CryptoPrimitives.constantTimeEquals(aad.destinationNodeIdBytes, localNodeIdBytes)) {
            throw SecurityException("Inbound packet destinationNodeId does not match localNodeId")
        }
    }

    companion object {
        const val EPOCH_HEADER_BYTES = 4
        /** Default automatic rekey cadence: 30,000 audio frames (~10 minutes at 20 ms/frame). */
        const val DEFAULT_REKEY_INTERVAL_PACKETS = 30_000L
        /** Keep previous epoch key for up to 128 in-flight packets or 5 seconds during rollover. */
        const val DEFAULT_PREVIOUS_EPOCH_GRACE_PACKETS = 128L
        const val DEFAULT_PREVIOUS_EPOCH_GRACE_MS = 5_000L
        private const val MAX_EPOCH_SKIP = 4

        private val REKEY_INFO_PREFIX = "DialMesh-v1-Rekey".encodeToByteArray()
        private val TRAFFIC_KEY_INFO_PREFIX = "DialMesh-v1-TrafficKey".encodeToByteArray()

        internal fun ratchetChainKey(currentChainKey: ByteArray, nextEpoch: Int): ByteArray {
            val epochBytes = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(nextEpoch).array()
            return CryptoPrimitives.hkdfSha256(
                ikm = currentChainKey,
                salt = epochBytes,
                info = REKEY_INFO_PREFIX,
                outputLength = CryptoPrimitives.AEAD_KEY_BYTES,
            )
        }

        internal fun deriveTrafficKey(chainKey: ByteArray, epoch: Int): ByteArray {
            val epochBytes = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(epoch).array()
            return CryptoPrimitives.hkdfSha256(
                ikm = chainKey,
                salt = epochBytes,
                info = TRAFFIC_KEY_INFO_PREFIX,
                outputLength = CryptoPrimitives.AEAD_KEY_BYTES,
            )
        }
    }
}

data class EncryptedPacketOut(
    val sequenceNumber: Long,
    val keyEpoch: Int,
    val encryptedPayload: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EncryptedPacketOut) return false
        return sequenceNumber == other.sequenceNumber &&
            keyEpoch == other.keyEpoch &&
            encryptedPayload.contentEquals(other.encryptedPayload)
    }

    override fun hashCode(): Int {
        var result = sequenceNumber.hashCode()
        result = 31 * result + keyEpoch
        result = 31 * result + encryptedPayload.contentHashCode()
        return result
    }
}
