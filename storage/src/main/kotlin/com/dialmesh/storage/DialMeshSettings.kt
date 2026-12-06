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
enum class ThemeMode {
    SYSTEM,
    DARK,
    LIGHT,
    ;

    companion object {
        fun fromNameOrDefault(
            name: String?,
            default: ThemeMode = SYSTEM,
        ): ThemeMode = entries.firstOrNull { it.name == name } ?: default
    }
}

@Serializable
enum class AnimationIntensity(val frenchLabel: String, val durationMultiplier: Float) {
    OFF("Désactivées", 0.0f),
    SUBTLE("Subtiles", 0.65f),
    NORMAL("Fluides (120 Hz)", 1.0f),
    ;

    companion object {
        fun fromNameOrDefault(
            name: String?,
            default: AnimationIntensity = NORMAL,
        ): AnimationIntensity = entries.firstOrNull { it.name == name } ?: default
    }
}

/**
 * Persisted user settings for DialMesh 3.0.
 *
 * Strict defaults:
 * - [relayModeEnabled] = `false` (explicit user opt-in required).
 * - [soundNotificationsEnabled] = `false` (silent by default; zero synthetic modem or Bluetooth sounds).
 * - [hapticFeedbackEnabled] = `true` (discrete configurable haptic feedback).
 * - [autoReconnectEnabled] = `true` (controlled exponential backoff reconnect on dropped links).
 */
@Serializable
data class DialMeshSettings(
    val displayName: String = DEFAULT_DISPLAY_NAME,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val reduceAnimationsOverride: Boolean = false,
    val animationIntensity: AnimationIntensity = AnimationIntensity.NORMAL,
    val hapticFeedbackEnabled: Boolean = true,
    val soundNotificationsEnabled: Boolean = false,
    val bleDiscoveryEnabled: Boolean = true,
    val autoReconnectEnabled: Boolean = true,
    val audioQuality: AudioQualityProfile = AudioQualityProfile.BALANCED_20K,
    val relayModeEnabled: Boolean = false,
    val maxRelayConnections: Int = 3,
    val privacyPolicy: PrivacyAuthPolicy = PrivacyAuthPolicy.TOFU_TRUST_ON_FIRST_USE,
    val persistentNotificationsEnabled: Boolean = true,
    val verboseDiagnosticsEnabled: Boolean = false,
    val messagingReadReceiptsEnabled: Boolean = true,
    val relayStoreAndForwardEnabled: Boolean = false,
    val relayMessageRetentionMinutes: Int = DEFAULT_RELAY_RETENTION_MINUTES,
    val maxQueuedMessages: Int = DEFAULT_MAX_QUEUED_MESSAGES,
) {
    fun normalized(): DialMeshSettings {
        val cleanName = displayName.trim().take(MAX_DISPLAY_NAME_LENGTH).ifEmpty { DEFAULT_DISPLAY_NAME }
        val clampedConnections = maxRelayConnections.coerceIn(MIN_RELAY_CONNECTIONS, MAX_RELAY_CONNECTIONS)
        val clampedRetention = relayMessageRetentionMinutes.coerceIn(MIN_RELAY_RETENTION_MINUTES, MAX_RELAY_RETENTION_MINUTES)
        val clampedQueue = maxQueuedMessages.coerceIn(MIN_QUEUED_MESSAGES, MAX_QUEUED_MESSAGES)
        return copy(
            displayName = cleanName,
            maxRelayConnections = clampedConnections,
            relayMessageRetentionMinutes = clampedRetention,
            maxQueuedMessages = clampedQueue,
        )
    }

    companion object {
        const val DEFAULT_DISPLAY_NAME = "DialMesh-Node"
        const val MAX_DISPLAY_NAME_LENGTH = 32
        const val MIN_RELAY_CONNECTIONS = 1
        const val MAX_RELAY_CONNECTIONS = 7
        const val MIN_RELAY_RETENTION_MINUTES = 15
        const val DEFAULT_RELAY_RETENTION_MINUTES = 60
        const val MAX_RELAY_RETENTION_MINUTES = 1_440
        const val MIN_QUEUED_MESSAGES = 10
        const val DEFAULT_MAX_QUEUED_MESSAGES = 100
        const val MAX_QUEUED_MESSAGES = 200
    }
}
