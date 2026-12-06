package com.dialmesh.storage

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesSerializer
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.dialmesh.diagnostics.DialMeshLogger
import com.dialmesh.diagnostics.NoOpLogger
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.FileSystem
import okio.Path.Companion.toOkioPath

interface SettingsRepository {
    val settings: StateFlow<DialMeshSettings>

    suspend fun awaitLoaded(): DialMeshSettings

    suspend fun updateSettings(transform: (DialMeshSettings) -> DialMeshSettings)

    suspend fun updateDisplayName(displayName: String) =
        updateSettings { it.copy(displayName = displayName) }

    suspend fun updateThemeMode(themeMode: ThemeMode) =
        updateSettings { it.copy(themeMode = themeMode) }

    suspend fun updateReduceAnimationsOverride(reduce: Boolean) =
        updateSettings { it.copy(reduceAnimationsOverride = reduce) }

    suspend fun updateAnimationIntensity(intensity: AnimationIntensity) =
        updateSettings { it.copy(animationIntensity = intensity) }

    suspend fun updateHapticFeedbackEnabled(enabled: Boolean) =
        updateSettings { it.copy(hapticFeedbackEnabled = enabled) }

    suspend fun updateSoundNotificationsEnabled(enabled: Boolean) =
        updateSettings { it.copy(soundNotificationsEnabled = enabled) }

    suspend fun updateBleDiscoveryEnabled(enabled: Boolean) =
        updateSettings { it.copy(bleDiscoveryEnabled = enabled) }

    suspend fun updateAutoReconnectEnabled(enabled: Boolean) =
        updateSettings { it.copy(autoReconnectEnabled = enabled) }

    suspend fun updateAudioQuality(profile: AudioQualityProfile) =
        updateSettings { it.copy(audioQuality = profile) }

    suspend fun updateRelayModeEnabled(enabled: Boolean) =
        updateSettings { it.copy(relayModeEnabled = enabled) }

    suspend fun updateMaxRelayConnections(maxConnections: Int) =
        updateSettings { it.copy(maxRelayConnections = maxConnections) }

    suspend fun updatePrivacyPolicy(policy: PrivacyAuthPolicy) =
        updateSettings { it.copy(privacyPolicy = policy) }

    suspend fun updatePersistentNotificationsEnabled(enabled: Boolean) =
        updateSettings { it.copy(persistentNotificationsEnabled = enabled) }

    suspend fun updateVerboseDiagnosticsEnabled(enabled: Boolean) =
        updateSettings { it.copy(verboseDiagnosticsEnabled = enabled) }

    suspend fun updateMessagingReadReceiptsEnabled(enabled: Boolean) =
        updateSettings { it.copy(messagingReadReceiptsEnabled = enabled) }

    suspend fun updateRelayStoreAndForwardEnabled(enabled: Boolean) =
        updateSettings { it.copy(relayStoreAndForwardEnabled = enabled) }

    suspend fun updateRelayMessageRetentionMinutes(minutes: Int) =
        updateSettings { it.copy(relayMessageRetentionMinutes = minutes) }

    suspend fun updateMaxQueuedMessages(maxQueued: Int) =
        updateSettings { it.copy(maxQueuedMessages = maxQueued) }

    suspend fun resetToDefaults() =
        updateSettings { DialMeshSettings() }
}

class InMemorySettingsRepository(
    initialSettings: DialMeshSettings = DialMeshSettings(),
) : SettingsRepository {
    private val mutex = Mutex()
    private val _settings = MutableStateFlow(initialSettings.normalized())
    override val settings: StateFlow<DialMeshSettings> = _settings.asStateFlow()

    override suspend fun awaitLoaded(): DialMeshSettings = _settings.value

    override suspend fun updateSettings(transform: (DialMeshSettings) -> DialMeshSettings) {
        mutex.withLock {
            _settings.value = transform(_settings.value).normalized()
        }
    }
}

