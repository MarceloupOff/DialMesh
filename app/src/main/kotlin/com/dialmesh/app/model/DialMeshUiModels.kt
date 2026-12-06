package com.dialmesh.app.model

import com.dialmesh.bluetooth.AdapterRadioState
import com.dialmesh.diagnostics.DiagnosticsSnapshot
import com.dialmesh.diagnostics.LogEntry
import com.dialmesh.relay.RelayState
import com.dialmesh.security.SecurityLevel
import com.dialmesh.storage.AudioQualityProfile
import com.dialmesh.storage.DialMeshSettings
import com.dialmesh.storage.PrivacyAuthPolicy
import com.dialmesh.storage.TrustedPeerRecord

/**
 * Top-level navigation destinations representing all 6 mandatory DialMesh screens.
 */
enum class DialMeshScreen(
    val route: String,
    val frenchTitle: String,
    val shortTabLabel: String,
) {
    HOME("home", "Accueil", "ACCUEIL"),
    DEVICES("devices", "Appareils", "NOEUDS"),
    CALL("call", "Appel Vocal", "APPEL"),
    RELAY("relay", "Mode Relais", "RELAIS"),
    DIAGNOSTICS("diagnostics", "Diagnostic", "DIAG"),
    SETTINGS("settings", "Paramètres", "CONFIG"),
}

enum class PeerConnectivityBadge {
    DIRECT_CONNECTED,
    REACHABLE_VIA_RELAY,
    CONNECTING,
    PAIRED_OFFLINE,
    DISCOVERED_NEARBY,
}

data class PeerListItemUi(
    val key: String,
    val displayName: String,
    val nodeIdHex: String?,
    val shortNodeId: String?,
    val bluetoothAddress: String?,
    val connectivity: PeerConnectivityBadge,
    val isRelayCapable: Boolean,
    val hopCount: Int?,
    val rttMs: Double?,
    val packetLossPercent: Double?,
    val routeScore: Double?,
    val routeSummary: String?,
    val rssiDbm: Int?,
    val safetyFingerprint: String?,
    val isVerifiedE2ee: Boolean,
) {
    val canInitiateCall: Boolean
        get() = nodeIdHex != null || bluetoothAddress != null
}

enum class CallVisualPhase(
    val stepIndex: Int,
    val frenchLabel: String,
    val modemBaudLabel: String,
) {
    IDLE(0, "Prêt • En veille", "STANDBY"),
    CONNECTING_RFCOMM(1, "Liaison RFCOMM Bluetooth…", "OFF-HOOK / DTMF"),
    HANDSHAKE_E2EE(2, "Handshake X25519 + Ed25519…", "V.8 ANSam 2100Hz"),
    DIALING_RINGING(3, "Sonnerie & synchronisation 56K…", "TRAINING QAM"),
    INCOMING_RINGING(3, "Appel entrant chiffré…", "RING DETECT"),
    ACTIVE_ENCRYPTED(4, "Appel chiffré E2EE actif", "CARRIER LOCK • OPUS"),
    RECONNECTING(2, "Reconnexion / bascule relais…", "RETRAIN"),
    ENDED_OR_FAILED(0, "Session terminée", "NO CARRIER"),
}

data class CallScreenUiState(
    val isCallActiveOrPending: Boolean = false,
    val isIncomingRinging: Boolean = false,
    val phase: CallVisualPhase = CallVisualPhase.IDLE,
    val peerDisplayName: String = "Aucun correspondant",
    val peerNodeIdHex: String = "",
    val peerShortId: String = "----",
    val peerBluetoothAddress: String? = null,
    val securityLevel: SecurityLevel? = null,
    val safetyFingerprint: String? = null,
    val fullSafetyNumberNumeric: String? = null,
    val isPeerVerified: Boolean = false,
    val durationSeconds: Long = 0L,
    val bitrateBps: Int = 20_000,
    val sampleRateHz: Int = 16_000,
    val estimatedLatencyMs: Int = 0,
    val packetLossPercent: Double = 0.0,
    val jitterMs: Double = 0.0,
    val relayHopCount: Int = 0, // hops - 1 (0 = direct, 1+ = relayed)
    val routePathLabels: List<String> = emptyList(),
    val isMicMuted: Boolean = false,
    val isSpeakerphoneOn: Boolean = false,
    val txMicLevelNormalized: Float = 0.0f,
    val rxSpeakerLevelNormalized: Float = 0.0f,
    val statusDetailMessage: String? = null,
)

