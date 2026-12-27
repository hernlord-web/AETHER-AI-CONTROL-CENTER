package com.aether.controlcenter.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import com.aether.controlcenter.ui.theme.isRobolectricRuntime
import com.aether.controlcenter.ui.theme.rememberReduceMotion
import kotlinx.coroutines.isActive
import kotlin.math.*

private val LAND_POLYGONS: List<List<Pair<Double, Double>>> = listOf(
    listOf(-17.0 to 15.0, -17.0 to 22.0, -10.0 to 32.0, 10.0 to 37.0, 32.0 to 31.0, 35.0 to 30.0, 43.0 to 12.0, 51.0 to 11.0, 48.0 to 3.0, 41.0 to -2.0, 40.0 to -15.0, 35.0 to -25.0, 32.0 to -30.0, 20.0 to -35.0, 18.0 to -30.0, 15.0 to -20.0, 12.0 to -12.0, 13.0 to -5.0, 9.0 to 4.0, 2.0 to 6.0, -8.0 to 5.0, -15.0 to 10.0),
    listOf(-10.0 to 36.0, -9.0 to 43.0, -2.0 to 44.0, -4.0 to 48.0, 0.0 to 49.0, 5.0 to 53.0, 8.0 to 57.0, 10.0 to 59.0, 5.0 to 62.0, 15.0 to 68.0, 28.0 to 71.0, 40.0 to 68.0, 60.0 to 69.0, 70.0 to 73.0, 105.0 to 77.0, 140.0 to 73.0, 170.0 to 70.0, 179.0 to 66.0, 160.0 to 60.0, 155.0 to 51.0, 142.0 to 50.0, 135.0 to 35.0, 121.0 to 23.0, 110.0 to 20.0, 108.0 to 12.0, 105.0 to 1.0, 100.0 to 6.0, 98.0 to 16.0, 90.0 to 22.0, 80.0 to 8.0, 72.0 to 20.0, 65.0 to 25.0, 57.0 to 25.0, 50.0 to 29.0, 43.0 to 12.0, 36.0 to 30.0, 35.0 to 36.0, 26.0 to 40.0, 20.0 to 40.0, 15.0 to 38.0, 10.0 to 44.0, 3.0 to 43.0),
    listOf(-168.0 to 65.0, -140.0 to 70.0, -125.0 to 72.0, -95.0 to 80.0, -80.0 to 70.0, -65.0 to 60.0, -55.0 to 52.0, -65.0 to 45.0, -75.0 to 35.0, -81.0 to 25.0, -90.0 to 20.0, -97.0 to 16.0, -105.0 to 20.0, -110.0 to 30.0, -117.0 to 33.0, -124.0 to 40.0, -125.0 to 49.0, -135.0 to 58.0, -150.0 to 60.0, -165.0 to 55.0),
    listOf(-80.0 to 10.0, -75.0 to 12.0, -62.0 to 10.0, -50.0 to 0.0, -35.0 to -6.0, -40.0 to -20.0, -50.0 to -28.0, -58.0 to -38.0, -65.0 to -50.0, -72.0 to -54.0, -75.0 to -46.0, -74.0 to -30.0, -70.0 to -18.0, -78.0 to -5.0, -81.0 to 2.0),
    listOf(114.0 to -22.0, 122.0 to -17.0, 130.0 to -12.0, 136.0 to -12.0, 142.0 to -11.0, 146.0 to -18.0, 153.0 to -27.0, 149.0 to -37.0, 140.0 to -38.0, 131.0 to -32.0, 115.0 to -34.0),
    listOf(-52.0 to 60.0, -42.0 to 60.0, -22.0 to 70.0, -18.0 to 78.0, -25.0 to 83.0, -45.0 to 83.0, -60.0 to 77.0, -55.0 to 68.0),
    listOf(-6.0 to 50.0, -5.0 to 55.0, -3.0 to 58.0, 0.0 to 59.0, 2.0 to 53.0, 1.0 to 51.0),
    listOf(130.0 to 31.0, 132.0 to 34.0, 136.0 to 35.0, 140.0 to 36.0, 141.0 to 41.0, 145.0 to 44.0, 143.0 to 45.0, 140.0 to 40.0, 135.0 to 33.0),
    listOf(96.0 to 5.0, 104.0 to 1.0, 109.0 to -4.0, 106.0 to -6.0, 98.0 to 3.0),
    listOf(110.0 to -6.0, 120.0 to -8.0, 130.0 to -5.0, 136.0 to -4.0, 141.0 to -9.0, 132.0 to -10.0, 118.0 to -9.0),
    listOf(167.0 to -45.0, 172.0 to -41.0, 178.0 to -38.0, 174.0 to -37.0, 170.0 to -43.0)
)

