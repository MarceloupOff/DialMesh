package com.dialmesh.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dialmesh.app.R
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.model.PeerListItemUi
import com.dialmesh.app.ui.localizedLabel
import com.dialmesh.app.ui.components.BluetoothScanRadarIndicator
import com.dialmesh.app.ui.components.DialMeshMonochromeLogo
import com.dialmesh.app.ui.components.ExpandableSectionCard
import com.dialmesh.app.ui.components.MeasuredTrafficPulseIndicator
import com.dialmesh.app.ui.components.MetricTile
import com.dialmesh.app.ui.components.ModernSectionCard
import com.dialmesh.app.ui.components.MonochromeStatusBadge
import com.dialmesh.app.ui.components.MonochromeSwitch
import com.dialmesh.app.ui.components.MonochromeTone
import com.dialmesh.app.ui.components.PrimaryActionButton
import com.dialmesh.app.ui.components.SecondaryActionButton
import com.dialmesh.app.ui.components.technologyStatusTone
import com.dialmesh.app.ui.theme.AmoledPalette
import com.dialmesh.app.ui.theme.staggeredEntrance
import com.dialmesh.app.ui.theme.DialMeshMotion
import com.dialmesh.app.ui.theme.LocalAnimationIntensity
import com.dialmesh.app.ui.theme.LocalReduceMotion
import com.dialmesh.bluetooth.AdapterRadioState
import com.dialmesh.bluetooth.BluetoothTechnology

/**
 * DialMesh 3.0 AMOLED Monochrome Dashboard (Section 5).
 * Displays strictly verified live state, elegant empty states, and instant shortcuts.
 */
