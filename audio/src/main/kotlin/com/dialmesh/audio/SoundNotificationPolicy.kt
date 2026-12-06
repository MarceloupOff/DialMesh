package com.dialmesh.audio

/**
 * DialMesh 2.0 strict sound & acoustic notification policy.
 *
 * Design rules enforced:
 * - Completely removes all synthetic 56K modem sounds.
 * - Never generates fake Bluetooth connection, discovery, or disconnection beeps.
 * - Silent by default ([isSilentByDefault] = `true`); Android manages its own system sounds.
 * - Any optional notification sound MUST correspond to a real, confirmed event and remain
 *   user-disableable.
 */
enum class ConfirmedCallEvent {
    INCOMING_CALL_RINGING,
    CALL_ESTABLISHED_E2EE,
    CALL_ENDED,
}

class SoundNotificationPolicy(
    @Volatile private var userSoundNotificationsEnabled: Boolean = false,
) {
    val isSilentByDefault: Boolean = true

    fun setSoundNotificationsEnabled(enabled: Boolean) {
        userSoundNotificationsEnabled = enabled
    }

    fun isSoundNotificationsEnabled(): Boolean = userSoundNotificationsEnabled

    /**
     * Returns `true` ONLY if the user explicitly enabled optional event notifications AND the
     * event is genuinely confirmed. Never returns `true` for discovery or synthetic radio cues.
     */
    fun shouldAllowSystemNotificationCue(
        event: ConfirmedCallEvent,
        isEventConfirmed: Boolean,
    ): Boolean {
        if (!userSoundNotificationsEnabled || !isEventConfirmed) return false
        return when (event) {
            ConfirmedCallEvent.INCOMING_CALL_RINGING,
            ConfirmedCallEvent.CALL_ESTABLISHED_E2EE,
            ConfirmedCallEvent.CALL_ENDED,
            -> true
        }
    }
}
