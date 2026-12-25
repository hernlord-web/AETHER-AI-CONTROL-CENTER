package com.aether.controlcenter.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch

/**
 * Jelly-physics press feedback for Compose buttons:
 *  - Damped harmonic overshoot on release (scale bounces past 1.0 and settles)
 *  - Jelly shear/rotation wobble driven by a low-damping spring
 *  - Driven by the button's own InteractionSource so click handling is never intercepted.
 */
@Composable
fun rememberJellyButton(
    enabled: Boolean = true,
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() }
): Pair<Modifier, MutableInteractionSource> {
    val scale = remember { Animatable(1f) }
    val wobble = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val jellyEnabled = isJellyPhysicsEnabled()

    LaunchedEffect(interactionSource, enabled, jellyEnabled) {
        if (!jellyEnabled || !enabled) {
            scale.snapTo(1f)
            wobble.snapTo(0f)
            return@LaunchedEffect
        }
        interactionSource.interactions.filter { it is PressInteraction.Press || it is PressInteraction.Release || it is PressInteraction.Cancel }
            .collect { interaction ->
                when (interaction) {
                    is PressInteraction.Press -> {
                        scope.launch { scale.animateTo(0.91f, spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMedium, visibilityThreshold = 0.001f)) }
                        scope.launch { wobble.snapTo(0f); wobble.animateTo(2.2f, spring(dampingRatio = 0.25f, stiffness = 700f, visibilityThreshold = 0.01f)) }
                    }
                    else -> {
                        scope.launch { scale.animateTo(1f, spring(dampingRatio = 0.32f, stiffness = 620f, visibilityThreshold = 0.001f)) }
                        scope.launch { wobble.animateTo(0f, spring(dampingRatio = 0.2f, stiffness = 800f, visibilityThreshold = 0.01f)) }
                    }
                }
            }
    }

    val mod = Modifier.graphicsLayer {
        val s = scale.value
        // Jelly volume conservation: squash one axis, stretch the perpendicular axis slightly
        scaleX = s + (s - 1f).coerceAtMost(0f) * -0.35f
        scaleY = s
        rotationZ = wobble.value * 0.8f
    }
    return Pair(mod, interactionSource)
}

@Composable
fun isJellyPhysicsEnabled(): Boolean = true