data class RuntimePermissionsUiState(
    val bluetoothScanGranted: Boolean = false,
    val bluetoothConnectGranted: Boolean = false,
    val bluetoothAdvertiseGranted: Boolean = false,
    val recordAudioGranted: Boolean = false,
    val postNotificationsGranted: Boolean = true,
) {
    val hasBluetoothCore: Boolean
        get() = bluetoothScanGranted && bluetoothConnectGranted

    val allBluetoothGranted: Boolean
        get() = bluetoothScanGranted && bluetoothConnectGranted && bluetoothAdvertiseGranted
}

data class SafetyVerificationDialogState(
    val peerDisplayName: String,
    val nodeIdHex: String,
    val shortFingerprint: String,
    val numericCode60: String,
    val isCurrentlyVerified: Boolean,
)

data class AppUiState(
    val currentScreen: DialMeshScreen = DialMeshScreen.HOME,
    val localDisplayName: String = DialMeshSettings.DEFAULT_DISPLAY_NAME,
    val localNodeIdHex: String = "",
    val localShortNodeId: String = "--------",
    val localIdentityFingerprint: String = "----",
    val adapterState: AdapterRadioState = AdapterRadioState.OFF,
    val isBluetoothSupported: Boolean = true,
    val isRfcommServerListening: Boolean = false,
    val isDiscoveringBluetooth: Boolean = false,
    val permissions: RuntimePermissionsUiState = RuntimePermissionsUiState(),
    val peers: List<PeerListItemUi> = emptyList(),
    val selectedDialTargetKey: String? = null,
    val callUi: CallScreenUiState = CallScreenUiState(),
    val relayState: RelayState = RelayState(),
    val diagnosticsSnapshot: DiagnosticsSnapshot = DiagnosticsSnapshot(),
    val recentLogs: List<LogEntry> = emptyList(),
    val settings: DialMeshSettings = DialMeshSettings(),
    val trustedPeers: List<TrustedPeerRecord> = emptyList(),
    val safetyDialog: SafetyVerificationDialogState? = null,
    val transientBannerMessage: String? = null,
    val isModemPreviewPlaying: Boolean = false,
) {
    val connectedDirectCount: Int
        get() = peers.count { it.connectivity == PeerConnectivityBadge.DIRECT_CONNECTED }

    val reachableTotalCount: Int
        get() = peers.count {
            it.connectivity == PeerConnectivityBadge.DIRECT_CONNECTED ||
                it.connectivity == PeerConnectivityBadge.REACHABLE_VIA_RELAY
        }

    fun formatAudioQualityLabel(profile: AudioQualityProfile): String = when (profile) {
        AudioQualityProfile.LOW_BANDWIDTH_12K -> "12 kbps • Éco longue portée"
        AudioQualityProfile.BALANCED_20K -> "20 kbps • Voix équilibrée"
        AudioQualityProfile.HIGH_VOICE_32K -> "32 kbps • Haute clarté"
    }

    fun formatPrivacyPolicyLabel(policy: PrivacyAuthPolicy): String = when (policy) {
        PrivacyAuthPolicy.TOFU_TRUST_ON_FIRST_USE -> "TOFU (Épinglage au 1er contact)"
        PrivacyAuthPolicy.STRICT_VERIFIED_ONLY -> "Strict (Empreintes vérifiées uniquement)"
    }
}
