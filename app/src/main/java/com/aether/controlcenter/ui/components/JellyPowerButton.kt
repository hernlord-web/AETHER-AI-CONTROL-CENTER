package com.aether.controlcenter.ui.components

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlin.math.cos
import kotlin.math.sin

/** Big front-and-center jelly-physics VPN power button. */
@Composable
fun JellyPowerButton(
    isOn: Boolean,
    busy: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    testTagName: String = "vpn_master_power_button"
) {
    val scope = rememberCoroutineScope()
    val scaleX = remember { Animatable(1f) }
    val scaleY = remember { Animatable(1f) }
    val pressSource = remember { MutableInteractionSource() }
    var pulse by remember { mutableStateOf(0f) }

    LaunchedEffect(isOn, isRobolectricLocal()) {
        if (isRobolectricLocal()) return@LaunchedEffect
        while (isActive) {
            delay(32)
            pulse = (pulse + 0.035f) % 1f
        }
    }

    LaunchedEffect(pressSource, enabled) {
        pressSource.interactions.collect { interaction ->
            when (interaction) {
                is PressInteraction.Press -> {
                    scope.launch { scaleX.animateTo(0.84f, spring(dampingRatio = 0.4f, stiffness = 500f)) }
                    scope.launch { scaleY.animateTo(0.80f, spring(dampingRatio = 0.35f, stiffness = 500f)) }
                }
                else -> {
                    scope.launch { scaleX.animateTo(1f, spring(dampingRatio = 0.26f, stiffness = 540f)) }
                    scope.launch { scaleY.animateTo(1f, spring(dampingRatio = 0.26f, stiffness = 540f)) }
                }
            }
        }
    }

    val primary = MaterialTheme.colorScheme.primary
    val glow = if (isOn) Color(0xFF38C98B) else if (busy) Color(0xFFF2A65A) else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)

    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier
                .size(190.dp)
                .scale(scaleX.value, scaleY.value)
                .testTag(testTagName)
                // Clickable even while busy (CONNECTING…): a tap must always be able to cancel a slow connect.
                .clickable(enabled = enabled, interactionSource = pressSource, indication = null) { onClick() },
            contentAlignment = Alignment.Center
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val c = center
                val r = size.minDimension * 0.38f
                // Outer jelly aura
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(glow.copy(alpha = if (isOn) 0.34f else 0.12f), Color.Transparent),
                        center = c, radius = r * 1.35f
                    ),
                    radius = r * 1.35f, center = c
                )
                // Expanding ring when connected
                if (isOn) {
                    drawCircle(color = glow.copy(alpha = (1f - pulse) * 0.55f), radius = r + pulse * 28f, center = c, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 3f))
                }
                // Jelly glass body with liquid gradient
                drawCircle(
                    brush = Brush.linearGradient(
                        colors = listOf(glow.copy(alpha = 0.85f), glow.copy(alpha = 0.45f), primary.copy(alpha = 0.35f)),
                        start = Offset(c.x - r, c.y - r), end = Offset(c.x + r, c.y + r)
                    ),
                    radius = r, center = c
                )
                drawCircle(
                    brush = Brush.linearGradient(listOf(Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.08f))),
                    radius = r, center = c, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2.5f)
                )
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.PowerSettingsNew, contentDescription = "Power VPN", modifier = Modifier.size(42.dp), tint = Color.White)
                Spacer(Modifier.height(4.dp))
                Text(
                    if (isOn) "ON" else if (busy) "…" else "START",
                    color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp, letterSpacing = 1.2.sp
                )
            }
        }
    }
}

private fun isRobolectricLocal(): Boolean = com.aether.controlcenter.ui.theme.isRobolectricRuntime()
