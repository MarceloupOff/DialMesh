package com.dialmesh.app.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.dialmesh.app.R
import com.dialmesh.app.ui.theme.AmoledPalette
import com.dialmesh.app.ui.theme.DialMeshMotion
import com.dialmesh.app.ui.theme.LocalHapticsEnabled
import com.dialmesh.app.ui.theme.LocalReduceMotion
import com.dialmesh.app.ui.theme.tactilePressScale
import com.dialmesh.bluetooth.TechnologyStatus

/**
 * Monochrome visual hierarchy for status badges (zero colored accents).
 */
enum class MonochromeTone {
    /** High-contrast solid white pill with black text — used ONLY for truly connected/active states. */
    SOLID_WHITE,
    /** Crisp subtle surface with white text and hairline border — used for available/ready states. */
    OUTLINED_WHITE,
    /** Muted dark gray — used for disabled/unsupported/offline states. */
    MUTED_GRAY,
    /** Prominent bordered monochrome alert with warning icon — used for errors or missing permissions. */
    ALERT_MONOCHROME,
}

@Composable
fun rememberHapticClick(onClick: () -> Unit): () -> Unit {
    val haptic = LocalHapticFeedback.current
    val enabled = LocalHapticsEnabled.current
    return {
        if (enabled) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        onClick()
    }
}

/**
 * Minimalist geometric monochrome DialMesh vector emblem drawn on pure AMOLED canvas.
 */
@Composable
fun DialMeshMonochromeLogo(
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
) {
    val reduceMotion = LocalReduceMotion.current
    val pulse = if (!reduceMotion) {
        val transition = rememberInfiniteTransition(label = "logoBreath")
        transition.animateFloat(
            initialValue = 0.55f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2_400, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "logoNodePulse",
        ).value
    } else {
        0.85f
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(10.dp))
            .background(AmoledPalette.SecondarySurface)
            .border(1.dp, AmoledPalette.SubtleBorder, RoundedCornerShape(10.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(size * 0.68f)) {
            val w = this.size.width
            val h = this.size.height
            val topLeft = Offset(w * 0.20f, h * 0.24f)
            val topRight = Offset(w * 0.80f, h * 0.24f)
            val bottom = Offset(w * 0.50f, h * 0.82f)
            val center = Offset(w * 0.50f, h * 0.44f)

            drawLine(AmoledPalette.TextSecondary, topLeft, topRight, strokeWidth = 2.2f, cap = StrokeCap.Round)
            drawLine(AmoledPalette.TextSecondary, topLeft, bottom, strokeWidth = 2.2f, cap = StrokeCap.Round)
            drawLine(AmoledPalette.TextSecondary, topRight, bottom, strokeWidth = 2.2f, cap = StrokeCap.Round)
            drawLine(AmoledPalette.TextPrimary.copy(alpha = 0.7f + 0.3f * pulse), center, bottom, strokeWidth = 2.0f, cap = StrokeCap.Round)

            drawCircle(AmoledPalette.TextPrimary, radius = w * 0.10f, center = topLeft)
            drawCircle(AmoledPalette.TextPrimary, radius = w * 0.10f, center = topRight)
            drawCircle(AmoledPalette.TextPrimary, radius = w * 0.11f, center = bottom)
            drawCircle(AmoledPalette.TextPrimary.copy(alpha = pulse), radius = w * (0.065f + 0.02f * pulse), center = center)
        }
    }
}

@Composable
fun ModernSectionCard(
    title: String? = null,
    subtitle: String? = null,
    icon: ImageVector? = null,
    trailing: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
    containerColor: Color = AmoledPalette.CardBlack,
    borderColor: Color = AmoledPalette.SubtleBorder,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reduceMotion = LocalReduceMotion.current
    val animatedBorder by animateColorAsState(
        targetValue = borderColor,
        animationSpec = tween(if (reduceMotion) 1 else DialMeshMotion.MEDIUM_MS),
        label = "cardBorderColor",
    )
    val animatedContainer by animateColorAsState(
        targetValue = containerColor,
        animationSpec = tween(if (reduceMotion) 1 else DialMeshMotion.MEDIUM_MS),
        label = "cardContainerColor",
    )
    val glassShape = RoundedCornerShape(28.dp)
    Card(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(
                animationSpec = if (reduceMotion) {
                    tween(1)
                } else {
                    spring(
                        dampingRatio = Spring.DampingRatioLowBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    )
                },
            ),
        shape = glassShape,
        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
        border = BorderStroke(
            width = 0.85.dp,
            brush = Brush.verticalGradient(
                colors = listOf(
                    if (borderColor == AmoledPalette.SubtleBorder) AmoledPalette.GlassBorderTop else animatedBorder,
                    AmoledPalette.GlassBorderBottom,
                ),
            ),
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            animatedContainer.copy(alpha = 0.92f),
                            AmoledPalette.GlassSurfaceBottom.copy(alpha = 0.96f),
                        ),
                    ),
                )
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (title != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        if (icon != null) {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(AmoledPalette.SecondarySurface)
                                    .border(1.dp, AmoledPalette.SubtleBorder, RoundedCornerShape(10.dp)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = AmoledPalette.IconPrimary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        Column {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleMedium,
                                color = AmoledPalette.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (subtitle != null) {
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AmoledPalette.TextSecondary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (trailing != null) {
                        Spacer(Modifier.width(8.dp))
                        trailing()
                    }
                }
            }
            content()
        }
    }
}

