package com.dialmesh.storage

import android.content.Context
import com.dialmesh.diagnostics.DialMeshLogger
import com.dialmesh.diagnostics.NoOpLogger
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class TrustedPeerRecord(
    val nodeIdHex: String,
    val displayName: String,
    val signingPublicKeyBase64: String,
    val dhPublicKeyBase64: String,
    val safetyFingerprint: String,
    val verifiedByUser: Boolean,
    val firstSeenEpochMs: Long,
    val lastSeenEpochMs: Long,
    val bluetoothAddress: String? = null,
) {
    fun normalized(): TrustedPeerRecord = copy(
        nodeIdHex = nodeIdHex.trim().lowercase(Locale.ROOT),
        displayName = displayName.trim().take(DialMeshSettings.MAX_DISPLAY_NAME_LENGTH),
    )
}

@Serializable
data class LocalNodeMetadata(
    val nodeIdHex: String,
    val signingPublicKeyBase64: String,
    val dhPublicKeyBase64: String = "",
    val createdAtEpochMs: Long,
) {
    fun normalized(): LocalNodeMetadata = copy(
        nodeIdHex = nodeIdHex.trim().lowercase(Locale.ROOT),
    )
}

interface TrustedPeerStore {
    val peers: StateFlow<Map<String, TrustedPeerRecord>>
    val localMetadata: StateFlow<LocalNodeMetadata?>

    suspend fun getLocalMetadata(): LocalNodeMetadata?
    suspend fun saveLocalMetadata(metadata: LocalNodeMetadata)

    suspend fun getPeer(nodeIdHex: String): TrustedPeerRecord?
    suspend fun upsertPeer(record: TrustedPeerRecord)
    suspend fun setPeerVerified(nodeIdHex: String, verified: Boolean): Boolean
    suspend fun updateLastSeen(
        nodeIdHex: String,
        lastSeenEpochMs: Long,
        bluetoothAddress: String? = null,
    ): Boolean
    suspend fun removePeer(nodeIdHex: String): Boolean
    suspend fun clearPeers()
}

class InMemoryTrustedPeerStore : TrustedPeerStore {
    private val mutex = Mutex()
    private val _peers = MutableStateFlow<Map<String, TrustedPeerRecord>>(emptyMap())
    private val _localMetadata = MutableStateFlow<LocalNodeMetadata?>(null)

    override val peers: StateFlow<Map<String, TrustedPeerRecord>> = _peers.asStateFlow()
    override val localMetadata: StateFlow<LocalNodeMetadata?> = _localMetadata.asStateFlow()

    override suspend fun getLocalMetadata(): LocalNodeMetadata? = _localMetadata.value

    override suspend fun saveLocalMetadata(metadata: LocalNodeMetadata) {
        mutex.withLock {
            _localMetadata.value = metadata.normalized()
        }
    }

    override suspend fun getPeer(nodeIdHex: String): TrustedPeerRecord? =
        _peers.value[nodeIdHex.trim().lowercase(Locale.ROOT)]

    override suspend fun upsertPeer(record: TrustedPeerRecord) {
        val norm = record.normalized()
        mutex.withLock {
            val next = LinkedHashMap(_peers.value)
            next[norm.nodeIdHex] = norm
            _peers.value = next
        }
    }

    override suspend fun setPeerVerified(nodeIdHex: String, verified: Boolean): Boolean {
        val key = nodeIdHex.trim().lowercase(Locale.ROOT)
        return mutex.withLock {
            val existing = _peers.value[key] ?: return@withLock false
            val next = LinkedHashMap(_peers.value)
            next[key] = existing.copy(verifiedByUser = verified)
            _peers.value = next
            true
        }
    }

    override suspend fun updateLastSeen(
        nodeIdHex: String,
        lastSeenEpochMs: Long,
        bluetoothAddress: String?,
    ): Boolean {
        val key = nodeIdHex.trim().lowercase(Locale.ROOT)
        return mutex.withLock {
            val existing = _peers.value[key] ?: return@withLock false
            val next = LinkedHashMap(_peers.value)
            next[key] = existing.copy(
                lastSeenEpochMs = maxOf(existing.lastSeenEpochMs, lastSeenEpochMs),
                bluetoothAddress = bluetoothAddress ?: existing.bluetoothAddress,
            )
            _peers.value = next
            true
        }
    }

    override suspend fun removePeer(nodeIdHex: String): Boolean {
        val key = nodeIdHex.trim().lowercase(Locale.ROOT)
        return mutex.withLock {
            if (!_peers.value.containsKey(key)) return@withLock false
            val next = LinkedHashMap(_peers.value)
            next.remove(key)
            _peers.value = next
            true
        }
    }

    override suspend fun clearPeers() {
        mutex.withLock {
            _peers.value = emptyMap()
        }
    }
}

@Serializable
private data class PersistedTrustDatabase(
    val localMetadata: LocalNodeMetadata? = null,
    val peers: List<TrustedPeerRecord> = emptyList(),
)

/**
 * Atomic JSON file-backed [TrustedPeerStore] storing public peer trust records and local public metadata.
 * Private keys are NEVER stored here; `:security` encrypts private keys separately via AndroidKeyStore + [KeyBlobStore].
 */
