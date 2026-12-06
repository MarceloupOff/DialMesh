package com.dialmesh.app.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dialmesh.app.model.CallVisualPhase
import com.dialmesh.app.ui.theme.DialMeshColors

enum class HardwareButtonStyle {
    PRIMARY_GREEN,
    CYAN_ACTION,
    AMBER_WARNING,
    DANGER_CRIMSON,
    NEUTRAL_BEZEL,
}

/**
 * Glowing 1998 modem status LED with optional pulse animation during active RFCOMM/56K negotiation.
 */
@Composable
fun LedIndicator(
    litColor: Color,
    isLit: Boolean = true,
    isBlinking: Boolean = false,
    label: String? = null,
    modifier: Modifier = Modifier,
) {
    val alpha by if (isLit && isBlinking) {
        val transition = rememberInfiniteTransition(label = "ledBlink")
        transition.animateFloat(
            initialValue = 1.0f,
            targetValue = 0.28f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 520),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "ledAlpha",
        )
    } else {
        androidx.compose.runtime.rememberUpdatedState(1.0f)
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(9.dp)
                .alpha(if (isLit) alpha else 1.0f)
                .clip(CircleShape)
                .background(if (isLit) litColor else DialMeshColors.DimLedOff)
                .border(
                    width = 1.dp,
                    color = if (isLit) litColor.copy(alpha = 0.7f) else DialMeshColors.BezelBorder,
                    shape = CircleShape,
                ),
        )
        if (label != null) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (isLit) DialMeshColors.TerminalWhite else DialMeshColors.MutedPhosphor,
                maxLines = 1,
            )
        }
    }
}

/**
 * Custom vector/Canvas 1995–2002 DialMesh 56K External Hardware Modem Rack Header
 * displaying live hardware LEDs (`PWR`, `BT`, `CARRIER`, `RLY`, `E2EE`).
 */
