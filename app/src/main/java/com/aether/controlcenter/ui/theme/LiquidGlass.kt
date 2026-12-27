package com.aether.controlcenter.ui.theme

import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.gestures.detectTapGestures
import kotlinx.coroutines.launch
import androidx.compose.runtime.*
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Liquid Glass engine for Compose, modeled on moerat.dev/liquid-glass:
 *  - exact closed-form damped harmonic oscillator integrator (response, dampingRatio)
 *  - press controller with rubber-band pull limit (32px), size-aware tracking/release specs
 *    and anisotropic stretch/skew from pointer pull + light sweep spring
 *  - velocity-driven soft-min (tanh) squash/stretch lens model
 *  - AGSL fragment shader (API 33+) with rounded-box SDF rim bend, 7-tap spectral dispersion
 *    along the rotated dispersion axis, specular rims, sheen and hairline highlight.
 */

data class GlassSpringSpec(val response: Double, val dampingRatio: Double)

class GlassSpring(initial: Double = 0.0) {
    var value: Double = initial
        private set
    var target: Double = initial
        private set
    var velocity: Double = 0.0
        private set
    var params: GlassSpringSpec = GlassSpringSpec(0.4, 0.85)
        private set
    var active: Boolean = false
        private set

    fun setTarget(target: Double, spec: GlassSpringSpec, velocity: Double? = null) {
        this.target = target
        this.params = spec
        if (velocity != null) this.velocity = velocity
        this.active = true
        if (params.response <= 0.0) snapTo(target)
    }

    fun snapTo(v: Double) {
        value = v
        target = v
        velocity = 0.0
        active = false
    }

    /** Exact analytical step from moerat's spring engine (panel-6HF6qo9Q.js). */
    fun step(dt: Double): Boolean {
        val n = params
        if (!active || !(dt > 0.0)) return active
        val r = value - target
        val i = velocity
        val w = 2.0 * Math.PI / n.response
        val o = n.dampingRatio
        val s: Double
        val c: Double
        if (o < 1.0) {
            val e = o * w
            val nd = w * sqrt(1.0 - o * o)
            val l = exp(-e * dt)
            val u = (i + e * r) / nd
            val d = cos(nd * dt)
            val f = sin(nd * dt)
            s = l * (r * d + u * f)
            c = l * ((u * nd - e * r) * d - (r * nd + e * u) * f)
        } else if (o == 1.0) {
            val e = i + w * r
            val nn = exp(-w * dt)
            s = (r + e * dt) * nn
            c = (e - w * (r + e * dt)) * nn
        } else {
            val e = o * w
            val nd = w * sqrt(o * o - 1.0)
            val l = -e + nd
            val u = -e - nd
            val d = (i - l * r) / (u - l)
            val f = r - d
            val p = exp(l * dt)
            val m = exp(u * dt)
            s = f * p + d * m
            c = f * l * p + d * u * m
        }
        val displacement = 1e-4
        val speed = 0.001
        if (Math.abs(s) < displacement && Math.abs(c) < speed) {
            value = target
            velocity = 0.0
            active = false
        } else {
            value = target + s
            velocity = c
        }
        return active
    }

    companion object {
        val PRESS_ON = GlassSpringSpec(0.1, 1.0)
        val PRESS_OFF = GlassSpringSpec(0.5, 1.0)
        val SETTLE = GlassSpringSpec(0.4, 0.85)
        val FOLLOW = GlassSpringSpec(0.2, 0.85)
    }
}

data class GlassFrame(
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val light: Float = 0f,
    val press: Float = 0f
)

class GlassPressPhysics(val pullLimit: Double = 32.0) {
    private var w = 100.0
    private var h = 48.0
    private var px = 0.0
    private var py = 0.0
    private var pressed = false
    private var sizeScale = 1.06
    private var threshold = 4000.0

    val scale = GlassSpring(1.0)
    val dx = GlassSpring(0.0)
    val dy = GlassSpring(0.0)
    val skew = GlassSpring(0.0)
    val light = GlassSpring(0.0)

