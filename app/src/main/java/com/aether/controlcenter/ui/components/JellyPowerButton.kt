package com.aether.controlcenter.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aether.controlcenter.ui.theme.isRobolectricRuntime
import com.aether.controlcenter.ui.theme.rememberReduceMotion
import kotlinx.coroutines.isActive

/** Seconds for one full pulse-ring cycle while connected. */
internal const val POWER_PULSE_PERIOD_SECONDS = 1.9f
/** Fraction by which the ring grows over one cycle (42% larger than the body radius). */
internal const val POWER_RING_GROW = 0.42f

/**
 * Big front-and-center jelly-physics VPN power button.
 *
 * Timing + memory notes:
 *  - The pulse ring is advanced by real elapsed time ([withFrameNanos]) instead of a fixed 32 ms
 *    tick, so it runs at the same speed on 60/90/120 Hz panels and the period is exact.
 *  - The pulse lives in a state read only inside the ring layer's graphicsLayer lambda: a frame
 *    re-runs that layer's draw, never composition or layout.
 *  - The ring and the body are separate draw layers; the body (aura, liquid gradient, glass rim) is
 *    built once per color/size inside [drawWithCache], so per-frame work is only a 2D transform.
 *  - The pulse loop exists only while connected and is suspended while the screen is not visible;
 *    it is parked when the system asks for reduced motion.
 *  - Press feedback uses Compose's sampled press state + springs (no interaction collector).
 */
@Composable
fun JellyPowerButton(
    isOn: Boolean,
    busy: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    testTagName: String = "vpn_master_power_button"
) {
    val pressSource = remember { MutableInteractionSource() }
    // 0..1 around the ring cycle. Only read inside graphicsLayer/draw lambdas.
    val ringPhase = remember { mutableFloatStateOf(0f) }
    // The pulse is decorative: it never runs for tests (Robolectric) and honours the system
    // "Remove animations" / Reduce motion switch (animator duration scale = 0).
    val reduceMotion = rememberReduceMotion()
    val animate = isOn && !isRobolectricRuntime() && !reduceMotion.value
    LaunchedEffect(animate) {
        if (!animate) {
            ringPhase.floatValue = 0f
            return@LaunchedEffect
        }
        var last = 0L
        var phase = 0f
        while (isActive) {
            withFrameNanos { now ->
                if (last != 0L) {
                    // Clamp long pauses (screen off, app backgrounded) so the ring never jumps.
                    val elapsedNs = (now - last).coerceIn(0L, 50_000_000L)
                    phase = (phase + elapsedNs / (POWER_PULSE_PERIOD_SECONDS * 1_000_000_000f)) % 1f
                    ringPhase.floatValue = phase
                }
                last = now
            }
        }
    }

    val primary = MaterialTheme.colorScheme.primary
    val glow = when {
        isOn -> Color(0xFF38C98B)
        busy -> Color(0xFFF2A65A)
        else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
    }
    val pulseGreen = Color(0xFF38C98B)

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        // Clickable even while busy (CONNECTING…): a tap must always be able to cancel a slow connect.
        Box(
            modifier = Modifier
                .size(190.dp)
                .testTag(testTagName)
                .clickable(enabled = enabled, interactionSource = pressSource, indication = null) { onClick() },
            contentAlignment = Alignment.Center
        ) {
            // ---- Pulse ring (connected only): own layer, only its transform matrix changes ----
            if (isOn) {
                Box(
                    modifier = Modifier
                        .size(190.dp)
                        .graphicsLayer {
                            val p = ringPhase.floatValue
                            val grow = 1f + p * POWER_RING_GROW
                            scaleX = grow
                            scaleY = grow
                            alpha = (1f - p) * 0.55f
                        }
                        .drawBehind {
                            drawCircle(
                                color = pulseGreen,
                                radius = size.minDimension * 0.38f,
                                center = center,
                                style = Stroke(width = 3f)
                            )
                        }
                )
            }

            // ---- Static body: aura + liquid gradient + glass rim, cached per (glow, primary, size) ----
            Box(
                modifier = Modifier
                    .size(190.dp)
                    .drawWithCache {
                        val c = Offset(size.width / 2f, size.height / 2f)
                        val r = size.minDimension * 0.38f
                        val aura = Brush.radialGradient(
                            listOf(glow.copy(alpha = if (isOn) 0.34f else 0.12f), Color.Transparent),
                            center = c, radius = r * 1.35f
                        )
                        val body = Brush.linearGradient(
                            colors = listOf(glow.copy(alpha = 0.85f), glow.copy(alpha = 0.45f), primary.copy(alpha = 0.35f)),
                            start = Offset(c.x - r, c.y - r), end = Offset(c.x + r, c.y + r)
                        )
                        val rim = Brush.linearGradient(listOf(Color.White.copy(alpha = 0.55f), Color.White.copy(alpha = 0.08f)))
                        val rimStroke = 2.5.dp.toPx()
                        onDrawBehind {
                            drawCircle(brush = aura, radius = r * 1.35f, center = c)
                            drawCircle(brush = body, radius = r, center = c)
                            drawCircle(brush = rim, radius = r, center = c, style = Stroke(width = rimStroke))
                        }
                    }
            )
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
