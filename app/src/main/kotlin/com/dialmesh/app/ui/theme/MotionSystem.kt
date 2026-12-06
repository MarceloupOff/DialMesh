package com.dialmesh.app.ui.theme

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import com.dialmesh.storage.AnimationIntensity
import kotlin.math.roundToInt

/**
 * DialMesh 3.0 high-refresh (120 Hz & 60 Hz) native Compose motion system.
 * Respects both Android system reduced-motion (`ANIMATOR_DURATION_SCALE == 0`) and in-app
 * [AnimationIntensity] (`OFF`, `SUBTLE`, `NORMAL`).
 */
object DialMeshMotion {
    const val FAST_MS = 150
    const val MEDIUM_MS = 230
    const val SLOW_MS = 300

    fun scaledMs(baseMs: Int, reduceMotion: Boolean, intensity: AnimationIntensity = AnimationIntensity.NORMAL): Int {
        if (reduceMotion || intensity == AnimationIntensity.OFF) return 1
        return (baseMs * intensity.durationMultiplier).roundToInt().coerceAtLeast(60)
    }

    fun screenTransition(
        reduceMotion: Boolean,
        intensity: AnimationIntensity = AnimationIntensity.NORMAL,
    ): ContentTransform {
        if (reduceMotion || intensity == AnimationIntensity.OFF) {
            return fadeIn(tween(1)) togetherWith fadeOut(tween(1))
        }
        val enterMs = scaledMs(MEDIUM_MS, false, intensity)
        val exitMs = scaledMs(FAST_MS, false, intensity)
        val slideDivisor = if (intensity == AnimationIntensity.SUBTLE) 48 else 28
        val enter = fadeIn(tween(enterMs, easing = FastOutSlowInEasing)) +
            slideInVertically(tween(enterMs, easing = FastOutSlowInEasing)) { it / slideDivisor }
        val exit = fadeOut(tween(exitMs, easing = FastOutSlowInEasing)) +
            slideOutVertically(tween(exitMs, easing = FastOutSlowInEasing)) { -it / (slideDivisor + 16) }
        return enter togetherWith exit
    }

    fun panelEnter(
        reduceMotion: Boolean,
        intensity: AnimationIntensity = AnimationIntensity.NORMAL,
    ): EnterTransition {
        if (reduceMotion || intensity == AnimationIntensity.OFF) return fadeIn(tween(1))
        val ms = scaledMs(MEDIUM_MS, false, intensity)
        return fadeIn(tween(ms, easing = FastOutSlowInEasing)) +
            expandVertically(tween(ms, easing = FastOutSlowInEasing))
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
            slideInVertically(tween(ms, easing = FastOutSlowInEasing)) { -it / 3 }
    }

    fun bannerExit(
        reduceMotion: Boolean,
        intensity: AnimationIntensity = AnimationIntensity.NORMAL,
    ): ExitTransition {
        if (reduceMotion || intensity == AnimationIntensity.OFF) return fadeOut(tween(1))
        val ms = scaledMs(FAST_MS, false, intensity)
        return fadeOut(tween(ms)) + slideOutVertically(tween(ms)) { -it / 3 }
    }
}

/**
 * 120 Hz spring tactile press-scale modifier (`0.97f` normal, `0.985f` subtle, `1.0f` when reduced).
 */
@Composable
fun Modifier.tactilePressScale(
    interactionSource: MutableInteractionSource,
    enabled: Boolean = true,
    pressedScale: Float = 0.97f,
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
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "tactilePressScale",
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}