    private fun sizeInfo(ww: Double, hh: Double): Triple<Double, Double, Pair<GlassSpringSpec, GlassSpringSpec>> {
        val n = max(ww, hh)
        val r = n < 120.0
        val i = if (r) 0.0 else ((min(ww, hh) - 44.0) / 116.0).coerceIn(0.0, 1.0)
        val a = if (r) 0.0 else ((n - 44.0) / 116.0).coerceIn(0.0, 1.0)
        val sc = if (n > 0.0) 1.0 + (16.0 - 12.0 * i) / n else 1.0
        val th = if (r) 2000.0 else 6000.0 + 18000.0 * i
        val tracking = GlassSpringSpec(0.262 + 0.052 * a, 0.625)
        val release = GlassSpringSpec(0.4 - 0.04 * a, 0.375 + 0.225 * a)
        return Triple(sc, th, Pair(tracking, release))
    }

    fun size(width: Double, height: Double) {
        w = max(1.0, width)
        h = max(1.0, height)
        val info = sizeInfo(w, h)
        sizeScale = info.first
        threshold = info.second
        if (pressed) applyTargets(true, px, py)
    }

    private fun rubberPull(e: Double, t: Double, n: Double): Double {
        val a = e - t
        val o = max(e, 0.0) - max(t, 0.0)
        return sign(a) * min(pullLimit / max(1.0, n), (Math.abs(a) - 0.75 * Math.abs(o)) / 1.0)
    }

    private fun applyTargets(isPressed: Boolean, x: Double, y: Double) {
        val spec = if (isPressed) sizeInfo(w, h).third.first else sizeInfo(w, h).third.second
        val gx = rubberPull(x, px, w)
        val gy = rubberPull(y, py, h)
        scale.setTarget(if (isPressed) sizeScale else 1.0, spec)
        dx.setTarget(gx * w, spec)
        dy.setTarget(gy * h, spec)
        skew.setTarget(Math.abs(gx) - Math.abs(gy), spec)
        light.setTarget(if (isPressed) 1.0 else 0.0, if (isPressed) GlassSpring.PRESS_ON else GlassSpring.PRESS_OFF)
    }

    fun press(localX: Double = w / 2.0, localY: Double = h / 2.0) {
        px = localX.coerceIn(0.0, w)
        py = localY.coerceIn(0.0, h)
        pressed = true
        applyTargets(true, px, py)
    }

    fun move(localX: Double, localY: Double) {
        if (!pressed) return
        applyTargets(true, localX, localY)
    }

    fun release() {
        if (!pressed) return
        pressed = false
        applyTargets(false, px, py)
    }

    fun advance(dt: Double): GlassFrame {
        scale.step(dt); dx.step(dt); dy.step(dt); skew.step(dt); light.step(dt)
        val r = scale.value
        val o = max(0.01, r + skew.value)
        val s = max(0.01, r - skew.value)
        val c = w * o
        val m = h * s
        val bodyX = w / 2.0 + dx.value * o - c / 2.0
        val bodyY = h / 2.0 + dy.value * s - m / 2.0
        return GlassFrame(
            scaleX = (c / w).toFloat(),
            scaleY = (m / h).toFloat(),
            offsetX = (bodyX).toFloat(),
            offsetY = (bodyY).toFloat(),
            light = light.value.toFloat().coerceIn(0f, 1f),
            press = if (pressed) 1f else 0f
        )
    }

    val moving: Boolean get() = scale.active || dx.active || dy.active || skew.active || light.active || pressed
}

/** Velocity-based soft-min (tanh) lens stretch from moerat's lens model. */
fun softLensStretch(value: Double, target: Double, maxLimit: Double): Double {
    val d = maxLimit / 3.0
    val r = value.coerceIn(min(target, target + maxLimit), max(target, target - maxLimit))
    return if (d > 0.0) r + d * tanh(0.55 * (value - r) / d) else r
}

data class LiquidGlassConfig(
    val enabled: Boolean = true,
    val style: String = "JELLY", // JELLY, CLEAR, FROSTED, CYBER
    val accent: Color = AetherPrimary
)

val LocalLiquidGlass = staticCompositionLocalOf { LiquidGlassConfig() }

/** Robolectric's paused main-thread looper spins forever on infinite frame animations; render static frames there. */
fun isRobolectricRuntime(): Boolean =
    android.os.Build.FINGERPRINT.orEmpty().contains("robolectric", ignoreCase = true) ||
        android.os.Build.MODEL.orEmpty().contains("robolectric", ignoreCase = true)

