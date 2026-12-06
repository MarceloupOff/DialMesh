package com.dialmesh.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.dialmesh.diagnostics.DialMeshLogger
import com.dialmesh.diagnostics.NoOpLogger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

enum class AudioRouteType(val frenchLabel: String) {
    EARPIECE("Écouteur"),
    SPEAKERPHONE("Haut-parleur"),
    WIRED_HEADSET("Casque filaire"),
    USB_HEADSET("Casque USB-C"),
    BLUETOOTH_HEADSET("Casque Bluetooth (HFP)"),
    BLUETOOTH_LE_AUDIO("Casque LE Audio (LC3)"),
}

data class AudioDeviceEndpoint(
    val id: Int,
    val type: AudioRouteType,
    val productName: String,
)

enum class AudioFocusStatus {
    INACTIVE,
    GRANTED,
    TRANSIENT_LOSS_PAUSED,
    TRANSIENT_DUCKING,
    PERMANENT_LOSS,
    DENIED,
}

data class AudioSessionState(
    val isSessionActive: Boolean = false,
    val focusStatus: AudioFocusStatus = AudioFocusStatus.INACTIVE,
    val activeRoute: AudioRouteType = AudioRouteType.EARPIECE,
    val availableRoutes: Set<AudioRouteType> = setOf(AudioRouteType.EARPIECE, AudioRouteType.SPEAKERPHONE),
    val speakerphoneRequested: Boolean = false,
    val duckingGainMultiplier: Float = 1.0f,
    val isInterrupted: Boolean = false,
)

interface AudioInterruptionListener {
    fun onInterruptionStarted(transient: Boolean) {}
    fun onInterruptionEnded() {}
    fun onDuckingChanged(gainMultiplier: Float) {}
    fun onRouteChanged(newRoute: AudioRouteType) {}
}

/**
 * Platform abstraction for Android API 31+ `AudioManager` communication routing and audio focus,
 * allowing deterministic unit testing on JVM without Robolectric stubs while delegating to real
 * `AudioManager.setCommunicationDevice` on Android devices.
 */
interface AudioPlatformAdapter {
    fun requestVoiceFocus(onFocusChange: (Int) -> Unit): Boolean
    fun abandonVoiceFocus()
    fun enterCommunicationMode()
    fun exitCommunicationMode()
    fun listAvailableEndpoints(): List<AudioDeviceEndpoint>
    fun selectCommunicationEndpoint(endpointId: Int): Boolean
    fun clearCommunicationEndpoint()
    fun registerDeviceHotplugListener(onDevicesUpdated: () -> Unit)
    fun unregisterDeviceHotplugListener()
}

