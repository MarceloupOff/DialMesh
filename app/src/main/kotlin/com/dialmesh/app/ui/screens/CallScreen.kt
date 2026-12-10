package com.dialmesh.app.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.SpeakerPhone
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.dialmesh.app.R
import com.dialmesh.app.model.AppUiState
import com.dialmesh.app.model.CallVisualPhase
import com.dialmesh.app.ui.localizedLabel
import com.dialmesh.app.ui.components.ActiveMicIndicator
import com.dialmesh.app.ui.components.CircularCallButton
import com.dialmesh.app.ui.components.ConnectingArcIndicator
import com.dialmesh.app.ui.components.ExpandableSectionCard
import com.dialmesh.app.ui.components.MeasuredTrafficPulseIndicator
import com.dialmesh.app.ui.components.MetricTile
import com.dialmesh.app.ui.components.ModernSectionCard
import com.dialmesh.app.ui.components.MonochromeCallAvatar
import com.dialmesh.app.ui.components.MonochromeStatusBadge
import com.dialmesh.app.ui.components.MonochromeTone
import com.dialmesh.app.ui.components.PrimaryActionButton
import com.dialmesh.app.ui.components.RealAudioActivityMeter
import com.dialmesh.app.ui.components.SettingsOverflowMenuButton
import com.dialmesh.app.ui.theme.AmoledPalette
import com.dialmesh.app.ui.theme.staggeredEntrance
import com.dialmesh.app.ui.theme.DialMeshMotion
import com.dialmesh.app.ui.theme.LocalReduceMotion
import com.dialmesh.audio.AudioRouteType
import com.dialmesh.security.SecurityLevel

