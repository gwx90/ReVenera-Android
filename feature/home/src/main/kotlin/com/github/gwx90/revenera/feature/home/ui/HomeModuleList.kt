package com.github.gwx90.revenera.feature.home.ui

import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.github.gwx90.revenera.core.designsystem.LibraryEntry
import com.github.gwx90.revenera.core.designsystem.LocalFloatingDockInset
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.pixelSpatialSpec
import com.github.gwx90.revenera.core.designsystem.spatialSpec
import kotlin.math.roundToInt

// LazyColumn uses spacing when scrolling and calls arrange only when all items fit.
// Its content padding already reserves the two outer 12 dp gaps.
private object DashboardGaps : Arrangement.Vertical {
    override val spacing = 12.dp

    override fun Density.arrange(totalSize: Int, sizes: IntArray, outPositions: IntArray) {
        val base = spacing.roundToPx()
        val spare = (totalSize - sizes.sum() - base * (sizes.size - 1)).coerceAtLeast(0)
        val extra = if (sizes.size > 1) spare.toFloat() / (sizes.size + 1) else 0f
        var top = 0
        for (i in sizes.indices) {
            outPositions[i] = top + (extra * (i + 1)).roundToInt()
            top += sizes[i] + base
        }
    }
}

@Composable
internal fun HomeModuleList(
    modules: List<HomeModule>,
    host: HomeModuleHost,
    editor: HomeLayoutEditor,
    phase: EditPhase,
    begin: () -> Unit,
    margin: Dp,
    modifier: Modifier = Modifier,
) {
    val list = rememberLazyListState()
    val haptics = LocalReVeneraHaptics.current
    val drag = remember(list, editor) { ModuleDrag(list, editor) }
    val dockInset = LocalFloatingDockInset.current
    val dockPx = with(LocalDensity.current) { dockInset.toPx() }
    val edge = with(LocalDensity.current) { 64.dp.toPx() }
    val canEdit = phase == EditPhase.EDITING
    LaunchedEffect(drag.id, canEdit, edge, dockPx) {
        if (drag.id != null && canEdit) drag.autoScroll(edge, dockPx)
    }
    val enter = rememberUpdatedState(begin)
    val blank = if (host.editing) Modifier else Modifier.pointerInput(list, margin) {
        awaitEachGesture {
            val down = awaitFirstDown()
            val info = list.layoutInfo
            val y = down.position.y + info.viewportStartOffset
            if (down.position.x in margin.toPx()..(size.width - margin.toPx()) &&
                info.visibleItemsInfo.any { y >= it.offset && y < it.offset + it.size }
            ) return@awaitEachGesture
            if (awaitLongPressOrCancellation(down.id) != null) {
                haptics.longPress()
                enter.value()
            }
        }
    }
    val placement = pixelSpatialSpec(IntOffset.VisibilityThreshold)
    val scale = animateFloatAsState(if (host.editing) .97f else 1f, spatialSpec(), label = "Home edit")
    LazyColumn(
        modifier.then(blank), state = list,
        contentPadding = PaddingValues(
            start = margin, end = margin, top = DashboardGaps.spacing, bottom = DashboardGaps.spacing + dockInset,
        ),
        verticalArrangement = DashboardGaps,
    ) {
        if (!host.editing && ShortcutsModule !in modules) item {
            ShelfMenu(host)
        }
        if (modules.isEmpty()) item {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (host.editing) Text("没有可见模块，请从底栏添加模块或恢复默认。", Modifier.padding(16.dp))
                else Button(onClick = begin) { Text("自定义首页") }
            }
        }
        itemsIndexed(modules, key = { _, module -> module.descriptor.id }) { index, module ->
            val id = module.descriptor.id
            val dragging = drag.id == id
            val motion = when {
                dragging -> Modifier.zIndex(1f).graphicsLayer { translationY = drag.translation(id) }
                host.editing -> Modifier.animateItem(null, placement, null)
                else -> Modifier
            }
            val frame = if (host.editing) {
                val shape = RoundedCornerShape(28.dp)
                Modifier.background(MaterialTheme.colorScheme.surfaceContainer, shape)
                    .border(if (dragging) 2.dp else 1.dp,
                        if (dragging) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, shape)
                    .padding(4.dp)
            } else Modifier
            Column(motion.fillMaxWidth().testTag("home.module.$id")
                .graphicsLayer { scaleX = scale.value; scaleY = scale.value }.then(frame)) {
                if (host.editing) {
                    ModuleTools(module.descriptor, canEdit, drag, editor,
                        above = modules.getOrNull(index - 1)?.descriptor?.id,
                        below = modules.getOrNull(index + 1)?.descriptor?.id)
                }
                val guard = if (host.editing) Modifier.clearAndSetSemantics {}.focusProperties { canFocus = false }
                    else Modifier
                Box(guard) {
                    module.Content(host, Modifier.fillMaxWidth())
                    // Exclude underlying buttons from hit testing without consuming vertical list scroll.
                    if (host.editing) Box(Modifier.matchParentSize().pointerInput(Unit) {})
                }
            }
        }
    }
}

