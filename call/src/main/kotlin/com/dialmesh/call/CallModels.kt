package com.dialmesh.call

import com.dialmesh.audio.AudioLevelSnapshot
import com.dialmesh.audio.AudioRouteType
import com.dialmesh.codec.VoiceQualityTier
import com.dialmesh.protocol.NodeId
import com.dialmesh.protocol.SessionId
import com.dialmesh.security.SafetyNumber
import com.dialmesh.security.SecurityLevel

/**
 * High-level lifecycle phases of a DialMesh voice call session.
 */
enum class CallPhase {
    IDLE,
    CONNECTING_RFCOMM,
    NEGOTIATING_E2EE_HANDSHAKE,
    DIALING_OUTGOING,
    INCOMING_RINGING,
    ACTIVE_CALL,
    RECONNECTING,
    ENDING,
    ENDED,
}

/**
 * Structured reason explaining why a call session ended or failed.
 */
enum class CallEndReason(val frenchLabel: String) {
    LOCAL_HANGUP("Appel terminé"),
    REMOTE_HANGUP("Correspondant a raccroché"),
    CALL_REJECTED("Appel refusé"),
    LOCAL_REJECTED("Appel entrant refusé"),
    DIALING_TIMEOUT("Délai d'appel dépassé (aucune réponse)"),
    RFCOMM_CONNECT_FAILED("Échec de liaison Bluetooth RFCOMM"),
    NO_MESH_ROUTE("Aucune route Bluetooth disponible"),
    HANDSHAKE_SECURITY_FAILED("Échec d'authentification E2EE"),
    UNTRUSTED_KEY_CHANGE("Alerte sécurité : clé du pair modifiée !"),
    STRICT_POLICY_UNVERIFIED("Pair non vérifié (politique stricte active)"),
    ROUTE_LOST_TIMEOUT("Perte de liaison / relais hors de portée"),
    AUDIO_PERMISSION_OR_HARDWARE_ERROR("Permission microphone ou matériel audio indisponible"),
    BUSY("Ligne occupée"),
}

/**
 * Configuration tuning timeouts and cadences for [CallController].
 * Exposed so production uses realistic Bluetooth VoIP timers while multi-phone unit tests can run fast.
 */
data class CallControllerConfig(
    val handshakeTimeoutMs: Long = 12_000L,
    val outgoingRingTimeoutMs: Long = 30_000L,
    val incomingRingTimeoutMs: Long = 35_000L,
    val reconnectGraceTimeoutMs: Long = 10_000L,
    val telemetryIntervalMs: Long = 1_000L,
    val routeDiscoveryPollIntervalMs: Long = 250L,
    val routeDiscoveryWaitTimeoutMs: Long = 4_000L,
    val endedStateResetDelayMs: Long = 3_500L,
    val autoResetEndedToIdle: Boolean = false,
)

/**
 * Complete, immutable UI & telemetry snapshot of the current call session exposed via `StateFlow<CallUiState>`.
 */
data class CallUiState(
    val phase: CallPhase = CallPhase.IDLE,
    val callId: String? = null,
    val sessionId: SessionId? = null,
    val peerNodeId: NodeId? = null,
    val peerDisplayName: String = "",
    val peerBluetoothAddress: String? = null,
    val isIncoming: Boolean = false,
    val securityLevel: SecurityLevel? = null,
    val safetyNumber: SafetyNumber? = null,
    val isPeerVerifiedByUser: Boolean = false,
    val activeTransportLabel: String = "Bluetooth Classic RFCOMM",
    val codecName: String = "Opus 1.5.2 (VoIP)",
    val codecFecEnabled: Boolean = true,
    val callDurationSeconds: Long = 0L,
    val audioSampleRateHz: Int = 16_000,
    val currentBitrateBps: Int = 20_000,
    val qualityTier: VoiceQualityTier = VoiceQualityTier.BALANCED_VOIP,
    val estimatedLatencyMs: Int = 0,
    val measuredRttMs: Double = 0.0,
    val packetLossPercent: Double = 0.0,
    val jitterMs: Double = 0.0,
    val jitterBufferTargetMs: Int = 60,
    val activeRoutePath: List<NodeId> = emptyList(), // Ordered nodes starting after localNodeId, ending at peerNodeId
    val hopCount: Int = 0,
    val relayCount: Int = 0, // max(0, hopCount - 1)
    val isMicMuted: Boolean = false,
    val isSpeakerphoneEnabled: Boolean = false,
    val activeAudioRoute: AudioRouteType = AudioRouteType.EARPIECE,
    val availableAudioRoutes: Set<AudioRouteType> = setOf(AudioRouteType.EARPIECE, AudioRouteType.SPEAKERPHONE),
    val txAudioLevel: AudioLevelSnapshot = AudioLevelSnapshot.SILENT,
    val rxAudioLevel: AudioLevelSnapshot = AudioLevelSnapshot.SILENT,
    val framesSent: Long = 0L,
    val framesReceived: Long = 0L,
    val fecFramesRecovered: Long = 0L,
    val plcFramesSynthesized: Long = 0L,
    val keyRotationEpoch: Int = 0,
    val endReason: CallEndReason? = null,
    val statusDetail: String = "Prêt",
) {
    val isCallInProgress: Boolean
        get() = phase == CallPhase.CONNECTING_RFCOMM ||
            phase == CallPhase.NEGOTIATING_E2EE_HANDSHAKE ||
            phase == CallPhase.DIALING_OUTGOING ||
            phase == CallPhase.INCOMING_RINGING ||
            phase == CallPhase.ACTIVE_CALL ||
            phase == CallPhase.RECONNECTING

    val isMicrophoneActive: Boolean
        get() = phase == CallPhase.ACTIVE_CALL
}