/**
 * Expandable AMOLED panel with smooth native Compose open/close animation and chevron rotation.
 */
@Composable
fun ExpandableSectionCard(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    initiallyExpanded: Boolean = false,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reduceMotion = LocalReduceMotion.current
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = if (reduceMotion) {
            tween(1)
        } else {
            spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMedium,
            )
        },
        label = "chevronRotation",
    )
    val toggle = rememberHapticClick { expanded = !expanded }

    ModernSectionCard(
        modifier = modifier,
        containerColor = AmoledPalette.CardBlack,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = toggle)
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f),
            ) {
                if (icon != null) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(AmoledPalette.SecondarySurface)
                            .border(1.dp, AmoledPalette.SubtleBorder, RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = AmoledPalette.IconPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                Column {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = AmoledPalette.TextPrimary,
                    )
                    if (subtitle != null) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = AmoledPalette.TextSecondary,
                        )
                    }
                }
            }
            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = stringResource(if (expanded) R.string.action_collapse else R.string.action_expand),
                tint = AmoledPalette.IconSecondary,
                modifier = Modifier
                    .size(22.dp)
                    .rotate(chevronRotation),
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = DialMeshMotion.panelEnter(reduceMotion),
            exit = DialMeshMotion.panelExit(reduceMotion),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content,
            )
        }
    }
}

