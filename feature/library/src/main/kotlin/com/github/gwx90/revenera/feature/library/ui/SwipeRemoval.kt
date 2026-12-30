package com.github.gwx90.revenera.feature.library.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.LazyGridState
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
import androidx.compose.ui.draw.drawBehind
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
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
import kotlin.math.tanh
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val RemovalThreshold = 0.4f
private const val ReattachThreshold = 0.36f

internal val LocalSwipeNeighbors = staticCompositionLocalOf<SwipeNeighborState?> { null }

@Composable
fun ProvideSwipeNeighbors(grid: LazyGridState, enabled: Boolean = true, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val cap = with(LocalDensity.current) { 18.dp.toPx() }
    val spring = spatialSpec<Float>(MotionPace.FAST)
    val neighbors = if (enabled && !LocalReduceMotion.current) {
        remember(grid, cap, spring) { SwipeNeighborState(grid, scope, cap, spring) }
    } else null
    CompositionLocalProvider(LocalSwipeNeighbors provides neighbors, content = content)
}

/** One owner per grid. Indices are only compared within the same current layout snapshot. */
internal class SwipeNeighborState(
    private val grid: LazyGridState,
    private val scope: CoroutineScope,
    private val cap: Float,
    private val spring: FiniteAnimationSpec<Float>,
) {
    private var owner by mutableStateOf<String?>(null)
    private var pull by mutableFloatStateOf(0f)
    private var rebound: Job? = null

    fun translationFor(key: String): Float {
        val active = owner ?: return 0f
        if (active == key) return 0f
        val layout = grid.layoutInfo
        if (layout.maxSpan != 1) return 0f
        val items = layout.visibleItemsInfo
        val from = items.firstOrNull { it.key == active } ?: return 0f
        val to = items.firstOrNull { it.key == key } ?: return 0f
        return if (abs(from.index - to.index) == 1) pull else 0f
    }

    fun drag(key: String, dx: Float) {
        if (grid.layoutInfo.maxSpan != 1) return
        rebound?.cancel()
        rebound = null
        owner = key
        pull = cap * tanh(dx * 0.18f / cap)
    }

    // Only follow motion accepted by M3. A nested image strip owns its own scroll.
    suspend fun track(key: String, state: SwipeToDismissBoxState, width: Int, rtl: Boolean) {
        var detached = false
        snapshotFlow { if (state.dismissDirection == Settled) 0f else state.requireOffset() }
            .collect { dx ->
                when {
                    dx == 0f || abs(dx) >= width * RemovalThreshold -> {
                        release(key)
                        detached = dx != 0f
                    }
                    !detached || abs(dx) < width * ReattachThreshold -> {
                        detached = false
                        drag(key, if (rtl) -dx else dx)
                    }
                }
            }
    }

    fun release(key: String) {
        if (key != owner || rebound?.isActive == true) return
        rebound = scope.launch {
            animate(pull, 0f, animationSpec = spring) { value, _ -> pull = value }
            if (owner == key) owner = null
        }
    }

    fun clear(key: String) {
        if (key != owner) return
        rebound?.cancel()
        owner = null
        pull = 0f
    }
}

@Composable
fun SwipeRemoval(
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = MaterialTheme.shapes.medium,
    confirming: Boolean = false,
    itemKey: String? = null,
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
    val neighbors = LocalSwipeNeighbors.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val linked = if (neighbors != null && itemKey != null) {
        DisposableEffect(neighbors, itemKey) { onDispose { neighbors.clear(itemKey) } }
        Modifier.graphicsLayer { translationX = neighbors.translationFor(itemKey) }
    } else Modifier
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
        modifier = modifier.then(linked).clipToBounds().onSizeChanged { width = it.width }.semantics {
            customActions = listOf(CustomAccessibilityAction("删除") {
                released = false
                haptics.select()
                remove()
                true
            })
        }.pointerInput(state, neighbors, itemKey, rtl) {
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
                val tracking = if (neighbors != null && itemKey != null) {
                    scope.launch { neighbors.track(itemKey, state, width, rtl) }
                } else null
                try {
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        event.changes.singleOrNull()?.let { velocity.addPointerInputChange(it) }
                    } while (event.changes.any { it.pressed })
                } finally {
                    tracking?.cancel()
                    if (itemKey != null) neighbors?.release(itemKey)
                }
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
        }.drawBehind { drawRect(color) },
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
