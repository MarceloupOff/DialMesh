package com.dialmesh.storage

import android.content.Context
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Storage helper for opaque encrypted key blobs managed by `:security` (e.g., AndroidKeyStore AES-GCM wrapped private keys).
 * Never interprets or logs key bytes.
 */
interface KeyBlobStore {
    suspend fun writeBlob(alias: String, encryptedBytes: ByteArray)
    suspend fun readBlob(alias: String): ByteArray?
    suspend fun deleteBlob(alias: String): Boolean
    suspend fun exists(alias: String): Boolean
}

class InMemoryKeyBlobStore : KeyBlobStore {
    private val mutex = Mutex()
    private val blobs = HashMap<String, ByteArray>()

    override suspend fun writeBlob(alias: String, encryptedBytes: ByteArray) {
        val safeAlias = sanitizeAlias(alias)
        mutex.withLock {
            blobs[safeAlias] = encryptedBytes.copyOf()
        }
    }

    override suspend fun readBlob(alias: String): ByteArray? {
        val safeAlias = sanitizeAlias(alias)
        return mutex.withLock {
            blobs[safeAlias]?.copyOf()
        }
    }

    override suspend fun deleteBlob(alias: String): Boolean {
        val safeAlias = sanitizeAlias(alias)
        return mutex.withLock {
            val removed = blobs.remove(safeAlias)
            removed?.fill(0)
            removed != null
        }
    }

    override suspend fun exists(alias: String): Boolean {
        val safeAlias = sanitizeAlias(alias)
        return mutex.withLock {
            blobs.containsKey(safeAlias)
        }
    }
}

class FileKeyBlobStore(
    private val blobDir: File,
) : KeyBlobStore {

    constructor(context: Context) : this(File(context.applicationContext.filesDir, "dialmesh_keyblobs"))

    private val mutex = Mutex()

    override suspend fun writeBlob(alias: String, encryptedBytes: ByteArray): Unit = withContext(Dispatchers.IO) {
        val safeAlias = sanitizeAlias(alias)
        val snapshot = encryptedBytes.copyOf()
        mutex.withLock {
            if (!blobDir.exists() && !blobDir.mkdirs() && !blobDir.exists()) {
                throw IOException("Unable to create keyblob directory")
            }
            val target = File(blobDir, "$safeAlias.blob")
            val tmp = File(blobDir, "$safeAlias.blob.tmp")
            tmp.writeBytes(snapshot)
            if (target.exists() && !tmp.renameTo(target)) {
                target.writeBytes(snapshot)
                tmp.delete()
            } else if (!target.exists() && !tmp.renameTo(target)) {
                target.writeBytes(snapshot)
                tmp.delete()
            }
        }
    }

    override suspend fun readBlob(alias: String): ByteArray? = withContext(Dispatchers.IO) {
        val safeAlias = sanitizeAlias(alias)
        mutex.withLock {
            val target = File(blobDir, "$safeAlias.blob")
            if (target.exists()) target.readBytes() else null
        }
    }

    override suspend fun deleteBlob(alias: String): Boolean = withContext(Dispatchers.IO) {
        val safeAlias = sanitizeAlias(alias)
        mutex.withLock {
            val target = File(blobDir, "$safeAlias.blob")
            if (!target.exists()) return@withLock false
            val len = target.length().toInt().coerceIn(0, 65_536)
            if (len > 0) {
                runCatching { target.writeBytes(ByteArray(len)) }
            }
            target.delete()
        }
    }

    override suspend fun exists(alias: String): Boolean = withContext(Dispatchers.IO) {
        val safeAlias = sanitizeAlias(alias)
        mutex.withLock {
            File(blobDir, "$safeAlias.blob").exists()
        }
    }
}

private val ALIAS_REGEX = Regex("^[a-zA-Z0-9._-]{1,64}$")

private fun sanitizeAlias(alias: String): String {
    val trimmed = alias.trim()
    require(ALIAS_REGEX.matches(trimmed) && !trimmed.contains("..")) {
        "Invalid key blob alias"
    }
    return trimmed
}
