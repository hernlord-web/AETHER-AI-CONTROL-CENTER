package com.aether.controlcenter.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

val AetherBackground = Color(0xFF101216)
val AetherSurface = Color(0xFF191D24)
val AetherSurface2 = Color(0xFF222833)
val AetherPrimary = Color(0xFF19C6B3)
val AetherSecondary = Color(0xFF5599FF)
val AetherSuccess = Color(0xFF38C98B)
val AetherWarning = Color(0xFFF2A65A)
val AetherError = Color(0xFFE46C75)
val AetherText = Color(0xFFF1F3F5)
val AetherMuted = Color(0xFFA0A7B2)

private val DarkScheme = darkColorScheme(
    primary = AetherPrimary,
    onPrimary = Color(0xFF04201D),
    primaryContainer = Color(0xFF0E3B36),
    onPrimaryContainer = Color(0xFFB9F5EC),
    secondary = AetherSecondary,
    onSecondary = Color(0xFF071A36),
    secondaryContainer = Color(0xFF1A3156),
    onSecondaryContainer = Color(0xFFD6E5FF),
    background = AetherBackground,
    onBackground = AetherText,
    surface = AetherSurface,
    onSurface = AetherText,
    surfaceVariant = AetherSurface2,
    onSurfaceVariant = AetherMuted,
    error = AetherError,
    onError = Color(0xFF2B090D),
    outline = Color(0xFF313947)
)

private val LightScheme = lightColorScheme(
    primary = Color(0xFF00897B),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCFF4EE),
    onPrimaryContainer = Color(0xFF003D37),
    secondary = Color(0xFF2568D8),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD9E6FF),
    onSecondaryContainer = Color(0xFF0A2352),
    background = Color(0xFFF4F6FA),
    onBackground = Color(0xFF14181E),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF14181E),
    surfaceVariant = Color(0xFFE9EDF4),
    onSurfaceVariant = Color(0xFF4A5260),
    error = Color(0xFFC62838),
    onError = Color.White,
    outline = Color(0xFFD0D6E0)
)


data class AetherThemePreset(
    val key: String,
    val label: String,
    val mode: String = "DARK",
    val accentHex: String,
    val glassStyle: String = "JELLY",
    val bgHex: Long,
    val surfaceHex: Long,
    val surface2Hex: Long,
    val secondaryHex: Long
)

object ThemePalettes {
    val presets = listOf(
        AetherThemePreset("JELLY_DEFAULT", "Jelly Cyber", "DARK", "19C6B3", "JELLY", 0xFF0D1218, 0xFF18222D, 0xFF22303E, 0xFF6EA8FF),
        AetherThemePreset("WHALEPUNK", "Dishonored Whalepunk", "DARK", "C9A05B", "JELLY", 0xFF0B1116, 0xFF172028, 0xFF222E38, 0xFF4EE6C5),
        AetherThemePreset("CYBERPUNK", "Cyberpunk 2077 Neon", "DARK", "FCEE0A", "CYBER", 0xFF0B0B14, 0xFF171829, 0xFF23253D, 0xFF00F0FF),
        AetherThemePreset("NEON_MAGENTA", "Synthwave Miami", "DARK", "FF2E93", "JELLY", 0xFF140A20, 0xFF221033, 0xFF311847, 0xFF00E5FF),
        AetherThemePreset("VIOLET", "Midnight Violet", "DARK", "A78BFA", "JELLY", 0xFF100D1A, 0xFF1B1630, 0xFF282044, 0xFF60A5FA),
        AetherThemePreset("JELLY_CANDY", "Jelly Candy", "DARK", "FF5E9E", "JELLY", 0xFF1C0E1B, 0xFF2E192C, 0xFF402540, 0xFF5CE1E6),
        AetherThemePreset("OCEAN", "Ocean Glass", "DARK", "38BDF8", "CLEAR", 0xFF071420, 0xFF0F2538, 0xFF18344C, 0xFF34D399),
        AetherThemePreset("MATRIX", "Matrix Emerald", "DARK", "00E676", "CYBER", 0xFF050D08, 0xFF0C1A10, 0xFF142B1B, 0xFF84CC16),
        AetherThemePreset("SUNSET", "Sunset Amber", "DARK", "FB923C", "JELLY", 0xFF1A0F0A, 0xFF2C1A11, 0xFF3E2618, 0xFFF43F5E),
        AetherThemePreset("SAKURA", "Sakura Rose", "DARK", "F472B6", "JELLY", 0xFF1B1018, 0xFF2D1B28, 0xFF3E2638, 0xFFA78BFA),
        AetherThemePreset("CRIMSON", "Crimson Noir", "DARK", "EF4444", "FROSTED", 0xFF14090B, 0xFF251215, 0xFF361B1F, 0xFFF97316),
        AetherThemePreset("GOLD", "Royal Obsidian Gold", "DARK", "EAB308", "FROSTED", 0xFF111110, 0xFF1E1D19, 0xFF2D2B25, 0xFFCBD5E1),
        AetherThemePreset("OLED", "Pure OLED Black", "DARK", "22D3EE", "CLEAR", 0xFF000000, 0xFF0A0A0A, 0xFF151515, 0xFF94A3B8),
        AetherThemePreset("FOREST", "Bioluminescent Forest", "DARK", "34D399", "JELLY", 0xFF08140F, 0xFF10261C, 0xFF193A2B, 0xFFA3E635),
        AetherThemePreset("ARCTIC", "Arctic Frost (Light)", "LIGHT", "0284C7", "FROSTED", 0xFFEFF6FF, 0xFFFFFFFF, 0xFFDBEAFE, 0xFF6366F1),
        AetherThemePreset("PEACH_LIGHT", "Peach Daybreak (Light)", "LIGHT", "EA580C", "JELLY", 0xFFFFF7ED, 0xFFFFFFFF, 0xFFFFEDD5, 0xFFDB2777)
    )
    fun byKey(k: String?): AetherThemePreset? = presets.firstOrNull { it.key == k }
}