/**
 * DialMesh 2.1 Modern AMOLED Monochrome Call Screen (Section 4).
 *
 * Features:
 * - Pure #000000 AMOLED background.
 * - Monochrome circular avatar driven strictly by real measured audio activity (never simulated).
 * - Animated call duration & fluid phase transitions (Incoming / Connecting / Active / Ended).
 * - Monochrome circular controls (Mute, Speaker, E2EE, Accept, Reject, Hang Up).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CallScreen(
    state: AppUiState,
    onAcceptIncoming: () -> Unit,
    onRejectIncoming: () -> Unit,
    onHangUp: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleSpeakerphone: () -> Unit,
    onSelectAudioRoute: (AudioRouteType) -> Unit,
    onOpenSafetyVerification: () -> Unit,
    onNavigateToContacts: () -> Unit,
    onOpenSettings: () -> Unit = {},
) {
    val reduceMotion = LocalReduceMotion.current
    val call = state.callUi
    val mm = call.durationSeconds / 60
    val ss = call.durationSeconds % 60
    val formattedDuration = "%02d:%02d".format(mm, ss)
    val isActiveCall = call.phase == CallVisualPhase.ACTIVE_ENCRYPTED
    val isConnectingPhase = call.phase == CallVisualPhase.CONNECTING_RFCOMM ||
        call.phase == CallVisualPhase.HANDSHAKE_E2EE ||
        call.phase == CallVisualPhase.DIALING_RINGING ||
        call.phase == CallVisualPhase.RECONNECTING

    // Strict real-audio driving: 0.0f when silent or not in active call
    val combinedRealAudio = if (isActiveCall) {
        maxOf(if (call.isMicMuted) 0f else call.txMicLevelNormalized, call.rxSpeakerLevelNormalized)
    } else {
        0f
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "call_top_bar") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SettingsOverflowMenuButton(onOpenSettings = onOpenSettings)
            }
        }

        // 1. Hero Correspondent & Monochrome Avatar Block
        item(key = "call_hero") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (call.isCallActiveOrPending) {
                    MonochromeCallAvatar(
                        displayName = call.peerDisplayName,
                        isActiveCall = isActiveCall,
                        liveAudioLevel = combinedRealAudio,
                        size = 104.dp,
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(108.dp)
                            .clip(CircleShape)
                            .background(
                                brush = Brush.verticalGradient(
                                    colors = listOf(
                                        AmoledPalette.GlassPillTop,
                                        AmoledPalette.GlassSurfaceBottom,
                                    ),
                                ),
                            )
                            .border(
                                width = 1.dp,
                                brush = Brush.verticalGradient(
                                    colors = listOf(
                                        AmoledPalette.GlassPillBorder,
                                        AmoledPalette.GlassBorderBottom,
                                    ),
                                ),
                                shape = CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Bluetooth,
                            contentDescription = stringResource(R.string.call_cd_bt_calls),
                            tint = Color.White,
                            modifier = Modifier.size(48.dp),
                        )
                    }
                }

                Text(
                    text = if (call.peerDisplayName == "Aucun correspondant") {
                        stringResource(R.string.call_no_peer)
                    } else {
                        call.peerDisplayName
                    },
                    style = MaterialTheme.typography.headlineMedium,
                    color = AmoledPalette.TextPrimary,
                    textAlign = TextAlign.Center,
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ConnectingArcIndicator(isConnecting = isConnectingPhase, size = 16.dp)
                    AnimatedContent(
                        targetState = call.phase.localizedLabel(),
                        transitionSpec = {
                            fadeIn(tween(if (reduceMotion) 1 else DialMeshMotion.FAST_MS)) togetherWith
                                fadeOut(tween(if (reduceMotion) 1 else DialMeshMotion.FAST_MS))
                        },
                        label = "callPhaseLabel",
                    ) { label ->
                        Text(
                            text = label,
                            style = MaterialTheme.typography.bodyMedium,
                            color = AmoledPalette.TextSecondary,
                        )
                    }
                }

                // Animated Call Duration (visible during active/reconnecting/ended call)
                AnimatedVisibility(
                    visible = isActiveCall || call.durationSeconds > 0L,
                    enter = DialMeshMotion.panelEnter(reduceMotion),
                    exit = DialMeshMotion.panelExit(reduceMotion),
                ) {
                    AnimatedContent(
                        targetState = formattedDuration,
                        transitionSpec = {
                            fadeIn(tween(if (reduceMotion) 1 else 140)) togetherWith
                                fadeOut(tween(if (reduceMotion) 1 else 140))
                        },
                        label = "callDurationTicker",
                    ) { timeText ->
                        Text(
                            text = timeText,
                            style = MaterialTheme.typography.displaySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Light,
                            ),
                            color = AmoledPalette.TextPrimary,
                        )
                    }
                }

                // Security & Active Mic Badges
                if (call.securityLevel != null) {
                    MonochromeStatusBadge(
                        label = stringResource(
                            when (call.securityLevel) {
                                SecurityLevel.VERIFIED_E2EE -> R.string.call_badge_verified
                                SecurityLevel.TOFU_AUTHENTICATED_E2EE -> R.string.call_badge_encrypted
                                else -> R.string.call_badge_encrypted_short
                            },
                        ),
                        tone = if (call.isPeerVerified) MonochromeTone.SOLID_WHITE else MonochromeTone.OUTLINED_WHITE,
                    )
                }
                ActiveMicIndicator(
                    isMicActiveAndUnmuted = isActiveCall && !call.isMicMuted,
                    micLevelNormalized = call.txMicLevelNormalized,
                )
            }
        }

        // 2. Fluid Phase-Driven Primary Circular Controls
        item(key = "call_primary_controls") {
            AnimatedContent(
                targetState = call.phase,
                transitionSpec = { DialMeshMotion.screenTransition(reduceMotion) },
                label = "callControlsTransition",
            ) { phase ->
                when (phase) {
                    CallVisualPhase.INCOMING_RINGING -> {
                        ModernSectionCard(borderColor = AmoledPalette.TextPrimary) {
                            Text(
                                text = stringResource(R.string.call_incoming_label),
                                style = MaterialTheme.typography.bodySmall,
                                color = AmoledPalette.TextSecondary,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(4.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                            ) {
                                CircularCallButton(
                                    icon = Icons.Rounded.CallEnd,
                                    label = stringResource(R.string.call_btn_reject),
                                    onClick = onRejectIncoming,
                                    buttonSize = 68.dp,
                                )
                                CircularCallButton(
                                    icon = Icons.Rounded.Call,
                                    label = stringResource(R.string.call_btn_accept),
                                    onClick = onAcceptIncoming,
                                    isEmphasized = true,
                                    buttonSize = 68.dp,
                                )
                            }
                        }
                    }

                    CallVisualPhase.CONNECTING_RFCOMM,
                    CallVisualPhase.HANDSHAKE_E2EE,
                    CallVisualPhase.DIALING_RINGING,
                    CallVisualPhase.ACTIVE_ENCRYPTED,
                    CallVisualPhase.RECONNECTING,
                    -> {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(20.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                            ) {
                                CircularCallButton(
                                    icon = if (call.isMicMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                                    label = stringResource(if (call.isMicMuted) R.string.call_btn_muted else R.string.call_btn_mic),
                                    onClick = onToggleMute,
                                    isActive = call.isMicMuted,
                                )
                                CircularCallButton(
                                    icon = Icons.Rounded.SpeakerPhone,
                                    label = stringResource(if (call.isSpeakerphoneOn) R.string.call_btn_speaker else R.string.call_btn_earpiece),
                                    onClick = onToggleSpeakerphone,
                                    isActive = call.isSpeakerphoneOn,
                                )
                                CircularCallButton(
                                    icon = Icons.Rounded.VerifiedUser,
                                    label = stringResource(R.string.call_btn_fingerprint),
                                    onClick = onOpenSafetyVerification,
                                    enabled = call.safetyFingerprint != null,
                                    isActive = call.isPeerVerified,
                                )
                            }
                            CircularCallButton(
                                icon = Icons.Rounded.CallEnd,
                                label = stringResource(R.string.call_btn_hangup),
                                onClick = onHangUp,
                                isEmphasized = true,
                                buttonSize = 72.dp,
                            )
                        }
                    }

                    else -> {
                        ModernSectionCard {
                            Text(
                                text = call.statusDetailMessage ?: stringResource(R.string.call_idle_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = AmoledPalette.TextSecondary,
                            )
                            PrimaryActionButton(
                                text = stringResource(R.string.call_btn_choose_peer),
                                onClick = onNavigateToContacts,
                                icon = Icons.Rounded.Contacts,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }

        // 3. Local Audio Output Peripheral (ONLY when call is active/pending)
        if (call.isCallActiveOrPending) {
            item(key = "call_route_audio") {
                ExpandableSectionCard(
                    modifier = Modifier.staggeredEntrance(2),
                    title = stringResource(R.string.call_audio_output_title),
                    subtitle = call.activeAudioRoute.localizedLabel(),
                    icon = Icons.Rounded.Headphones,
                    initiallyExpanded = false,
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        call.availableAudioRoutes.forEach { route ->
                            val selected = call.activeAudioRoute == route
                            FilterChip(
                                selected = selected,
                                onClick = { onSelectAudioRoute(route) },
                                label = { Text(route.localizedLabel()) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = AmoledPalette.TextPrimary,
                                    selectedLabelColor = AmoledPalette.PureBlack,
                                    containerColor = AmoledPalette.SecondarySurface,
                                    labelColor = AmoledPalette.TextSecondary,
                                ),
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) AmoledPalette.TextPrimary else AmoledPalette.SubtleBorder,
                                ),
                            )
                        }
                    }
                    val routePath = if (call.routePathLabels.isNotEmpty()) {
                        call.routePathLabels.joinToString("  →  ")
                    } else {
                        "${stringResource(R.string.common_you)}  →  ${call.peerDisplayName}"
                    }
                    Text(
                        text = stringResource(R.string.call_route_prefix, routePath),
                        style = MaterialTheme.typography.bodySmall,
                        color = AmoledPalette.TextSecondary,
                    )
                    Text(
                        text = stringResource(R.string.call_jitter_measured, call.jitterMs.toInt()),
                        style = MaterialTheme.typography.bodySmall,
                        color = AmoledPalette.TextMuted,
                    )
                }
            }
        }
    }
}
