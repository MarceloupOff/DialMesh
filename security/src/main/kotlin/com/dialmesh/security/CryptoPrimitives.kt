package com.dialmesh.security

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer

/**
 * Core, standard, zero-homegrown cryptographic primitives for DialMesh.
 *
 * - Identity signatures: RFC 8032 Ed25519 (32-byte keys, 64-byte signatures)
 * - Ephemeral key agreement: RFC 7748 X25519 (32-byte keys, 32-byte shared secret)
 * - Key derivation: RFC 5869 HKDF-SHA256
 * - Authenticated Encryption: RFC 8439 ChaCha20-Poly1305 (or NIST AES-256-GCM) with 96-bit nonce and AAD
 * - Hashing: FIPS 180-4 SHA-256
 */
object CryptoPrimitives {

    const val ED25519_PRIVATE_KEY_BYTES = 32
    const val ED25519_PUBLIC_KEY_BYTES = 32
    const val ED25519_SIGNATURE_BYTES = 64

    const val X25519_PRIVATE_KEY_BYTES = 32
    const val X25519_PUBLIC_KEY_BYTES = 32
    const val X25519_SHARED_SECRET_BYTES = 32

    const val NODE_ID_BYTES = 16
    const val NONCE_32_BYTES = 32
    const val AEAD_KEY_BYTES = 32
    const val AEAD_NONCE_BYTES = 12
    const val AEAD_TAG_BYTES = 16
    const val SHA256_BYTES = 32

    private val secureRandom = SecureRandom()

    enum class AeadCipherSuite(val jcaTransformation: String) {
        CHACHA20_POLY1305("ChaCha20-Poly1305"),
        AES_256_GCM("AES/GCM/NoPadding"),
    }

    /** Generates cryptographically secure random bytes. */
    fun randomBytes(length: Int): ByteArray {
        require(length >= 0) { "length must be non-negative: $length" }
        return ByteArray(length).also { if (length > 0) secureRandom.nextBytes(it) }
    }

    /** Computes standard SHA-256 over one or more byte arrays without concatenating copies. */
    fun sha256(vararg chunks: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256")
        for (chunk in chunks) {
            digest.update(chunk)
        }
        return digest.digest()
    }

