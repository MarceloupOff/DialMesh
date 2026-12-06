package com.dialmesh.app.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dialmesh.app.ui.theme.AmoledPalette
import com.dialmesh.app.ui.theme.LocalReduceMotion

/**
 * Monochrome circular radar sweep animation driven strictly by the real Bluetooth scanning state.
 *
 * Battery & Reduced-Motion guarantee:
 * - Infinite animation runs ONLY when [isScanning] is `true` AND [LocalReduceMotion] is `false`.
 * - When idle (`isScanning == false`), zero animation frames are scheduled.
 */
@Composable
fun BluetoothScanRadarIndicator(
    isScanning: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 76.dp,
) {
    val reduceMotion = LocalReduceMotion.current

    Box(
        modifier = modifier.size(size),
        contentAlignment = Alignment.Center,
    ) {
        if (isScanning && !reduceMotion) {
            val transition = rememberInfiniteTransition(label = "btScanRadar")
            val sweepAngle by transition.animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 1_900, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "radarSweepAngle",
            )
            val pulseRadius by transition.animateFloat(
                initialValue = 0.28f,
                targetValue = 0.96f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 1_900, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "radarPulseRadius",
            )

            Canvas(modifier = Modifier.size(size)) {
                val radius = this.size.minDimension / 2f
                val center = Offset(this.size.width / 2f, this.size.height / 2f)

                drawCircle(
                    color = AmoledPalette.SubtleBorder,
                    radius = radius * 0.95f,
                    center = center,
                    style = Stroke(width = 1.5f),
                )
                drawCircle(
                    color = AmoledPalette.SubtleBorder.copy(alpha = 0.7f),
                    radius = radius * 0.62f,
                    center = center,
                    style = Stroke(width = 1.2f),
                )
                // Expanding monochrome pulse wave
                val pulseAlpha = (1f - pulseRadius).coerceIn(0f, 0.55f)
                drawCircle(
                    color = AmoledPalette.TextPrimary.copy(alpha = pulseAlpha),
                    radius = radius * pulseRadius,
                    center = center,
                    style = Stroke(width = 2.0f),
                )
                // Crisp rotating monochrome radar arc
                val arcInset = radius * 0.05f
                drawArc(
                    color = AmoledPalette.TextPrimary,
                    startAngle = sweepAngle,
                    sweepAngle = 72f,
                    useCenter = false,
                    topLeft = Offset(arcInset, arcInset),
                    size = Size(this.size.width - arcInset * 2f, this.size.height - arcInset * 2f),
                    style = Stroke(width = 2.6f, cap = StrokeCap.Round),
                )
            }
        } else {
            Canvas(modifier = Modifier.size(size)) {
                val radius = this.size.minDimension / 2f
                val center = Offset(this.size.width / 2f, this.size.height / 2f)
                drawCircle(
                    color = if (isScanning) AmoledPalette.TextPrimary else AmoledPalette.SubtleBorder,
                    radius = radius * 0.92f,
                    center = center,
                    style = Stroke(width = if (isScanning) 2f else 1.4f),
                )
                drawCircle(
                    color = AmoledPalette.SubtleBorder.copy(alpha = 0.6f),
                    radius = radius * 0.62f,
                    center = center,
                    style = Stroke(width = 1.1f),
                )
            }
        }

        Box(
            modifier = Modifier
                .size(size * 0.44f)
                .clip(CircleShape)
                .background(if (isScanning) AmoledPalette.TextPrimary else AmoledPalette.SecondarySurface)
                .border(1.dp, if (isScanning) AmoledPalette.TextPrimary else AmoledPalette.SubtleBorder, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Bluetooth,
                contentDescription = null,
                tint = if (isScanning) AmoledPalette.PureBlack else AmoledPalette.IconSecondary,
                modifier = Modifier.size(size * 0.24f),
            )
        }
    }
}

/**
 * Minimal monochrome rotating arc shown ONLY while a real RFCOMM/E2EE connection is in progress.
 */
@Composable
fun ConnectingArcIndicator(
    isConnecting: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 18.dp,
) {
    if (!isConnecting) return
    val reduceMotion = LocalReduceMotion.current

    if (reduceMotion) {
        Box(
            modifier = modifier
                .size(size)
                .clip(CircleShape)
                .border(1.8.dp, AmoledPalette.TextPrimary, CircleShape),
        )
        return
    }

    val transition = rememberInfiniteTransition(label = "connectingArc")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 950, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "connectingAngle",
    )

    Canvas(modifier = modifier.size(size)) {
        drawCircle(
            color = AmoledPalette.SubtleBorder,
            style = Stroke(width = 2.2f),
        )
        drawArc(
            color = AmoledPalette.TextPrimary,
            startAngle = angle,
            sweepAngle = 110f,
            useCenter = false,
            style = Stroke(width = 2.4f, cap = StrokeCap.Round),
        )
    }
}