@Composable
fun MonochromeStatusBadge(
    label: String,
    tone: MonochromeTone,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = LocalReduceMotion.current
    val animSpec = tween<Color>(if (reduceMotion) 1 else DialMeshMotion.MEDIUM_MS)

    val bgColor by animateColorAsState(
        targetValue = when (tone) {
            MonochromeTone.SOLID_WHITE -> AmoledPalette.TextPrimary
            MonochromeTone.OUTLINED_WHITE -> AmoledPalette.SecondarySurface
            MonochromeTone.MUTED_GRAY -> AmoledPalette.CardBlack
            MonochromeTone.ALERT_MONOCHROME -> AmoledPalette.ElevatedSurface
        },
        animationSpec = animSpec,
        label = "badgeBg",
    )
    val contentColor by animateColorAsState(
        targetValue = when (tone) {
            MonochromeTone.SOLID_WHITE -> AmoledPalette.PureBlack
            MonochromeTone.OUTLINED_WHITE -> AmoledPalette.TextPrimary
            MonochromeTone.MUTED_GRAY -> AmoledPalette.TextSecondary
            MonochromeTone.ALERT_MONOCHROME -> AmoledPalette.TextPrimary
        },
        animationSpec = animSpec,
        label = "badgeFg",
    )
    val borderColor by animateColorAsState(
        targetValue = when (tone) {
            MonochromeTone.SOLID_WHITE -> AmoledPalette.TextPrimary
            MonochromeTone.OUTLINED_WHITE -> AmoledPalette.StrongBorder
            MonochromeTone.MUTED_GRAY -> AmoledPalette.SubtleBorder
            MonochromeTone.ALERT_MONOCHROME -> AmoledPalette.TextPrimary
        },
        animationSpec = animSpec,
        label = "badgeBorder",
    )

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (tone == MonochromeTone.ALERT_MONOCHROME) {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(12.dp),
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(contentColor),
                )
            }
            AnimatedContent(
                targetState = label,
                transitionSpec = {
                    fadeIn(tween(if (reduceMotion) 1 else DialMeshMotion.FAST_MS)) togetherWith
                        fadeOut(tween(if (reduceMotion) 1 else DialMeshMotion.FAST_MS))
                },
                label = "badgeText",
            ) { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelSmall,
                    color = contentColor,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

fun technologyStatusTone(status: TechnologyStatus): MonochromeTone = when (status) {
    TechnologyStatus.CONNECTED -> MonochromeTone.SOLID_WHITE
    TechnologyStatus.AVAILABLE -> MonochromeTone.OUTLINED_WHITE
    TechnologyStatus.DISABLED, TechnologyStatus.UNSUPPORTED -> MonochromeTone.MUTED_GRAY
    TechnologyStatus.PERMISSION_MISSING, TechnologyStatus.ERROR -> MonochromeTone.ALERT_MONOCHROME
}

@Composable
fun PrimaryActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hapticClick = rememberHapticClick(onClick)
    Button(
        onClick = hapticClick,
        enabled = enabled,
        interactionSource = interactionSource,
        modifier = modifier
            .heightIn(min = 48.dp)
            .tactilePressScale(interactionSource, enabled)
            .clip(CircleShape)
            .background(
                brush = if (enabled) {
                    Brush.verticalGradient(
                        colors = listOf(AmoledPalette.Accent, AmoledPalette.AccentDeep),
                    )
                } else {
                    Brush.verticalGradient(
                        colors = listOf(AmoledPalette.DisabledSurface, AmoledPalette.DisabledSurface),
                    )
                },
            ),
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
            contentColor = Color.White,
            disabledContainerColor = Color.Transparent,
            disabledContentColor = AmoledPalette.DisabledContent,
        ),
        border = if (enabled) {
            BorderStroke(0.75.dp, Brush.verticalGradient(listOf(Color(0x66FFFFFF), Color(0x11FFFFFF))))
        } else {
            null
        },
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text = text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun SecondaryActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    highContrastBorder: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val hapticClick = rememberHapticClick(onClick)
    OutlinedButton(
        onClick = hapticClick,
        enabled = enabled,
        interactionSource = interactionSource,
        modifier = modifier
            .heightIn(min = 48.dp)
            .tactilePressScale(interactionSource, enabled),
        shape = CircleShape,
        border = BorderStroke(
            width = 0.8.dp,
            brush = Brush.verticalGradient(
                colors = listOf(
                    when {
                        !enabled -> AmoledPalette.SubtleBorder
                        highContrastBorder -> AmoledPalette.GlassPillBorder
                        else -> AmoledPalette.GlassBorderTop
                    },
                    AmoledPalette.GlassBorderBottom,
                ),
            ),
        ),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = AmoledPalette.GlassSurfaceTop.copy(alpha = 0.72f),
            contentColor = AmoledPalette.TextPrimary,
            disabledContainerColor = AmoledPalette.CardBlack,
            disabledContentColor = AmoledPalette.DisabledContent,
        ),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text = text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * Monochrome circular control button for the Call screen (Mute, Speaker, Hang Up, Accept, Reject).
 */
@Composable
fun CircularCallButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isEmphasized: Boolean = false,
    isActive: Boolean = false,
    enabled: Boolean = true,
    buttonSize: Dp = 64.dp,
) {
    val reduceMotion = LocalReduceMotion.current
    val interactionSource = remember { MutableInteractionSource() }
    val hapticClick = rememberHapticClick(onClick)
    val bg by animateColorAsState(
        targetValue = when {
            !enabled -> AmoledPalette.DisabledSurface
            isEmphasized || isActive -> AmoledPalette.TextPrimary
            else -> AmoledPalette.SecondarySurface
        },
        animationSpec = tween(if (reduceMotion) 1 else DialMeshMotion.FAST_MS),
        label = "circularBtnBg",
    )
    val fg by animateColorAsState(
        targetValue = when {
            !enabled -> AmoledPalette.DisabledContent
            isEmphasized || isActive -> AmoledPalette.PureBlack
            else -> AmoledPalette.TextPrimary
        },
        animationSpec = tween(if (reduceMotion) 1 else DialMeshMotion.FAST_MS),
        label = "circularBtnFg",
    )

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            onClick = hapticClick,
            enabled = enabled,
            interactionSource = interactionSource,
            shape = CircleShape,
            color = bg,
            border = BorderStroke(
                width = if (isEmphasized) 1.5.dp else 1.dp,
                color = if (isEmphasized || isActive) AmoledPalette.TextPrimary else AmoledPalette.StrongBorder,
            ),
            modifier = Modifier
                .size(buttonSize)
                .tactilePressScale(interactionSource, enabled, pressedScale = 0.94f),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = fg,
                    modifier = Modifier.size(26.dp),
                )
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (enabled) AmoledPalette.TextSecondary else AmoledPalette.DisabledContent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun MonochromeSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val haptic = LocalHapticFeedback.current
    val hapticsEnabled = LocalHapticsEnabled.current
    Switch(
        checked = checked,
        onCheckedChange = { next ->
            if (hapticsEnabled) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            }
            onCheckedChange(next)
        },
        enabled = enabled,
        modifier = modifier,
        colors = SwitchDefaults.colors(
            checkedThumbColor = Color.White,
            checkedTrackColor = AmoledPalette.Accent,
            checkedBorderColor = AmoledPalette.Accent,
            uncheckedThumbColor = AmoledPalette.TextLight,
            uncheckedTrackColor = AmoledPalette.SecondarySurface,
            uncheckedBorderColor = AmoledPalette.StrongBorder,
            disabledCheckedThumbColor = AmoledPalette.DisabledContent,
            disabledCheckedTrackColor = AmoledPalette.DisabledSurface,
            disabledUncheckedThumbColor = AmoledPalette.DisabledContent,
            disabledUncheckedTrackColor = AmoledPalette.CardBlack,
        ),
    )
}

