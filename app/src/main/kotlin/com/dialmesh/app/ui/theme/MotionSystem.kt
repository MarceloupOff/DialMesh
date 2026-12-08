package com.dialmesh.app.ui.theme

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import com.dialmesh.storage.AnimationIntensity
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * DialMesh high-refresh (120 Hz & 60 Hz) native Compose motion system.
 * Uses spring physics and directional transitions while respecting Android reduced-motion
 * (`ANIMATOR_DURATION_SCALE == 0`) and in-app [AnimationIntensity] (`OFF`, `SUBTLE`, `NORMAL`).
 */
object DialMeshMotion {
    const val FAST_MS = 160
    const val MEDIUM_MS = 260
    const val SLOW_MS = 340

    fun scaledMs(baseMs: Int, reduceMotion: Boolean, intensity: AnimationIntensity = AnimationIntensity.NORMAL): Int {
        if (reduceMotion || intensity == AnimationIntensity.OFF) return 1
        return (baseMs * intensity.durationMultiplier).roundToInt().coerceAtLeast(60)
    }

    /**
     * Directional horizontal screen transition for primary tabs and push/pop sub-screens.
     * [direction] > 0 slides forward (right-to-left), < 0 slides backward (left-to-right), 0 cross-fades with scale.
     */
    fun screenTransition(
        reduceMotion: Boolean,
        intensity: AnimationIntensity = AnimationIntensity.NORMAL,
        direction: Int = 0,
    ): ContentTransform {
        if (reduceMotion || intensity == AnimationIntensity.OFF) {
            return fadeIn(tween(1)) togetherWith fadeOut(tween(1))
        }
        val enterMs = scaledMs(MEDIUM_MS, false, intensity)
        val exitMs = scaledMs(FAST_MS, false, intensity)
        val slideFraction = if (intensity == AnimationIntensity.SUBTLE) 12 else 6
        val enterScale = if (intensity == AnimationIntensity.SUBTLE) 0.985f else 0.96f

        val enter = if (direction != 0) {
            val sign = if (direction > 0) 1 else -1
            fadeIn(tween(enterMs, easing = FastOutSlowInEasing)) +
                slideInHorizontally(tween(enterMs, easing = FastOutSlowInEasing)) { sign * (it / slideFraction) } +
                scaleIn(initialScale = enterScale, animationSpec = tween(enterMs, easing = FastOutSlowInEasing))
        } else {
            fadeIn(tween(enterMs, easing = FastOutSlowInEasing)) +
                scaleIn(initialScale = enterScale, animationSpec = tween(enterMs, easing = FastOutSlowInEasing))
        }

        val exit = if (direction != 0) {
            val sign = if (direction > 0) -1 else 1
            fadeOut(tween(exitMs, easing = FastOutSlowInEasing)) +
                slideOutHorizontally(tween(exitMs, easing = FastOutSlowInEasing)) { sign * (it / (slideFraction * 2)) } +
                scaleOut(targetScale = 0.98f, animationSpec = tween(exitMs, easing = FastOutSlowInEasing))
        } else {
            fadeOut(tween(exitMs, easing = FastOutSlowInEasing)) +
                scaleOut(targetScale = 0.98f, animationSpec = tween(exitMs, easing = FastOutSlowInEasing))
        }
        return enter togetherWith exit
    }

    fun panelEnter(
        reduceMotion: Boolean,
        intensity: AnimationIntensity = AnimationIntensity.NORMAL,
    ): EnterTransition {
        if (reduceMotion || intensity == AnimationIntensity.OFF) return fadeIn(tween(1))
        val ms = scaledMs(MEDIUM_MS, false, intensity)
        return fadeIn(tween(ms, easing = FastOutSlowInEasing)) +
            expandVertically(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioLowBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            )
    }

    fun panelExit(
        reduceMotion: Boolean,
        intensity: AnimationIntensity = AnimationIntensity.NORMAL,
    ): ExitTransition {
        if (reduceMotion || intensity == AnimationIntensity.OFF) return fadeOut(tween(1))
        val ms = scaledMs(FAST_MS, false, intensity)
        return fadeOut(tween(ms, easing = FastOutSlowInEasing)) +
            shrinkVertically(tween(ms, easing = FastOutSlowInEasing))
    }

    fun bannerEnter(
        reduceMotion: Boolean,
        intensity: AnimationIntensity = AnimationIntensity.NORMAL,
    ): EnterTransition {
        if (reduceMotion || intensity == AnimationIntensity.OFF) return fadeIn(tween(1))
        val ms = scaledMs(MEDIUM_MS, false, intensity)
        return fadeIn(tween(scaledMs(FAST_MS, false, intensity))) +
            slideInVertically(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            ) { -it / 2 }
    }

    fun bannerExit(
        reduceMotion: Boolean,
        intensity: AnimationIntensity = AnimationIntensity.NORMAL,
    ): ExitTransition {
        if (reduceMotion || intensity == AnimationIntensity.OFF) return fadeOut(tween(1))
        val ms = scaledMs(FAST_MS, false, intensity)
        return fadeOut(tween(ms)) + slideOutVertically(tween(ms)) { -it / 2 }
    }
}

/**
 * 120 Hz spring tactile press-scale modifier (`0.95f` normal, `0.98f` subtle, `1.0f` when reduced).
 */
@Composable
fun Modifier.tactilePressScale(
    interactionSource: MutableInteractionSource,
    enabled: Boolean = true,
    pressedScale: Float = 0.95f,
): Modifier {
    val reduceMotion = LocalReduceMotion.current
    val intensity = LocalAnimationIntensity.current
    val isPressed by interactionSource.collectIsPressedAsState()
    val effectivePressed = if (intensity == AnimationIntensity.SUBTLE) {
        1.0f - ((1.0f - pressedScale) * 0.5f)
    } else {
        pressedScale
    }
    val scale by animateFloatAsState(
        targetValue = if (enabled && isPressed && !reduceMotion) effectivePressed else 1.0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "tactilePressScale",
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * Staggered spring entrance animation (fade + upward slide + subtle scale) for screen cards & sections.
 * Runs once per composition and immediately renders at rest when reduced-motion is active.
 */
fun Modifier.staggeredEntrance(
    index: Int,
    delayStepMs: Long = 35L,
): Modifier = composed {
    val reduceMotion = LocalReduceMotion.current
    val intensity = LocalAnimationIntensity.current
    if (reduceMotion || intensity == AnimationIntensity.OFF) {
        return@composed this
    }
    val progress = remember { Animatable(0f) }
    val clampedIndex = index.coerceIn(0, 8)
    val effectiveDelay = if (intensity == AnimationIntensity.SUBTLE) (delayStepMs / 2L) * clampedIndex else delayStepMs * clampedIndex
    val slidePx = if (intensity == AnimationIntensity.SUBTLE) 18f else 36f

    LaunchedEffect(Unit) {
        if (effectiveDelay > 0L) delay(effectiveDelay)
        progress.animateTo(
            targetValue = 1f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioLowBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
        )
    }

    val p = progress.value
    this.graphicsLayer {
        alpha = p.coerceIn(0f, 1f)
        translationY = (1f - p) * slidePx
        val s = 0.965f + (0.035f * p)
        scaleX = s
        scaleY = s
    }
}