class AndroidAudioPlatformAdapter(
    context: Context,
) : AudioPlatformAdapter {

    private val appContext = context.applicationContext
    private val audioManager: AudioManager =
        requireNotNull(appContext.getSystemService(AudioManager::class.java)) {
            "AudioManager system service unavailable"
        }
    private val mainHandler = Handler(Looper.getMainLooper())

    private var activeFocusRequest: AudioFocusRequest? = null
    private var previousAudioMode: Int? = null
    private var deviceCallback: AudioDeviceCallback? = null

    override fun requestVoiceFocus(onFocusChange: (Int) -> Unit): Boolean {
        abandonVoiceFocus()
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener({ focusChange -> onFocusChange(focusChange) }, mainHandler)
            .build()

        val result = audioManager.requestAudioFocus(request)
        return if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            activeFocusRequest = request
            true
        } else {
            false
        }
    }

    override fun abandonVoiceFocus() {
        val req = activeFocusRequest
        activeFocusRequest = null
        if (req != null) {
            runCatching { audioManager.abandonAudioFocusRequest(req) }
        }
    }

    override fun enterCommunicationMode() {
        if (previousAudioMode == null) {
            previousAudioMode = audioManager.mode
        }
        runCatching {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        }
    }

    override fun exitCommunicationMode() {
        val prev = previousAudioMode
        previousAudioMode = null
        runCatching {
            audioManager.clearCommunicationDevice()
            if (prev != null && audioManager.mode == AudioManager.MODE_IN_COMMUNICATION) {
                audioManager.mode = prev
            }
        }
    }

    override fun listAvailableEndpoints(): List<AudioDeviceEndpoint> {
        val devices = runCatching { audioManager.availableCommunicationDevices }
            .getOrDefault(emptyList())
        return devices.mapNotNull { info ->
            val routeType = mapDeviceType(info.type) ?: return@mapNotNull null
            AudioDeviceEndpoint(
                id = info.id,
                type = routeType,
                productName = info.productName?.toString().orEmpty(),
            )
        }
    }

    override fun selectCommunicationEndpoint(endpointId: Int): Boolean {
        val target = runCatching { audioManager.availableCommunicationDevices }
            .getOrDefault(emptyList())
            .firstOrNull { it.id == endpointId }
            ?: return false
        return runCatching { audioManager.setCommunicationDevice(target) }.getOrDefault(false)
    }

    override fun clearCommunicationEndpoint() {
        runCatching { audioManager.clearCommunicationDevice() }
    }

    override fun registerDeviceHotplugListener(onDevicesUpdated: () -> Unit) {
        unregisterDeviceHotplugListener()
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                onDevicesUpdated()
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                onDevicesUpdated()
            }
        }
        deviceCallback = cb
        runCatching { audioManager.registerAudioDeviceCallback(cb, mainHandler) }
    }

    override fun unregisterDeviceHotplugListener() {
        val cb = deviceCallback
        deviceCallback = null
        if (cb != null) {
            runCatching { audioManager.unregisterAudioDeviceCallback(cb) }
        }
    }

    private fun mapDeviceType(androidType: Int): AudioRouteType? = when (androidType) {
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> AudioRouteType.EARPIECE
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> AudioRouteType.SPEAKERPHONE
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        -> AudioRouteType.WIRED_HEADSET
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE,
        -> AudioRouteType.USB_HEADSET
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> AudioRouteType.BLUETOOTH_HEADSET
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        -> AudioRouteType.BLUETOOTH_LE_AUDIO
        else -> null
    }
}

/**
 * Coordinates VoIP audio focus, `MODE_IN_COMMUNICATION`, speakerphone/earpiece/headset routing,
 * hot-plug peripheral changes, and OS call interruptions.
 *
 * Note on Bluetooth routing: because DialMesh carries encrypted voice packets over Bluetooth
 * Classic RFCOMM, [allowBluetoothAudioRouting] defaults to `false` so Bluetooth HFP SCO audio
 * does not contend with piconet RFCOMM bandwidth unless the user explicitly selects a BT headset.
 */