@Composable
fun DialMesh56kConsoleHeader(
    localDisplayName: String,
    shortNodeId: String,
    btActive: Boolean,
    isDiscovering: Boolean,
    carrierLocked: Boolean,
    relayActive: Boolean,
    e2eeReady: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(DialMeshColors.CharcoalPanel)
            .border(1.dp, DialMeshColors.BezelHighlight, RoundedCornerShape(6.dp))
            .padding(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Custom 56K Carrier Emblem Canvas
                Canvas(
                    modifier = Modifier
                        .size(width = 46.dp, height = 34.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(DialMeshColors.RecessedWell)
                        .border(1.dp, DialMeshColors.BezelBorder, RoundedCornerShape(4.dp)),
                ) {
                    val w = size.width
                    val h = size.height
                    val midY = h * 0.52f

                    // Subtle CRT horizontal scanlines
                    var scanY = 4f
                    while (scanY < h) {
                        drawLine(
                            color = Color(0x1833FF66),
                            start = Offset(0f, scanY),
                            end = Offset(w, scanY),
                            strokeWidth = 1f,
                        )
                        scanY += 5f
                    }

                    // 56K modulated carrier wave path
                    val wave = Path().apply {
                        moveTo(w * 0.08f, midY)
                        lineTo(w * 0.24f, midY)
                        lineTo(w * 0.34f, h * 0.20f)
                        lineTo(w * 0.45f, h * 0.82f)
                        lineTo(w * 0.56f, h * 0.16f)
                        lineTo(w * 0.67f, h * 0.78f)
                        lineTo(w * 0.76f, midY)
                        lineTo(w * 0.92f, midY)
                    }
                    drawPath(
                        path = wave,
                        color = if (carrierLocked) DialMeshColors.PhosphorGreen else DialMeshColors.CyberCyan,
                        style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                    )
                }

                Column {
                    Text(
                        text = "DIALMESH // V.90 RFCOMM",
                        style = MaterialTheme.typography.titleMedium,
                        color = DialMeshColors.PhosphorGreen,
                    )
                    Text(
                        text = "$localDisplayName • ID:$shortNodeId",
                        style = MaterialTheme.typography.labelMedium,
                        color = DialMeshColors.MutedPhosphor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            StatusPill(
                text = "SANS INTERNET",
                accentColor = DialMeshColors.CyberCyan,
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Classic front-panel LED strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(4.dp))
                .background(DialMeshColors.RecessedWell)
                .border(1.dp, DialMeshColors.BezelBorder, RoundedCornerShape(4.dp))
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LedIndicator(litColor = DialMeshColors.PhosphorGreen, isLit = true, label = "PWR")
            LedIndicator(
                litColor = DialMeshColors.CyberCyan,
                isLit = btActive || isDiscovering,
                isBlinking = isDiscovering,
                label = "BT",
            )
            LedIndicator(
                litColor = DialMeshColors.PhosphorGreen,
                isLit = carrierLocked,
                label = "CD",
            )
            LedIndicator(
                litColor = DialMeshColors.ModemAmber,
                isLit = relayActive,
                label = "RLY",
            )
            LedIndicator(
                litColor = DialMeshColors.PhosphorGreen,
                isLit = e2eeReady,
                label = "E2EE",
            )
        }
    }
}

@Composable
fun StatusPill(
    text: String,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(accentColor.copy(alpha = 0.14f))
            .border(1.dp, accentColor.copy(alpha = 0.65f), RoundedCornerShape(4.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = accentColor,
            fontWeight = FontWeight.Bold,
        )
    }
}

/**
 * Industrial 1dp-bordered console panel card (`[ SECTION TITLE ]`).
 */
@Composable
fun TerminalPanel(
    title: String,
    modifier: Modifier = Modifier,
    accentColor: Color = DialMeshColors.BezelBorder,
    trailingHeader: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .background(DialMeshColors.CharcoalPanel)
            .border(1.dp, accentColor, RoundedCornerShape(6.dp))
            .padding(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "[ $title ]",
                style = MaterialTheme.typography.titleSmall,
                color = DialMeshColors.CyberCyan,
            )
            trailingHeader?.invoke()
        }
        Spacer(modifier = Modifier.height(10.dp))
        content()
    }
}

/**
 * Tactile >=48dp accessible hardware button styled after industrial telecom gear.
 */
