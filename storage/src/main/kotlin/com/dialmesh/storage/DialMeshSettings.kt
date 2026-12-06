package com.dialmesh.storage

import kotlinx.serialization.Serializable

@Serializable
enum class AudioQualityProfile(
    val targetBitrateBps: Int,
    val sampleRateHz: Int = 16_000,
    val frameDurationMs: Int = 20,
) {
    LOW_BANDWIDTH_12K(targetBitrateBps = 12_000, sampleRateHz = 16_000, frameDurationMs = 20),
    BALANCED_20K(targetBitrateBps = 20_000, sampleRateHz = 16_000, frameDurationMs = 20),
    HIGH_VOICE_32K(targetBitrateBps = 32_000, sampleRateHz = 16_000, frameDurationMs = 20),
    ;

    companion object {
        fun fromNameOrDefault(
            name: String?,
            default: AudioQualityProfile = BALANCED_20K,
        ): AudioQualityProfile = entries.firstOrNull { it.name == name } ?: default
    }
}

@Serializable
enum class PrivacyAuthPolicy {
    TOFU_TRUST_ON_FIRST_USE,
    STRICT_VERIFIED_ONLY,
    ;

    companion object {
        fun fromNameOrDefault(
            name: String?,
            default: PrivacyAuthPolicy = TOFU_TRUST_ON_FIRST_USE,
        ): PrivacyAuthPolicy = entries.firstOrNull { it.name == name } ?: default
    }
}

@Serializable
data class DialMeshSettings(
    val displayName: String = DEFAULT_DISPLAY_NAME,
    val modemSoundEnabled: Boolean = true,
    val modemVolume: Float = 0.75f,
    val audioQuality: AudioQualityProfile = AudioQualityProfile.BALANCED_20K,
    val relayModeEnabled: Boolean = false,
    val maxRelayConnections: Int = 3,
    val privacyPolicy: PrivacyAuthPolicy = PrivacyAuthPolicy.TOFU_TRUST_ON_FIRST_USE,
    val persistentNotificationsEnabled: Boolean = true,
    val verboseDiagnosticsEnabled: Boolean = false,
) {
    fun normalized(): DialMeshSettings {
        val cleanName = displayName.trim().take(MAX_DISPLAY_NAME_LENGTH).ifEmpty { DEFAULT_DISPLAY_NAME }
        val clampedVolume = if (modemVolume.isNaN()) 0.75f else modemVolume.coerceIn(0.0f, 1.0f)
        val clampedConnections = maxRelayConnections.coerceIn(MIN_RELAY_CONNECTIONS, MAX_RELAY_CONNECTIONS)
        return copy(
            displayName = cleanName,
            modemVolume = clampedVolume,
            maxRelayConnections = clampedConnections,
        )
    }

    companion object {
        const val DEFAULT_DISPLAY_NAME = "MODEM-NODE"
        const val MAX_DISPLAY_NAME_LENGTH = 32
        const val MIN_RELAY_CONNECTIONS = 1
        const val MAX_RELAY_CONNECTIONS = 7
    }
}
