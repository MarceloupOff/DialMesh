package com.dialmesh.security

import com.dialmesh.protocol.ControlPayloadCodec
import com.dialmesh.protocol.HandshakePayload
import com.dialmesh.protocol.HandshakeStep
import com.dialmesh.protocol.NodeId
import com.dialmesh.protocol.PacketType
import com.dialmesh.protocol.ProtocolConstants
import com.dialmesh.protocol.SessionId
import com.dialmesh.protocol.WirePacket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap

/**
 * 3-Message Authenticated Ephemeral Key Agreement (`HANDSHAKE_INIT` -> `HANDSHAKE_RESPONSE` -> `HANDSHAKE_CONFIRM`)
 * providing:
 * - **Mutual Authentication** via `Ed25519` identity signatures over the full session transcript hash (`SHA-256`)
 * - **Sybil / NodeId Spoofing Defense** via strict `NodeId == SHA-256(peerEd25519Pub)[0..15]` verification
 * - **Forward Secrecy** via fresh per-session ephemeral `X25519` keypairs zeroized immediately upon key derivation
 * - **Key Separation** via RFC 5869 `HKDF-SHA256` with transcript hash salt and distinct directional info labels:
 *   `"DialMesh-v1-InitiatorToResponder"` and `"DialMesh-v1-ResponderToInitiator"`
 * - **TOFU / Strict Pinning & Key-Change Detection** via [PeerTrustVerifier]
 * - **CPU / Memory DoS Protection** via [HandshakeRateLimiter]
 *
 * Works seamlessly both directly (1 hop) and end-to-end across untrusted multi-hop relays (Phone A <-> B <-> C).
 */
