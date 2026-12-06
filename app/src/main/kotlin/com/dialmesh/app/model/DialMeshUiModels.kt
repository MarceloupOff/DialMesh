package com.dialmesh.app.model

import androidx.compose.runtime.Immutable
import com.dialmesh.app.diagnostics.DiagnosticTestResult
import com.dialmesh.app.diagnostics.DiagnosticTestType
import com.dialmesh.audio.AudioRouteType
import com.dialmesh.bluetooth.AdapterRadioState
import com.dialmesh.bluetooth.BluetoothDeviceMode
import com.dialmesh.bluetooth.BluetoothTransportManagerState
import com.dialmesh.diagnostics.DiagnosticsSnapshot
import com.dialmesh.diagnostics.LogEntry
import com.dialmesh.messaging.MessagingSnapshot
import com.dialmesh.relay.RelayState
import com.dialmesh.security.SecurityLevel
import com.dialmesh.storage.AnimationIntensity
import com.dialmesh.storage.AudioQualityProfile
import com.dialmesh.storage.ConnectionHistoryEntry
import com.dialmesh.storage.DialMeshSettings
import com.dialmesh.storage.PrivacyAuthPolicy
import com.dialmesh.storage.ThemeMode
import com.dialmesh.storage.TrustedPeerRecord

/**
 * Navigation destinations for DialMesh 3.0.
 * Primary 6 sections: HOME, DEVICES, CALL, RELAY, DIAGNOSTICS, SETTINGS.
 * Sub-page: BLUETOOTH (accessible from DEVICES and HOME with coherent back navigation).
 */
enum class DialMeshScreen(
    val route: String,
    val frenchTitle: String,
    val shortTabLabel: String,
    val isPrimaryTab: Boolean = true,
) {
    HOME("home", "Accueil", "Accueil", true),
    MESSAGES("messages", "Messages", "Messages", true),
    DEVICES("devices", "Appareils", "Appareils", true),
    CALL("call", "Appels", "Appels", true),
    RELAY("relay", "Relais", "Relais", true),
    DIAGNOSTICS("diagnostics", "Diagnostics", "Diag", true),
    SETTINGS("settings", "Paramètres", "Réglages", true),
    BLUETOOTH("bluetooth", "Technologies Bluetooth", "Bluetooth", false),
}

enum class PeerFilterTab(val frenchLabel: String) {
    ALL("Tous"),
    FAVORITES("Favoris"),
    CONNECTED("Connectés"),
    DISCOVERED("Détectés"),
}

enum class PeerConnectivityBadge(val frenchLabel: String) {
    DIRECT_CONNECTED("Connecté"),
    REACHABLE_VIA_RELAY("Via relais"),
    CONNECTING("Connexion…"),
    GATT_SIGNALING_ONLY("BLE Signalisation"),
    PAIRED_OFFLINE("Associé"),
    DISCOVERED_NEARBY("Détecté"),
    DISCONNECTED("Déconnecté"),
    UNAVAILABLE("Non disponible"),
}

@Immutable
data class PeerListItemUi(
    val key: String,
    val profileKey: String,
    val displayName: String,
    val originalName: String,
    val customAlias: String? = null,
    val isFavorite: Boolean = false,
    val lastConnectedEpochMs: Long? = null,
    val lastTransportLabel: String? = null,
    val nodeIdHex: String?,
    val shortNodeId: String?,
    val bluetoothAddress: String?,
    val connectivity: PeerConnectivityBadge,
    val deviceMode: BluetoothDeviceMode = BluetoothDeviceMode.CLASSIC_ONLY,
    val isVoiceCapable: Boolean = true,
    val isRelayCapable: Boolean,
    val hopCount: Int?,
    val rttMs: Double?,
    val packetLossPercent: Double?,
    val routeScore: Double?,
    val routeSummary: String?,
    val rssiDbm: Int?,
    val bytesTransferred: Long = 0L,
    val safetyFingerprint: String?,
    val isVerifiedE2ee: Boolean,
    val transportSelectionReason: String? = null,
) {
    val canInitiateCall: Boolean
        get() = isVoiceCapable &&
            connectivity != PeerConnectivityBadge.UNAVAILABLE &&
            (nodeIdHex != null || bluetoothAddress != null)
}

enum class CallVisualPhase(
    val stepIndex: Int,
    val frenchLabel: String,
) {
    IDLE(0, "Prêt"),
    CONNECTING_RFCOMM(1, "Connexion Bluetooth RFCOMM…"),
    HANDSHAKE_E2EE(2, "Authentification E2EE (X25519 / Ed25519)…"),
    DIALING_RINGING(3, "Appel sortant en cours…"),
    INCOMING_RINGING(3, "Appel entrant chiffré"),
    ACTIVE_ENCRYPTED(4, "Appel chiffré E2EE actif"),
    RECONNECTING(2, "Reconnexion / bascule de route…"),
    ENDED_OR_FAILED(0, "Appel terminé"),
}

