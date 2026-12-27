package com.aether.controlcenter.ui.theme

import android.content.Context
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/** Global setting holding the user's animation speed (Developer options -> Animator duration scale). */
private const val ANIMATOR_DURATION_SCALE_SETTING = "animator_duration_scale"

/**
 * System "Remove animations" / Reduce motion state as Compose state.
 *
 * Android exposes this as the animator duration scale being 0: the Android 13+ Accessibility
 * toggle and the Developer options "Animator duration scale = Off" both write it. When it is 0
 * (or the global animations are disabled), purely decorative infinite motion (globe drift,
 * aurora backdrop) is parked so the app stays still and stops waking the GPU.
 */
@Composable
fun rememberReduceMotion(): State<Boolean> {
    val context = LocalContext.current
    val state = remember(context) { mutableStateOf(readReduceMotion(context)) }
    return state
}

fun readReduceMotion(context: Context): Boolean = runCatching {
    val resolver = context.contentResolver
    val animatorScale = Settings.Global.getFloat(resolver, ANIMATOR_DURATION_SCALE_SETTING, 1f)
    val animationsOff = Settings.Global.getInt(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1) == 0
    animatorScale == 0f || animationsOff
}.getOrDefault(false)

