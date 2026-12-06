package com.dialmesh.storage

import android.content.Context
import com.dialmesh.diagnostics.DialMeshLogger
import com.dialmesh.diagnostics.NoOpLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.atomic.AtomicLong

@Serializable
enum class ConnectionHistoryEventType(val frenchLabel: String) {
    CONNECTED("Connecté"),
    DISCONNECTED("Déconnecté"),
    RECONNECTED("Reconnecté"),
    FAILED("Échec"),
}

/**
 * Local user-managed profile metadata for a discovered or paired peer:
 * custom local alias, favorite flag, and last observed connection metadata.
 */
@Serializable
data class PeerLocalProfile(
    val peerKey: String,
    val customAlias: String? = null,
    val isFavorite: Boolean = false,
    val lastConnectedEpochMs: Long? = null,
    val lastTransportLabel: String? = null,
)

/**
 * Bounded local connection history record (no secrets, no audio).
 */
@Serializable
data class ConnectionHistoryEntry(
    val id: Long,
    val peerKey: String,
    val peerName: String,
    val transportLabel: String,
    val eventType: ConnectionHistoryEventType,
    val detail: String,
    val timestampMs: Long,
)

@Serializable
private data class PeerProfileFilePayload(
    val profiles: Map<String, PeerLocalProfile> = emptyMap(),
    val history: List<ConnectionHistoryEntry> = emptyList(),
)

interface PeerLocalProfileStore {
    val profiles: StateFlow<Map<String, PeerLocalProfile>>
    val connectionHistory: StateFlow<List<ConnectionHistoryEntry>>

    suspend fun setCustomAlias(peerKey: String, alias: String?)
    suspend fun setFavorite(peerKey: String, favorite: Boolean)
    suspend fun recordConnectionEvent(
        peerKey: String,
        peerName: String,
        transportLabel: String,
        eventType: ConnectionHistoryEventType,
        detail: String,
        timestampMs: Long = System.currentTimeMillis(),
    )
    suspend fun clearHistory()
}

class InMemoryPeerLocalProfileStore : PeerLocalProfileStore {
    private val mutex = Mutex()
    private val idGen = AtomicLong(1L)
    private val _profiles = MutableStateFlow<Map<String, PeerLocalProfile>>(emptyMap())
    override val profiles: StateFlow<Map<String, PeerLocalProfile>> = _profiles.asStateFlow()

    private val _history = MutableStateFlow<List<ConnectionHistoryEntry>>(emptyList())
    override val connectionHistory: StateFlow<List<ConnectionHistoryEntry>> = _history.asStateFlow()

    override suspend fun setCustomAlias(peerKey: String, alias: String?) = mutex.withLock {
        val normKey = normalizeKey(peerKey)
        val cleanAlias = alias?.trim()?.take(MAX_ALIAS_LENGTH)?.ifEmpty { null }
        val updated = _profiles.value.toMutableMap()
        val prev = updated[normKey] ?: PeerLocalProfile(peerKey = normKey)
        updated[normKey] = prev.copy(customAlias = cleanAlias)
        _profiles.value = updated
    }

    override suspend fun setFavorite(peerKey: String, favorite: Boolean) = mutex.withLock {
        val normKey = normalizeKey(peerKey)
        val updated = _profiles.value.toMutableMap()
        val prev = updated[normKey] ?: PeerLocalProfile(peerKey = normKey)
        updated[normKey] = prev.copy(isFavorite = favorite)
        _profiles.value = updated
    }

    override suspend fun recordConnectionEvent(
        peerKey: String,
        peerName: String,
        transportLabel: String,
        eventType: ConnectionHistoryEventType,
        detail: String,
        timestampMs: Long,
    ) = mutex.withLock {
        val normKey = normalizeKey(peerKey)
        if (eventType == ConnectionHistoryEventType.CONNECTED || eventType == ConnectionHistoryEventType.RECONNECTED) {
            val updated = _profiles.value.toMutableMap()
            val prev = updated[normKey] ?: PeerLocalProfile(peerKey = normKey)
            updated[normKey] = prev.copy(
                lastConnectedEpochMs = timestampMs,
                lastTransportLabel = transportLabel,
            )
            _profiles.value = updated
        }
        val entry = ConnectionHistoryEntry(
            id = idGen.getAndIncrement(),
            peerKey = normKey,
            peerName = peerName.trim().take(48).ifEmpty { normKey },
            transportLabel = transportLabel.take(32),
            eventType = eventType,
            detail = detail.take(120),
            timestampMs = timestampMs,
        )
        _history.value = (listOf(entry) + _history.value).take(MAX_HISTORY_ENTRIES)
    }

    override suspend fun clearHistory() = mutex.withLock {
        _history.value = emptyList()
    }

