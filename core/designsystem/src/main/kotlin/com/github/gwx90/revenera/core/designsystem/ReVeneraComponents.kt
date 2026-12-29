package com.github.gwx90.revenera.core.designsystem

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.height
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ReVeneraLoadingIndicator(
    modifier: Modifier = Modifier,
    progress: Float? = null,
    contained: Boolean = false,
) {
    val reduceMotion = LocalReduceMotion.current
    val stableProgress = progress?.coerceIn(0f, 1f)
        ?: if (reduceMotion) 0f else null
    if (contained) {
        if (stableProgress == null) {
            ContainedLoadingIndicator(modifier = modifier)
        } else {
            ContainedLoadingIndicator(
                progress = { stableProgress },
                modifier = modifier,
            )
        }
    } else if (stableProgress == null) {
        LoadingIndicator(modifier = modifier)
    } else {
        LoadingIndicator(
            progress = { stableProgress },
            modifier = modifier,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ReVeneraWavyProgressIndicator(
    progress: Float,
    modifier: Modifier = Modifier,
) {
    val stableProgress = progress.coerceIn(0f, 1f)
    val line = with(LocalDensity.current) { Stroke(3.5.dp.toPx(), cap = StrokeCap.Round) }
    LinearWavyProgressIndicator(
        progress = { stableProgress },
        modifier = modifier.height(10.dp),
        trackColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.22f),
        stroke = line,
        trackStroke = line,
        gapSize = 8.dp,
        stopSize = 2.dp,
        waveSpeed = if (LocalReduceMotion.current) 0.dp else 40.dp,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ReVeneraWavyProgressIndicator(modifier: Modifier = Modifier) {
    if (LocalReduceMotion.current) {
        ReVeneraWavyProgressIndicator(0f, modifier.clearAndSetSemantics {
            progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
        })
    } else {
        LinearWavyProgressIndicator(modifier = modifier.height(10.dp))
    }
}

/** Expressive spring feedback for buttons and navigation affordances. */
fun Modifier.pressFeedback(pressedScale: Float = 0.966f): Modifier = composed {
    val reduceMotion = LocalReduceMotion.current
    val scope = rememberCoroutineScope()
    val scale = remember(reduceMotion, pressedScale) { Animatable(1f) }
    val spec = spatialSpec<Float>(MotionPace.FAST)

    graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }.pointerInput(reduceMotion, pressedScale) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            scope.launch { scale.animateTo(pressedScale.coerceIn(0.5f, 1f), spec) }
            waitForUpOrCancellation()
            scope.launch { scale.animateTo(1f, spec) }
        }
    }
}
