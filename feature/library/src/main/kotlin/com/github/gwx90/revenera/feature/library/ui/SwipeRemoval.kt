package com.github.gwx90.revenera.feature.library.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.SwipeToDismissBoxValue.Settled
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.LocalReduceMotion
import com.github.gwx90.revenera.core.designsystem.MotionPace
import com.github.gwx90.revenera.core.designsystem.effectsSpec
import com.github.gwx90.revenera.core.designsystem.spatialSpec
import kotlin.math.abs
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val RemovalThreshold = 0.4f

@Composable
fun SwipeRemoval(
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = MaterialTheme.shapes.medium,
    confirming: Boolean = false,
    content: @Composable () -> Unit,
) {
    if (!enabled) {
        Box(modifier) { content() }
        return
    }

    // A restored dismiss anchor must never replay a deletion after recreation or undo.
    val state = remember { SwipeToDismissBoxState(Settled) { it * RemovalThreshold } }
    val remove by rememberUpdatedState(onRemove)
    val haptics = LocalReVeneraHaptics.current
    val reduced by rememberUpdatedState(LocalReduceMotion.current)
    val scope = rememberCoroutineScope()
    var width by remember { mutableIntStateOf(0) }
    val crossed by remember {
        derivedStateOf {
            width > 0 && state.dismissDirection != Settled && abs(state.requireOffset()) >= width * RemovalThreshold
        }
    }
    var tickPending by remember { mutableStateOf(false) }
    LaunchedEffect(crossed) {
        if (crossed && tickPending) {
            tickPending = false
            haptics.select()
        }
    }
    var released by remember { mutableStateOf(false) }
    var resetPending by remember { mutableStateOf(false) }
    val onDismiss: (SwipeToDismissBoxValue) -> Unit = remember(state) {
        {
            if (released) {
                released = false
                remove()
            }
            resetPending = true
        }
    }
    // Usually the item leaves the list. A shelf confirmation can instead be cancelled.
    LaunchedEffect(resetPending, confirming) {
        if (resetPending && !confirming) {
            if (reduced) state.snapTo(Settled) else state.reset()
            resetPending = false
        }
    }

    SwipeToDismissBox(
        state = state,
        onDismiss = onDismiss,
        modifier = modifier.clipToBounds().onSizeChanged { width = it.width }.semantics {
            customActions = listOf(CustomAccessibilityAction("删除") {
                released = false
                haptics.select()
                remove()
                true
            })
        }.pointerInput(state) {
            // Observe only. M3 owns drag, scroll arbitration, RTL and fling. Compose synthesizes
            // a consumed up on cancellation; Foundation can still settle it at the far anchor.
            var settle: Job? = null
            val velocity = VelocityTracker()
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                settle?.cancel()
                released = false
                tickPending = !crossed
                velocity.resetTracking()
                velocity.addPointerInputChange(down)
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.singleOrNull()?.let { velocity.addPointerInputChange(it) }
                } while (event.changes.any { it.pressed })
                val direction = state.dismissDirection
                if (direction == Settled) return@awaitEachGesture
                // A tap on a returning row must not commit its previous, cancelled drag.
                val up = currentEvent.changes.firstOrNull { it.id == down.id && it.changedToUp() }
                val dx = if (up == null) 0f else up.position.x - down.position.x
                released = abs(dx) > viewConfiguration.touchSlop
                // Foundation 1.12 picks the nearest anchor at zero velocity, bypassing the
                // positional threshold. Honor a held 40% drag without overriding a fling.
                val speed = velocity.calculateVelocity().x
                if (!released || crossed && (speed == 0f || reduced && speed * dx > 0f)) {
                    settle = scope.launch {
                        withFrameNanos { }
                        when {
                            reduced -> state.snapTo(if (released) direction else Settled)
                            released -> state.dismiss(direction)
                            else -> state.reset()
                        }
                    }
                }
            }
        },
        backgroundContent = { RemovalBackground(state, shape, crossed) },
    ) { content() }
}

@Composable
private fun RemovalBackground(state: SwipeToDismissBoxState, shape: Shape, crossed: Boolean) {
    val colors = MaterialTheme.colorScheme
    val color by animateColorAsState(if (crossed) colors.error else colors.errorContainer, effectsSpec(MotionPace.FAST))
    val scale by animateFloatAsState(
        if (crossed) 28f / 24f else 1f,
        spatialSpec(MotionPace.FAST),
    )
    val direction by remember(state) { derivedStateOf { state.dismissDirection } }
    Box(
        Modifier.fillMaxSize().clip(shape).drawWithContent {
            // The foreground can be transparent between the cover and its title.
            if (state.dismissDirection == Settled) return@drawWithContent
            val dx = state.requireOffset() * if (layoutDirection == LayoutDirection.Rtl) -1f else 1f
            if (dx > 0) clipRect(right = dx) { this@drawWithContent.drawContent() }
            if (dx < 0) clipRect(left = size.width + dx) { this@drawWithContent.drawContent() }
        }.background(color),
        contentAlignment = if (direction == SwipeToDismissBoxValue.StartToEnd) Alignment.CenterStart else Alignment.CenterEnd,
    ) {
        Icon(
            Icons.Filled.Delete, contentDescription = null,
            modifier = Modifier.padding(horizontal = 20.dp).size(24.dp).graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
            tint = if (crossed) colors.onError else colors.onErrorContainer,
        )
    }
}