@Immutable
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
    val activeTransportLabel: String = "Bluetooth Classic RFCOMM",
    val codecName: String = "Opus 1.5.2 (VoIP)",
    val codecFecEnabled: Boolean = true,
    val durationSeconds: Long = 0L,
    val bitrateBps: Int = 20_000,
    val sampleRateHz: Int = 16_000,
    val estimatedLatencyMs: Int = 0,
    val packetLossPercent: Double = 0.0,
    val jitterMs: Double = 0.0,
    val relayHopCount: Int = 0,
    val routePathLabels: List<String> = emptyList(),
    val isMicMuted: Boolean = false,
    val isSpeakerphoneOn: Boolean = false,
    val activeAudioRoute: AudioRouteType = AudioRouteType.EARPIECE,
    val availableAudioRoutes: Set<AudioRouteType> = setOf(AudioRouteType.EARPIECE, AudioRouteType.SPEAKERPHONE),
    val txMicLevelNormalized: Float = 0.0f,
    val rxSpeakerLevelNormalized: Float = 0.0f,
    val statusDetailMessage: String? = null,
)

@Immutable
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

@Immutable
data class SafetyVerificationDialogState(
    val peerDisplayName: String,
    val nodeIdHex: String,
    val shortFingerprint: String,
    val numericCode60: String,
    val isCurrentlyVerified: Boolean,
)

@Immutable
data class RenamePeerDialogState(
    val profileKey: String,
    val originalName: String,
    val currentAlias: String,
)

data class AppUiState(
    val currentScreen: DialMeshScreen = DialMeshScreen.HOME,
    val previousScreen: DialMeshScreen = DialMeshScreen.HOME,
    val activePeerFilter: PeerFilterTab = PeerFilterTab.ALL,
    val localDisplayName: String = DialMeshSettings.DEFAULT_DISPLAY_NAME,
    val localNodeIdHex: String = "",
    val localShortNodeId: String = "--------",
    val localIdentityFingerprint: String = "----",
    val adapterState: AdapterRadioState = AdapterRadioState.OFF,
    val isBluetoothSupported: Boolean = true,
    val isRfcommServerListening: Boolean = false,
    val isDiscoveringBluetooth: Boolean = false,
    val isBleScanning: Boolean = false,
    val isTrafficActive: Boolean = false,
    val totalMeasuredTrafficBytes: Long = 0L,
    val permissions: RuntimePermissionsUiState = RuntimePermissionsUiState(),
    val transportManagerState: BluetoothTransportManagerState = BluetoothTransportManagerState(),
    val peers: List<PeerListItemUi> = emptyList(),
    val connectionHistory: List<ConnectionHistoryEntry> = emptyList(),
    val selectedDialTargetKey: String? = null,
    val callUi: CallScreenUiState = CallScreenUiState(),
    val messagingSnapshot: MessagingSnapshot = MessagingSnapshot(),
    val activeConversationIdHex: String? = null,
    val showNewConversationPicker: Boolean = false,
    val showConversationInfo: Boolean = false,
    val relayState: RelayState = RelayState(),
    val diagnosticsSnapshot: DiagnosticsSnapshot = DiagnosticsSnapshot(),
    val diagnosticTestResults: Map<DiagnosticTestType, DiagnosticTestResult> = emptyMap(),
    val isRunningDiagnostics: Boolean = false,
    val recentLogs: List<LogEntry> = emptyList(),
    val settings: DialMeshSettings = DialMeshSettings(),
    val trustedPeers: List<TrustedPeerRecord> = emptyList(),
    val safetyDialog: SafetyVerificationDialogState? = null,
    val renamePeerDialog: RenamePeerDialogState? = null,
    val transientBannerMessage: String? = null,
) {
    val connectedDirectCount: Int
        get() = peers.count { it.connectivity == PeerConnectivityBadge.DIRECT_CONNECTED }

    val reachableTotalCount: Int
        get() = peers.count {
            it.connectivity == PeerConnectivityBadge.DIRECT_CONNECTED ||
                it.connectivity == PeerConnectivityBadge.REACHABLE_VIA_RELAY
        }

    val filteredPeers: List<PeerListItemUi>
        get() = when (activePeerFilter) {
            PeerFilterTab.ALL -> peers
            PeerFilterTab.FAVORITES -> peers.filter { it.isFavorite }
            PeerFilterTab.CONNECTED -> peers.filter {
                it.connectivity == PeerConnectivityBadge.DIRECT_CONNECTED ||
                    it.connectivity == PeerConnectivityBadge.REACHABLE_VIA_RELAY
            }
            PeerFilterTab.DISCOVERED -> peers.filter {
                it.connectivity == PeerConnectivityBadge.DISCOVERED_NEARBY ||
                    it.connectivity == PeerConnectivityBadge.GATT_SIGNALING_ONLY
            }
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

    fun formatThemeModeLabel(mode: ThemeMode): String = when (mode) {
        ThemeMode.SYSTEM -> "Système"
        ThemeMode.DARK -> "Sombre"
        ThemeMode.LIGHT -> "Clair"
    }

    fun formatAnimationIntensityLabel(intensity: AnimationIntensity): String = intensity.frenchLabel
}
