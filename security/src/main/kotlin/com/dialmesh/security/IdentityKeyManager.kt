package com.dialmesh.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Abstraction for wrapping/unwrapping secret identity blobs at rest.
 *
 * - On real Android devices (API 31+), [AndroidKeyStoreMasterKeyWrapper] generates and uses a
 *   non-exportable hardware/TEE-backed `AES-256-GCM` key in `AndroidKeyStore`.
 * - In JVM unit tests (where `AndroidKeyStore` provider is absent), [SoftwareMasterKeyWrapper]
 *   provides deterministic/authenticated `AES-256-GCM` wrapping with a distinct master key so
 *   encrypted-at-rest persistence, tamper detection, and reload paths are thoroughly exercised.
 */
interface MasterKeyWrapper {
    fun wrap(plaintext: ByteArray, aad: ByteArray): ByteArray
    fun unwrap(wrappedBlob: ByteArray, aad: ByteArray): ByteArray
}

class AndroidKeyStoreMasterKeyWrapper(
    private val keyAlias: String = DEFAULT_KEYSTORE_ALIAS,
) : MasterKeyWrapper {

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER).apply { load(null) }
        val existing = keyStore.getEntry(keyAlias, null) as? KeyStore.SecretKeyEntry
        if (existing != null) {
            return existing.secretKey
        }
        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE_PROVIDER,
        )
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    override fun wrap(plaintext: ByteArray, aad: ByteArray): ByteArray {
        val secretKey = getOrCreateSecretKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        if (aad.isNotEmpty()) cipher.updateAAD(aad)
        val iv = cipher.iv ?: throw SecurityException("AndroidKeyStore AES-GCM did not return IV")
        val ciphertext = cipher.doFinal(plaintext)

        val out = ByteBuffer.allocate(2 + iv.size + ciphertext.size).order(ByteOrder.BIG_ENDIAN)
        out.put(WRAP_FORMAT_VERSION)
        out.put(iv.size.toByte())
        out.put(iv)
        out.put(ciphertext)
        return out.array()
    }

    override fun unwrap(wrappedBlob: ByteArray, aad: ByteArray): ByteArray {
        if (wrappedBlob.size < 2 + CryptoPrimitives.AEAD_TAG_BYTES) {
            throw SecurityException("Wrapped identity blob truncated")
        }
        val buf = ByteBuffer.wrap(wrappedBlob).order(ByteOrder.BIG_ENDIAN)
        val version = buf.get()
        if (version != WRAP_FORMAT_VERSION) {
            throw SecurityException("Unsupported wrapped blob version: $version")
        }
        val ivLen = buf.get().toInt() and 0xFF
        if (ivLen !in 12..16 || buf.remaining() < ivLen + CryptoPrimitives.AEAD_TAG_BYTES) {
            throw SecurityException("Invalid IV length in wrapped identity blob: $ivLen")
        }
        val iv = ByteArray(ivLen).also { buf.get(it) }
        val ciphertext = ByteArray(buf.remaining()).also { buf.get(it) }

        val secretKey = getOrCreateSecretKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
        if (aad.isNotEmpty()) cipher.updateAAD(aad)
        return try {
            cipher.doFinal(ciphertext)
        } catch (e: Exception) {
            throw SecurityException("Failed to decrypt identity key from AndroidKeyStore", e)
        }
    }

    companion object {
        const val ANDROID_KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val DEFAULT_KEYSTORE_ALIAS = "com.dialmesh.security.identity_master_key_v1"
        private const val WRAP_FORMAT_VERSION: Byte = 1

        fun isAvailable(): Boolean {
            return try {
                val ks = KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER)
                ks.load(null)
                true
            } catch (_: Throwable) {
                false
            }
        }
    }
}

/**
 * Software AES-256-GCM master key wrapper used for JVM unit tests where `AndroidKeyStore` is absent.
 */
class SoftwareMasterKeyWrapper(
    masterKeyBytes: ByteArray = CryptoPrimitives.randomBytes(CryptoPrimitives.AEAD_KEY_BYTES),
) : MasterKeyWrapper {

    private val masterKey: ByteArray = masterKeyBytes.copyOf()

    init {
        require(masterKey.size == CryptoPrimitives.AEAD_KEY_BYTES) {
            "Software master key must be 32 bytes"
        }
    }

    override fun wrap(plaintext: ByteArray, aad: ByteArray): ByteArray {
        val nonce = CryptoPrimitives.randomBytes(CryptoPrimitives.AEAD_NONCE_BYTES)
        val ciphertext = CryptoPrimitives.aeadEncrypt(
            key = masterKey,
            nonce12 = nonce,
            plaintext = plaintext,
            aad = aad,
            suite = CryptoPrimitives.AeadCipherSuite.AES_256_GCM,
        )
        val out = ByteBuffer.allocate(2 + nonce.size + ciphertext.size).order(ByteOrder.BIG_ENDIAN)
        out.put(WRAP_FORMAT_VERSION)
        out.put(nonce.size.toByte())
        out.put(nonce)
        out.put(ciphertext)
        return out.array()
    }

    override fun unwrap(wrappedBlob: ByteArray, aad: ByteArray): ByteArray {
        if (wrappedBlob.size < 2 + CryptoPrimitives.AEAD_NONCE_BYTES + CryptoPrimitives.AEAD_TAG_BYTES) {
            throw SecurityException("Wrapped software identity blob truncated")
        }
        val buf = ByteBuffer.wrap(wrappedBlob).order(ByteOrder.BIG_ENDIAN)
        val version = buf.get()
        if (version != WRAP_FORMAT_VERSION) {
            throw SecurityException("Unsupported software wrapped blob version: $version")
        }
        val nonceLen = buf.get().toInt() and 0xFF
        if (nonceLen != CryptoPrimitives.AEAD_NONCE_BYTES ||
            buf.remaining() < nonceLen + CryptoPrimitives.AEAD_TAG_BYTES
        ) {
            throw SecurityException("Invalid nonce length in software wrapped blob: $nonceLen")
        }
        val nonce = ByteArray(nonceLen).also { buf.get(it) }
        val ciphertext = ByteArray(buf.remaining()).also { buf.get(it) }
        return CryptoPrimitives.aeadDecrypt(
            key = masterKey,
            nonce12 = nonce,
            ciphertextWithTag = ciphertext,
            aad = aad,
            suite = CryptoPrimitives.AeadCipherSuite.AES_256_GCM,
        )
    }

    companion object {
        private const val WRAP_FORMAT_VERSION: Byte = 1
    }
}