class AuthenticatedHandshakeCoordinator(
    private val localIdentity: LocalIdentity,
    private val trustVerifier: PeerTrustVerifier = PeerTrustVerifier(),
    private val rateLimiter: HandshakeRateLimiter = HandshakeRateLimiter(),
    private val cipherSuite: CryptoPrimitives.AeadCipherSuite = CryptoPrimitives.AeadCipherSuite.CHACHA20_POLY1305,
    private val autoRekeyIntervalPackets: Long = E2eeSessionCipher.DEFAULT_REKEY_INTERVAL_PACKETS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) : AutoCloseable {

    private class PendingInitiatorState(
        val protocolVersion: Byte,
        val sessionId: SessionId,
        val responderNodeId: NodeId,
        val ephemeralKeyPair: CryptoPrimitives.X25519RawKeyPair,
        val initiatorNonce: ByteArray,
        val policy: PeerTrustPolicy,
        val peerBluetoothAddress: String?,
    ) {
        fun destroy() {
            ephemeralKeyPair.destroy()
            CryptoPrimitives.zeroize(initiatorNonce)
        }
    }

    private class PendingResponderState(
        val protocolVersion: Byte,
        val sessionId: SessionId,
        val initiatorNodeId: NodeId,
        val initiatorSigningPub: ByteArray,
        val initiatorStaticDhPub: ByteArray,
        val initiatorEphPub: ByteArray,
        val responderEphPub: ByteArray,
        val initiatorNonce: ByteArray,
        val responderNonce: ByteArray,
        val transcriptHash: ByteArray,
        val derivedTxChainKey: ByteArray,
        val derivedRxChainKey: ByteArray,
        val securityLevel: SecurityLevel,
        val safetyNumber: SafetyNumber,
    ) {
        fun destroy() {
            CryptoPrimitives.zeroize(
                initiatorNonce,
                responderNonce,
                transcriptHash,
                derivedTxChainKey,
                derivedRxChainKey,
            )
        }
    }

    private val pendingInitiators = ConcurrentHashMap<String, PendingInitiatorState>()
    private val pendingResponders = ConcurrentHashMap<String, PendingResponderState>()

    val localNodeId: NodeId
        get() = NodeId(localIdentity.nodeIdBytes)

    /**
     * Step 1 (Initiator Phone A -> Responder Phone C):
     * Generates a fresh `SessionId` (or uses provided one), fresh ephemeral `X25519` keypair, and
     * 32-byte random `initiatorNonce`. Signs `(version, sessionId, initiatorNodeId, responderNodeId, ephPub, nonce)`
     * so Responder can reject unauthenticated floods early before allocating state.
     */
    fun createHandshakeInit(
        responderNodeId: NodeId,
        sessionId: SessionId = SessionId.random(),
        policy: PeerTrustPolicy = PeerTrustPolicy.TOFU_TRUST_ON_FIRST_USE,
        peerBluetoothAddress: String? = null,
        sequenceNumber: Long = 0L,
        ttl: Int = ProtocolConstants.DEFAULT_TTL_HOPS,
    ): HandshakeInitOut {
        require(!responderNodeId.isZero && !responderNodeId.isBroadcast) {
            "Invalid responder NodeId: $responderNodeId"
        }
        require(responderNodeId != localNodeId) { "Cannot initiate handshake with self" }

        val sessionKey = sessionId.toHex()
        val rateDecision = rateLimiter.tryAcquireHandshakeSlot(
            peerIdentifier = responderNodeId.toHex(),
            sessionIdHex = sessionKey,
            enforceCooldown = false, // Outbound user-initiated call should not self-throttle on cooldown
            onExpireCleanup = {
                pendingInitiators.remove(sessionKey)?.destroy()
            },
        )
        if (rateDecision !is RateLimitDecision.Allowed) {
            throw HandshakeSecurityException(
                HandshakeFailureReason.RATE_LIMITED,
                "Outbound handshake rate-limited: $rateDecision",
            )
        }

        val ephKeyPair = CryptoPrimitives.generateX25519KeyPair()
        val initNonce = CryptoPrimitives.randomBytes(CryptoPrimitives.NONCE_32_BYTES)
        val version = ProtocolConstants.PROTOCOL_VERSION

        val initPreTranscript = computeInitAuthDigest(
            protocolVersion = version,
            sessionIdBytes = sessionId.bytes,
            initiatorNodeIdBytes = localIdentity.nodeIdBytes,
            responderNodeIdBytes = responderNodeId.bytes,
            initiatorEphPub = ephKeyPair.publicKeyBytes,
            initiatorNonce = initNonce,
        )
        val initSignature = localIdentity.sign(initPreTranscript)

        val state = PendingInitiatorState(
            protocolVersion = version,
            sessionId = sessionId,
            responderNodeId = responderNodeId,
            ephemeralKeyPair = ephKeyPair,
            initiatorNonce = initNonce,
            policy = policy,
            peerBluetoothAddress = peerBluetoothAddress,
        )
        pendingInitiators[sessionKey] = state

        val payload = HandshakePayload(
            step = HandshakeStep.INIT,
            identitySigningPubKey = localIdentity.signingPublicKeyBytes,
            identityDhPubKey = localIdentity.staticDhPublicKeyBytes,
            ephemeralDhPubKey = ephKeyPair.publicKeyBytes.copyOf(),
            nonce = initNonce.copyOf(),
            signature = initSignature,
            timestampMs = clockMs(),
        )

        val packet = WirePacket.create(
            type = PacketType.HANDSHAKE,
            origin = localNodeId,
            destination = responderNodeId,
            sequenceNumber = sequenceNumber,
            payload = ControlPayloadCodec.encode(payload),
            sessionId = sessionId,
            ttl = ttl,
            version = version,
        )
        return HandshakeInitOut(
            sessionId = sessionId,
            payload = payload,
            wirePacket = packet,
        )
    }

    /**
     * Step 2 (Responder Phone C processes `HANDSHAKE_INIT` from Phone A and produces `HANDSHAKE_RESPONSE`):
     * 1. Enforces `HandshakeRateLimiter` per-peer cooldown & max half-open cap.
     * 2. Verifies `initiatorNodeId == SHA-256(initiatorSigningPub)[0..15]` (blocks Sybil/NodeId spoofing).
     * 3. Verifies Initiator's `Ed25519` signature on `INIT`.
     * 4. Evaluates Initiator's identity against `PeerTrustVerifier` (`TOFU` vs `STRICT_VERIFIED_ONLY`, `UntrustedKeyChange`).
     * 5. Generates Responder ephemeral `X25519` keypair + 32-byte `responderNonce`, computes full transcript hash
     *    `SHA-256(version, sessionId, initiatorNodeId, responderNodeId, initiatorEphPub, responderEphPub, initiatorNonce, responderNonce)`,
     *    signs transcript with Responder's `Ed25519` private key, derives directional `HKDF-SHA256` keys, and zeroes ephemeral private key!
     */
    fun processHandshakeInit(
        packet: WirePacket,
        policy: PeerTrustPolicy = PeerTrustPolicy.TOFU_TRUST_ON_FIRST_USE,
        peerDisplayName: String = "",
        peerBluetoothAddress: String? = null,
        responseSequenceNumber: Long = 0L,
        ttl: Int = ProtocolConstants.DEFAULT_TTL_HOPS,
    ): HandshakeResponseOut {
        validateHandshakeEnvelope(packet, expectedDestination = localNodeId)
        val initPayload = decodeHandshakePayload(packet.payload, expectedStep = HandshakeStep.INIT)
        validateKeySizes(initPayload, requireEphemeralAndNonce = true)

        val initiatorNodeId = packet.header.origin
        val sessionId = packet.header.sessionId
        if (sessionId.isNone) {
            throw HandshakeSecurityException(HandshakeFailureReason.MALFORMED_HANDSHAKE, "SessionId cannot be NONE")
        }

        // 1. Verify NodeId == SHA-256(peerEd25519Pub)[0..15] BEFORE allocating state
        if (!CryptoPrimitives.verifyNodeIdBinding(initiatorNodeId.bytes, initPayload.identitySigningPubKey)) {
            throw HandshakeSecurityException(
                HandshakeFailureReason.NODE_ID_SPOOFED,
                "Initiator NodeId ${initiatorNodeId.toHex()} does not match SHA-256(Ed25519Pub)[0..15]",
            )
        }

        // 2. Verify Initiator's Ed25519 pre-transcript signature BEFORE recording peer cooldown!
        //    (Prevents a MITM/relay attacker from forging a bad signature claiming Alice's NodeId to lock out Alice!)
        val initPreTranscript = computeInitAuthDigest(
            protocolVersion = packet.header.version,
            sessionIdBytes = sessionId.bytes,
            initiatorNodeIdBytes = initiatorNodeId.bytes,
            responderNodeIdBytes = localIdentity.nodeIdBytes,
            initiatorEphPub = initPayload.ephemeralDhPubKey,
            initiatorNonce = initPayload.nonce,
        )
        if (!CryptoPrimitives.ed25519Verify(
                publicKeyBytes = initPayload.identitySigningPubKey,
                message = initPreTranscript,
                signature = initPayload.signature,
            )
        ) {
            throw HandshakeSecurityException(
                HandshakeFailureReason.INVALID_SIGNATURE,
                "Invalid Ed25519 signature on HANDSHAKE_INIT",
            )
        }

        // 3. Rate-limit check (keyed by cryptographically authenticated NodeId!)
        val sessionKey = sessionId.toHex()
        val rateDecision = rateLimiter.tryAcquireHandshakeSlot(
            peerIdentifier = initiatorNodeId.toHex(),
            sessionIdHex = sessionKey,
            enforceCooldown = true,
            onExpireCleanup = {
                pendingResponders.remove(sessionKey)?.destroy()
            },
        )
        if (rateDecision !is RateLimitDecision.Allowed) {
            throw HandshakeSecurityException(
                HandshakeFailureReason.RATE_LIMITED,
                "Inbound HANDSHAKE_INIT rejected by rate limiter: $rateDecision",
            )
        }

        try {
            // 4. Evaluate TOFU / Strict Policy / UntrustedKeyChange
            val trustDecision = trustVerifier.evaluatePeer(
                localSigningPublicKey = localIdentity.signingPublicKeyBytes,
                peerNodeIdBytes = initiatorNodeId.bytes,
                peerSigningPublicKey = initPayload.identitySigningPubKey,
                peerStaticDhPublicKey = normalizeStaticDhKey(initPayload.identityDhPubKey),
                policy = policy,
                displayName = peerDisplayName,
                bluetoothAddress = peerBluetoothAddress,
            )
            when (trustDecision) {
                is PeerTrustDecision.UntrustedKeyChange ->
                    throw HandshakeSecurityException(
                        HandshakeFailureReason.UNTRUSTED_KEY_CHANGE,
                        trustDecision.reason,
                        trustDecision = trustDecision,
                    )
                is PeerTrustDecision.UnverifiedPeerBlockedByStrictPolicy ->
                    throw HandshakeSecurityException(
                        HandshakeFailureReason.STRICT_POLICY_UNVERIFIED,
                        trustDecision.reason,
                        trustDecision = trustDecision,
                    )
                is PeerTrustDecision.Allowed -> Unit
            }
            val allowedDecision: PeerTrustDecision.Allowed = trustDecision

            // 5. Ephemeral X25519 ECDH + Full Transcript Hash + Responder Signature
            val responderEph = CryptoPrimitives.generateX25519KeyPair()
            val responderNonce = CryptoPrimitives.randomBytes(CryptoPrimitives.NONCE_32_BYTES)
            val sharedSecret = try {
                CryptoPrimitives.x25519SharedSecret(
                    localPrivateKeyBytes = responderEph.privateKeyBytes,
                    remotePublicKeyBytes = initPayload.ephemeralDhPubKey,
                )
            } catch (e: SecurityException) {
                responderEph.destroy()
                throw HandshakeSecurityException(HandshakeFailureReason.INVALID_EPHEMERAL_KEY, e.message ?: "ECDH failed", e)
            }

            val transcriptHash = computeFullTranscriptHash(
                protocolVersion = packet.header.version,
                sessionIdBytes = sessionId.bytes,
                initiatorNodeIdBytes = initiatorNodeId.bytes,
                responderNodeIdBytes = localIdentity.nodeIdBytes,
                initiatorEphPub = initPayload.ephemeralDhPubKey,
                responderEphPub = responderEph.publicKeyBytes,
                initiatorNonce = initPayload.nonce,
                responderNonce = responderNonce,
            )

            // Responder signs domain-separated transcript
            val responderSigInput = CryptoPrimitives.sha256(RESPONDER_SIG_DOMAIN, transcriptHash)
            val responderSignature = localIdentity.sign(responderSigInput)

            // Derive directional session chain keys and immediately zeroize X25519 sharedSecret + ephemeral private key!
            val directionalKeys = try {
                deriveDirectionalChainKeys(sharedSecret, transcriptHash)
            } finally {
                CryptoPrimitives.zeroize(sharedSecret)
                responderEph.destroy()
            }

            // For Responder: rxKey = InitiatorToResponder, txKey = ResponderToInitiator
            val pending = PendingResponderState(
                protocolVersion = packet.header.version,
                sessionId = sessionId,
                initiatorNodeId = initiatorNodeId,
                initiatorSigningPub = initPayload.identitySigningPubKey.copyOf(),
                initiatorStaticDhPub = normalizeStaticDhKey(initPayload.identityDhPubKey),
                initiatorEphPub = initPayload.ephemeralDhPubKey.copyOf(),
                responderEphPub = responderEph.publicKeyBytes.copyOf(),
                initiatorNonce = initPayload.nonce.copyOf(),
                responderNonce = responderNonce,
                transcriptHash = transcriptHash,
                derivedTxChainKey = directionalKeys.responderToInitiatorKey,
                derivedRxChainKey = directionalKeys.initiatorToResponderKey,
                securityLevel = allowedDecision.securityLevel,
                safetyNumber = allowedDecision.safetyNumber,
            )
            pendingResponders[sessionKey] = pending

            val responsePayload = HandshakePayload(
                step = HandshakeStep.RESPONSE,
                identitySigningPubKey = localIdentity.signingPublicKeyBytes,
                identityDhPubKey = localIdentity.staticDhPublicKeyBytes,
                ephemeralDhPubKey = responderEph.publicKeyBytes.copyOf(),
                nonce = responderNonce.copyOf(),
                signature = responderSignature,
                timestampMs = clockMs(),
            )
            val responsePacket = WirePacket.create(
                type = PacketType.HANDSHAKE,
                origin = localNodeId,
                destination = initiatorNodeId,
                sequenceNumber = responseSequenceNumber,
                payload = ControlPayloadCodec.encode(responsePayload),
                sessionId = sessionId,
                ttl = ttl,
                version = packet.header.version,
            )
            return HandshakeResponseOut(
                sessionId = sessionId,
                payload = responsePayload,
                wirePacket = responsePacket,
                safetyNumber = allowedDecision.safetyNumber,
                securityLevel = allowedDecision.securityLevel,
            )
        } catch (t: Throwable) {
            rateLimiter.releaseHandshakeSlot(sessionKey)
            pendingResponders.remove(sessionKey)?.destroy()
            throw t
        }
    }

    /**
     * Step 3 (Initiator Phone A processes `HANDSHAKE_RESPONSE` from Phone C, produces `HANDSHAKE_CONFIRM`,
     * and returns the established [E2eeSessionCipher]):
     * 1. Matches active pending Initiator session `(sessionId, responderNodeId)`.
     * 2. Verifies `responderNodeId == SHA-256(responderSigningPub)[0..15]`.
     * 3. Computes full transcript hash and verifies Responder's `Ed25519` signature over the full transcript.
     * 4. Evaluates Responder's identity via `PeerTrustVerifier` (`TOFU` vs `STRICT_VERIFIED_ONLY`, `UntrustedKeyChange`).
     * 5. Computes `X25519` shared secret, derives directional `HKDF-SHA256` keys (`A.tx == C.rx`, `A.rx == C.tx`),
     *    zeroes ephemeral private key + shared secret, and signs `HANDSHAKE_CONFIRM` over the full transcript!
     */
    fun processHandshakeResponse(
        packet: WirePacket,
        peerDisplayName: String = "",
        confirmSequenceNumber: Long = 1L,
        ttl: Int = ProtocolConstants.DEFAULT_TTL_HOPS,
    ): HandshakeConfirmOut {
        validateHandshakeEnvelope(packet, expectedDestination = localNodeId)
        val responsePayload = decodeHandshakePayload(packet.payload, expectedStep = HandshakeStep.RESPONSE)
        validateKeySizes(responsePayload, requireEphemeralAndNonce = true)

        val sessionKey = packet.header.sessionId.toHex()
        val initState = pendingInitiators.remove(sessionKey)
            ?: throw HandshakeSecurityException(
                HandshakeFailureReason.UNKNOWN_OR_EXPIRED_SESSION,
                "No pending initiator handshake for session ${packet.header.sessionId}",
            )
        rateLimiter.releaseHandshakeSlot(sessionKey)

        try {
            if (packet.header.origin != initState.responderNodeId) {
                throw HandshakeSecurityException(
                    HandshakeFailureReason.UNEXPECTED_PEER,
                    "Expected response from ${initState.responderNodeId}, got ${packet.header.origin}",
                )
            }

            // 1. Verify NodeId == SHA-256(responderSigningPub)[0..15]
            if (!CryptoPrimitives.verifyNodeIdBinding(
                    initState.responderNodeId.bytes,
                    responsePayload.identitySigningPubKey,
                )
            ) {
                throw HandshakeSecurityException(
                    HandshakeFailureReason.NODE_ID_SPOOFED,
                    "Responder NodeId ${initState.responderNodeId.toHex()} does not match SHA-256(Ed25519Pub)[0..15]",
                )
            }

            // 2. Compute full transcript hash and verify Responder's Ed25519 signature
            val transcriptHash = computeFullTranscriptHash(
                protocolVersion = initState.protocolVersion,
                sessionIdBytes = initState.sessionId.bytes,
                initiatorNodeIdBytes = localIdentity.nodeIdBytes,
                responderNodeIdBytes = initState.responderNodeId.bytes,
                initiatorEphPub = initState.ephemeralKeyPair.publicKeyBytes,
                responderEphPub = responsePayload.ephemeralDhPubKey,
                initiatorNonce = initState.initiatorNonce,
                responderNonce = responsePayload.nonce,
            )
            val expectedResponderSigInput = CryptoPrimitives.sha256(RESPONDER_SIG_DOMAIN, transcriptHash)
            if (!CryptoPrimitives.ed25519Verify(
                    publicKeyBytes = responsePayload.identitySigningPubKey,
                    message = expectedResponderSigInput,
                    signature = responsePayload.signature,
                )
            ) {
                throw HandshakeSecurityException(
                    HandshakeFailureReason.INVALID_SIGNATURE,
                    "Invalid Ed25519 signature on HANDSHAKE_RESPONSE",
                )
            }

            // 3. Evaluate TOFU / Strict Policy / UntrustedKeyChange
            val trustDecision = trustVerifier.evaluatePeer(
                localSigningPublicKey = localIdentity.signingPublicKeyBytes,
                peerNodeIdBytes = initState.responderNodeId.bytes,
                peerSigningPublicKey = responsePayload.identitySigningPubKey,
                peerStaticDhPublicKey = normalizeStaticDhKey(responsePayload.identityDhPubKey),
                policy = initState.policy,
                displayName = peerDisplayName,
                bluetoothAddress = initState.peerBluetoothAddress,
            )
            when (trustDecision) {
                is PeerTrustDecision.UntrustedKeyChange ->
                    throw HandshakeSecurityException(
                        HandshakeFailureReason.UNTRUSTED_KEY_CHANGE,
                        trustDecision.reason,
                        trustDecision = trustDecision,
                    )
                is PeerTrustDecision.UnverifiedPeerBlockedByStrictPolicy ->
                    throw HandshakeSecurityException(
                        HandshakeFailureReason.STRICT_POLICY_UNVERIFIED,
                        trustDecision.reason,
                        trustDecision = trustDecision,
                    )
                is PeerTrustDecision.Allowed -> Unit
            }
            val allowedDecision: PeerTrustDecision.Allowed = trustDecision

            // 4. Compute X25519 shared secret & derive directional keys
            val sharedSecret = try {
                CryptoPrimitives.x25519SharedSecret(
                    localPrivateKeyBytes = initState.ephemeralKeyPair.privateKeyBytes,
                    remotePublicKeyBytes = responsePayload.ephemeralDhPubKey,
                )
            } catch (e: SecurityException) {
                throw HandshakeSecurityException(HandshakeFailureReason.INVALID_EPHEMERAL_KEY, e.message ?: "ECDH failed", e)
            }

            val directionalKeys = try {
                deriveDirectionalChainKeys(sharedSecret, transcriptHash)
            } finally {
                CryptoPrimitives.zeroize(sharedSecret)
            }

            // 5. Sign HANDSHAKE_CONFIRM over the full transcript (mutual confirmation binding Responder's nonce + ephemeral key!)
            val confirmSigInput = CryptoPrimitives.sha256(INITIATOR_CONFIRM_SIG_DOMAIN, transcriptHash)
            val confirmSignature = localIdentity.sign(confirmSigInput)
            CryptoPrimitives.zeroize(transcriptHash)

            val confirmPayload = HandshakePayload(
                step = HandshakeStep.CONFIRM,
                identitySigningPubKey = localIdentity.signingPublicKeyBytes,
                identityDhPubKey = localIdentity.staticDhPublicKeyBytes,
                ephemeralDhPubKey = ByteArray(0),
                nonce = ByteArray(0),
                signature = confirmSignature,
                timestampMs = clockMs(),
            )
            val confirmPacket = WirePacket.create(
                type = PacketType.HANDSHAKE,
                origin = localNodeId,
                destination = initState.responderNodeId,
                sequenceNumber = confirmSequenceNumber,
                payload = ControlPayloadCodec.encode(confirmPayload),
                sessionId = initState.sessionId,
                ttl = ttl,
                version = initState.protocolVersion,
            )

            // For Initiator: txKey = InitiatorToResponder, rxKey = ResponderToInitiator
            val sessionCipher = try {
                E2eeSessionCipher(
                    sessionIdBytes = initState.sessionId.bytes,
                    localNodeIdBytes = localIdentity.nodeIdBytes,
                    peerNodeIdBytes = initState.responderNodeId.bytes,
                    securityLevel = allowedDecision.securityLevel,
                    safetyNumber = allowedDecision.safetyNumber,
                    initialTxChainKey = directionalKeys.initiatorToResponderKey,
                    initialRxChainKey = directionalKeys.responderToInitiatorKey,
                    cipherSuite = cipherSuite,
                    autoRekeyIntervalPackets = autoRekeyIntervalPackets,
                    clockMs = clockMs,
                )
            } finally {
                CryptoPrimitives.zeroize(
                    directionalKeys.initiatorToResponderKey,
                    directionalKeys.responderToInitiatorKey,
                )
            }

            return HandshakeConfirmOut(
                sessionId = initState.sessionId,
                confirmPayload = confirmPayload,
                confirmPacket = confirmPacket,
                sessionCipher = sessionCipher,
                trustDecision = allowedDecision,
            )
        } finally {
            initState.destroy()
        }
    }

    /**
     * Step 4 (Responder Phone C processes `HANDSHAKE_CONFIRM` from Phone A and activates its [E2eeSessionCipher]):
     * Verifies Initiator's `Ed25519` signature over the full 2-party transcript (including `responderNonce` and
     * `responderEphPub`), proving freshness and liveness of Initiator before activating the Responder session!
     */
    fun processHandshakeConfirm(packet: WirePacket): EstablishedPeerSession {
        validateHandshakeEnvelope(packet, expectedDestination = localNodeId)
        val confirmPayload = decodeHandshakePayload(packet.payload, expectedStep = HandshakeStep.CONFIRM)
        validateKeySizes(confirmPayload, requireEphemeralAndNonce = false)

        val sessionKey = packet.header.sessionId.toHex()
        val respState = pendingResponders.remove(sessionKey)
            ?: throw HandshakeSecurityException(
                HandshakeFailureReason.UNKNOWN_OR_EXPIRED_SESSION,
                "No pending responder handshake for session ${packet.header.sessionId}",
            )
        rateLimiter.releaseHandshakeSlot(sessionKey)

        try {
            if (packet.header.origin != respState.initiatorNodeId) {
                throw HandshakeSecurityException(
                    HandshakeFailureReason.UNEXPECTED_PEER,
                    "Expected CONFIRM from ${respState.initiatorNodeId}, got ${packet.header.origin}",
                )
            }
            if (!CryptoPrimitives.constantTimeEquals(
                    confirmPayload.identitySigningPubKey,
                    respState.initiatorSigningPub,
                )
            ) {
                throw HandshakeSecurityException(
                    HandshakeFailureReason.UNTRUSTED_KEY_CHANGE,
                    "Initiator Ed25519 key changed mid-handshake between INIT and CONFIRM!",
                )
            }

            val expectedConfirmSigInput = CryptoPrimitives.sha256(
                INITIATOR_CONFIRM_SIG_DOMAIN,
                respState.transcriptHash,
            )
            if (!CryptoPrimitives.ed25519Verify(
                    publicKeyBytes = respState.initiatorSigningPub,
                    message = expectedConfirmSigInput,
                    signature = confirmPayload.signature,
                )
            ) {
                throw HandshakeSecurityException(
                    HandshakeFailureReason.INVALID_SIGNATURE,
                    "Invalid Ed25519 signature on HANDSHAKE_CONFIRM",
                )
            }

            val cipher = E2eeSessionCipher(
                sessionIdBytes = respState.sessionId.bytes,
                localNodeIdBytes = localIdentity.nodeIdBytes,
                peerNodeIdBytes = respState.initiatorNodeId.bytes,
                securityLevel = respState.securityLevel,
                safetyNumber = respState.safetyNumber,
                initialTxChainKey = respState.derivedTxChainKey,
                initialRxChainKey = respState.derivedRxChainKey,
                cipherSuite = cipherSuite,
                autoRekeyIntervalPackets = autoRekeyIntervalPackets,
                clockMs = clockMs,
            )
            return EstablishedPeerSession(
                sessionId = respState.sessionId,
                peerNodeId = respState.initiatorNodeId,
                peerSigningPublicKey = respState.initiatorSigningPub.copyOf(),
                securityLevel = respState.securityLevel,
                safetyNumber = respState.safetyNumber,
                sessionCipher = cipher,
            )
        } finally {
            respState.destroy()
        }
    }

    /** Purges expired half-open initiator/responder handshakes and zeroes their ephemeral secrets. */
    fun evictExpiredHandshakes(): Int = rateLimiter.evictExpired()

    override fun close() {
        for ((key, state) in pendingInitiators) {
            pendingInitiators.remove(key)
            state.destroy()
            rateLimiter.releaseHandshakeSlot(key)
        }
        for ((key, state) in pendingResponders) {
            pendingResponders.remove(key)
            state.destroy()
            rateLimiter.releaseHandshakeSlot(key)
        }
    }

    private data class DirectionalKeys(
        val initiatorToResponderKey: ByteArray,
        val responderToInitiatorKey: ByteArray,
    )

    private fun deriveDirectionalChainKeys(
        x25519SharedSecret: ByteArray,
        transcriptHash: ByteArray,
    ): DirectionalKeys {
        val prk = CryptoPrimitives.hkdfExtract(salt = transcriptHash, ikm = x25519SharedSecret)
        return try {
            val initToResp = CryptoPrimitives.hkdfExpand(
                prk = prk,
                info = INFO_INITIATOR_TO_RESPONDER,
                outputLength = CryptoPrimitives.AEAD_KEY_BYTES,
            )
            val respToInit = CryptoPrimitives.hkdfExpand(
                prk = prk,
                info = INFO_RESPONDER_TO_INITIATOR,
                outputLength = CryptoPrimitives.AEAD_KEY_BYTES,
            )
            DirectionalKeys(
                initiatorToResponderKey = initToResp,
                responderToInitiatorKey = respToInit,
            )
        } finally {
            CryptoPrimitives.zeroize(prk)
        }
    }

    private fun validateHandshakeEnvelope(packet: WirePacket, expectedDestination: NodeId) {
        if (packet.header.type != PacketType.HANDSHAKE) {
            throw HandshakeSecurityException(
                HandshakeFailureReason.MALFORMED_HANDSHAKE,
                "Expected PacketType.HANDSHAKE, got ${packet.header.type}",
            )
        }
        if (packet.header.destination != expectedDestination) {
            throw HandshakeSecurityException(
                HandshakeFailureReason.UNEXPECTED_PEER,
                "Handshake packet destination ${packet.header.destination} != local $expectedDestination",
            )
        }
    }

    private fun decodeHandshakePayload(bytes: ByteArray, expectedStep: HandshakeStep): HandshakePayload {
        val payload = ControlPayloadCodec.decode<HandshakePayload>(bytes).getOrElse { e ->
            throw HandshakeSecurityException(
                HandshakeFailureReason.MALFORMED_HANDSHAKE,
                "Malformed HandshakePayload: ${e.message}",
                e,
            )
        }
        if (payload.step != expectedStep) {
            throw HandshakeSecurityException(
                HandshakeFailureReason.MALFORMED_HANDSHAKE,
                "Expected handshake step $expectedStep, got ${payload.step}",
            )
        }
        return payload
    }

    private fun validateKeySizes(payload: HandshakePayload, requireEphemeralAndNonce: Boolean) {
        if (payload.identitySigningPubKey.size != CryptoPrimitives.ED25519_PUBLIC_KEY_BYTES) {
            throw HandshakeSecurityException(
                HandshakeFailureReason.MALFORMED_HANDSHAKE,
                "Invalid Ed25519 public key length: ${payload.identitySigningPubKey.size}",
            )
        }
        if (payload.identityDhPubKey.isNotEmpty() &&
            payload.identityDhPubKey.size != CryptoPrimitives.X25519_PUBLIC_KEY_BYTES
        ) {
            throw HandshakeSecurityException(
                HandshakeFailureReason.MALFORMED_HANDSHAKE,
                "Invalid static X25519 public key length: ${payload.identityDhPubKey.size}",
            )
        }
        if (payload.signature.size != CryptoPrimitives.ED25519_SIGNATURE_BYTES) {
            throw HandshakeSecurityException(
                HandshakeFailureReason.INVALID_SIGNATURE,
                "Invalid Ed25519 signature length: ${payload.signature.size}",
            )
        }
        if (requireEphemeralAndNonce) {
            if (payload.ephemeralDhPubKey.size != CryptoPrimitives.X25519_PUBLIC_KEY_BYTES) {
                throw HandshakeSecurityException(
                    HandshakeFailureReason.INVALID_EPHEMERAL_KEY,
                    "Invalid ephemeral X25519 key length: ${payload.ephemeralDhPubKey.size}",
                )
            }
            if (payload.nonce.size != CryptoPrimitives.NONCE_32_BYTES) {
                throw HandshakeSecurityException(
                    HandshakeFailureReason.MALFORMED_HANDSHAKE,
                    "Invalid handshake nonce length: ${payload.nonce.size}",
                )
            }
        }
    }

    private fun normalizeStaticDhKey(raw: ByteArray): ByteArray =
        if (raw.size == CryptoPrimitives.X25519_PUBLIC_KEY_BYTES) raw else ByteArray(CryptoPrimitives.X25519_PUBLIC_KEY_BYTES)

    companion object {
        const val INFO_LABEL_INITIATOR_TO_RESPONDER = "DialMesh-v1-InitiatorToResponder"
        const val INFO_LABEL_RESPONDER_TO_INITIATOR = "DialMesh-v1-ResponderToInitiator"

        private val INFO_INITIATOR_TO_RESPONDER = INFO_LABEL_INITIATOR_TO_RESPONDER.encodeToByteArray()
        private val INFO_RESPONDER_TO_INITIATOR = INFO_LABEL_RESPONDER_TO_INITIATOR.encodeToByteArray()

        private val INIT_PRE_TRANSCRIPT_DOMAIN = "DialMesh-v1-HandshakeInit".encodeToByteArray()
        private val FULL_TRANSCRIPT_DOMAIN = "DialMesh-v1-HandshakeTranscript".encodeToByteArray()
        private val RESPONDER_SIG_DOMAIN = "DialMesh-v1-ResponderAuth".encodeToByteArray()
        private val INITIATOR_CONFIRM_SIG_DOMAIN = "DialMesh-v1-InitiatorConfirm".encodeToByteArray()

        internal fun computeInitAuthDigest(
            protocolVersion: Byte,
            sessionIdBytes: ByteArray,
            initiatorNodeIdBytes: ByteArray,
            responderNodeIdBytes: ByteArray,
            initiatorEphPub: ByteArray,
            initiatorNonce: ByteArray,
        ): ByteArray {
            val header = ByteBuffer.allocate(1 + 16 + 16 + 16).order(ByteOrder.BIG_ENDIAN)
                .put(protocolVersion)
                .put(sessionIdBytes)
                .put(initiatorNodeIdBytes)
                .put(responderNodeIdBytes)
                .array()
            return CryptoPrimitives.sha256(
                INIT_PRE_TRANSCRIPT_DOMAIN,
                header,
                initiatorEphPub,
                initiatorNonce,
            )
        }

        /**
         * Canonical transcript hash binding:
         * `(protocolVersion, sessionId, initiatorNodeId, responderNodeId, initiatorEphPub, responderEphPub, initiatorNonce, responderNonce)`.
         */
        fun computeFullTranscriptHash(
            protocolVersion: Byte,
            sessionIdBytes: ByteArray,
            initiatorNodeIdBytes: ByteArray,
            responderNodeIdBytes: ByteArray,
            initiatorEphPub: ByteArray,
            responderEphPub: ByteArray,
            initiatorNonce: ByteArray,
            responderNonce: ByteArray,
        ): ByteArray {
            val buf = ByteBuffer.allocate(1 + 16 + 16 + 16 + 32 + 32 + 32 + 32).order(ByteOrder.BIG_ENDIAN)
            buf.put(protocolVersion)
            buf.put(sessionIdBytes)
            buf.put(initiatorNodeIdBytes)
            buf.put(responderNodeIdBytes)
            buf.put(initiatorEphPub)
            buf.put(responderEphPub)
            buf.put(initiatorNonce)
            buf.put(responderNonce)
            return CryptoPrimitives.sha256(FULL_TRANSCRIPT_DOMAIN, buf.array())
        }
    }
}

