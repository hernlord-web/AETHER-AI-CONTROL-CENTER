package com.aether.controlcenter.ui.theme

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer

/**
 * Jelly-physics press feedback for Compose buttons:
 *  - Damped harmonic overshoot on release (scale bounces past 1.0 and settles)
 *  - Jelly shear/rotation wobble driven by a low-damping spring
 *  - Driven by the button's own press state sampled with collectIsPressedAsState + two
 *    animateFloatAsState springs: no per-button collector coroutine, and the springs stop
 *    ticking by themselves when settled (zero idle cost).
 */
@Composable
fun rememberJellyButton(
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() }
): Pair<Modifier, MutableInteractionSource> {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) 0.94f else 1f,
        animationSpec = spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMedium, visibilityThreshold = 0.001f),
        label = "jellyButtonScale"
    )
    val wobble by animateFloatAsState(
        targetValue = if (pressed && enabled) 2.2f else 0f,
        animationSpec = spring(dampingRatio = 0.25f, stiffness = 700f, visibilityThreshold = 0.01f),
        label = "jellyButtonWobble"
    )
    val mod = Modifier.graphicsLayer {
        val s = scale
        // Jelly volume conservation: squash one axis, stretch the perpendicular axis slightly
        scaleX = s + (s - 1f).coerceAtMost(0f) * -0.35f
        scaleY = s
        rotationZ = wobble * 0.8f
    }
    return Pair(mod, interactionSource)
}

@Composable
fun isJellyPhysicsEnabled(): Boolean = true