data class ExtendedColors(val success: Color, val warning: Color, val errorSoft: Color)
val LocalExtendedColors = staticCompositionLocalOf { ExtendedColors(AetherSuccess, AetherWarning, AetherError) }

fun parseAccentColor(hex: String?): Color? {
    val clean = hex?.trim()?.removePrefix("#") ?: return null
    if (!clean.matches(Regex("^[0-9A-Fa-f]{6}$"))) return null
    return Color(0xFF000000L or clean.toLong(16))
}

private fun mixColors(fg: Color, bg: Color, ratio: Float): Color = Color(
    red = bg.red * (1f - ratio) + fg.red * ratio,
    green = bg.green * (1f - ratio) + fg.green * ratio,
    blue = bg.blue * (1f - ratio) + fg.blue * ratio,
    alpha = 1f
)

@Composable
fun AetherTheme(themeMode: String = "DARK", accentColorHex: String = "19C6B3", fontScale: Float = 1f, liquidGlass: Boolean = true, glassStyle: String = "JELLY", paletteKey: String = "JELLY_DEFAULT", content: @Composable () -> Unit) {
    val preset = ThemePalettes.byKey(paletteKey)
    val effectiveMode = preset?.mode ?: themeMode
    val effectiveAccent = preset?.accentHex ?: accentColorHex
    val effectiveGlass = if (glassStyle == "CYBER" && preset != null && preset.key == "JELLY_DEFAULT") "JELLY" else (preset?.glassStyle ?: glassStyle)
    val dark = when (effectiveMode.uppercase()) {
        "LIGHT" -> false
        "SYSTEM" -> isSystemInDarkTheme()
        else -> true
    }
    val accent = parseAccentColor(effectiveAccent) ?: AetherPrimary
    val presetBg = preset?.let { Color(it.bgHex) }
    val presetSurface = preset?.let { Color(it.surfaceHex) }
    val presetSurface2 = preset?.let { Color(it.surface2Hex) }
    val presetSecondary = preset?.let { Color(it.secondaryHex) }
    val scheme = if (dark) {
        val onAcc = if (accent.red * 0.299f + accent.green * 0.587f + accent.blue * 0.114f > 0.62f) Color(0xFF061C19) else Color.White
        DarkScheme.copy(
            primary = accent, onPrimary = onAcc,
            secondary = presetSecondary ?: AetherSecondary,
            primaryContainer = mixColors(accent, presetSurface ?: AetherSurface, 0.30f), onPrimaryContainer = accent,
            background = presetBg ?: AetherBackground,
            surface = presetSurface ?: AetherSurface,
            surfaceVariant = presetSurface2 ?: AetherSurface2
        )
    } else {
        val lBg = presetBg ?: Color(0xFFF4F6FA)
        val lSurf = presetSurface ?: Color.White
        DarkScheme.copy(
            primary = accent, onPrimary = Color.White,
            secondary = presetSecondary ?: Color(0xFF2568D8),
            primaryContainer = mixColors(accent, lSurf, 0.22f), onPrimaryContainer = Color(0xFF101216),
            background = lBg, onBackground = Color(0xFF14181E),
            surface = lSurf, onSurface = Color(0xFF14181E),
            surfaceVariant = presetSurface2 ?: Color(0xFFE9EDF4), onSurfaceVariant = Color(0xFF4A5260),
            outline = Color(0xFFD0D6E0)
        )
    }
    val baseDensity = androidx.compose.ui.platform.LocalDensity.current
    MaterialTheme(
        colorScheme = scheme,
        content = {
            CompositionLocalProvider(
                LocalExtendedColors provides ExtendedColors(AetherSuccess, AetherWarning, AetherError),
                LocalLiquidGlass provides LiquidGlassConfig(liquidGlass, effectiveGlass, accent),
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(baseDensity.density, fontScale.coerceIn(0.8f, 1.4f)),
                content = content
            )
        }
    )
}