class AudioSessionManager(
    private val platform: AudioPlatformAdapter,
    private val allowBluetoothAudioRouting: Boolean = false,
    private val logger: DialMeshLogger = NoOpLogger,
) {
    constructor(
        context: Context,
        allowBluetoothAudioRouting: Boolean = false,
        logger: DialMeshLogger = NoOpLogger,
    ) : this(AndroidAudioPlatformAdapter(context), allowBluetoothAudioRouting, logger)

    private val lock = ReentrantLock()
    private val listeners = LinkedHashSet<AudioInterruptionListener>()

    private var userPreferredRoute: AudioRouteType? = null

    private val _state = MutableStateFlow(AudioSessionState())
    val state: StateFlow<AudioSessionState> = _state.asStateFlow()

    fun addListener(listener: AudioInterruptionListener) = lock.withLock {
        listeners.add(listener)
    }

    fun removeListener(listener: AudioInterruptionListener) = lock.withLock {
        listeners.remove(listener)
    }

    /**
     * Acquires transient VoIP audio focus, enters `MODE_IN_COMMUNICATION`, registers device
     * hot-plug callbacks, and selects the optimal communication audio device.
     */
    fun acquireCallSession(preferSpeakerphone: Boolean = false): Boolean {
        var routeToNotify: AudioRouteType? = null
        val granted = lock.withLock {
            userPreferredRoute = if (preferSpeakerphone) AudioRouteType.SPEAKERPHONE else null
            val focusOk = platform.requestVoiceFocus(::handleFocusChange)
            if (!focusOk) {
                logger.w("AudioSession", "AudioFocus request denied for VoIP session")
                _state.value = AudioSessionState(
                    isSessionActive = false,
                    focusStatus = AudioFocusStatus.DENIED,
                )
                return@withLock false
            }

            platform.enterCommunicationMode()
            platform.registerDeviceHotplugListener(::handleDevicesUpdated)

            val selectedRoute = applyBestRouteLocked(preferSpeakerphone)
            logger.i("AudioSession", "Acquired VoIP audio session (route=$selectedRoute)")
            _state.value = AudioSessionState(
                isSessionActive = true,
                focusStatus = AudioFocusStatus.GRANTED,
                activeRoute = selectedRoute,
                availableRoutes = availableRouteSetLocked(),
                speakerphoneRequested = preferSpeakerphone,
                duckingGainMultiplier = 1.0f,
                isInterrupted = false,
            )
            routeToNotify = selectedRoute
            true
        }
        routeToNotify?.let { route -> notifyListeners { it.onRouteChanged(route) } }
        return granted
    }

    /** Toggles speakerphone on or off during an active call. */
    fun setSpeakerphoneEnabled(enabled: Boolean) {
        val updatedRoute = lock.withLock {
            userPreferredRoute = if (enabled) AudioRouteType.SPEAKERPHONE else AudioRouteType.EARPIECE
            if (!_state.value.isSessionActive) {
                _state.value = _state.value.copy(speakerphoneRequested = enabled)
                return@withLock null
            }
            val selected = applyBestRouteLocked(enabled)
            _state.value = _state.value.copy(
                activeRoute = selected,
                availableRoutes = availableRouteSetLocked(),
                speakerphoneRequested = enabled,
            )
            selected
        }
        updatedRoute?.let { route -> notifyListeners { it.onRouteChanged(route) } }
    }

    /** Explicitly selects a specific available [AudioRouteType]. */
    fun selectRoute(route: AudioRouteType): Boolean {
        var changedRoute: AudioRouteType? = null
        val ok = lock.withLock {
            if (!_state.value.isSessionActive) return@withLock false
            val endpoints = platform.listAvailableEndpoints()
            val match = endpoints.firstOrNull { it.type == route } ?: return@withLock false
            if (!platform.selectCommunicationEndpoint(match.id)) {
                return@withLock false
            }
            userPreferredRoute = route
            _state.value = _state.value.copy(
                activeRoute = route,
                availableRoutes = availableRouteSetLocked(),
                speakerphoneRequested = (route == AudioRouteType.SPEAKERPHONE),
            )
            changedRoute = route
            true
        }
        changedRoute?.let { r -> notifyListeners { it.onRouteChanged(r) } }
        return ok
    }

    /** Releases communication routing, exits `MODE_IN_COMMUNICATION`, and abandons audio focus. */
    fun releaseCallSession() {
        lock.withLock {
            platform.unregisterDeviceHotplugListener()
            platform.clearCommunicationEndpoint()
            platform.exitCommunicationMode()
            platform.abandonVoiceFocus()
            userPreferredRoute = null
            _state.value = AudioSessionState()
        }
    }

    internal fun handleFocusChange(focusChange: Int) {
        var interruptionStarted: Boolean? = null
        var interruptionEnded = false
        var duckGain: Float? = null

        lock.withLock {
            if (!_state.value.isSessionActive) return
            when (focusChange) {
                AudioManager.AUDIOFOCUS_GAIN -> {
                    val wasInterrupted = _state.value.isInterrupted
                    val wasDucked = _state.value.duckingGainMultiplier < 1.0f
                    _state.value = _state.value.copy(
                        focusStatus = AudioFocusStatus.GRANTED,
                        duckingGainMultiplier = 1.0f,
                        isInterrupted = false,
                    )
                    if (wasInterrupted) interruptionEnded = true
                    if (wasDucked) duckGain = 1.0f
                }

                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    _state.value = _state.value.copy(
                        focusStatus = AudioFocusStatus.TRANSIENT_LOSS_PAUSED,
                        isInterrupted = true,
                    )
                    interruptionStarted = true
                }

                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    _state.value = _state.value.copy(
                        focusStatus = AudioFocusStatus.TRANSIENT_DUCKING,
                        duckingGainMultiplier = DUCKING_GAIN,
                        isInterrupted = false,
                    )
                    duckGain = DUCKING_GAIN
                }

                AudioManager.AUDIOFOCUS_LOSS -> {
                    _state.value = _state.value.copy(
                        focusStatus = AudioFocusStatus.PERMANENT_LOSS,
                        isInterrupted = true,
                    )
                    interruptionStarted = false
                }
            }
        }

        interruptionStarted?.let { transient ->
            notifyListeners { it.onInterruptionStarted(transient) }
        }
        if (interruptionEnded) {
            notifyListeners { it.onInterruptionEnded() }
        }
        duckGain?.let { gain ->
            notifyListeners { it.onDuckingChanged(gain) }
        }
    }

    private fun handleDevicesUpdated() {
        val newRoute = lock.withLock {
            if (!_state.value.isSessionActive) return@withLock null
            val previous = _state.value.activeRoute
            val preferSpeaker = userPreferredRoute == AudioRouteType.SPEAKERPHONE
            val selected = applyBestRouteLocked(preferSpeaker)
            _state.value = _state.value.copy(
                activeRoute = selected,
                availableRoutes = availableRouteSetLocked(),
            )
            if (selected != previous) selected else null
        }
        newRoute?.let { route -> notifyListeners { it.onRouteChanged(route) } }
    }

    private fun applyBestRouteLocked(preferSpeakerphone: Boolean): AudioRouteType {
        val endpoints = platform.listAvailableEndpoints()
            .filter { allowBluetoothAudioRouting || it.type != AudioRouteType.BLUETOOTH_HEADSET }

        if (endpoints.isEmpty()) {
            return if (preferSpeakerphone) AudioRouteType.SPEAKERPHONE else AudioRouteType.EARPIECE
        }

        // Priority: explicit user preference (if connected) -> Wired/USB headset -> Earpiece -> Speakerphone
        val preferred = userPreferredRoute
        val chosen = when {
            preferred != null && endpoints.any { it.type == preferred } ->
                endpoints.first { it.type == preferred }

            preferSpeakerphone && endpoints.any { it.type == AudioRouteType.SPEAKERPHONE } ->
                endpoints.first { it.type == AudioRouteType.SPEAKERPHONE }

            endpoints.any { it.type == AudioRouteType.WIRED_HEADSET } ->
                endpoints.first { it.type == AudioRouteType.WIRED_HEADSET }

            endpoints.any { it.type == AudioRouteType.USB_HEADSET } ->
                endpoints.first { it.type == AudioRouteType.USB_HEADSET }

            allowBluetoothAudioRouting && endpoints.any { it.type == AudioRouteType.BLUETOOTH_HEADSET } ->
                endpoints.first { it.type == AudioRouteType.BLUETOOTH_HEADSET }

            endpoints.any { it.type == AudioRouteType.EARPIECE } ->
                endpoints.first { it.type == AudioRouteType.EARPIECE }

            else -> endpoints.first()
        }

        platform.selectCommunicationEndpoint(chosen.id)
        return chosen.type
    }

    private fun availableRouteSetLocked(): Set<AudioRouteType> {
        val detected = platform.listAvailableEndpoints()
            .map { it.type }
            .filter { allowBluetoothAudioRouting || it != AudioRouteType.BLUETOOTH_HEADSET }
            .toSet()
        return detected.ifEmpty { setOf(AudioRouteType.EARPIECE, AudioRouteType.SPEAKERPHONE) }
    }

    private inline fun notifyListeners(action: (AudioInterruptionListener) -> Unit) {
        val snapshot = lock.withLock { listeners.toList() }
        for (listener in snapshot) {
            runCatching { action(listener) }
        }
    }

    companion object {
        const val DUCKING_GAIN: Float = 0.25f
    }
}