    companion object {
        const val MAX_ALIAS_LENGTH = 32
        const val MAX_HISTORY_ENTRIES = 100
        fun normalizeKey(key: String): String = key.trim().lowercase()
    }
}

class FilePeerLocalProfileStore(
    private val storageDir: File,
    private val logger: DialMeshLogger = NoOpLogger,
) : PeerLocalProfileStore {

    constructor(
        context: Context,
        logger: DialMeshLogger = NoOpLogger,
    ) : this(File(context.applicationContext.filesDir, "dialmesh_peer_profiles"), logger)

    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val dataFile = File(storageDir, "peer_profiles_v3.json")
    private val idGen = AtomicLong(1L)

    private val _profiles = MutableStateFlow<Map<String, PeerLocalProfile>>(emptyMap())
    override val profiles: StateFlow<Map<String, PeerLocalProfile>> = _profiles.asStateFlow()

    private val _history = MutableStateFlow<List<ConnectionHistoryEntry>>(emptyList())
    override val connectionHistory: StateFlow<List<ConnectionHistoryEntry>> = _history.asStateFlow()

    init {
        loadFromDisk()
    }

    private fun loadFromDisk() {
        if (!dataFile.exists()) return
        runCatching {
            val payload = json.decodeFromString<PeerProfileFilePayload>(dataFile.readText())
            _profiles.value = payload.profiles
            _history.value = payload.history.take(InMemoryPeerLocalProfileStore.MAX_HISTORY_ENTRIES)
            val maxId = payload.history.maxOfOrNull { it.id } ?: 0L
            idGen.set(maxId + 1L)
        }.onFailure { err ->
            logger.w(TAG, "Failed reading peer profiles file; starting fresh", err)
        }
    }

    private fun persistLocked() {
        runCatching {
            if (!storageDir.exists()) storageDir.mkdirs()
            val payload = PeerProfileFilePayload(
                profiles = _profiles.value,
                history = _history.value,
            )
            val tmp = File(storageDir, "peer_profiles_v3.json.tmp")
            tmp.writeText(json.encodeToString(payload))
            if (dataFile.exists() && !dataFile.delete()) {
                // fallback overwrite below
            }
            if (!tmp.renameTo(dataFile)) {
                dataFile.writeText(tmp.readText())
                tmp.delete()
            }
        }.onFailure { err ->
            logger.e(TAG, "Failed persisting peer profiles", err)
        }
    }

    override suspend fun setCustomAlias(peerKey: String, alias: String?) = mutex.withLock {
        val normKey = InMemoryPeerLocalProfileStore.normalizeKey(peerKey)
        val cleanAlias = alias?.trim()?.take(InMemoryPeerLocalProfileStore.MAX_ALIAS_LENGTH)?.ifEmpty { null }
        val updated = _profiles.value.toMutableMap()
        val prev = updated[normKey] ?: PeerLocalProfile(peerKey = normKey)
        updated[normKey] = prev.copy(customAlias = cleanAlias)
        _profiles.value = updated
        persistLocked()
    }

    override suspend fun setFavorite(peerKey: String, favorite: Boolean) = mutex.withLock {
        val normKey = InMemoryPeerLocalProfileStore.normalizeKey(peerKey)
        val updated = _profiles.value.toMutableMap()
        val prev = updated[normKey] ?: PeerLocalProfile(peerKey = normKey)
        updated[normKey] = prev.copy(isFavorite = favorite)
        _profiles.value = updated
        persistLocked()
    }

    override suspend fun recordConnectionEvent(
        peerKey: String,
        peerName: String,
        transportLabel: String,
        eventType: ConnectionHistoryEventType,
        detail: String,
        timestampMs: Long,
    ) = mutex.withLock {
        val normKey = InMemoryPeerLocalProfileStore.normalizeKey(peerKey)
        if (eventType == ConnectionHistoryEventType.CONNECTED || eventType == ConnectionHistoryEventType.RECONNECTED) {
            val updated = _profiles.value.toMutableMap()
            val prev = updated[normKey] ?: PeerLocalProfile(peerKey = normKey)
            updated[normKey] = prev.copy(
                lastConnectedEpochMs = timestampMs,
                lastTransportLabel = transportLabel,
            )
            _profiles.value = updated
        }
        val entry = ConnectionHistoryEntry(
            id = idGen.getAndIncrement(),
            peerKey = normKey,
            peerName = peerName.trim().take(48).ifEmpty { normKey },
            transportLabel = transportLabel.take(32),
            eventType = eventType,
            detail = detail.take(120),
            timestampMs = timestampMs,
        )
        _history.value = (listOf(entry) + _history.value).take(InMemoryPeerLocalProfileStore.MAX_HISTORY_ENTRIES)
        persistLocked()
    }

    override suspend fun clearHistory() = mutex.withLock {
        _history.value = emptyList()
        persistLocked()
    }

    companion object {
        private const val TAG = "PeerProfileStore"
    }
}