class FileTrustedPeerStore(
    private val storageDir: File,
    private val logger: DialMeshLogger = NoOpLogger,
) : TrustedPeerStore {

    constructor(
        context: Context,
        logger: DialMeshLogger = NoOpLogger,
    ) : this(File(context.applicationContext.filesDir, "dialmesh_trust"), logger)

    private val mutex = Mutex()
    private val dbFile = File(storageDir, "trusted_peers.json")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private var loaded = false
    private val _peers = MutableStateFlow<Map<String, TrustedPeerRecord>>(emptyMap())
    private val _localMetadata = MutableStateFlow<LocalNodeMetadata?>(null)

    override val peers: StateFlow<Map<String, TrustedPeerRecord>> = _peers.asStateFlow()
    override val localMetadata: StateFlow<LocalNodeMetadata?> = _localMetadata.asStateFlow()

    init {
        loadSynchronouslyIfPresent()
    }

    override suspend fun getLocalMetadata(): LocalNodeMetadata? = mutex.withLock {
        ensureLoadedLocked()
        _localMetadata.value
    }

    override suspend fun saveLocalMetadata(metadata: LocalNodeMetadata) {
        mutex.withLock {
            ensureLoadedLocked()
            val norm = metadata.normalized()
            _localMetadata.value = norm
            persistLocked()
        }
    }

    override suspend fun getPeer(nodeIdHex: String): TrustedPeerRecord? = mutex.withLock {
        ensureLoadedLocked()
        _peers.value[nodeIdHex.trim().lowercase(Locale.ROOT)]
    }

    override suspend fun upsertPeer(record: TrustedPeerRecord) {
        val norm = record.normalized()
        mutex.withLock {
            ensureLoadedLocked()
            val next = LinkedHashMap(_peers.value)
            next[norm.nodeIdHex] = norm
            _peers.value = next
            persistLocked()
        }
    }

    override suspend fun setPeerVerified(nodeIdHex: String, verified: Boolean): Boolean = mutex.withLock {
        ensureLoadedLocked()
        val key = nodeIdHex.trim().lowercase(Locale.ROOT)
        val existing = _peers.value[key] ?: return@withLock false
        val next = LinkedHashMap(_peers.value)
        next[key] = existing.copy(verifiedByUser = verified)
        _peers.value = next
        persistLocked()
        true
    }

    override suspend fun updateLastSeen(
        nodeIdHex: String,
        lastSeenEpochMs: Long,
        bluetoothAddress: String?,
    ): Boolean = mutex.withLock {
        ensureLoadedLocked()
        val key = nodeIdHex.trim().lowercase(Locale.ROOT)
        val existing = _peers.value[key] ?: return@withLock false
        val next = LinkedHashMap(_peers.value)
        next[key] = existing.copy(
            lastSeenEpochMs = maxOf(existing.lastSeenEpochMs, lastSeenEpochMs),
            bluetoothAddress = bluetoothAddress ?: existing.bluetoothAddress,
        )
        _peers.value = next
        persistLocked()
        true
    }

    override suspend fun removePeer(nodeIdHex: String): Boolean = mutex.withLock {
        ensureLoadedLocked()
        val key = nodeIdHex.trim().lowercase(Locale.ROOT)
        if (!_peers.value.containsKey(key)) return@withLock false
        val next = LinkedHashMap(_peers.value)
        next.remove(key)
        _peers.value = next
        persistLocked()
        true
    }

    override suspend fun clearPeers() {
        mutex.withLock {
            ensureLoadedLocked()
            _peers.value = emptyMap()
            persistLocked()
        }
    }

    private fun loadSynchronouslyIfPresent() {
        try {
            if (!dbFile.exists()) {
                loaded = true
                return
            }
            val content = dbFile.readText(Charsets.UTF_8)
            val parsed = json.decodeFromString<PersistedTrustDatabase>(content)
            _localMetadata.value = parsed.localMetadata?.normalized()
            val map = LinkedHashMap<String, TrustedPeerRecord>()
            for (record in parsed.peers) {
                val norm = record.normalized()
                map[norm.nodeIdHex] = norm
            }
            _peers.value = map
            loaded = true
        } catch (e: Exception) {
            logger.e(TAG, "Failed loading trusted peer database; starting clean", e)
            loaded = true
        }
    }

    private fun ensureLoadedLocked() {
        if (!loaded) {
            loadSynchronouslyIfPresent()
        }
    }

    private suspend fun persistLocked(): Unit = withContext(Dispatchers.IO) {
        try {
            if (!storageDir.exists() && !storageDir.mkdirs() && !storageDir.exists()) {
                throw IOException("Unable to create trust storage directory")
            }
            val payload = PersistedTrustDatabase(
                localMetadata = _localMetadata.value,
                peers = _peers.value.values.toList(),
            )
            val encoded = json.encodeToString(payload)
            val tmpFile = File(storageDir, "trusted_peers.json.tmp")
            tmpFile.writeText(encoded, Charsets.UTF_8)
            if (dbFile.exists() && !tmpFile.renameTo(dbFile)) {
                dbFile.writeText(encoded, Charsets.UTF_8)
                tmpFile.delete()
            } else if (!dbFile.exists()) {
                if (!tmpFile.renameTo(dbFile)) {
                    dbFile.writeText(encoded, Charsets.UTF_8)
                    tmpFile.delete()
                }
            }
        } catch (e: Exception) {
            logger.e(TAG, "Failed persisting trusted peer database", e)
            throw e
        }
    }

    companion object {
        private const val TAG = "TrustedPeerStore"
    }
}
