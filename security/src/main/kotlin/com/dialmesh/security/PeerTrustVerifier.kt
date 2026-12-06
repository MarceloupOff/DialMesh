package com.dialmesh.security

import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * Cryptographic security level negotiated for a peer session.
 */
enum class SecurityLevel {
    /** Peer's Ed25519 identity matches a user-verified safety fingerprint. */
    VERIFIED_E2EE,
    /** Peer's Ed25519 identity was pinned via Trust-On-First-Use (TOFU) and has never changed. */
    TOFU_AUTHENTICATED_E2EE,
    /** Peer rejected due to STRICT_VERIFIED_ONLY policy or untrusted key change (`KeyMismatch`). */
    UNVERIFIED_REJECTED,
}

/**
 * Trust enforcement policy (aligned with `:storage` `PrivacyAuthPolicy`).
 */
enum class PeerTrustPolicy {
    TOFU_TRUST_ON_FIRST_USE,
    STRICT_VERIFIED_ONLY,
}

/**
 * Detailed outcome of evaluating a peer's authenticated Ed25519 identity during handshake.
 */
sealed interface PeerTrustDecision {
    val safetyNumber: SafetyNumber
    val securityLevel: SecurityLevel

    data class Allowed(
        override val securityLevel: SecurityLevel,
        override val safetyNumber: SafetyNumber,
        val newlyPinnedTofu: Boolean,
    ) : PeerTrustDecision

    sealed interface Rejected : PeerTrustDecision {
        override val securityLevel: SecurityLevel
            get() = SecurityLevel.UNVERIFIED_REJECTED
        val reason: String
    }

    /**
     * Known peer key key-change / impersonation warning (`UntrustedKeyChange` / `KeyMismatch`).
     * Note: Because `NodeId = SHA-256(Ed25519Pub)[0..15]`, a different Ed25519 key for the same
     * claimed NodeId is already caught by `verifyNodeIdBinding` unless a display/contact alias or
     * pinned Bluetooth/contact record mapped to an earlier key. Both cases are flagged immediately!
     */
    data class UntrustedKeyChange(
        val peerIdentifier: String,
        val expectedSigningPublicKey: ByteArray,
        val presentedSigningPublicKey: ByteArray,
        override val safetyNumber: SafetyNumber,
        override val reason: String = "Peer presented a different Ed25519 identity key than previously pinned (KeyMismatch)!",
    ) : Rejected

    data class UnverifiedPeerBlockedByStrictPolicy(
        val nodeIdHex: String,
        override val safetyNumber: SafetyNumber,
        override val reason: String = "Strict authentication policy requires manual safety-number verification before connecting.",
    ) : Rejected
}

/**
 * Pinned peer cryptographic record in `:security` (can sync directly with `:storage`'s `TrustedPeerStore`).
 */
data class PinnedPeerKey(
    val nodeIdHex: String,
    val displayName: String,
    val signingPublicKeyBytes: ByteArray,
    val staticDhPublicKeyBytes: ByteArray,
    val safetyFingerprint: String,
    val verifiedByUser: Boolean,
    val firstSeenEpochMs: Long,
    val lastSeenEpochMs: Long,
    val bluetoothAddress: String? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PinnedPeerKey) return false
        return nodeIdHex == other.nodeIdHex &&
            displayName == other.displayName &&
            signingPublicKeyBytes.contentEquals(other.signingPublicKeyBytes) &&
            staticDhPublicKeyBytes.contentEquals(other.staticDhPublicKeyBytes) &&
            safetyFingerprint == other.safetyFingerprint &&
            verifiedByUser == other.verifiedByUser &&
            bluetoothAddress == other.bluetoothAddress
    }

    override fun hashCode(): Int {
        var result = nodeIdHex.hashCode()
        result = 31 * result + signingPublicKeyBytes.contentHashCode()
        result = 31 * result + verifiedByUser.hashCode()
        return result
    }
}

interface PeerPinningRepository {
    fun findByNodeIdHex(nodeIdHex: String): PinnedPeerKey?
    fun findByBluetoothAddress(bluetoothAddress: String): PinnedPeerKey?
    fun upsert(record: PinnedPeerKey)
    fun remove(nodeIdHex: String)
    fun listAll(): List<PinnedPeerKey>
}

class InMemoryPeerPinningRepository : PeerPinningRepository {
    private val byNodeId = ConcurrentHashMap<String, PinnedPeerKey>()