    /** Constant-time byte array equality check. */
    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        return MessageDigest.isEqual(a, b)
    }

    /** Securely overwrites sensitive key material in memory. */
    fun zeroize(vararg buffers: ByteArray?) {
        for (buffer in buffers) {
            buffer?.fill(0)
        }
    }

    /**
     * Derives the canonical 128-bit (16-byte) NodeId from a raw 32-byte Ed25519 public key:
     * `NodeId = SHA-256(ed25519PublicKeyBytes)[0..15]`.
     */
    fun deriveNodeIdBytes(ed25519PublicKeyBytes: ByteArray): ByteArray {
        require(ed25519PublicKeyBytes.size == ED25519_PUBLIC_KEY_BYTES) {
            "Ed25519 public key must be $ED25519_PUBLIC_KEY_BYTES bytes, got ${ed25519PublicKeyBytes.size}"
        }
        return sha256(ed25519PublicKeyBytes).copyOfRange(0, NODE_ID_BYTES)
    }

    /** Verifies in constant time that [claimedNodeIdBytes] matches `SHA-256(ed25519PublicKeyBytes)[0..15]`. */
    fun verifyNodeIdBinding(claimedNodeIdBytes: ByteArray, ed25519PublicKeyBytes: ByteArray): Boolean {
        if (claimedNodeIdBytes.size != NODE_ID_BYTES || ed25519PublicKeyBytes.size != ED25519_PUBLIC_KEY_BYTES) {
            return false
        }
        val expected = deriveNodeIdBytes(ed25519PublicKeyBytes)
        return constantTimeEquals(claimedNodeIdBytes, expected)
    }

    // ---- Ed25519 (RFC 8032) ----

    class Ed25519RawKeyPair(
        val privateKeySeed: ByteArray,
        val publicKeyBytes: ByteArray,
    ) {
        init {
            require(privateKeySeed.size == ED25519_PRIVATE_KEY_BYTES) { "Invalid Ed25519 private seed length" }
            require(publicKeyBytes.size == ED25519_PUBLIC_KEY_BYTES) { "Invalid Ed25519 public key length" }
        }

        fun destroy() {
            zeroize(privateKeySeed)
        }
    }

    fun generateEd25519KeyPair(random: SecureRandom = secureRandom): Ed25519RawKeyPair {
        val privParams = Ed25519PrivateKeyParameters(random)
        val pubParams = privParams.generatePublicKey()
        return Ed25519RawKeyPair(
            privateKeySeed = privParams.encoded,
            publicKeyBytes = pubParams.encoded,
        )
    }

    fun ed25519PublicKeyFromPrivateSeed(privateKeySeed: ByteArray): ByteArray {
        require(privateKeySeed.size == ED25519_PRIVATE_KEY_BYTES) {
            "Ed25519 private seed must be $ED25519_PRIVATE_KEY_BYTES bytes"
        }
        val privParams = Ed25519PrivateKeyParameters(privateKeySeed, 0)
        return privParams.generatePublicKey().encoded
    }

    fun ed25519Sign(privateKeySeed: ByteArray, message: ByteArray): ByteArray {
        require(privateKeySeed.size == ED25519_PRIVATE_KEY_BYTES) {
            "Ed25519 private seed must be $ED25519_PRIVATE_KEY_BYTES bytes"
        }
        val privParams = Ed25519PrivateKeyParameters(privateKeySeed, 0)
        val signer = Ed25519Signer()
        signer.init(true, privParams)
        signer.update(message, 0, message.size)
        return signer.generateSignature()
    }

    fun ed25519Verify(publicKeyBytes: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKeyBytes.size != ED25519_PUBLIC_KEY_BYTES || signature.size != ED25519_SIGNATURE_BYTES) {
            return false
        }
        return try {
            val pubParams = Ed25519PublicKeyParameters(publicKeyBytes, 0)
            val verifier = Ed25519Signer()
            verifier.init(false, pubParams)
            verifier.update(message, 0, message.size)
            verifier.verifySignature(signature)
        } catch (_: Exception) {
            false
        }
    }

    // ---- X25519 (RFC 7748) ----

    class X25519RawKeyPair(
        val privateKeyBytes: ByteArray,
        val publicKeyBytes: ByteArray,
    ) {
        init {
            require(privateKeyBytes.size == X25519_PRIVATE_KEY_BYTES) { "Invalid X25519 private key length" }
            require(publicKeyBytes.size == X25519_PUBLIC_KEY_BYTES) { "Invalid X25519 public key length" }
        }

        fun destroy() {
            zeroize(privateKeyBytes)
        }
    }

    fun generateX25519KeyPair(random: SecureRandom = secureRandom): X25519RawKeyPair {
        val privParams = X25519PrivateKeyParameters(random)
        val pubParams = privParams.generatePublicKey()
        return X25519RawKeyPair(
            privateKeyBytes = privParams.encoded,
            publicKeyBytes = pubParams.encoded,
        )
    }

    fun x25519PublicKeyFromPrivate(privateKeyBytes: ByteArray): ByteArray {
        require(privateKeyBytes.size == X25519_PRIVATE_KEY_BYTES) {
            "X25519 private key must be $X25519_PRIVATE_KEY_BYTES bytes"
        }
        return X25519PrivateKeyParameters(privateKeyBytes, 0).generatePublicKey().encoded
    }

    /**
     * Computes RFC 7748 X25519 shared secret and rejects all-zero low-order point outputs.
     */
    fun x25519SharedSecret(localPrivateKeyBytes: ByteArray, remotePublicKeyBytes: ByteArray): ByteArray {
        if (localPrivateKeyBytes.size != X25519_PRIVATE_KEY_BYTES) {
            throw SecurityException("Invalid local X25519 private key size: ${localPrivateKeyBytes.size}")
        }
        if (remotePublicKeyBytes.size != X25519_PUBLIC_KEY_BYTES) {
            throw SecurityException("Invalid remote X25519 public key size: ${remotePublicKeyBytes.size}")
        }
        val privParams = try {
            X25519PrivateKeyParameters(localPrivateKeyBytes, 0)
        } catch (e: Exception) {
            throw SecurityException("Invalid local X25519 private key", e)
        }
        val pubParams = try {
            X25519PublicKeyParameters(remotePublicKeyBytes, 0)
        } catch (e: Exception) {
            throw SecurityException("Invalid remote X25519 public key", e)
        }
        val sharedSecret = ByteArray(X25519_SHARED_SECRET_BYTES)
        val agreement = X25519Agreement()
        agreement.init(privParams)
        agreement.calculateAgreement(pubParams, sharedSecret, 0)

        // RFC 7748 Section 6.1: Reject all-zero shared secret (small-subgroup / contributory check)
        val allZero = ByteArray(X25519_SHARED_SECRET_BYTES)
        if (constantTimeEquals(sharedSecret, allZero)) {
            zeroize(sharedSecret)
            throw SecurityException("Rejected non-contributory all-zero X25519 shared secret")
        }
        return sharedSecret
    }

    // ---- RFC 5869 HKDF-SHA256 ----

    fun hkdfExtract(salt: ByteArray?, ikm: ByteArray): ByteArray {
        val actualSalt = if (salt == null || salt.isEmpty()) ByteArray(SHA256_BYTES) else salt
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(actualSalt, "HmacSHA256"))
        return mac.doFinal(ikm)
    }

    fun hkdfExpand(prk: ByteArray, info: ByteArray, outputLength: Int): ByteArray {
        require(prk.size >= SHA256_BYTES) { "HKDF PRK must be at least $SHA256_BYTES bytes" }
        require(outputLength in 1..(255 * SHA256_BYTES)) { "Invalid HKDF outputLength: $outputLength" }

        val mac = Mac.getInstance("HmacSHA256")
        val keySpec = SecretKeySpec(prk, "HmacSHA256")
        val result = ByteArray(outputLength)
        var offset = 0
        var counter = 1
        var previousT = ByteArray(0)

        while (offset < outputLength) {
            mac.init(keySpec)
            mac.update(previousT)
            mac.update(info)
            mac.update(counter.toByte())
            val nextT = mac.doFinal()
            zeroize(previousT)
            previousT = nextT

            val toCopy = minOf(nextT.size, outputLength - offset)
            System.arraycopy(nextT, 0, result, offset, toCopy)
            offset += toCopy
            counter++
        }
        zeroize(previousT)
        return result
    }

    fun hkdfSha256(
        ikm: ByteArray,
        salt: ByteArray?,
        info: ByteArray,
        outputLength: Int = AEAD_KEY_BYTES,
    ): ByteArray {
        val prk = hkdfExtract(salt = salt, ikm = ikm)
        return try {
            hkdfExpand(prk = prk, info = info, outputLength = outputLength)
        } finally {
            zeroize(prk)
        }
    }

    // ---- AEAD Nonce & Encryption (ChaCha20-Poly1305 / AES-256-GCM) ----

    /**
     * Deterministically constructs a 96-bit (12-byte) AEAD nonce from:
     * - bytes [0..3]: 32-bit big-endian epoch / rotation counter
     * - bytes [4..11]: 64-bit big-endian monotonic packet sequence number
     */
    fun buildDeterministicNonce96(epoch: Int, packetSequence: Long): ByteArray {
        require(epoch >= 0) { "Epoch must be non-negative: $epoch" }
        require(packetSequence >= 0L) { "Packet sequence must be non-negative: $packetSequence" }
        val buffer = ByteBuffer.allocate(AEAD_NONCE_BYTES).order(ByteOrder.BIG_ENDIAN)
        buffer.putInt(epoch)
        buffer.putLong(packetSequence)
        return buffer.array()
    }

    fun aeadEncrypt(
        key: ByteArray,
        nonce12: ByteArray,
        plaintext: ByteArray,
        aad: ByteArray,
        suite: AeadCipherSuite = AeadCipherSuite.CHACHA20_POLY1305,
    ): ByteArray {
        require(key.size == AEAD_KEY_BYTES) { "AEAD key must be $AEAD_KEY_BYTES bytes" }
        require(nonce12.size == AEAD_NONCE_BYTES) { "AEAD nonce must be $AEAD_NONCE_BYTES bytes" }
        return try {
            when (suite) {
                AeadCipherSuite.CHACHA20_POLY1305 -> {
                    val cipher = Cipher.getInstance("ChaCha20-Poly1305")
                    val keySpec = SecretKeySpec(key, "ChaCha20")
                    cipher.init(Cipher.ENCRYPT_MODE, keySpec, IvParameterSpec(nonce12))
                    if (aad.isNotEmpty()) cipher.updateAAD(aad)
                    cipher.doFinal(plaintext)
                }
                AeadCipherSuite.AES_256_GCM -> {
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    val keySpec = SecretKeySpec(key, "AES")
                    cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(AEAD_TAG_BYTES * 8, nonce12))
                    if (aad.isNotEmpty()) cipher.updateAAD(aad)
                    cipher.doFinal(plaintext)
                }
            }
        } catch (e: GeneralSecurityException) {
            throw SecurityException("AEAD encryption failed (${suite.name})", e)
        }
    }

    fun aeadDecrypt(
        key: ByteArray,
        nonce12: ByteArray,
        ciphertextWithTag: ByteArray,
        aad: ByteArray,
        suite: AeadCipherSuite = AeadCipherSuite.CHACHA20_POLY1305,
    ): ByteArray {
        require(key.size == AEAD_KEY_BYTES) { "AEAD key must be $AEAD_KEY_BYTES bytes" }
        require(nonce12.size == AEAD_NONCE_BYTES) { "AEAD nonce must be $AEAD_NONCE_BYTES bytes" }
        if (ciphertextWithTag.size < AEAD_TAG_BYTES) {
            throw SecurityException("Ciphertext too short (${ciphertextWithTag.size} < $AEAD_TAG_BYTES)")
        }
        return try {
            when (suite) {
                AeadCipherSuite.CHACHA20_POLY1305 -> {
                    val cipher = Cipher.getInstance("ChaCha20-Poly1305")
                    val keySpec = SecretKeySpec(key, "ChaCha20")
                    cipher.init(Cipher.DECRYPT_MODE, keySpec, IvParameterSpec(nonce12))
                    if (aad.isNotEmpty()) cipher.updateAAD(aad)
                    cipher.doFinal(ciphertextWithTag)
                }
                AeadCipherSuite.AES_256_GCM -> {
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    val keySpec = SecretKeySpec(key, "AES")
                    cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(AEAD_TAG_BYTES * 8, nonce12))
                    if (aad.isNotEmpty()) cipher.updateAAD(aad)
                    cipher.doFinal(ciphertextWithTag)
                }
            }
        } catch (e: GeneralSecurityException) {
            throw SecurityException("AEAD authentication tag verification failed (${suite.name})", e)
        }
    }
}
