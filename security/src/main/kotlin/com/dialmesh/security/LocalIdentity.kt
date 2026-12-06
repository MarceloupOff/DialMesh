package com.dialmesh.security

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/**
 * Long-term cryptographic identity of a DialMesh node.
 *
 * - Uses RFC 8032 `Ed25519` for signing handshakes and route announcements.
 * - `nodeIdBytes` (128-bit / 16 bytes) is deterministically derived as
 *   `SHA-256(signingPublicKeyBytes)[0..15]`.
 * - Optionally carries a static `X25519` public key (`staticDhPublicKeyBytes`) for metadata/storage compatibility,
 *   while all session key agreements strictly use fresh ephemeral `X25519` keypairs for Forward Secrecy.
 */
class LocalIdentity internal constructor(
    private val signingPrivateSeed: ByteArray,
    private val signingPublicKey: ByteArray,
    private val staticDhPrivateKey: ByteArray,
    private val staticDhPublicKey: ByteArray,
) : AutoCloseable {

    @Volatile
    private var destroyed: Boolean = false

    init {
        require(signingPrivateSeed.size == CryptoPrimitives.ED25519_PRIVATE_KEY_BYTES)
        require(signingPublicKey.size == CryptoPrimitives.ED25519_PUBLIC_KEY_BYTES)
        require(staticDhPrivateKey.size == CryptoPrimitives.X25519_PRIVATE_KEY_BYTES)
        require(staticDhPublicKey.size == CryptoPrimitives.X25519_PUBLIC_KEY_BYTES)
    }

    val nodeIdBytes: ByteArray = CryptoPrimitives.deriveNodeIdBytes(signingPublicKey)

    val nodeIdHex: String = nodeIdBytes.toHexLower()

    val signingPublicKeyBytes: ByteArray
        get() = signingPublicKey.copyOf()

    val staticDhPublicKeyBytes: ByteArray
        get() = staticDhPublicKey.copyOf()

    val signingPublicKeyBase64: String
        get() = Base64.getEncoder().encodeToString(signingPublicKey)

    val staticDhPublicKeyBase64: String
        get() = Base64.getEncoder().encodeToString(staticDhPublicKey)

    val isDestroyed: Boolean
        get() = destroyed

    /** Signs arbitrary message bytes using the local Ed25519 identity private key. */
    fun sign(message: ByteArray): ByteArray {
        check(!destroyed) { "LocalIdentity has been destroyed" }
        return CryptoPrimitives.ed25519Sign(signingPrivateSeed, message)
    }

    /**
     * Computes an RFC 7748 X25519 shared secret between this node's static DH private key
     * and a sender's fresh ephemeral X25519 public key (used for asynchronous E2EE messaging).
     */
    fun computeStaticDhSharedSecret(peerEphemeralPublicKey: ByteArray): ByteArray {
        check(!destroyed) { "LocalIdentity has been destroyed" }
        return CryptoPrimitives.x25519SharedSecret(staticDhPrivateKey, peerEphemeralPublicKey)
    }

    /** Signs a domain-separated route announcement payload so peers can verify origin authenticity. */
    fun signRouteAnnouncement(routePayloadBytes: ByteArray): ByteArray {
        check(!destroyed) { "LocalIdentity has been destroyed" }
        val domain = ROUTE_ANNOUNCEMENT_DOMAIN
        val transcript = CryptoPrimitives.sha256(domain, nodeIdBytes, signingPublicKey, routePayloadBytes)
        return CryptoPrimitives.ed25519Sign(signingPrivateSeed, transcript)
    }

    internal fun serializeSecretMaterial(): ByteArray {
        check(!destroyed) { "LocalIdentity has been destroyed" }
        // Format: [version=1 (1B)][signingSeed (32B)][signingPub (32B)][staticDhPriv (32B)][staticDhPub (32B)] = 129B
        val buf = ByteBuffer.allocate(SERIALIZED_SECRET_BYTES).order(ByteOrder.BIG_ENDIAN)
        buf.put(SERIALIZATION_VERSION)
        buf.put(signingPrivateSeed)
        buf.put(signingPublicKey)
        buf.put(staticDhPrivateKey)
        buf.put(staticDhPublicKey)
        return buf.array()
    }

    override fun close() {
        destroyed = true
        CryptoPrimitives.zeroize(signingPrivateSeed, staticDhPrivateKey)
    }

    companion object {
        private const val SERIALIZATION_VERSION: Byte = 1
        private const val SERIALIZED_SECRET_BYTES =
            1 + CryptoPrimitives.ED25519_PRIVATE_KEY_BYTES +
                CryptoPrimitives.ED25519_PUBLIC_KEY_BYTES +
                CryptoPrimitives.X25519_PRIVATE_KEY_BYTES +
                CryptoPrimitives.X25519_PUBLIC_KEY_BYTES

        private val ROUTE_ANNOUNCEMENT_DOMAIN = "DialMesh-v1-RouteAnnouncement".encodeToByteArray()

        fun generate(): LocalIdentity {
            val edKp = CryptoPrimitives.generateEd25519KeyPair()
            val xKp = CryptoPrimitives.generateX25519KeyPair()
            return LocalIdentity(
                signingPrivateSeed = edKp.privateKeySeed,
                signingPublicKey = edKp.publicKeyBytes,
                staticDhPrivateKey = xKp.privateKeyBytes,
                staticDhPublicKey = xKp.publicKeyBytes,
            )
        }

        fun verifyRouteAnnouncement(
            claimedNodeIdBytes: ByteArray,
            peerSigningPublicKeyBytes: ByteArray,
            routePayloadBytes: ByteArray,
            signatureBytes: ByteArray,
        ): Boolean {
            if (!CryptoPrimitives.verifyNodeIdBinding(claimedNodeIdBytes, peerSigningPublicKeyBytes)) {
                return false
            }
            val transcript = CryptoPrimitives.sha256(
                ROUTE_ANNOUNCEMENT_DOMAIN,
                claimedNodeIdBytes,
                peerSigningPublicKeyBytes,
                routePayloadBytes,
            )
            return CryptoPrimitives.ed25519Verify(peerSigningPublicKeyBytes, transcript, signatureBytes)
        }

        internal fun deserializeSecretMaterial(bytes: ByteArray): LocalIdentity {
            if (bytes.size != SERIALIZED_SECRET_BYTES) {
                throw SecurityException("Corrupt serialized identity length: ${bytes.size}")
            }
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            val version = buf.get()
            if (version != SERIALIZATION_VERSION) {
                throw SecurityException("Unsupported serialized identity version: $version")
            }
            val edSeed = ByteArray(CryptoPrimitives.ED25519_PRIVATE_KEY_BYTES).also { buf.get(it) }
            val edPub = ByteArray(CryptoPrimitives.ED25519_PUBLIC_KEY_BYTES).also { buf.get(it) }
            val xPriv = ByteArray(CryptoPrimitives.X25519_PRIVATE_KEY_BYTES).also { buf.get(it) }
            val xPub = ByteArray(CryptoPrimitives.X25519_PUBLIC_KEY_BYTES).also { buf.get(it) }

            val derivedEdPub = CryptoPrimitives.ed25519PublicKeyFromPrivateSeed(edSeed)
            val derivedXPub = CryptoPrimitives.x25519PublicKeyFromPrivate(xPriv)
            if (!CryptoPrimitives.constantTimeEquals(edPub, derivedEdPub) ||
                !CryptoPrimitives.constantTimeEquals(xPub, derivedXPub)
            ) {
                CryptoPrimitives.zeroize(edSeed, xPriv)
                throw SecurityException("Corrupt identity keypair consistency check failed")
            }

            return LocalIdentity(
                signingPrivateSeed = edSeed,
                signingPublicKey = edPub,
                staticDhPrivateKey = xPriv,
                staticDhPublicKey = xPub,
            )
        }
    }
}

internal fun ByteArray.toHexLower(): String {
    val hexChars = "0123456789abcdef"
    val out = CharArray(size * 2)
    for (i in indices) {
        val v = this[i].toInt() and 0xFF
        out[i * 2] = hexChars[v ushr 4]
        out[i * 2 + 1] = hexChars[v and 0x0F]
    }
    return String(out)
}

internal fun String.hexToBytes(): ByteArray {
    val clean = trim()
    require(clean.length % 2 == 0) { "Hex string must have even length" }
    return ByteArray(clean.length / 2) { idx ->
        val hi = Character.digit(clean[idx * 2], 16)
        val lo = Character.digit(clean[idx * 2 + 1], 16)
        require(hi >= 0 && lo >= 0) { "Invalid hex character at index ${idx * 2}" }
        ((hi shl 4) or lo).toByte()
    }
}