enum class HandshakeFailureReason {
    RATE_LIMITED,
    MALFORMED_HANDSHAKE,
    NODE_ID_SPOOFED,
    INVALID_SIGNATURE,
    INVALID_EPHEMERAL_KEY,
    UNTRUSTED_KEY_CHANGE,
    STRICT_POLICY_UNVERIFIED,
    UNKNOWN_OR_EXPIRED_SESSION,
    UNEXPECTED_PEER,
}

class HandshakeSecurityException(
    val reason: HandshakeFailureReason,
    message: String,
    cause: Throwable? = null,
    val trustDecision: PeerTrustDecision.Rejected? = null,
) : SecurityException(message, cause)

data class HandshakeInitOut(
    val sessionId: SessionId,
    val payload: HandshakePayload,
    val wirePacket: WirePacket,
)

data class HandshakeResponseOut(
    val sessionId: SessionId,
    val payload: HandshakePayload,
    val wirePacket: WirePacket,
    val safetyNumber: SafetyNumber,
    val securityLevel: SecurityLevel,
)

data class HandshakeConfirmOut(
    val sessionId: SessionId,
    val confirmPayload: HandshakePayload,
    val confirmPacket: WirePacket,
    val sessionCipher: E2eeSessionCipher,
    val trustDecision: PeerTrustDecision.Allowed,
)

data class EstablishedPeerSession(
    val sessionId: SessionId,
    val peerNodeId: NodeId,
    val peerSigningPublicKey: ByteArray,
    val securityLevel: SecurityLevel,
    val safetyNumber: SafetyNumber,
    val sessionCipher: E2eeSessionCipher,
)