private const val GLASS_AGSL = """
uniform float2 uSize;
uniform float uRadius;
uniform float4 uTint;
uniform float4 uAccent;
uniform float uLight;
uniform float uDark;
uniform float2 uOffset;

float sdRoundBox(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + r;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

float caustic(float2 p) {
    float w = sin(p.x * 0.021 + p.y * 0.013) * cos(p.y * 0.024 - p.x * 0.011);
    float w2 = sin(length(p - uSize * 0.35) * 0.032);
    return 0.5 + 0.25 * w + 0.25 * w2;
}

half4 main(float2 p) {
    float2 halfSize = uSize * 0.5;
    float2 center = halfSize + uOffset;
    float2 rel = p - center;
    float d = sdRoundBox(rel, halfSize - 1.0, uRadius);
    float aa = 1.2;
    float coverage = 1.0 - smoothstep(-aa, aa, d);
    if (coverage <= 0.001) return half4(0.0);

    float depth = max(0.0, -d);
    float lensH = clamp(min(uSize.x, uSize.y) * 0.42, 12.0, 34.0);
    float rim = 1.0 - smoothstep(0.0, lensH, depth);

    // Surface normal from SDF gradient
    float eps = 1.5;
    float2 n = float2(
        sdRoundBox(rel + float2(eps, 0.0), halfSize - 1.0, uRadius) - sdRoundBox(rel - float2(eps, 0.0), halfSize - 1.0, uRadius),
        sdRoundBox(rel + float2(0.0, eps), halfSize - 1.0, uRadius) - sdRoundBox(rel - float2(0.0, eps), halfSize - 1.0, uRadius)
    );
    float nl = length(n);
    n = nl > 0.0001 ? n / nl : float2(0.0, -1.0);

    // Rotated spectral axis (15 deg) — same orientation law as moerat's lens shader
    float2 axis = float2(-0.258819 * n.x + 0.965926 * n.y, 0.965926 * n.x + 0.258819 * n.y);
    float band = 14.0;
    float dispWeight = (1.0 - clamp(depth / band, 0.0, 1.0)) * rim;

    // Refracted rim lighting with red/blue separation (triangular 7-tap spectrum weights)
    float stepPx = max(2.0, min(uSize.x, uSize.y) / 19.0) * 0.32 * (0.35 + 0.65 * uLight);
    float s0 = caustic(p - axis * 0.0);
    float r1 = caustic(p + axis * stepPx) * 1.0 + caustic(p + axis * (2.0 * stepPx)) * 2.0 + caustic(p + axis * (3.0 * stepPx)) * 3.0;
    float g1 = s0 * 3.0 + caustic(p + axis * stepPx) * 2.0 + caustic(p - axis * stepPx) * 2.0 + caustic(p + axis * (2.0 * stepPx)) + caustic(p - axis * (2.0 * stepPx));
    float b1 = caustic(p - axis * stepPx) * 1.0 + caustic(p - axis * (2.0 * stepPx)) * 2.0 + caustic(p - axis * (3.0 * stepPx)) * 3.0;
    float3 spectrum = float3(r1 / 6.0, g1 / 9.0, b1 / 6.0);

    // Specular rims: light from top-left, secondary reflection bottom-right
    float topLeft = max(0.0, dot(n, normalize(float2(-0.65, -0.76))));
    float botRight = max(0.0, dot(n, normalize(float2(0.65, 0.76))));
    float spec = pow(topLeft, 3.0) * rim * 0.55 + pow(botRight, 2.5) * rim * 0.18;

    // Diagonal sheen sweep driven by press light spring
    float sweepPos = mix(-0.6, 1.6, uLight);
    float diag = (p.x / max(1.0, uSize.x) * 0.8 + p.y / max(1.0, uSize.y) * 0.2);
    float sheen = exp(-pow((diag - sweepPos) * 6.5, 2.0)) * uLight * 0.34;

    float3 base = uTint.rgb;
    float tintAlpha = uTint.a;
    // Dark glass adds inner shadow & luma contrast
    float innerShade = (1.0 - rim) * 0.04 * uDark;
    float3 col = base + spectrum * (uAccent.rgb * 0.55 + 0.45) * dispWeight * 0.42 * uDark - innerShade;
    col += float3(1.0, 1.0, 1.0) * (spec * (0.45 + 0.55 * uDark) + sheen);

    // Hairline border (1px crisp rim, brightest at top-left)
    float hairline = 1.0 - smoothstep(0.6, 2.2, depth);
    float hairAlpha = hairline * (0.20 + 0.30 * topLeft + 0.08 * uLight);
    col = mix(col, float3(0.92, 0.98, 1.0), hairAlpha);

    float alpha = (tintAlpha + rim * 0.10 * uDark + spec * 0.22 + sheen * 0.25 + hairAlpha * 0.35) * coverage;
    alpha = clamp(alpha, 0.0, 0.96);
    return half4(col * alpha, alpha);
}
"""