private fun pointInPoly(lon: Double, lat: Double, poly: List<Pair<Double, Double>>): Boolean {
    var inside = false
    var j = poly.size - 1
    for (i in poly.indices) {
        val xi = poly[i].first; val yi = poly[i].second
        val xj = poly[j].first; val yj = poly[j].second
        val intersect = ((yi > lat) != (yj > lat)) && (lon < (xj - xi) * (lat - yi) / ((yj - yi).takeIf { abs(it) > 1e-9 } ?: 1e-9) + xi)
        if (intersect) inside = !inside
        j = i
    }
    return inside
}

private data class SphereDot(val lat: Double, val lon: Double)

/** ~30 fps for the idle drift: 33 ms expressed in withFrameNanos time units (nanoseconds). */
private const val IDLE_FRAME_NANOS = 33_000_000L

internal fun computeLandDotsForTest(): Int = LAND_DOTS.size

private val LAND_DOTS: List<SphereDot> by lazy {
    val out = ArrayList<SphereDot>(2600)
    // Deterministic Fibonacci lattice. Note: projectLatLon maps (lat, lon) to
    // x = cos(lat)*sin(lon), y = -sin(lat), z = cos(lat)*cos(lon).
    // For a lattice point (xx = cos(theta)*r, zz = sin(theta)*r), lon = atan2(xx, zz)
    // gives sin(lon)=xx/r and cos(lon)=zz/r — so dots and marker share ONE projection.
    val n = 14000
    val golden = Math.PI * (3.0 - sqrt(5.0))
    for (i in 0 until n) {
        val yy = 1.0 - (2.0 * i + 1.0) / n
        val r = sqrt(max(0.0, 1.0 - yy * yy))
        val theta = golden * i
        val xx = cos(theta) * r
        val zz = sin(theta) * r
        val lat = Math.toDegrees(asin(yy))
        var lon = Math.toDegrees(atan2(xx, zz))
        if (lon > 180.0) lon -= 360.0
        if (lon < -180.0) lon += 360.0
        if (LAND_POLYGONS.any { poly -> pointInPoly(lon, lat, poly) }) {
            out.add(SphereDot(lat, lon))
        }
    }
    out
}

internal data class Vec3(val x: Float, val y: Float, val z: Float)

internal fun projectLatLon(latDeg: Double, lonDeg: Double, yawDeg: Double, pitchDeg: Double): Vec3 {
    val lat = Math.toRadians(latDeg)
    val lon = Math.toRadians(lonDeg)
    // Initial position on sphere (x right, y down, z toward viewer)
    var x = (cos(lat) * sin(lon)).toFloat()
    var y = (-sin(lat)).toFloat()
    var z = (cos(lat) * cos(lon)).toFloat()
    // Rotate around Y axis by yaw
    val yr = Math.toRadians(yawDeg)
    val x1 = (x * cos(yr) + z * sin(yr)).toFloat()
    val z1 = (-x * sin(yr) + z * cos(yr)).toFloat()
    // Rotate around X axis by pitch
    val pr = Math.toRadians(pitchDeg)
    val y2 = (y * cos(pr) - z1 * sin(pr)).toFloat()
    val z2 = (y * sin(pr) + z1 * cos(pr)).toFloat()
    return Vec3(x1, y2, z2)
}

