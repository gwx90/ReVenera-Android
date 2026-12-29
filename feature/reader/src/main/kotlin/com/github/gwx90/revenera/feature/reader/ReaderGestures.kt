package com.github.gwx90.revenera.feature.reader

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.github.gwx90.revenera.core.model.QuickCollectImageMode
import com.github.gwx90.revenera.core.model.ReaderMode
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** No frame-level state is read by composition. Telephoto owns its own tile transform. */
internal class ReaderMotion(private val mode: ReaderMode, private val onSelect: () -> Unit = {}) : NestedScrollConnection {
    var hit: ((Float, Float) -> Int?)? = null
    var retryPress = false
    private var signalled = false
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set
    var pull by mutableFloatStateOf(0f)
        private set

    fun transform(size: Size, focal: Offset, factor: Float, pan: Offset) {
        val next = (scale * factor).coerceIn(1f, mode.zoomLimit)
        val pivot = focal - Offset(size.width / 2, size.height / 2)
        val shift = (offset - pivot) * (next / scale) + pivot + pan
        val x = size.width * (next - 1) / 2
        val y = size.height * (next - 1) / 2
        offset = Offset(shift.x.coerceIn(-x, x), shift.y.coerceIn(-y, y))
        scale = next
        pull = 0f
    }

    suspend fun rebound() {
        val extra = scale - 1f
        val pan = offset
        animate(1f, 0f, animationSpec = spring(stiffness = 550f)) { value, _ ->
            scale = 1f + extra * value
            offset = pan * value
        }
    }

    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }

    private fun axis(value: Offset) = when {
        mode.vertical -> -value.y
        mode.rtl -> value.x
        else -> -value.x
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (axis(available) * pull < 0) pull = 0f
        return Offset.Zero
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (retryPress || source != NestedScrollSource.UserInput || scale != 1f) return Offset.Zero
        val distance = axis(available)
        if (distance == 0f) return Offset.Zero
        pull += distance
        if (ReaderStateMachine.pullStep(pull, mode) != 0) selectOnce()
        return if (mode.vertical) Offset(0f, available.y) else Offset(available.x, 0f)
    }

    // Diagonal swipes can reach both the chapter edge and the quick-collect threshold.
    fun selectOnce() {
        if (signalled) return
        signalled = true
        onSelect()
    }

    fun release(): Int {
        val step = ReaderStateMachine.pullStep(pull, mode)
        pull = 0f
        signalled = false
        return step
    }
}

/** Use the vertical wheel along the reading axis, leaving Ctrl+wheel to zoom. */
internal fun Modifier.readerWheel(speed: Float, scroll: (Float) -> Unit) = pointerInput(speed) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.type != PointerEventType.Scroll || event.keyboardModifiers.isCtrlPressed) continue
            val wheel = event.changes.first()
            val dy = wheel.scrollDelta.y
            if (dy != 0f && !wheel.isConsumed) {
                scroll(dy * 64.dp.toPx() * speed)
                wheel.consume()
            }
        }
    }
}