class DataStoreSettingsRepository(
    private val dataStore: DataStore<Preferences>,
    private val logger: DialMeshLogger = NoOpLogger,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : SettingsRepository {

    constructor(
        context: Context,
        logger: DialMeshLogger = NoOpLogger,
        fileName: String = DEFAULT_STORE_NAME,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    ) : this(
        dataStore = obtainDataStore(context.applicationContext, fileName),
        logger = logger,
        scope = scope,
    )

    private val _settings = MutableStateFlow(DialMeshSettings())
    override val settings: StateFlow<DialMeshSettings> = _settings.asStateFlow()

    private val preferencesFlow = dataStore.data
        .catch { err ->
            if (err is IOException) {
                logger.e(TAG, "Failed reading settings DataStore; falling back to defaults", err)
                emit(emptyPreferences())
            } else {
                throw err
            }
        }
        .map { prefs -> prefs.toDialMeshSettings() }

    init {
        scope.launch {
            preferencesFlow.collect { loaded ->
                _settings.value = loaded
            }
        }
    }

    override suspend fun awaitLoaded(): DialMeshSettings {
        val loaded = preferencesFlow.first()
        _settings.value = loaded
        return loaded
    }

    override suspend fun updateSettings(transform: (DialMeshSettings) -> DialMeshSettings) {
        var updatedResult = _settings.value
        dataStore.edit { prefs ->
            val current = prefs.toDialMeshSettings()
            val updated = transform(current).normalized()
            prefs[KEY_DISPLAY_NAME] = updated.displayName
            prefs[KEY_THEME_MODE] = updated.themeMode.name
            prefs[KEY_REDUCE_ANIMATIONS] = updated.reduceAnimationsOverride
            prefs[KEY_ANIMATION_INTENSITY] = updated.animationIntensity.name
            prefs[KEY_HAPTIC_FEEDBACK] = updated.hapticFeedbackEnabled
            prefs[KEY_SOUND_NOTIFICATIONS] = updated.soundNotificationsEnabled
            prefs[KEY_BLE_DISCOVERY] = updated.bleDiscoveryEnabled
            prefs[KEY_AUTO_RECONNECT] = updated.autoReconnectEnabled
            prefs[KEY_AUDIO_QUALITY] = updated.audioQuality.name
            prefs[KEY_RELAY_MODE_ENABLED] = updated.relayModeEnabled
            prefs[KEY_MAX_RELAY_CONNECTIONS] = updated.maxRelayConnections
            prefs[KEY_PRIVACY_POLICY] = updated.privacyPolicy.name
            prefs[KEY_PERSISTENT_NOTIFICATIONS] = updated.persistentNotificationsEnabled
            prefs[KEY_VERBOSE_DIAGNOSTICS] = updated.verboseDiagnosticsEnabled
            prefs[KEY_MESSAGING_READ_RECEIPTS] = updated.messagingReadReceiptsEnabled
            prefs[KEY_RELAY_STORE_AND_FORWARD] = updated.relayStoreAndForwardEnabled
            prefs[KEY_RELAY_MESSAGE_RETENTION_MIN] = updated.relayMessageRetentionMinutes
            prefs[KEY_MAX_QUEUED_MESSAGES] = updated.maxQueuedMessages
            updatedResult = updated
        }
        _settings.value = updatedResult
        logger.d(
            TAG,
            "Settings updated: motion=${updatedResult.animationIntensity.name}, autoReconnect=${updatedResult.autoReconnectEnabled}, " +
                "relay=${updatedResult.relayModeEnabled}, quality=${updatedResult.audioQuality.name}",
        )
    }

    private fun Preferences.toDialMeshSettings(): DialMeshSettings = DialMeshSettings(
        displayName = this[KEY_DISPLAY_NAME] ?: DialMeshSettings.DEFAULT_DISPLAY_NAME,
        themeMode = ThemeMode.fromNameOrDefault(this[KEY_THEME_MODE]),
        reduceAnimationsOverride = this[KEY_REDUCE_ANIMATIONS] ?: false,
        animationIntensity = AnimationIntensity.fromNameOrDefault(this[KEY_ANIMATION_INTENSITY]),
        hapticFeedbackEnabled = this[KEY_HAPTIC_FEEDBACK] ?: true,
        soundNotificationsEnabled = this[KEY_SOUND_NOTIFICATIONS] ?: false,
        bleDiscoveryEnabled = this[KEY_BLE_DISCOVERY] ?: true,
        autoReconnectEnabled = this[KEY_AUTO_RECONNECT] ?: true,
        audioQuality = AudioQualityProfile.fromNameOrDefault(this[KEY_AUDIO_QUALITY]),
        relayModeEnabled = this[KEY_RELAY_MODE_ENABLED] ?: false,
        maxRelayConnections = this[KEY_MAX_RELAY_CONNECTIONS] ?: 3,
        privacyPolicy = PrivacyAuthPolicy.fromNameOrDefault(this[KEY_PRIVACY_POLICY]),
        persistentNotificationsEnabled = this[KEY_PERSISTENT_NOTIFICATIONS] ?: true,
        verboseDiagnosticsEnabled = this[KEY_VERBOSE_DIAGNOSTICS] ?: false,
        messagingReadReceiptsEnabled = this[KEY_MESSAGING_READ_RECEIPTS] ?: true,
        relayStoreAndForwardEnabled = this[KEY_RELAY_STORE_AND_FORWARD] ?: false,
        relayMessageRetentionMinutes = this[KEY_RELAY_MESSAGE_RETENTION_MIN] ?: DialMeshSettings.DEFAULT_RELAY_RETENTION_MINUTES,
        maxQueuedMessages = this[KEY_MAX_QUEUED_MESSAGES] ?: DialMeshSettings.DEFAULT_MAX_QUEUED_MESSAGES,
    ).normalized()

    companion object {
        private const val TAG = "SettingsRepo"
        const val DEFAULT_STORE_NAME = "dialmesh_settings"

        private val KEY_DISPLAY_NAME = stringPreferencesKey("display_name")
        private val KEY_THEME_MODE = stringPreferencesKey("theme_mode")
        private val KEY_REDUCE_ANIMATIONS = booleanPreferencesKey("reduce_animations_override")
        private val KEY_ANIMATION_INTENSITY = stringPreferencesKey("animation_intensity")
        private val KEY_HAPTIC_FEEDBACK = booleanPreferencesKey("haptic_feedback_enabled")
        private val KEY_SOUND_NOTIFICATIONS = booleanPreferencesKey("sound_notifications_enabled")
        private val KEY_BLE_DISCOVERY = booleanPreferencesKey("ble_discovery_enabled")
        private val KEY_AUTO_RECONNECT = booleanPreferencesKey("auto_reconnect_enabled")
        private val KEY_AUDIO_QUALITY = stringPreferencesKey("audio_quality")
        private val KEY_RELAY_MODE_ENABLED = booleanPreferencesKey("relay_mode_enabled")
        private val KEY_MAX_RELAY_CONNECTIONS = intPreferencesKey("max_relay_connections")
        private val KEY_PRIVACY_POLICY = stringPreferencesKey("privacy_policy")
        private val KEY_PERSISTENT_NOTIFICATIONS = booleanPreferencesKey("persistent_notifications_enabled")
        private val KEY_VERBOSE_DIAGNOSTICS = booleanPreferencesKey("verbose_diagnostics_enabled")
        private val KEY_MESSAGING_READ_RECEIPTS = booleanPreferencesKey("messaging_read_receipts_enabled")
        private val KEY_RELAY_STORE_AND_FORWARD = booleanPreferencesKey("relay_store_and_forward_enabled")
        private val KEY_RELAY_MESSAGE_RETENTION_MIN = intPreferencesKey("relay_message_retention_minutes")
        private val KEY_MAX_QUEUED_MESSAGES = intPreferencesKey("max_queued_messages")

        private val storeCache = ConcurrentHashMap<String, DataStore<Preferences>>()

        fun createDataStoreForFile(
            file: File,
            scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
        ): DataStore<Preferences> {
            val canonical = file.canonicalFile
            val storage = OkioStorage(
                fileSystem = FileSystem.SYSTEM,
                serializer = PreferencesSerializer,
                producePath = { canonical.toOkioPath() },
            )
            return PreferenceDataStoreFactory.create(
                storage = storage,
                scope = scope,
            )
        }

        private fun obtainDataStore(appContext: Context, fileName: String): DataStore<Preferences> {
            val targetFile = appContext.preferencesDataStoreFile(fileName).canonicalFile
            return storeCache.computeIfAbsent(targetFile.path) {
                createDataStoreForFile(targetFile)
            }
        }
    }
}
