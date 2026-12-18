package com.lix.app.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import com.lix.app.ui.theme.LocalReducedMotion

/**
 * Shared motion tokens matching better-motion guidelines:
 * - Press feedback scales to 0.96 over 150ms ease-out (disabled controls and reduced motion never scale).
 * - Panel enters take 250ms ease-out; exits are shorter at 150ms ease-out (opacity-only under reduced motion).
 */
object LixMotion {
    val EaseOut = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    const val PRESS_SCALE = 0.96f
    const val PRESS_DURATION_MS = 150
    const val ENTER_DURATION_MS = 250
    const val EXIT_DURATION_MS = 150

    fun panelEnter(reducedMotion: Boolean = false): EnterTransition = if (reducedMotion) {
        fadeIn(animationSpec = tween(EXIT_DURATION_MS, easing = EaseOut))
    } else {
        fadeIn(animationSpec = tween(ENTER_DURATION_MS, easing = EaseOut)) +
            expandVertically(animationSpec = tween(ENTER_DURATION_MS, easing = EaseOut))
    }

    fun panelExit(reducedMotion: Boolean = false): ExitTransition = if (reducedMotion) {
        fadeOut(animationSpec = tween(EXIT_DURATION_MS, easing = EaseOut))
    } else {
        fadeOut(animationSpec = tween(EXIT_DURATION_MS, easing = EaseOut)) +
            shrinkVertically(animationSpec = tween(EXIT_DURATION_MS, easing = EaseOut))
    }
}

fun Modifier.pressScale(
    interactionSource: MutableInteractionSource,
    enabled: Boolean = true,
): Modifier = composed {
    val reducedMotion = LocalReducedMotion.current
    if (reducedMotion) return@composed this
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (enabled && isPressed) LixMotion.PRESS_SCALE else 1f,
        animationSpec = tween(durationMillis = LixMotion.PRESS_DURATION_MS, easing = LixMotion.EaseOut),
        label = "lixPressScale",
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}