@Composable
fun HomeScreen(
    state: AppUiState,
    onRequestBluetoothPermissions: () -> Unit,
    onRequestEnableBluetooth: () -> Unit,
    onStartDiscovery: () -> Unit,
    onStopDiscovery: () -> Unit,
    onRequestDiscoverable: () -> Unit,
    onCallPeer: (PeerListItemUi) -> Unit,
    onNavigateToContacts: () -> Unit,
    onNavigateToBluetooth: () -> Unit,
    onNavigateToCall: () -> Unit,
) {
    val reduceMotion = LocalReduceMotion.current
    val intensity = LocalAnimationIntensity.current
    val hw = state.transportManagerState.hardwareProfile
    val rfcommStatus = hw.statusOf(BluetoothTechnology.RFCOMM)
    val bleStatus = hw.statusOf(BluetoothTechnology.BLE)
    val isScanning = state.isDiscoveringBluetooth || state.isBleScanning

    val preferredDialPeer = state.peers.firstOrNull { it.key == state.selectedDialTargetKey && it.canInitiateCall }
        ?: state.peers.firstOrNull { it.isFavorite && it.canInitiateCall }
        ?: state.peers.firstOrNull { it.canInitiateCall }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1. Brand & Global DialMesh State Header
        item(key = "home_header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    DialMeshMonochromeLogo(size = 42.dp)
                    Column {
                        Text(
                            text = "DialMesh",
                            style = MaterialTheme.typography.headlineMedium,
                            color = AmoledPalette.TextPrimary,
                        )
                        Text(
                            text = state.localDisplayName,
                            style = MaterialTheme.typography.bodySmall,
                            color = AmoledPalette.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                MonochromeStatusBadge(
                    label = when {
                        state.callUi.isCallActiveOrPending -> stringResource(R.string.home_badge_in_call)
                        state.connectedDirectCount > 0 -> stringResource(R.string.home_badge_active, state.connectedDirectCount)
                        state.adapterState == AdapterRadioState.ON -> stringResource(R.string.home_badge_ready)
                        else -> stringResource(R.string.home_badge_bt_off)
                    },
                    tone = when {
                        state.callUi.isCallActiveOrPending || state.connectedDirectCount > 0 -> MonochromeTone.SOLID_WHITE
                        state.adapterState == AdapterRadioState.ON -> MonochromeTone.OUTLINED_WHITE
                        else -> MonochromeTone.MUTED_GRAY
                    },
                )
            }
        }

        // 2. Permissions / Radio Action Card (only when needed)
        item(key = "home_perm_card") {
            AnimatedVisibility(
                visible = !state.permissions.hasBluetoothCore || state.adapterState != AdapterRadioState.ON,
                enter = DialMeshMotion.panelEnter(reduceMotion, intensity),
                exit = DialMeshMotion.panelExit(reduceMotion, intensity),
            ) {
                ModernSectionCard(
                    title = stringResource(if (!state.permissions.hasBluetoothCore) R.string.home_perm_title else R.string.home_bt_enable_title),
                    subtitle = stringResource(R.string.home_bt_subtitle),
                    icon = Icons.Rounded.Bluetooth,
                    borderColor = AmoledPalette.StrongBorder,
                ) {
                    if (!state.permissions.hasBluetoothCore) {
                        PrimaryActionButton(
                            text = stringResource(R.string.home_btn_allow_bt),
                            onClick = onRequestBluetoothPermissions,
                            icon = Icons.Rounded.Bluetooth,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        PrimaryActionButton(
                            text = stringResource(R.string.home_btn_enable_bt),
                            onClick = onRequestEnableBluetooth,
                            icon = Icons.Rounded.Bluetooth,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        // 3. Active Call Banner Card
        item(key = "home_active_call") {
            AnimatedVisibility(
                visible = state.callUi.isCallActiveOrPending,
                enter = DialMeshMotion.panelEnter(reduceMotion, intensity),
                exit = DialMeshMotion.panelExit(reduceMotion, intensity),
            ) {
                ModernSectionCard(
                    title = stringResource(R.string.home_active_call_title, state.callUi.peerDisplayName),
                    subtitle = state.callUi.phase.localizedLabel(),
                    icon = Icons.Rounded.GraphicEq,
                    containerColor = AmoledPalette.SecondarySurface,
                    borderColor = AmoledPalette.TextPrimary,
                ) {
                    PrimaryActionButton(
                        text = stringResource(R.string.home_btn_return_call),
                        onClick = onNavigateToCall,
                        icon = Icons.Rounded.Call,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // 4. Real-Time Dashboard Metrics
        item(key = "home_dashboard_metrics") {
            ModernSectionCard(
                modifier = Modifier.staggeredEntrance(1),
                title = stringResource(R.string.home_status_title),
                subtitle = stringResource(
                    if (state.adapterState == AdapterRadioState.ON) R.string.home_status_bt_on else R.string.home_status_bt_off,
                ),
                icon = Icons.Rounded.Hub,
                trailing = {
                    BluetoothScanRadarIndicator(isScanning = isScanning, size = 44.dp)
                },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    MetricTile(stringResource(R.string.home_metric_nearby), "${state.peers.size}", emphasized = state.peers.isNotEmpty(), modifier = Modifier.weight(1f))
                    MetricTile(stringResource(R.string.home_metric_connected), "${state.connectedDirectCount}", emphasized = state.connectedDirectCount > 0, modifier = Modifier.weight(1f))
                }
            }
        }

        // 5. Quick Actions Card
        item(key = "home_quick_actions") {
            ModernSectionCard(
                modifier = Modifier.staggeredEntrance(2),
                title = stringResource(R.string.home_quick_actions_title),
                subtitle = stringResource(R.string.home_quick_actions_subtitle),
                icon = Icons.Rounded.Bluetooth,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PrimaryActionButton(
                        text = stringResource(if (isScanning) R.string.home_btn_stop else R.string.home_btn_search),
                        onClick = if (isScanning) onStopDiscovery else onStartDiscovery,
                        icon = Icons.AutoMirrored.Rounded.BluetoothSearching,
                        modifier = Modifier.weight(1f),
                    )
                    SecondaryActionButton(
                        text = stringResource(if (preferredDialPeer != null) R.string.home_btn_call else R.string.nav_contacts),
                        onClick = {
                            if (preferredDialPeer != null) onCallPeer(preferredDialPeer) else onNavigateToContacts()
                        },
                        icon = Icons.Rounded.Call,
                        highContrastBorder = preferredDialPeer != null,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SecondaryActionButton(
                        text = stringResource(R.string.nav_contacts),
                        onClick = onNavigateToContacts,
                        icon = Icons.Rounded.Contacts,
                        modifier = Modifier.weight(1f),
                    )
                    SecondaryActionButton(
                        text = stringResource(R.string.home_btn_make_visible),
                        onClick = onRequestDiscoverable,
                        icon = Icons.Rounded.Bluetooth,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // 6. Elegant Empty State when no contacts are nearby
        if (state.peers.isEmpty()) {
            item(key = "home_empty_peers") {
                ModernSectionCard(
                    modifier = Modifier.staggeredEntrance(3),
                    title = stringResource(R.string.home_empty_peers_title),
                    subtitle = stringResource(R.string.home_empty_peers_subtitle),
                    icon = Icons.AutoMirrored.Rounded.BluetoothSearching,
                ) {
                    Text(
                        text = stringResource(R.string.home_empty_peers_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = AmoledPalette.TextSecondary,
                    )
                }
            }
        }
    }
}