internal fun Modifier.readerGestures(
    config: ReaderConfig,
    native: Boolean,
    motion: ReaderMotion,
    tap: (Int) -> Unit,
    cross: (Int) -> Unit,
    collect: (Float, Float) -> Unit,
    longPress: () -> Unit,
) = pointerInput(config, native, motion) {
    coroutineScope {
        val scope = this
        var pending: Job? = null
        var rebound: Job? = null
        var lastTap = Offset.Zero
        awaitEachGesture {
            val pass = PointerEventPass.Initial
            val down = awaitFirstDown(requireUnconsumed = false, pass = pass)
            if (rebound?.isActive == true) {
                rebound?.cancel()
                motion.reset()
            }
            val viewport = size.toSize()
            val center = Offset(viewport.width / 2, viewport.height / 2)
            val slop = viewConfiguration.touchSlop
            var moved = false
            var held = false
            var remaining = ReaderStateMachine.HOLD_MS
            var previous = down.position
            var multi = false
            try {
                // Telephoto also consumes taps. Only the retry button owns the entire gesture.
                if (!native) {
                    awaitPointerEvent(PointerEventPass.Main)
                    if (motion.retryPress) {
                        while (currentEvent.changes.any { it.pressed }) awaitPointerEvent()
                        return@awaitEachGesture
                    }
                }
                while (true) {
                    val event = if (config.longPress && !held && !moved && motion.scale == 1f) {
                        withTimeoutOrNull(remaining.coerceAtLeast(1L)) { awaitPointerEvent(pass) }
                    } else {
                        awaitPointerEvent(pass)
                    }
                    if (event == null) {
                        held = true
                        pending?.cancel()
                        motion.transform(viewport, if (config.zoomCenter) center else previous,
                            ReaderStateMachine.ZOOM, Offset.Zero)
                        longPress()
                        continue
                    }
                    val pointer = event.changes.first()
                    // Compose delivers cancellation as a consumed up in the initial pass.
                    if (!pointer.pressed && pointer.isConsumed) return@awaitEachGesture
                    remaining = ReaderStateMachine.HOLD_MS - (pointer.uptimeMillis - down.uptimeMillis)
                    multi = multi || event.changes.size > 1
                    moved = moved || multi || (pointer.position - down.position).getDistance() > slop
                    if (held) {
                        motion.transform(viewport, center, 1f, pointer.position - previous)
                        event.changes.forEach { it.consume() }
                    } else if (native && (multi || motion.scale > 1f)) {
                        val focus = event.calculateCentroid().takeUnless { it == Offset.Unspecified } ?: center
                        motion.transform(viewport, focus, event.calculateZoom(), event.calculatePan())
                        event.changes.forEach { it.consume() }
                    }
                    previous = pointer.position
                    if (event.changes.none { it.pressed }) break
                }
                val delta = previous - down.position
                val side = abs(if (config.mode.vertical) delta.x else delta.y)
                val along = abs(if (config.mode.vertical) delta.y else delta.x)
                if (config.quickCollect == QuickCollectImageMode.SWIPE && !held && !multi &&
                    side > 150f && side > along && motion.scale == 1f) {
                    pending?.cancel()
                    collect(down.position.x / viewport.width, down.position.y / viewport.height)
                    return@awaitEachGesture
                }
                val step = motion.release()
                if (step != 0 && !held && !multi) {
                    cross(step)
                } else if (!moved && !held) {
                    // The initial pass also sees taps on AndroidView. Let Telephoto handle its double tap.
                    val double = pending?.isActive == true && (previous - lastTap).getDistance() < slop * 3
                    if (double) {
                        pending?.cancel()
                        if (config.quickCollect == QuickCollectImageMode.DOUBLE_TAP) {
                            collect(previous.x / viewport.width, previous.y / viewport.height)
                        } else if (native && config.doubleTap) {
                            if (motion.scale > 1f) motion.reset()
                            else motion.transform(viewport, previous, ReaderStateMachine.ZOOM, Offset.Zero)
                        }
                    } else {
                        lastTap = previous
                        val action = if (config.tap) ReaderStateMachine.tap(
                            config.mode, previous.x / viewport.width, previous.y / viewport.height, config.reverse,
                        ) else 0
                        pending = scope.launch {
                            if (config.doubleTap || config.quickCollect == QuickCollectImageMode.DOUBLE_TAP) {
                                delay(viewConfiguration.doubleTapTimeoutMillis)
                            }
                            tap(action)
                        }
                    }
                }
            } finally {
                motion.retryPress = false
                if (held) rebound = scope.launch { motion.rebound() }
                motion.release()
            }
        }
    }
}.graphicsLayer {
    scaleX = motion.scale
    scaleY = motion.scale
    translationX = motion.offset.x
    translationY = motion.offset.y
}

@Composable
internal fun PullIndicator(motion: ReaderMotion, mode: ReaderMode) {
    val colors = MaterialTheme.colorScheme
    Canvas(Modifier.fillMaxSize()) {
        val pull = motion.pull
        if (pull == 0f) return@Canvas
        val progress = (abs(pull) / ReaderStateMachine.PULL_PX).coerceAtMost(1f)
        val trailing = (pull > 0f) xor mode.rtl
        val distance = (14 + progress * 52).dp.toPx()
        val length = 72.dp.toPx()
        val thickness = 12.dp.toPx()
        val capsule = if (mode.vertical) Size(length, thickness) else Size(thickness, length)
        val location = if (mode.vertical) {
            Offset(center.x, if (trailing) size.height - distance else distance)
        } else {
            Offset(if (trailing) size.width - distance else distance, center.y)
        }
        val radius = CornerRadius(thickness / 2)
        val start = location - Offset(capsule.width / 2, capsule.height / 2)
        drawRoundRect(colors.surfaceContainerHighest, start, capsule, radius)
        val fill = if (mode.vertical) capsule.copy(width = length * progress) else capsule.copy(height = length * progress)
        drawRoundRect(colors.primary, start, fill, radius)
    }
}
