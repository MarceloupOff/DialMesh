package com.dialmesh.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.dialmesh.app.R
import com.dialmesh.app.model.CallVisualPhase
import com.dialmesh.app.model.PeerConnectivityBadge
import com.dialmesh.app.model.PeerFilterTab
import com.dialmesh.audio.AudioRouteType
import com.dialmesh.bluetooth.BluetoothDeviceMode
import com.dialmesh.bluetooth.TechnologyStatus
import com.dialmesh.messaging.MessageDeliveryStatus
import com.dialmesh.storage.AudioQualityProfile
import com.dialmesh.storage.ConnectionHistoryEventType
import com.dialmesh.storage.PrivacyAuthPolicy

@Composable
fun PeerFilterTab.localizedLabel(): String = when (this) {
    PeerFilterTab.ALL -> stringResource(R.string.filter_all)
    PeerFilterTab.FAVORITES -> stringResource(R.string.filter_favorites)
    PeerFilterTab.CONNECTED -> stringResource(R.string.filter_connected)
    PeerFilterTab.DISCOVERED -> stringResource(R.string.filter_discovered)
}

@Composable
fun PeerConnectivityBadge.localizedLabel(): String = when (this) {
    PeerConnectivityBadge.DIRECT_CONNECTED -> stringResource(R.string.conn_direct_connected)
    PeerConnectivityBadge.REACHABLE_VIA_RELAY -> stringResource(R.string.conn_reachable_relay)
    PeerConnectivityBadge.CONNECTING -> stringResource(R.string.conn_connecting)
    PeerConnectivityBadge.GATT_SIGNALING_ONLY -> stringResource(R.string.conn_gatt_only)
    PeerConnectivityBadge.PAIRED_OFFLINE -> stringResource(R.string.conn_paired_offline)
    PeerConnectivityBadge.DISCOVERED_NEARBY -> stringResource(R.string.conn_discovered)
    PeerConnectivityBadge.DISCONNECTED -> stringResource(R.string.conn_disconnected)
    PeerConnectivityBadge.UNAVAILABLE -> stringResource(R.string.conn_unavailable)
}

@Composable
fun CallVisualPhase.localizedLabel(): String = when (this) {
    CallVisualPhase.IDLE -> stringResource(R.string.call_phase_idle)
    CallVisualPhase.CONNECTING_RFCOMM -> stringResource(R.string.call_phase_connecting_rfcomm)
    CallVisualPhase.HANDSHAKE_E2EE -> stringResource(R.string.call_phase_handshake)
    CallVisualPhase.DIALING_RINGING -> stringResource(R.string.call_phase_dialing)
    CallVisualPhase.INCOMING_RINGING -> stringResource(R.string.call_phase_incoming)
    CallVisualPhase.ACTIVE_ENCRYPTED -> stringResource(R.string.call_phase_active)
    CallVisualPhase.RECONNECTING -> stringResource(R.string.call_phase_reconnecting)
    CallVisualPhase.ENDED_OR_FAILED -> stringResource(R.string.call_phase_ended)
}

@Composable
fun AudioQualityProfile.localizedLabel(): String = when (this) {
    AudioQualityProfile.LOW_BANDWIDTH_12K -> stringResource(R.string.audio_quality_12k)
    AudioQualityProfile.BALANCED_20K -> stringResource(R.string.audio_quality_20k)
    AudioQualityProfile.HIGH_VOICE_32K -> stringResource(R.string.audio_quality_32k)
}

@Composable
fun PrivacyAuthPolicy.localizedLabel(): String = when (this) {
    PrivacyAuthPolicy.TOFU_TRUST_ON_FIRST_USE -> stringResource(R.string.privacy_tofu)
    PrivacyAuthPolicy.STRICT_VERIFIED_ONLY -> stringResource(R.string.privacy_strict)
}

@Composable
fun MessageDeliveryStatus.localizedLabel(): String = when (this) {
    MessageDeliveryStatus.PENDING -> stringResource(R.string.msg_status_pending)
    MessageDeliveryStatus.SENDING -> stringResource(R.string.msg_status_sending)
    MessageDeliveryStatus.SENT_TO_TRANSPORT -> stringResource(R.string.msg_status_sent)
    MessageDeliveryStatus.DELIVERED -> stringResource(R.string.msg_status_delivered)
    MessageDeliveryStatus.READ -> stringResource(R.string.msg_status_read)
    MessageDeliveryStatus.FAILED -> stringResource(R.string.msg_status_failed)
}

@Composable
fun AudioRouteType.localizedLabel(): String = when (this) {
    AudioRouteType.EARPIECE -> stringResource(R.string.audio_route_earpiece)
    AudioRouteType.SPEAKERPHONE -> stringResource(R.string.audio_route_speaker)
    AudioRouteType.WIRED_HEADSET -> stringResource(R.string.audio_route_wired)
    AudioRouteType.USB_HEADSET -> "USB-C"
    AudioRouteType.BLUETOOTH_HEADSET -> stringResource(R.string.audio_route_bt_sco)
    AudioRouteType.BLUETOOTH_LE_AUDIO -> stringResource(R.string.audio_route_bt_le)
}

@Composable
fun TechnologyStatus.localizedLabel(): String = when (this) {
    TechnologyStatus.CONNECTED -> stringResource(R.string.tech_status_connected)
    TechnologyStatus.AVAILABLE -> stringResource(R.string.tech_status_available)
    TechnologyStatus.DISABLED -> stringResource(R.string.tech_status_disabled)
    TechnologyStatus.UNSUPPORTED -> stringResource(R.string.tech_status_unsupported)
    TechnologyStatus.PERMISSION_MISSING -> stringResource(R.string.tech_status_permission_missing)
    TechnologyStatus.ERROR -> stringResource(R.string.tech_status_error)
}

@Composable
fun ConnectionHistoryEventType.localizedLabel(): String = when (this) {
    ConnectionHistoryEventType.CONNECTED -> stringResource(R.string.hist_connected)
    ConnectionHistoryEventType.DISCONNECTED -> stringResource(R.string.hist_disconnected)
    ConnectionHistoryEventType.RECONNECTED -> stringResource(R.string.hist_reconnected)
    ConnectionHistoryEventType.FAILED -> stringResource(R.string.hist_failed)
}

@Composable
fun BluetoothDeviceMode.localizedLabel(): String = when (this) {
    BluetoothDeviceMode.CLASSIC_ONLY -> stringResource(R.string.bt_mode_classic)
    BluetoothDeviceMode.BLE_ONLY -> stringResource(R.string.bt_mode_ble)
    BluetoothDeviceMode.DUAL_MODE -> stringResource(R.string.bt_mode_dual)
    BluetoothDeviceMode.UNKNOWN -> stringResource(R.string.bt_mode_unknown)
}