private val shaderCache = HashMap<String, RuntimeShader?>()
private val paintCache = HashMap<String, android.graphics.Paint>()

object LiquidGlassHealth {
    val status = kotlinx.coroutines.flow.MutableStateFlow("Not compiled yet")
    val usingFallback = kotlinx.coroutines.flow.MutableStateFlow(false)
}

internal fun compileGlassShaderOnceForTest(): RuntimeShader? = obtainGlassShader("UNIT_TEST", 0x19C6B3)

private fun obtainGlassShader(style: String, accentHex: Int): RuntimeShader? {
    if (Build.VERSION.SDK_INT < 33) { LiquidGlassHealth.status.value = "API < 33 fallback"; LiquidGlassHealth.usingFallback.value = true; return null }
    val key = "$style-$accentHex"
    synchronized(shaderCache) {
        if (shaderCache.containsKey(key)) return shaderCache[key]
        return try {
            val rs = RuntimeShader(GLASS_AGSL)
            shaderCache[key] = rs
            LiquidGlassHealth.status.value = "AGSL shader compiled OK"
            LiquidGlassHealth.usingFallback.value = false
            rs
        } catch (t: Throwable) {
            shaderCache[key] = null
            LiquidGlassHealth.status.value = "Shader fallback active: ${t.message?.lineSequence()?.firstOrNull()?.take(80)}"
            LiquidGlassHealth.usingFallback.value = true
            null
        }
    }
}

/**
 * Liquid glass surface modifier with moerat press physics. Reads animation state in draw phase only,
 * so spring frames invalidate drawing (not composition/layout) — keeps scrolling at 60/120fps.
 */