/**
 * Subtle monochrome transit indicator for Relay Mode.
 * Only animates when [isRelayActive] is `true` and [LocalReduceMotion] is `false`.
 */
@Composable
fun RelayDataFlowIndicator(
    isRelayActive: Boolean,
    packetsForwarded: Long,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = LocalReduceMotion.current

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(AmoledPalette.SecondarySurface)
            .border(1.dp, if (isRelayActive) AmoledPalette.StrongBorder else AmoledPalette.SubtleBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = "PAIR A",
            style = MaterialTheme.typography.labelSmall,
            color = if (isRelayActive) AmoledPalette.TextPrimary else AmoledPalette.TextMuted,
            fontWeight = FontWeight.SemiBold,
        )

        val progress = if (isRelayActive && !reduceMotion) {
            val transition = rememberInfiniteTransition(label = "relayFlow")
            transition.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 1_600, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "relayPacketDot",
            ).value
        } else {
            0.5f
        }

        Canvas(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp)
                .height(16.dp),
        ) {
            val y = size.height / 2f
            drawLine(
                color = AmoledPalette.SubtleBorder,
                start = Offset(0f, y),
                end = Offset(size.width, y),
                strokeWidth = 2f,
                cap = StrokeCap.Round,
            )
            // Center relay node marker
            drawCircle(
                color = if (isRelayActive) AmoledPalette.TextPrimary else AmoledPalette.DisabledContent,
                radius = 5.5f,
                center = Offset(size.width / 2f, y),
            )
            if (isRelayActive) {
                val x1 = size.width * progress
                val x2 = size.width * ((progress + 0.5f) % 1f)
                drawCircle(AmoledPalette.TextPrimary, radius = 3.5f, center = Offset(x1, y))
                drawCircle(AmoledPalette.TextSecondary, radius = 2.8f, center = Offset(x2, y))
            }
        }

        Text(
            text = if (isRelayActive) "PAIR C ($packetsForwarded)" else "INACTIF",
            style = MaterialTheme.typography.labelSmall,
            color = if (isRelayActive) AmoledPalette.TextPrimary else AmoledPalette.TextMuted,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/**
 * Monochrome circular correspondent avatar for the Call screen.
 * The subtle outer audio ring reacts strictly to REAL [liveAudioLevel] during an active call —
 * completely flat when audio level is 0.0f (zero simulated voice activity).
 */
@Composable
fun MonochromeCallAvatar(
    displayName: String,
    isActiveCall: Boolean,
    liveAudioLevel: Float,
    modifier: Modifier = Modifier,
    size: Dp = 112.dp,
) {
    val reduceMotion = LocalReduceMotion.current
    val initials = displayName
        .trim()
        .split(" ", "-", "_")
        .filter { it.isNotBlank() }
        .take(2)
        .joinToString("") { it.first().uppercaseChar().toString() }
        .ifEmpty { "DM" }

    val targetRingScale = if (isActiveCall && !reduceMotion) {
        1.0f + (liveAudioLevel.coerceIn(0f, 1f) * 0.22f)
    } else {
        1.0f
    }
    val ringScale by animateFloatAsState(
        targetValue = targetRingScale,
        animationSpec = tween(durationMillis = if (reduceMotion) 1 else 100),
        label = "avatarAudioRing",
    )

    Box(
        modifier = modifier.size(size * 1.28f),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(size * 1.28f)) {
            val baseRadius = (size.toPx() / 2f)
            val center = Offset(this.size.width / 2f, this.size.height / 2f)

            if (isActiveCall) {
                val activeAlpha = (0.18f + liveAudioLevel.coerceIn(0f, 1f) * 0.55f).coerceIn(0.18f, 0.75f)
                drawCircle(
                    color = AmoledPalette.TextPrimary.copy(alpha = activeAlpha),
                    radius = baseRadius * ringScale,
                    center = center,
                    style = Stroke(width = 2.0f),
                )
            }
            drawCircle(
                color = AmoledPalette.SubtleBorder,
                radius = baseRadius * 1.06f,
                center = center,
                style = Stroke(width = 1.2f),
            )
        }

        Box(
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .background(AmoledPalette.SecondarySurface)
                .border(1.5.dp, if (isActiveCall) AmoledPalette.TextPrimary else AmoledPalette.StrongBorder, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = initials,
                style = MaterialTheme.typography.displaySmall,
                color = AmoledPalette.TextPrimary,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}
