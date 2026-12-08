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
 * Persisted user settings for DialMesh.
 *
 * Strict defaults:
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
    val privacyPolicy: PrivacyAuthPolicy = PrivacyAuthPolicy.TOFU_TRUST_ON_FIRST_USE,
    val persistentNotificationsEnabled: Boolean = true,
    val messagingReadReceiptsEnabled: Boolean = true,
    val maxQueuedMessages: Int = DEFAULT_MAX_QUEUED_MESSAGES,
) {
    fun normalized(): DialMeshSettings {
        val cleanName = displayName.trim().take(MAX_DISPLAY_NAME_LENGTH).ifEmpty { DEFAULT_DISPLAY_NAME }
        val clampedQueue = maxQueuedMessages.coerceIn(MIN_QUEUED_MESSAGES, MAX_QUEUED_MESSAGES)
        return copy(
            displayName = cleanName,
            maxQueuedMessages = clampedQueue,
        )
    }

    companion object {
        const val DEFAULT_DISPLAY_NAME = "DialMesh-Node"
        const val MAX_DISPLAY_NAME_LENGTH = 32
        const val MIN_QUEUED_MESSAGES = 10
        const val DEFAULT_MAX_QUEUED_MESSAGES = 100
        const val MAX_QUEUED_MESSAGES = 200
    }
}