@Composable
fun HardwareActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    style: HardwareButtonStyle = HardwareButtonStyle.PRIMARY_GREEN,
) {
    val (accent, fill) = when (style) {
        HardwareButtonStyle.PRIMARY_GREEN -> DialMeshColors.PhosphorGreen to DialMeshColors.PhosphorGreenContainer
        HardwareButtonStyle.CYAN_ACTION -> DialMeshColors.CyberCyan to DialMeshColors.CyberCyanContainer
        HardwareButtonStyle.AMBER_WARNING -> DialMeshColors.ModemAmber to DialMeshColors.ModemAmberContainer
        HardwareButtonStyle.DANGER_CRIMSON -> DialMeshColors.CrimsonAlert to DialMeshColors.CrimsonContainer
        HardwareButtonStyle.NEUTRAL_BEZEL -> DialMeshColors.TerminalWhite to DialMeshColors.ElevatedBay
    }

    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(5.dp),
        border = BorderStroke(
            width = 1.dp,
            color = if (enabled) accent.copy(alpha = 0.85f) else DialMeshColors.BezelBorder,
        ),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (enabled) fill else DialMeshColors.RecessedWell,
            contentColor = if (enabled) accent else DialMeshColors.MutedPhosphor.copy(alpha = 0.5f),
            disabledContainerColor = DialMeshColors.RecessedWell,
            disabledContentColor = DialMeshColors.MutedPhosphor.copy(alpha = 0.45f),
        ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
        modifier = modifier.heightIn(min = 48.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 12-segment horizontal hardware VU meter driven by real normalized PCM audio amplitude.
 */
@Composable
fun SegmentedVuMeter(
    label: String,
    levelNormalized: Float,
    isMuted: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val clamped = if (isMuted) 0f else levelNormalized.coerceIn(0f, 1f)
    val totalSegments = 12
    // Non-linear perceptual curve so speech (-24..-6 dBFS) animates visibly across bars
    val litCount = if (clamped <= 0.002f) {
        0
    } else {
        (kotlin.math.sqrt(clamped.toDouble()) * totalSegments * 1.35)
            .toInt()
            .coerceIn(1, totalSegments)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = DialMeshColors.MutedPhosphor,
            )
            Text(
                text = if (isMuted) "MUET" else "${(clamped * 100).toInt()}%",
                style = MaterialTheme.typography.labelSmall,
                color = if (isMuted) DialMeshColors.CrimsonAlert else DialMeshColors.TerminalWhite,
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            for (i in 0 until totalSegments) {
                val active = i < litCount
                val segColor = when {
                    !active -> DialMeshColors.DimLedOff
                    i >= 10 -> DialMeshColors.CrimsonAlert
                    i >= 8 -> DialMeshColors.ModemAmber
                    else -> DialMeshColors.PhosphorGreen
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(10.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(segColor),
                )
            }
        }
    }
}

/**
 * 4-stage 56K connection negotiation progress bar synchronized with real call phases.
 */
@Composable
fun ModemPhaseStepper(
    phase: CallVisualPhase,
    modifier: Modifier = Modifier,
) {
    val stages = listOf("1.RFCOMM", "2.X25519", "3.56K SYNC", "4.OPUS E2EE")
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = phase.frenchLabel,
                style = MaterialTheme.typography.bodyMedium,
                color = DialMeshColors.TerminalWhite,
                fontWeight = FontWeight.SemiBold,
            )
            StatusPill(
                text = phase.modemBaudLabel,
                accentColor = when (phase) {
                    CallVisualPhase.ACTIVE_ENCRYPTED -> DialMeshColors.PhosphorGreen
                    CallVisualPhase.ENDED_OR_FAILED -> DialMeshColors.CrimsonAlert
                    CallVisualPhase.IDLE -> DialMeshColors.MutedPhosphor
                    else -> DialMeshColors.ModemAmber
                },
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            stages.forEachIndexed { idx, label ->
                val stepNum = idx + 1
                val reached = phase.stepIndex >= stepNum
                val barColor = when {
                    !reached -> DialMeshColors.DimLedOff
                    phase == CallVisualPhase.ACTIVE_ENCRYPTED -> DialMeshColors.PhosphorGreen
                    else -> DialMeshColors.ModemAmber
                }
                Column(modifier = Modifier.weight(1f)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(barColor),
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (reached) DialMeshColors.TerminalWhite else DialMeshColors.MutedPhosphor,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/**
 * Displays the active direct or multi-hop Bluetooth RFCOMM route chain (`VOUS -> [RELAIS] -> PAIR`).
 */
@Composable
fun MeshRouteVisualizer(
    routeLabels: List<String>,
    relayCount: Int,
    modifier: Modifier = Modifier,
) {
    val chainText = if (routeLabels.isEmpty()) {
        "VOUS ──▶ PAIR DIRECT"
    } else {
        routeLabels.joinToString(" ──▶ ")
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(4.dp))
            .background(DialMeshColors.RecessedWell)
            .border(1.dp, DialMeshColors.BezelBorder, RoundedCornerShape(4.dp))
            .padding(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (relayCount <= 0) "ROUTE DIRECTE (1 SAUT)" else "MULTI-SAUTS ($relayCount RELAIS)",
                style = MaterialTheme.typography.labelMedium,
                color = if (relayCount <= 0) DialMeshColors.PhosphorGreen else DialMeshColors.CyberCyan,
            )
            Text(
                text = "OPAQUE CHIFFRÉ",
                style = MaterialTheme.typography.labelSmall,
                color = DialMeshColors.MutedPhosphor,
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = chainText,
            style = MaterialTheme.typography.bodySmall,
            color = DialMeshColors.TerminalWhite,
        )
    }
}
