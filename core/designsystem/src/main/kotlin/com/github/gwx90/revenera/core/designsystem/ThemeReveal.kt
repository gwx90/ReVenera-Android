package com.github.gwx90.revenera.core.designsystem

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.hypot

/** Root coordinates of the initiating tap. Keyboard and system changes use the centre. */
val LocalThemeRevealOrigin = staticCompositionLocalOf<(Offset) -> Unit> { {} }

internal fun revealRadius(origin: Offset, size: Size): Float =
    hypot(maxOf(origin.x, size.width - origin.x), maxOf(origin.y, size.height - origin.y))

internal class ThemeRevealState(initial: ColorScheme) {
    var displayed by mutableStateOf(initial)
        private set
    var frame by mutableStateOf<ImageBitmap?>(null)
        private set

    private var generation = 0
    private var target = initial

    private var recording by mutableStateOf<CompletableDeferred<Unit>?>(null)

    // Only the draw phase observes this request. The first change has no previous recording.
    suspend fun afterRecording(copy: suspend () -> ImageBitmap): ImageBitmap {
        val request = CompletableDeferred<Unit>()
        recording = request
        try {
            request.await()
            return copy()
        } finally {
            if (recording === request) recording = null
        }
    }

    fun recordIfRequested(record: () -> Unit): Boolean {
        val request = recording?.takeIf { it.isActive } ?: return false
        record()
        request.complete(Unit)
        return true
    }

    fun clear() {
        generation++
        recording?.cancel()
        recording = null
        displayed = target
        // A queued draw may still hold the bitmap. Drop our reference without recycling it.
        frame = null
    }

    suspend fun switch(
        next: ColorScheme,
        enabled: Boolean,
        capture: suspend () -> ImageBitmap,
        animate: suspend () -> Unit,
    ) {
        val request = ++generation
        recording?.cancel()
        recording = null
        target = next
        frame = null
        if (!enabled || next == displayed) {
            displayed = next
            return
        }
        val old = try {
            capture()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Surface loss during a resize must not prevent applying the new palette.
            null
        }
        currentCoroutineContext().ensureActive()
        if (request != generation) return
        Snapshot.withMutableSnapshot {
            displayed = next
            frame = old
        }
        if (old == null) return
        try {
            animate()
        } finally {
            if (request == generation) frame = null
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ThemeReveal(
    locked: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val palette = MaterialTheme.colorScheme
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val enabled = !locked && !LocalReduceMotion.current && lifecycle == Lifecycle.State.RESUMED
    val layer = if (enabled) rememberGraphicsLayer() else null
    val transition = remember(enabled) { ThemeRevealState(palette) }
    val displayed = if (enabled) transition.displayed else palette
    val progress = remember(palette) { Animatable(0f) }
    LifecycleResumeEffect(transition) {
        onPauseOrDispose { transition.clear() }
    }
    var tap by remember(enabled) { mutableStateOf<Pair<Offset, Long>?>(null) }
    var origin by remember { mutableStateOf(Offset.Unspecified) }
    val report = remember(enabled) {
        { point: Offset -> if (enabled) tap = point to SystemClock.uptimeMillis() }
    }

    val reveal = effectsSpec<Float>(MotionPace.SLOW)
    LaunchedEffect(palette, layer) {
        val point = tap?.takeIf { SystemClock.uptimeMillis() - it.second < 1000 }?.first
        tap = null
        transition.switch(
            next = palette,
            enabled = layer != null,
            capture = { transition.afterRecording { checkNotNull(layer).toImageBitmap() } },
        ) {
            origin = point ?: Offset.Unspecified
            progress.animateTo(1f, reveal)
        }
    }

    Box(modifier) {
        CompositionLocalProvider(LocalThemeRevealOrigin provides report) {
            Box(Modifier.drawWithContent {
                val captured = layer != null && transition.recordIfRequested {
                    layer.record { this@drawWithContent.drawContent() }
                    drawLayer(layer)
                }
                if (!captured) drawContent()
            }) {
                // Recorded layers can point at live child RenderNodes. Keep their colours
                // unchanged until the old pixels are independent of those nodes.
                MaterialExpressiveTheme(
                    colorScheme = displayed,
                    motionScheme = MaterialTheme.motionScheme,
                    shapes = MaterialTheme.shapes,
                    typography = MaterialTheme.typography,
                    content = content,
                )
            }
        }
        val aperture = remember { Path() }
        Canvas(Modifier.matchParentSize()) {
            if (!enabled) return@Canvas
            val image = transition.frame ?: return@Canvas
            if (image.width != size.width.toInt() || image.height != size.height.toInt()) return@Canvas
            val t = progress.value
            val focus = if (origin.isSpecified) origin else center
            val radius = revealRadius(focus, size) * t
            aperture.rewind()
            aperture.addOval(Rect(focus, radius))
            clipPath(aperture, ClipOp.Difference) { drawImage(image) }
            val half = 24.dp.toPx()
            val outer = radius + half
            val primary = displayed.primary
            val clear = primary.copy(alpha = 0f)
            val glow = Brush.radialGradient(
                (radius - half).coerceAtLeast(0f) / outer to clear,
                radius / outer to primary,
                1f to clear,
                center = focus,
                radius = outer,
            )
            drawCircle(glow, outer, focus, alpha = 0.14f * (1f - t * t))
        }
    }
}
