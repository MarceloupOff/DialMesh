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

/**
 * DialMesh 2.1 battery-conscious, reduced-motion-aware motion specifications built strictly on
 * native Jetpack Compose transitions.
 */
object DialMeshMotion {
    const val FAST_MS = 160
    const val MEDIUM_MS = 240
    const val SLOW_MS = 320

    fun screenTransition(reduceMotion: Boolean): ContentTransform {
        if (reduceMotion) {
            return fadeIn(tween(1)) togetherWith fadeOut(tween(1))
        }
        val enter = fadeIn(tween(MEDIUM_MS, easing = FastOutSlowInEasing)) +
            slideInVertically(tween(MEDIUM_MS, easing = FastOutSlowInEasing)) { it / 28 }
        val exit = fadeOut(tween(FAST_MS, easing = FastOutSlowInEasing)) +
            slideOutVertically(tween(FAST_MS, easing = FastOutSlowInEasing)) { -it / 40 }
        return enter togetherWith exit
    }

    fun panelEnter(reduceMotion: Boolean): EnterTransition {
        if (reduceMotion) return fadeIn(tween(1))
        return fadeIn(tween(MEDIUM_MS, easing = FastOutSlowInEasing)) +
            expandVertically(tween(MEDIUM_MS, easing = FastOutSlowInEasing))
    }

    fun panelExit(reduceMotion: Boolean): ExitTransition {
        if (reduceMotion) return fadeOut(tween(1))
        return fadeOut(tween(FAST_MS, easing = FastOutSlowInEasing)) +
            shrinkVertically(tween(FAST_MS, easing = FastOutSlowInEasing))
    }

    fun bannerEnter(reduceMotion: Boolean): EnterTransition {
        if (reduceMotion) return fadeIn(tween(1))
        return fadeIn(tween(FAST_MS)) + slideInVertically(tween(MEDIUM_MS)) { -it / 3 }
    }

    fun bannerExit(reduceMotion: Boolean): ExitTransition {
        if (reduceMotion) return fadeOut(tween(1))
        return fadeOut(tween(FAST_MS)) + slideOutVertically(tween(FAST_MS)) { -it / 3 }
    }
}

/**
 * Subtle tactile press-scale modifier (`0.97f` while pressed) respecting [LocalReduceMotion].
 */
@Composable
fun Modifier.tactilePressScale(
    interactionSource: MutableInteractionSource,
    enabled: Boolean = true,
    pressedScale: Float = 0.97f,
): Modifier {
    val reduceMotion = LocalReduceMotion.current
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (enabled && isPressed && !reduceMotion) pressedScale else 1.0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "tactilePressScale",
    )
    return this.graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}