/** Raw encrypted byte persistence sink (can be backed by app private file, `:storage` KeyBlobStore, or memory). */
interface EncryptedBlobPersistence {
    fun read(key: String): ByteArray?
    fun write(key: String, bytes: ByteArray)
    fun delete(key: String)
}

class InMemoryBlobPersistence : EncryptedBlobPersistence {
    private val map = ConcurrentHashMap<String, ByteArray>()

    override fun read(key: String): ByteArray? = map[key]?.copyOf()

    override fun write(key: String, bytes: ByteArray) {
        map[key] = bytes.copyOf()
    }

    override fun delete(key: String) {
        map.remove(key)
    }
}

class DirectoryBlobPersistence(private val directory: File) : EncryptedBlobPersistence {
    init {
        if (!directory.exists()) {
            directory.mkdirs()
        }
    }

    private fun fileFor(key: String): File {
        val safeName = key.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        return File(directory, "$safeName.enc")
    }

    @Synchronized
    override fun read(key: String): ByteArray? {
        val file = fileFor(key)
        return if (file.exists()) file.readBytes() else null
    }

    @Synchronized
    override fun write(key: String, bytes: ByteArray) {
        val target = fileFor(key)
        val tmp = File(directory, "${target.name}.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
    }

    @Synchronized
    override fun delete(key: String) {
        fileFor(key).delete()
    }
}

/**
 * Manages generation, encrypted-at-rest persistence, and loading of the local node's [LocalIdentity].
 */
class IdentityKeyManager(
    private val persistence: EncryptedBlobPersistence,
    private val masterKeyWrapper: MasterKeyWrapper = defaultMasterKeyWrapper(),
    private val blobKey: String = DEFAULT_IDENTITY_BLOB_KEY,
) {
    private val lock = Any()

    @Volatile
    private var cachedIdentity: LocalIdentity? = null

    /** Loads the existing encrypted identity from storage, or generates & encrypts a new one on first boot. */
    fun getOrCreateIdentity(): LocalIdentity = synchronized(lock) {
        val existing = cachedIdentity
        if (existing != null && !existing.isDestroyed) {
            return existing
        }

        val wrapped = persistence.read(blobKey)
        if (wrapped != null) {
            val rawSecret = masterKeyWrapper.unwrap(wrapped, IDENTITY_STORAGE_AAD)
            val loaded = try {
                LocalIdentity.deserializeSecretMaterial(rawSecret)
            } finally {
                CryptoPrimitives.zeroize(rawSecret)
            }
            cachedIdentity = loaded
            return loaded
        }

        val fresh = LocalIdentity.generate()
        persistIdentityLocked(fresh)
        cachedIdentity = fresh
        return fresh
    }

    /** Forces rotation of the local long-term NodeIdentity and overwrites encrypted storage. */
    fun rotateIdentity(): LocalIdentity = synchronized(lock) {
        cachedIdentity?.close()
        val fresh = LocalIdentity.generate()
        persistIdentityLocked(fresh)
        cachedIdentity = fresh
        fresh
    }

    /** Clears in-memory cached secret material (does not delete persisted encrypted key). */
    fun evictFromMemory() = synchronized(lock) {
        cachedIdentity?.close()
        cachedIdentity = null
    }

    private fun persistIdentityLocked(identity: LocalIdentity) {
        val rawSecret = identity.serializeSecretMaterial()
        val wrapped = try {
            masterKeyWrapper.wrap(rawSecret, IDENTITY_STORAGE_AAD)
        } finally {
            CryptoPrimitives.zeroize(rawSecret)
        }
        persistence.write(blobKey, wrapped)
    }

    companion object {
        const val DEFAULT_IDENTITY_BLOB_KEY = "local_node_identity_v1"
        private val IDENTITY_STORAGE_AAD = "DialMesh-IdentityKeyStore-v1".encodeToByteArray()

        fun createForAndroid(context: Context): IdentityKeyManager {
            val dir = File(context.noBackupFilesDir, "dialmesh_keystore")
            return IdentityKeyManager(
                persistence = DirectoryBlobPersistence(dir),
                masterKeyWrapper = defaultMasterKeyWrapper(),
            )
        }

        fun defaultMasterKeyWrapper(): MasterKeyWrapper {
            return if (AndroidKeyStoreMasterKeyWrapper.isAvailable()) {
                AndroidKeyStoreMasterKeyWrapper()
            } else {
                SoftwareMasterKeyWrapper()
            }
        }
    }
}
