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

data class ExtendedColors(val success: Color, val warning: Color, val errorSoft: Color)
val LocalExtendedColors = staticCompositionLocalOf { ExtendedColors(AetherSuccess, AetherWarning, AetherError) }

@Composable
fun AetherTheme(themeMode: String = "DARK", content: @Composable () -> Unit) {
    val dark = when (themeMode.uppercase()) {
        "LIGHT" -> false
        "SYSTEM" -> isSystemInDarkTheme()
        else -> true
    }
    MaterialTheme(
        colorScheme = if (dark) DarkScheme else LightScheme,
        content = {
            CompositionLocalProvider(
                LocalExtendedColors provides ExtendedColors(AetherSuccess, AetherWarning, AetherError),
                content = content
            )
        }
    )
}
