package com.github.gwx90.revenera.core.designsystem

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.github.gwx90.revenera.core.model.ThemeColorKey
import com.github.gwx90.revenera.core.model.ThemeMode

/** Resolves the manual fallback used when Monet is disabled or unavailable. */
fun resolveManualColor(color: ThemeColorKey, manualColor: ThemeColorKey): ThemeColorKey = when {
    !color.isSystem -> color
    !manualColor.isSystem -> manualColor
    else -> ThemeColorKey.PURPLE
}

/** Pure helper used by both the theme and system-bar synchronisation. */
fun isDarkTheme(themeMode: ThemeMode, systemIsDark: Boolean): Boolean = when (themeMode) {
    ThemeMode.SYSTEM -> systemIsDark
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

private object SilentHaptics : HapticFeedback {
    override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) = Unit
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ReVeneraTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    color: ThemeColorKey = ThemeColorKey.SYSTEM,
    manualColor: ThemeColorKey = ThemeColorKey.PURPLE,
    hapticFeedback: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val darkTheme = isDarkTheme(themeMode, isSystemInDarkTheme())
    val scheme = if (color.isSystem && !LocalInspectionMode.current) {
        // A wallpaper change may not recreate the activity.
        var resumeGeneration by remember { mutableIntStateOf(0) }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumeGeneration++ }
        remember(context, darkTheme, resumeGeneration) {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
    } else {
        val seed = resolveManualColor(color, manualColor)
        remember(seed, darkTheme) { manualColorScheme(seed, darkTheme) }
    }

    val reduceMotion = rememberSystemReduceMotion()
    val haptics = remember(context, hapticFeedback) {
        AndroidReVeneraHaptics(context) { hapticFeedback }
    }
    DisposableEffect(haptics) { onDispose { haptics.close() } }

    CompositionLocalProvider(
        LocalReduceMotion provides reduceMotion,
        LocalHapticFeedback provides if (hapticFeedback) LocalHapticFeedback.current else SilentHaptics,
        LocalReVeneraHaptics provides haptics,
    ) {
        MaterialExpressiveTheme(
            colorScheme = scheme,
            motionScheme = MotionScheme.expressive(),
            shapes = ReVeneraShapes,
            typography = ReVeneraTypography,
            content = content,
        )
    }
}