/**
 * "Whalepunk" (Dishonored-inspired) rotating occult cartograph globe:
 * brass astrolabe rings, oxidized copper/verdigris land stippling, runic tick ring, whale-oil amber glow,
 * live rotating city/country reticle and inertial drag-to-spin.
 */
@Composable
fun WhalepunkGlobe(
    latitude: Double,
    longitude: Double,
    markerLabel: String,
    modifier: Modifier = Modifier,
    accentColor: Color = Color(0xFF38C6B4),
    centerToken: Int = 0
) {
    // Yaw starts centered roughly on user's longitude; auto-drifts westward slowly.
    // All motion lives in state that is read only inside the Canvas draw lambda, so a frame costs a
    // redraw of the globe area - never a recomposition or relayout of the screen around it.
    var yaw by remember { mutableFloatStateOf((-longitude).toFloat()) }
    var pitch by remember { mutableFloatStateOf((-latitude).toFloat().coerceIn(-55f, 55f)) }
    var velocityYaw by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    val pulseState = remember { mutableFloatStateOf(0f) }
    val reduceMotion = rememberReduceMotion()
    // Bumped whenever a parked clock (Reduce Motion) should start again.
    var clockGeneration by remember { mutableIntStateOf(0) }
    LaunchedEffect(centerToken, latitude, longitude) {
        yaw = ((-longitude) % 360.0).toFloat()
        pitch = (-latitude).coerceIn(-55.0, 55.0).toFloat()
        velocityYaw = 0f
    }

    // The clock runs while the globe is moving: dragging and inertia use the display refresh rate,
    // the slow idle drift is capped at ~30 fps. When Reduce Motion is on the clock parks as soon as
    // dragging/inertia stop (a drag or turning Reduce Motion off restarts it via clockGeneration).
    LaunchedEffect(clockGeneration, reduceMotion.value) {
        if (isRobolectricRuntime()) return@LaunchedEffect
        var last = 0L
        var lastDraw = 0L
        while (isActive) {
            val now = withFrameNanos { it }
            if (last == 0L) { last = now; continue }
            val dt = (now - last).coerceIn(0L, 50_000_000L) / 1_000_000_000f
            last = now
            val interactive = dragging || abs(velocityYaw) > 0.02f
            if (!interactive && now - lastDraw < IDLE_FRAME_NANOS) continue
            if (reduceMotion.value && !interactive) break
            lastDraw = now
            pulseState.floatValue = (pulseState.floatValue + dt) % 1f
            if (!dragging) {
                if (interactive) {
                    yaw = ((yaw + velocityYaw * dt) % 360f + 360f) % 360f
                    velocityYaw *= exp(-3.2f * dt)
                } else {
                    yaw = ((yaw + 4.2f * dt) % 360f + 360f) % 360f
                }
            }
        }
    }

    val brass = Color(0xFFC9A05B)
    val darkBrass = Color(0xFF5C482B)
    val copper = Color(0xFF9E5F3A)
    val verdigris = Color(0xFF3A9B8C)
    val bgCore = Color(0xFF101820)

    Box(
        modifier = modifier.testTag("whalepunk_globe").pointerInput(Unit) {
            detectDragGestures(
                onDragStart = { dragging = true; velocityYaw = 0f; clockGeneration++ },
                onDragEnd = { dragging = false },
                onDragCancel = { dragging = false },
                onDrag = { change, dragAmount ->
                    change.consume()
                    yaw += dragAmount.x * 0.38f
                    pitch = (pitch - dragAmount.y * 0.28f).coerceIn(-60f, 60f)
                    velocityYaw = (dragAmount.x * 9.5f).coerceIn(-220f, 220f)
                }
            )
        }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val radius = min(size.width, size.height) * 0.335f
            val center = Offset(cx, cy)

            // Whale-oil ambient glow
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(accentColor.copy(alpha = 0.28f), copper.copy(alpha = 0.10f), Color.Transparent),
                    center = center, radius = radius * 1.65f
                ),
                radius = radius * 1.65f, center = center
            )

            // Outer brass astrolabe housing rings
            drawCircle(color = darkBrass, radius = radius * 1.34f, center = center, style = Stroke(width = 2.5f))
            drawCircle(color = brass.copy(alpha = 0.65f), radius = radius * 1.26f, center = center, style = Stroke(width = 1.2f))
            drawCircle(color = brass.copy(alpha = 0.35f), radius = radius * 1.10f, center = center, style = Stroke(width = 1f))

            // Runic degree ticks
            val tickRot = (-yaw * 0.12f)
            rotate(degrees = tickRot, pivot = center) {
                for (i in 0 until 72) {
                    val ang = Math.toRadians(i * 5.0)
                    val major = i % 6 == 0
                    val r1 = radius * (if (major) 1.15f else 1.20f)
                    val r2 = radius * 1.25f
                    drawLine(
                        color = if (major) brass else brass.copy(alpha = 0.5f),
                        start = Offset(cx + (cos(ang) * r1).toFloat(), cy + (sin(ang) * r1).toFloat()),
                        end = Offset(cx + (cos(ang) * r2).toFloat(), cy + (sin(ang) * r2).toFloat()),
                        strokeWidth = if (major) 2.2f else 1.2f
                    )
                }
            }

            // Tilted celestial rings (Whalepunk astrolabe)
            for (tilt in listOf(-24f, 18f, 58f)) {
                val path = Path()
                val steps = 96
                for (s in 0..steps) {
                    val a = (2 * Math.PI * s / steps)
                    val px = cos(a) * radius * 1.38
                    val py = sin(a) * radius * 0.34
                    val tr = Math.toRadians(tilt.toDouble())
                    val rx = (px * cos(tr) - py * sin(tr)).toFloat()
                    val ry = (px * sin(tr) + py * cos(tr)).toFloat()
                    if (s == 0) path.moveTo(cx + rx, cy + ry) else path.lineTo(cx + rx, cy + ry)
                }
                drawPath(path, color = brass.copy(alpha = 0.24f), style = Stroke(width = 1.3f))
            }

            // Sphere body (dark abyssal water with radial shading)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF1B2E35), bgCore, Color(0xFF05090D)),
                    center = Offset(cx - radius * 0.35f, cy - radius * 0.35f),
                    radius = radius * 1.35f
                ),
                radius = radius, center = center
            )

            // Back-hemisphere graticule (faint)
            for (latLine in listOf(-60.0, -30.0, 0.0, 30.0, 60.0)) {
                var prev: Vec3? = null
                for (lonLine in 0..360 step 5) {
                    val v = projectLatLon(latLine, lonLine.toDouble(), yaw.toDouble(), pitch.toDouble())
                    if (v.z < 0f) {
                        prev?.let {
                            if (it.z < 0f) drawLine(Color(0xFF244A4E).copy(alpha = 0.35f), Offset(cx + it.x * radius, cy + it.y * radius), Offset(cx + v.x * radius, cy + v.y * radius), 1f)
                        }
                    }
                    prev = v
                }
            }

            // Land stippling dots projected with EXACT same projection as IP marker & graticule
            for (d in LAND_DOTS) {
                val p3 = projectLatLon(d.lat, d.lon, yaw.toDouble(), pitch.toDouble())
                val px = cx + p3.x * radius
                val py = cy + p3.y * radius
                if (p3.z >= -0.05f) {
                    val alpha = (0.40f + 0.60f * p3.z.coerceIn(0f, 1f))
                    // Cyberpunk Dishonored: neon verdigris/cyan land on abyssal dark sphere with amber highlights
                    val col = if (p3.z > 0.72f) Color(0xFF4EE6C5).copy(alpha = alpha * 0.92f) else verdigris.copy(alpha = alpha * 0.88f)
                    val dotR = 1.0f + p3.z * 1.25f
                    drawCircle(color = col, radius = dotR, center = Offset(px, py))
                } else {
                    drawCircle(color = Color(0xFF244A4E).copy(alpha = 0.12f), radius = 0.8f, center = Offset(px, py))
                }
            }

            // Front-hemisphere graticule lines
            for (latLine in listOf(-60.0, -30.0, 0.0, 30.0, 60.0)) {
                var prev: Vec3? = null
                for (lonLine in 0..360 step 4) {
                    val v = projectLatLon(latLine, lonLine.toDouble(), yaw.toDouble(), pitch.toDouble())
                    if (v.z >= 0f) {
                        prev?.let {
                            if (it.z >= 0f) drawLine(Color(0xFF63B8A8).copy(alpha = 0.22f), Offset(cx + it.x * radius, cy + it.y * radius), Offset(cx + v.x * radius, cy + v.y * radius), 1.1f)
                        }
                        prev = v
                    } else prev = null
                }
            }
            for (lonLine in -180..150 step 30) {
                var prev: Vec3? = null
                for (latLine in -88..88 step 4) {
                    val v = projectLatLon(latLine.toDouble(), lonLine.toDouble(), yaw.toDouble(), pitch.toDouble())
                    if (v.z >= 0f) {
                        prev?.let {
                            if (it.z >= 0f) drawLine(Color(0xFF63B8A8).copy(alpha = 0.20f), Offset(cx + it.x * radius, cy + it.y * radius), Offset(cx + v.x * radius, cy + v.y * radius), 1f)
                        }
                        prev = v
                    } else prev = null
                }
            }

            // Brass meridian ring around limb
            drawCircle(color = brass.copy(alpha = 0.85f), radius = radius, center = center, style = Stroke(width = 2.2f))
            drawCircle(color = accentColor.copy(alpha = 0.35f), radius = radius - 3f, center = center, style = Stroke(width = 1f))

            // Target country/IP reticle
            val tv = projectLatLon(latitude, longitude, yaw.toDouble(), pitch.toDouble())
            if (tv.z > -0.08f) {
                val tx = cx + tv.x * radius
                val ty = cy + tv.y * radius
                val visAlpha = (tv.z + 0.2f).coerceIn(0.2f, 1f)
                val p = (pulseState.floatValue * 1.3f) % 1f
                drawCircle(color = Color(0xFFFF6A3D).copy(alpha = (1f - p) * 0.85f * visAlpha), radius = 8f + p * 30f, center = Offset(tx, ty), style = Stroke(width = 2f))
                drawCircle(color = Color(0xFFFFB347).copy(alpha = visAlpha), radius = 6.5f, center = Offset(tx, ty))
                drawCircle(color = Color.White, radius = 2.5f, center = Offset(tx, ty))
                drawLine(Color(0xFFFFB347).copy(alpha = visAlpha), Offset(tx - 16f, ty), Offset(tx - 6f, ty), 2f)
                drawLine(Color(0xFFFFB347).copy(alpha = visAlpha), Offset(tx + 6f, ty), Offset(tx + 16f, ty), 2f)
                drawLine(Color(0xFFFFB347).copy(alpha = visAlpha), Offset(tx, ty - 16f), Offset(tx, ty - 6f), 2f)
                drawLine(Color(0xFFFFB347).copy(alpha = visAlpha), Offset(tx, ty + 6f), Offset(tx, ty + 16f), 2f)
            }

            // Cyberpunk scan arc rotating on bezel
            val arcAngle = (pulseState.floatValue * 40f) % 360f
            rotate(degrees = arcAngle, pivot = center) {
                drawArc(
                    color = accentColor.copy(alpha = 0.65f),
                    startAngle = 0f, sweepAngle = 42f, useCenter = false,
                    topLeft = Offset(cx - radius * 1.06f, cy - radius * 1.06f),
                    size = androidx.compose.ui.geometry.Size(radius * 2.12f, radius * 2.12f),
                    style = Stroke(width = 3f)
                )
            }
        }
    }
}
