package com.github.gwx90.revenera.core.designsystem

import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable

enum class MotionPace { FAST, DEFAULT, SLOW }

@Composable
fun <T> spatialSpec(pace: MotionPace = MotionPace.DEFAULT): FiniteAnimationSpec<T> {
    if (LocalReduceMotion.current) return snap()
    val scheme = MaterialTheme.motionScheme
    return when (pace) {
        MotionPace.FAST -> scheme.fastSpatialSpec()
        MotionPace.DEFAULT -> scheme.defaultSpatialSpec()
        MotionPace.SLOW -> scheme.slowSpatialSpec()
    }
}

@Composable
fun <T> effectsSpec(pace: MotionPace = MotionPace.DEFAULT): FiniteAnimationSpec<T> {
    if (LocalReduceMotion.current) return snap()
    val scheme = MaterialTheme.motionScheme
    return when (pace) {
        MotionPace.FAST -> scheme.fastEffectsSpec()
        MotionPace.DEFAULT -> scheme.defaultEffectsSpec()
        MotionPace.SLOW -> scheme.slowEffectsSpec()
    }
}

// Material's generic spring waits for 0.01 units. Bounds and offsets settle at pixel precision.
@Composable
fun <T> pixelSpatialSpec(threshold: T): FiniteAnimationSpec<T> = when (val spec = spatialSpec<T>()) {
    is SpringSpec -> spring(spec.dampingRatio, spec.stiffness, threshold)
    else -> spec
}

// NavHost seeks by fraction of the longest child. Every seekable track needs the same clock.
fun <T> predictiveBackSpec() = tween<T>(durationMillis = 300, easing = LinearEasing)