@Composable
fun Modifier.liquidGlass(
    cornerRadius: Dp = 18.dp,
    tintColor: Color = MaterialThemeColorHolder.surface(),
    accentColor: Color? = null,
    interactive: Boolean = false,
    strong: Boolean = false
): Modifier {
    val glass = LocalLiquidGlass.current
    if (!glass.enabled) return this
    val style = glass.style
    val accent = accentColor ?: glass.accent
    val density = androidx.compose.ui.platform.LocalDensity.current
    val radiusPx = with(density) { cornerRadius.toPx() }

    val pressPhysics = remember { GlassPressPhysics() }
    val frameState = remember { mutableStateOf(GlassFrame()) }
    val scope = rememberCoroutineScope()
    val animJob = remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    // Last frame time while the press spring is visibly active (nanos) -> end-of-spring taper.
    val lastActive = remember { longArrayOf(0L) }

    fun ensureTicker() {
        if (animJob.value?.isActive == true) return
        animJob.value = scope.launch {
            var last = 0L
            var lastTick = 0L
            while (isActive) {
                val now = withFrameNanos { it }
                if (last == 0L) { last = now; lastTick = now; continue }
                // Full display rate for the first BURST_NANOS of spring motion; after that only the
                // faint tail of the underdamped spring is left, so step and draw at ~30 fps.
                val dt = ((now - last).coerceIn(1_000_000L, 50_000_000L) / 1_000_000_000.0)
                last = now
                val during = now - lastActive[0] < BURST_NANOS
                if (!during && now - lastTick < SETTLE_FRAME_NANOS) continue
                lastTick = now
                frameState.value = pressPhysics.advance(dt)
                lastActive[0] = now
                if (!pressPhysics.moving) break
            }
        }
    }

    val tintAlpha = when (style) {
        "JELLY" -> if (strong) 0.64f else 0.44f
        "CLEAR" -> if (strong) 0.42f else 0.24f
        "FROSTED" -> if (strong) 0.74f else 0.56f
        else -> if (strong) 0.58f else 0.38f // CYBER
    }
    val baseTint = Color(tintColor.red, tintColor.green, tintColor.blue, tintAlpha)
    val accentInt = (accent.red * 255).toInt() shl 16 or ((accent.green * 255).toInt() shl 8) or (accent.blue * 255).toInt()

    val drawMod = Modifier.drawBehind {
        pressPhysics.size(size.width.toDouble(), size.height.toDouble())
        val f = frameState.value
        val argbTint = (baseTint.alpha * 255).toInt() shl 24 or ((baseTint.red * 255).toInt() shl 16) or ((baseTint.green * 255).toInt() shl 8) or (baseTint.blue * 255).toInt()
        val darkFlag = if (style == "FROSTED") 0.55f else 1.0f
        if (Build.VERSION.SDK_INT >= 33) {
            val rs = obtainGlassShader(style, accentInt)
            if (rs != null) {
                var drawn = false
                try {
                    rs.setFloatUniform("uSize", size.width, size.height)
                    rs.setFloatUniform("uRadius", radiusPx)
                    rs.setFloatUniform("uTint", baseTint.red, baseTint.green, baseTint.blue, baseTint.alpha)
                    rs.setFloatUniform("uAccent", accent.red, accent.green, accent.blue, 1f)
                    rs.setFloatUniform("uLight", f.light)
                    rs.setFloatUniform("uDark", darkFlag)
                    rs.setFloatUniform("uOffset", f.offsetX * 0.35f, f.offsetY * 0.35f)
                    val key = "p$accentInt"
                    val ap = synchronized(paintCache) { paintCache.getOrPut(key) { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG) } }
                    ap.shader = rs
                    val insetX = f.offsetX
                    val insetY = f.offsetY
                    if (size.width > 4f && size.height > 4f) {
                        drawIntoCanvas { canvas ->
                            val nc = canvas.nativeCanvas
                            if (style == "JELLY") {
                                val sx = f.scaleX.coerceIn(0.82f, 1.22f)
                                val sy = f.scaleY.coerceIn(0.82f, 1.22f)
                                nc.save()
                                nc.scale(sx, sy, size.width / 2f, size.height / 2f)
                                nc.drawRoundRect(insetX + 1f, insetY + 1f, size.width - insetX - 1f, size.height - insetY - 1f, radiusPx, radiusPx, ap)
                                nc.restore()
                            } else {
                                nc.drawRoundRect(
                                    insetX + 1f, insetY + 1f, size.width - insetX - 1f, size.height - insetY - 1f,
                                    radiusPx, radiusPx, ap
                                )
                            }
                        }
                        drawn = true
                    }
                } catch (t: Throwable) {
                    LiquidGlassHealth.status.value = "Draw fallback active: ${t.message?.take(60)}"
                    LiquidGlassHealth.usingFallback.value = true
                    drawn = false
                }
                if (drawn) return@drawBehind
            }
        }
        // Fallback for API 26-32: gradient specular rim + tint
        drawRoundRect(
            brush = Brush.linearGradient(
                listOf(Color.White.copy(alpha = 0.28f + 0.2f * f.light), baseTint, accent.copy(alpha = 0.25f)),
                start = Offset.Zero, end = Offset(size.width, size.height)
            ),
            cornerRadius = CornerRadius(radiusPx, radiusPx)
        )
    }

    if (!interactive) return drawMod
    return drawMod.pointerInput(Unit) {
        detectTapGestures(
            onPress = { offset ->
                pressPhysics.press(offset.x.toDouble(), offset.y.toDouble())
                ensureTicker()
                val released = tryAwaitRelease()
                pressPhysics.release()
                ensureTicker()
            }
        )
    }
}

/** How long after the last visible press motion the glass runs at full display rate. */
private const val BURST_NANOS = 260_000_000L
/** ~30 fps for the barely-visible tail of the underdamped spring. */
private const val SETTLE_FRAME_NANOS = 33_000_000L