    override fun findByNodeIdHex(nodeIdHex: String): PinnedPeerKey? =
        byNodeId[nodeIdHex.lowercase()]

    override fun findByBluetoothAddress(bluetoothAddress: String): PinnedPeerKey? {
        val normalized = bluetoothAddress.trim().uppercase()
        return byNodeId.values.firstOrNull { it.bluetoothAddress?.trim()?.uppercase() == normalized }
    }

    override fun upsert(record: PinnedPeerKey) {
        byNodeId[record.nodeIdHex.lowercase()] = record
    }

    override fun remove(nodeIdHex: String) {
        byNodeId.remove(nodeIdHex.lowercase())
    }

    override fun listAll(): List<PinnedPeerKey> = byNodeId.values.toList()
}

/**
 * Evaluates peer identity keys against TOFU pinning, key-change detection, and `STRICT_VERIFIED_ONLY` policy.
 */
class PeerTrustVerifier(
    private val repository: PeerPinningRepository = InMemoryPeerPinningRepository(),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()

    /**
     * Evaluates an incoming cryptographically-authenticated peer identity.
     * Caller MUST have already verified `NodeId == SHA-256(peerSigningPub)[0..15]` and the Ed25519 signature.
     */
    fun evaluatePeer(
        localSigningPublicKey: ByteArray,
        peerNodeIdBytes: ByteArray,
        peerSigningPublicKey: ByteArray,
        peerStaticDhPublicKey: ByteArray = ByteArray(CryptoPrimitives.X25519_PUBLIC_KEY_BYTES),
        policy: PeerTrustPolicy = PeerTrustPolicy.TOFU_TRUST_ON_FIRST_USE,
        displayName: String = "",
        bluetoothAddress: String? = null,
    ): PeerTrustDecision = synchronized(lock) {
        if (!CryptoPrimitives.verifyNodeIdBinding(peerNodeIdBytes, peerSigningPublicKey)) {
            throw SecurityException("NodeId spoofing detected: NodeId does not match SHA-256(peerEd25519Pub)[0..15]")
        }

        val nodeIdHex = peerNodeIdBytes.toHexLower()
        val safetyNumber = SafetyNumber.compute(localSigningPublicKey, peerSigningPublicKey)
        val now = clockMs()

        // 1. Check if this Bluetooth hardware address previously pinned a DIFFERENT identity key (KeyMismatch!)
        if (!bluetoothAddress.isNullOrBlank()) {
            val existingByBt = repository.findByBluetoothAddress(bluetoothAddress)
            if (existingByBt != null &&
                !CryptoPrimitives.constantTimeEquals(existingByBt.signingPublicKeyBytes, peerSigningPublicKey)
            ) {
                return PeerTrustDecision.UntrustedKeyChange(
                    peerIdentifier = bluetoothAddress,
                    expectedSigningPublicKey = existingByBt.signingPublicKeyBytes.copyOf(),
                    presentedSigningPublicKey = peerSigningPublicKey.copyOf(),
                    safetyNumber = safetyNumber,
                )
            }
        }

        // 2. Check existing record by NodeId
        val existingByNode = repository.findByNodeIdHex(nodeIdHex)
        if (existingByNode != null) {
            if (!CryptoPrimitives.constantTimeEquals(existingByNode.signingPublicKeyBytes, peerSigningPublicKey)) {
                return PeerTrustDecision.UntrustedKeyChange(
                    peerIdentifier = nodeIdHex,
                    expectedSigningPublicKey = existingByNode.signingPublicKeyBytes.copyOf(),
                    presentedSigningPublicKey = peerSigningPublicKey.copyOf(),
                    safetyNumber = safetyNumber,
                )
            }

            if (policy == PeerTrustPolicy.STRICT_VERIFIED_ONLY && !existingByNode.verifiedByUser) {
                return PeerTrustDecision.UnverifiedPeerBlockedByStrictPolicy(
                    nodeIdHex = nodeIdHex,
                    safetyNumber = safetyNumber,
                )
            }

            repository.upsert(
                existingByNode.copy(
                    displayName = displayName.ifBlank { existingByNode.displayName },
                    staticDhPublicKeyBytes = peerStaticDhPublicKey.copyOf(),
                    safetyFingerprint = safetyNumber.shortHexFingerprint,
                    lastSeenEpochMs = now,
                    bluetoothAddress = bluetoothAddress ?: existingByNode.bluetoothAddress,
                ),
            )
            val level = if (existingByNode.verifiedByUser) {
                SecurityLevel.VERIFIED_E2EE
            } else {
                SecurityLevel.TOFU_AUTHENTICATED_E2EE
            }
            return PeerTrustDecision.Allowed(
                securityLevel = level,
                safetyNumber = safetyNumber,
                newlyPinnedTofu = false,
            )
        }

        // 3. Brand new peer
        if (policy == PeerTrustPolicy.STRICT_VERIFIED_ONLY) {
            return PeerTrustDecision.UnverifiedPeerBlockedByStrictPolicy(
                nodeIdHex = nodeIdHex,
                safetyNumber = safetyNumber,
            )
        }

        // TOFU: Pin on first authenticated encounter
        repository.upsert(
            PinnedPeerKey(
                nodeIdHex = nodeIdHex,
                displayName = displayName.ifBlank { "Node-${nodeIdHex.take(8)}" },
                signingPublicKeyBytes = peerSigningPublicKey.copyOf(),
                staticDhPublicKeyBytes = peerStaticDhPublicKey.copyOf(),
                safetyFingerprint = safetyNumber.shortHexFingerprint,
                verifiedByUser = false,
                firstSeenEpochMs = now,
                lastSeenEpochMs = now,
                bluetoothAddress = bluetoothAddress,
            ),
        )
        return PeerTrustDecision.Allowed(
            securityLevel = SecurityLevel.TOFU_AUTHENTICATED_E2EE,
            safetyNumber = safetyNumber,
            newlyPinnedTofu = true,
        )
    }

    /**
     * Explicitly marks a peer's Ed25519 identity key as out-of-band verified by the user
     * (after comparing Safety Numbers visually/verbally). Also used to pre-enroll verified peers
     * under `STRICT_VERIFIED_ONLY` or explicitly accept a legitimate device reset key rotation.
     */
    fun markPeerVerified(
        localSigningPublicKey: ByteArray,
        peerSigningPublicKey: ByteArray,
        peerStaticDhPublicKey: ByteArray = ByteArray(CryptoPrimitives.X25519_PUBLIC_KEY_BYTES),
        displayName: String = "",
        bluetoothAddress: String? = null,
    ): PinnedPeerKey = synchronized(lock) {
        val nodeIdBytes = CryptoPrimitives.deriveNodeIdBytes(peerSigningPublicKey)
        val nodeIdHex = nodeIdBytes.toHexLower()
        val safety = SafetyNumber.compute(localSigningPublicKey, peerSigningPublicKey)
        val now = clockMs()

        // If bluetoothAddress previously mapped to an older rotated key, remove old stale pin on explicit user re-verify
        if (!bluetoothAddress.isNullOrBlank()) {
            val oldByBt = repository.findByBluetoothAddress(bluetoothAddress)
            if (oldByBt != null && oldByBt.nodeIdHex != nodeIdHex) {
                repository.remove(oldByBt.nodeIdHex)
            }
        }

        val existing = repository.findByNodeIdHex(nodeIdHex)
        val updated = PinnedPeerKey(
            nodeIdHex = nodeIdHex,
            displayName = displayName.ifBlank { existing?.displayName ?: "Node-${nodeIdHex.take(8)}" },
            signingPublicKeyBytes = peerSigningPublicKey.copyOf(),
            staticDhPublicKeyBytes = if (peerStaticDhPublicKey.any { it != 0.toByte() }) {
                peerStaticDhPublicKey.copyOf()
            } else {
                existing?.staticDhPublicKeyBytes ?: ByteArray(CryptoPrimitives.X25519_PUBLIC_KEY_BYTES)
            },
            safetyFingerprint = safety.shortHexFingerprint,
            verifiedByUser = true,
            firstSeenEpochMs = existing?.firstSeenEpochMs ?: now,
            lastSeenEpochMs = now,
            bluetoothAddress = bluetoothAddress ?: existing?.bluetoothAddress,
        )
        repository.upsert(updated)
        updated
    }

    fun unverifyPeer(nodeIdHex: String) {
        synchronized(lock) {
            val existing = repository.findByNodeIdHex(nodeIdHex) ?: return
            repository.upsert(existing.copy(verifiedByUser = false))
        }
    }

    fun getPinnedPeer(nodeIdHex: String): PinnedPeerKey? = repository.findByNodeIdHex(nodeIdHex)

    companion object {
        fun encodeBase64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)
        fun decodeBase64(b64: String): ByteArray = Base64.getDecoder().decode(b64)
    }
}
