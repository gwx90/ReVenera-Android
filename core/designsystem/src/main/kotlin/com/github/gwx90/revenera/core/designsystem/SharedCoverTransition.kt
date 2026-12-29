package com.github.gwx90.revenera.core.designsystem

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.SharedTransitionScope.SharedContentState
import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Shape
import java.util.Base64

val LocalSharedTransitionScope = staticCompositionLocalOf<SharedTransitionScope?> { null }
val LocalAnimatedVisibilityScope = compositionLocalOf<AnimatedVisibilityScope?> { null }

// Read when each new bounds target is created, after the dispatcher has notified NavHost.
val LocalPredictiveBack = staticCompositionLocalOf<() -> Boolean> { { false } }

/** Each origin identifies one shelf or section. Only count occurrences of the same book within it. */
fun sharedCoverKey(origin: String, sourceKey: String, comicId: String, occurrence: Int = 0): String {
    val encoder = Base64.getUrlEncoder().withoutPadding()
    fun segment(value: String) = encoder.encodeToString(value.toByteArray())
    return "${segment(origin)}:${segment(sourceKey)}:${segment(comicId)}:$occurrence"
}

/**
 * Put size and aspect ratio on the parent. Inside it use `sharedComicCover(key, shape).fillMaxSize()`
 * so the image follows the overlay's interpolated bounds, including between different aspect ratios.
 */
@Composable
fun Modifier.sharedComicCover(
    key: String,
    clipShape: Shape = RoundedCornerShape(ReVeneraRadii.DetailedComicCover),
): Modifier = sharedComicCover(rememberSharedCoverState(key), clipShape)

/** Share this instance with sibling decorations that need to observe the cover's actual match. */
@Composable
fun rememberSharedCoverState(key: String): SharedContentState? {
    if (key.isBlank() || LocalReduceMotion.current || LocalAnimatedVisibilityScope.current == null) return null
    return LocalSharedTransitionScope.current?.rememberSharedContentState(key)
}

@Composable
fun Modifier.sharedComicCover(
    state: SharedContentState?,
    clipShape: Shape = RoundedCornerShape(ReVeneraRadii.DetailedComicCover),
): Modifier = sharedTransition(state, clipShape, container = false)

@Composable
fun Modifier.sharedContainer(key: String, clipShape: Shape): Modifier =
    sharedTransition(rememberSharedCoverState(key), clipShape, container = true)

@Composable
private fun Modifier.sharedTransition(state: SharedContentState?, shape: Shape, container: Boolean): Modifier {
    if (state == null || LocalReduceMotion.current) return this
    val shared = LocalSharedTransitionScope.current ?: return this
    val visible = LocalAnimatedVisibilityScope.current ?: return this
    val spatial = pixelSpatialSpec(Rect.VisibilityThreshold)
    val isPredictiveBack = LocalPredictiveBack.current
    val bounds = BoundsTransform { _, _ ->
        // BoundsAnimation can retain this spec across a reversal. Choose once per target, not per frame.
        object : FiniteAnimationSpec<Rect> {
            override fun <V : AnimationVector> vectorize(converter: TwoWayConverter<Rect, V>) =
                (if (isPredictiveBack()) predictiveBackSpec<Rect>() else spatial).vectorize(converter)
        }
    }
    return with(shared) {
        val element = if (container) {
            val effects = effectsSpec<Float>()
            this@sharedTransition.sharedBounds(
                state, visible, enter = fadeIn(effects), exit = fadeOut(effects),
                boundsTransform = bounds, clipInOverlayDuringTransition = OverlayClip(shape),
            )
        } else {
            // HWUI can record the root overlay before dirty layers update clipPathInOverlay.
            // Clip inside the moving cover layer so a one-frame-old path cannot cut its corners.
            this@sharedTransition.sharedElement(
                state, visible, boundsTransform = bounds,
            )
        }
        // Parent clips do not follow the shared layer into the root overlay.
        element.clip(shape)
    }
}