private object MaterialThemeColorHolder {
    @Composable fun surface(): Color = androidx.compose.material3.MaterialTheme.colorScheme.surface
}

/** Frames per full aurora cycle at 60 fps. The backdrop animates at ~30 fps: it is a slow, soft glow, so
 *  halving the frame rate is visually indistinguishable while halving GPU cost and battery drain.
 *  All geometry is computed in draw phase (no per-frame recomposition, no per-frame allocations). */
private const val BACKDROP_DURATION_MS = 28_000
private const val BACKDROP_FPS = 30

/** Animated liquid aurora / sand-dune caustic backdrop placed behind transparent glass surfaces.
 *  Sits still (single static frame) when the system Reduce Motion setting is on. */
@Composable
fun LiquidBackdrop(modifier: Modifier = Modifier, dark: Boolean = true) {
    val glass = LocalLiquidGlass.current
    val base = if (dark) Color(0xFF0B0E13) else Color(0xFFEFF3F8)
    if (!glass.enabled) {
        androidx.compose.foundation.Canvas(modifier.background(if (dark) Color(0xFF101216) else Color(0xFFF4F6FA))) {}
        return
    }
    if (isRobolectricRuntime()) {
        androidx.compose.foundation.Canvas(modifier.fillMaxSize().background(base)) {}
        return
    }
    val accent = glass.accent
    // Phase in radians (0..2π). Read only inside the draw lambda, so a frame only redraws the canvas.
    val phaseState = remember { mutableFloatStateOf(0f) }
    val toneA = remember(accent, dark) { accent.copy(alpha = if (dark) 0.30f else 0.28f) }
    val toneB = remember(dark) { Color(0xFF6A5CFF).copy(alpha = if (dark) 0.25f else 0.24f) }
    val toneC = remember(dark) { Color(0xFFF2A65A).copy(alpha = if (dark) 0.20f else 0.22f) }
    val toneD = remember(dark) { Color(0xFF19C6B3).copy(alpha = if (dark) 0.22f else 0.25f) }
    val radiansPerNs = (2.0 * PI / (BACKDROP_DURATION_MS * 1_000_000.0)).toFloat()
    val fullTurn = (2.0 * PI).toFloat()
    val reduceMotion = rememberReduceMotion()
    LaunchedEffect(reduceMotion.value) {
        if (reduceMotion.value) return@LaunchedEffect
        var lastTick = 0L
        val tickNs = 1_000_000_000L / BACKDROP_FPS
        while (isActive) {
            withFrameNanos { now ->
                if (lastTick == 0L) {
                    lastTick = now
                } else if (now - lastTick >= tickNs) {
                    // Clamp long pauses (screen off) so the aurora never jumps after resume.
                    val elapsedNs = (now - lastTick).coerceAtMost(250_000_000L)
                    lastTick = now
                    phaseState.floatValue = (phaseState.floatValue + elapsedNs * radiansPerNs) % fullTurn
                }
            }
        }
    }
    androidx.compose.foundation.Canvas(modifier.fillMaxSize().background(base)) {
        val w = size.width
        val h = size.height
        val phase = phaseState.floatValue
        val radius = w * 0.85f
        drawGlow(toneA, w * (0.2f + 0.15f * sin(phase)), h * (0.18f + 0.08f * cos(phase)), radius)
        drawGlow(toneB, w * (0.85f - 0.18f * cos(phase * 0.8f)), h * (0.42f + 0.14f * sin(phase * 0.7f)), radius)
        drawGlow(toneC, w * (0.3f + 0.25f * sin(phase * 0.6f + 1.2f)), h * (0.88f - 0.12f * cos(phase)), radius)
        drawGlow(toneD, w * (0.7f + 0.1f * cos(phase)), h * (0.75f + 0.1f * sin(phase)), radius)
    }
}

private fun DrawScope.drawGlow(color: Color, cx: Float, cy: Float, radius: Float) {
    val center = Offset(cx, cy)
    drawCircle(brush = Brush.radialGradient(listOf(color, Color.Transparent), center = center, radius = radius), radius = radius, center = center)
}