// The launcher belongs to the host. Opening it must not start any hidden count subscriptions.
@Composable
private fun ShelfMenu(host: HomeModuleHost) {
    var expanded by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        Box {
            FilledTonalButton(onClick = { expanded = true }) {
                Text("书库")
                Icon(Icons.Default.ArrowDropDown, contentDescription = null)
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                for (entry in LibraryEntry.entries) {
                    val name = when (entry) {
                        LibraryEntry.LOCAL -> "本地漫画"
                        LibraryEntry.HISTORY -> "阅读历史"
                        LibraryEntry.FOLLOW -> "追更"
                        LibraryEntry.IMAGES -> "图片收藏"
                    }
                    DropdownMenuItem(text = { Text(name) }, onClick = {
                        expanded = false
                        host.dispatch(HomeAction.Shortcut(entry))
                    })
                }
            }
        }
    }
}

@Composable
private fun ModuleTools(
    descriptor: HomeModuleDescriptor, enabled: Boolean, drag: ModuleDrag, editor: HomeLayoutEditor,
    above: String?, below: String?,
) {
    val haptics = LocalReVeneraHaptics.current
    val id = descriptor.id
    val title = descriptor.title()
    fun move(target: String): Boolean {
        editor.edit { it.move(id, target) }
        haptics.select()
        return true
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(48.dp).semantics {
                contentDescription = "拖动$title"
                customActions = buildList {
                    if (enabled && above != null) add(CustomAccessibilityAction("上移") { move(above) })
                    if (enabled && below != null) add(CustomAccessibilityAction("下移") { move(below) })
                }
            }.pointerInput(drag, id, enabled) {
                if (!enabled) return@pointerInput
                try {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { haptics.longPress(); drag.start(id, it.y) },
                        onDragEnd = { drag.stop(id) },
                        onDragCancel = { drag.stop(id) },
                    ) { change, delta ->
                        change.consume()
                        drag.move(delta.y)
                    }
                } finally {
                    drag.stop(id)
                }
            },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Default.Menu, null) }
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        if (descriptor.packageLabel != null) {
            IconButton(
                enabled = enabled,
                onClick = { haptics.tap(); editor.edit { it.remove(id) } },
            ) { Icon(Icons.Default.Delete, "移除$title") }
        }
        IconButton(
            enabled = enabled,
            onClick = { haptics.tap(); editor.edit { it.setHidden(id, true) } },
        ) { Icon(Icons.Default.Close, "隐藏$title") }
    }
}

/** Positions are in the list's viewport coordinates. Only stable keys cross the draft boundary. */
private class ModuleDrag(private val list: LazyListState, private val editor: HomeLayoutEditor) {
    var id by mutableStateOf<String?>(null)
        private set
    private var top by mutableFloatStateOf(0f)
    private var grip = 0f

    fun start(key: String, touchY: Float) {
        val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return
        top = item.offset.toFloat()
        grip = touchY
        id = key
    }

    fun stop(key: String) {
        if (id == key) id = null
    }

    fun translation(key: String): Float {
        val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return 0f
        return top - item.offset
    }

    fun move(delta: Float) {
        val key = id ?: return
        top += delta
        val visible = list.layoutInfo.visibleItemsInfo
        val item = visible.firstOrNull { it.key == key } ?: return
        // Don't act twice on the same measured order before LazyColumn has laid out a swap.
        val order = editor.state.value.draft?.visibleIds ?: return
        if (order.getOrNull(item.index) != key) return
        val down = top > item.offset
        val target = visible.firstOrNull {
            if (down) it.index == item.index + 1 && top + item.size > it.offset + it.size / 2f
            else it.index == item.index - 1 && top < it.offset + it.size / 2f
        } ?: return
        val other = target.key as String
        if (order.getOrNull(target.index) != other) return
        if (minOf(item.index, target.index) == list.firstVisibleItemIndex) {
            // Anchor the viewport instead of following the old first item's key as it moves.
            list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
        }
        editor.edit { it.move(key, other) }
    }

    suspend fun autoScroll(edge: Float, dockPx: Float) {
        var last = withFrameNanos { it }
        while (id != null) {
            val now = withFrameNanos { it }
            val info = list.layoutInfo
            val y = top + grip
            val bottom = info.viewportEndOffset - dockPx
            val band = minOf(edge, (bottom - info.viewportStartOffset) / 3f).coerceAtLeast(1f)
            val speed = when {
                y < info.viewportStartOffset + band -> y - info.viewportStartOffset - band
                y > bottom - band -> y - bottom + band
                else -> 0f
            }
            if (speed != 0f) list.scrollBy(speed.coerceIn(-band, band) * 12f * (now - last).coerceAtMost(50_000_000L) / 1e9f)
            last = now
            move(0f)
        }
    }
}