@Composable
fun MetricTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    emphasized: Boolean = false,
) {
    val reduceMotion = LocalReduceMotion.current
    val borderColor by animateColorAsState(
        targetValue = if (emphasized) AmoledPalette.StrongBorder else AmoledPalette.SubtleBorder,
        animationSpec = tween(if (reduceMotion) 1 else DialMeshMotion.MEDIUM_MS),
        label = "metricBorder",
    )
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = AmoledPalette.SecondarySurface,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = AmoledPalette.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            AnimatedContent(
                targetState = value,
                transitionSpec = {
                    if (reduceMotion) {
                        fadeIn(tween(1)) togetherWith fadeOut(tween(1))
                    } else {
                        (fadeIn(tween(DialMeshMotion.FAST_MS)) + slideInVertically(tween(DialMeshMotion.FAST_MS)) { it / 2 }) togetherWith
                            (fadeOut(tween(DialMeshMotion.FAST_MS)) + slideOutVertically(tween(DialMeshMotion.FAST_MS)) { -it / 2 })
                    }
                },
                label = "metricValue",
            ) { animatedValue ->
                Text(
                    text = animatedValue,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (emphasized) AmoledPalette.TextPrimary else AmoledPalette.TextPrimary.copy(alpha = 0.92f),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Monochrome real-time audio activity bar driven strictly by real measured audio RMS (`0f..1f`).
 * Displays flat 0% when audio is silent or muted — NEVER fabricates activity!
 */
@Composable
fun RealAudioActivityMeter(
    label: String,
    levelNormalized: Float,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = LocalReduceMotion.current
    val clamped = levelNormalized.coerceIn(0f, 1f)
    val animatedLevel by animateFloatAsState(
        targetValue = clamped,
        animationSpec = tween(durationMillis = if (reduceMotion) 1 else 90),
        label = "realAudioLevel",
    )

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = AmoledPalette.TextSecondary)
            Text(
                text = "${(clamped * 100).toInt()} %",
                style = MaterialTheme.typography.labelSmall,
                color = if (clamped > 0.02f) AmoledPalette.TextPrimary else AmoledPalette.TextMuted,
                fontWeight = FontWeight.Medium,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(50))
                .background(AmoledPalette.SecondarySurface)
                .border(0.5.dp, AmoledPalette.SubtleBorder, RoundedCornerShape(50)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction = animatedLevel)
                    .height(6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(AmoledPalette.TextPrimary),
            )
        }
    }
}

/**
 * Liquid Glass 3-dots overflow button with a spinning gear icon when opened.
 */
@Composable
fun SettingsOverflowMenuButton(
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = LocalReduceMotion.current
    var expanded by remember { mutableStateOf(false) }
    var spinCount by remember { mutableStateOf(0) }
    val gearRotation by animateFloatAsState(
        targetValue = if (reduceMotion) 0f else spinCount * 180f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow,
        ),
        label = "settingsGearSpin",
    )

    LaunchedEffect(expanded) {
        if (expanded) {
            spinCount += 1
        }
    }

    Box(modifier = modifier) {
        Surface(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .clickable(onClick = rememberHapticClick { expanded = true }),
            shape = CircleShape,
            color = Color.Transparent,
            border = BorderStroke(
                width = 0.85.dp,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        AmoledPalette.GlassBorderTop,
                        AmoledPalette.GlassBorderBottom,
                    ),
                ),
            ),
            shadowElevation = 4.dp,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .background(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                AmoledPalette.GlassSurfaceTop.copy(alpha = 0.92f),
                                AmoledPalette.GlassSurfaceBottom.copy(alpha = 0.96f),
                            ),
                        ),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = stringResource(R.string.action_more_options),
                    tint = AmoledPalette.TextPrimary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            offset = DpOffset(0.dp, 8.dp),
            shape = RoundedCornerShape(20.dp),
            containerColor = AmoledPalette.CardBlack,
            border = BorderStroke(0.85.dp, AmoledPalette.GlassBorderTop),
        ) {
            DropdownMenuItem(
                text = {
                    Text(
                        text = stringResource(R.string.nav_settings),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = AmoledPalette.TextPrimary,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = null,
                        tint = AmoledPalette.Accent,
                        modifier = Modifier
                            .size(20.dp)
                            .rotate(gearRotation),
                    )
                },
                onClick = {
                    expanded = false
                    onOpenSettings()
                },
            )
        }
    }
}
