package com.github.gwx90.revenera.core.designsystem

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt

data class HomeSourceItem(val key: String, val name: String, val enabled: Boolean)

/** Native content only. The menu owns focus, gestures, source identities and the management entry. */
class HomeSourceSelectorView(
    val title: @Composable RowScope.(
        sources: List<HomeSourceItem>, updates: Int, expanded: Boolean, progress: () -> Float,
    ) -> Unit,
    val item: @Composable RowScope.(HomeSourceItem) -> Unit,
)

val LocalHomeSourceSelector = staticCompositionLocalOf {
    HomeSourceSelectorView(
        title = { sources, updates, _, progress -> DefaultSourceTitle(sources, updates, progress) },
        item = { DefaultSourceItem(it) },
    )
}

private const val OpenMillis = 383
private const val CloseMillis = 250
private const val RowDelayMillis = 30

private object WindowOrigin : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize,
    ) = IntOffset.Zero
}

@Composable
fun HomeSourceMenu(
    sources: List<HomeSourceItem>,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onManage: () -> Unit,
    enabled: Boolean = true,
    updates: Int = 0,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val haptics = LocalReVeneraHaptics.current
    val reduce = LocalReduceMotion.current
    val focus = remember { FocusRequester() }
    val open = enabled && expanded
    val motion = remember { Animatable(0f) }
    val elapsed = { motion.value }
    val progress = { FastOutSlowInEasing.transform(elapsed()) }
    var mounted by remember { mutableStateOf(false) }
    var manage by remember { mutableStateOf(false) }
    val latestManage by rememberUpdatedState(onManage)
    var anchor by remember { mutableStateOf(IntRect.Zero) }
    var origin by remember { mutableStateOf<IntOffset?>(null) }
    val selector = LocalHomeSourceSelector.current
    LaunchedEffect(open, reduce) {
        if (!open && !mounted) return@LaunchedEffect
        mounted = true
        val target = if (open) 1f else 0f
        if (reduce) motion.snapTo(target)
        else motion.animateTo(target, tween(if (open) OpenMillis else CloseMillis, easing = LinearEasing))
        if (!open) {
            mounted = false
            origin = null
            if (manage) {
                manage = false
                latestManage()
            } else if (enabled) focus.requestFocus()
        }
    }
    val toggle = {
        haptics.tap()
        manage = false
        onExpandedChange(!open)
    }
    val density = LocalDensity.current
    val safe = WindowInsets.safeDrawing
    val windowHeight = LocalWindowInfo.current.containerSize.height
    val bottom = windowHeight - safe.getBottom(density)
    val available = bottom - safe.getTop(density)
    var windowTop by remember { mutableIntStateOf(0) }
    Box(
        modifier.fillMaxWidth().height(SourceHeaderHeight).onGloballyPositioned {
            anchor = IntRect(it.positionOnScreen().round(), it.size)
            windowTop = it.positionInWindow().round().y
        },
    ) {
        val covered = mounted && origin != null
        SourceTitle(
            selector, sources, updates, enabled, false, progress, toggle,
            Modifier.focusRequester(focus)
                .then(if (covered) Modifier.clearAndSetSemantics { hideFromAccessibility() } else Modifier)
                .graphicsLayer { alpha = if (covered) 0f else 1f }
                .clip(CircleShape).background(colors.secondaryContainer),
        )
        if (!mounted || anchor.width == 0) return@Box
        val dismiss = { if (open) onExpandedChange(false) }
        Popup(
            popupPositionProvider = WindowOrigin,
            onDismissRequest = dismiss,
            properties = PopupProperties(focusable = true, clippingEnabled = false, excludeFromSystemGesture = false),
        ) {
            Box(
                Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionOnScreen().round() },
                contentAlignment = AbsoluteAlignment.TopLeft, // The anchor uses physical screen coordinates in RTL too.
            ) {
                // The transparent sibling owns outside gestures, including those over the app dock.
                val close by rememberUpdatedState(dismiss)
                Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { close() } })
                val start = origin ?: return@Box
                val limit = minOf(available * .45f, (bottom - windowTop).toFloat())
                val height = with(density) { limit.toDp().coerceAtLeast(SourceHeaderHeight) }
                val width = with(density) { anchor.width.toDp() }
                // Measure at final height and clip a single surface. Rows never scale or move the page.
                Column(
                    Modifier.absoluteOffset { anchor.topLeft - start }.width(width).heightIn(max = height)
                        .graphicsLayer {
                            val t = progress()
                            val header = SourceHeaderHeight.toPx()
                            val radius = header / 2 + (28.dp.toPx() - header / 2) * t
                            shape = RoundedCornerShape(radius)
                            clip = true
                        }
                        .layout { measurable, constraints ->
                            val full = measurable.measure(constraints)
                            val min = SourceHeaderHeight.roundToPx()
                            val shown = min + ((full.height - min) * progress()).roundToInt()
                            layout(full.width, shown) { full.place(0, 0) }
                        }
                        .background(colors.secondaryContainer).pointerInput(Unit) {},
                ) {
                    SourceTitle(selector, sources, updates, enabled, open, progress, toggle)
                    LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                        if (sources.isEmpty()) item {
                            Text("暂无已安装漫画源", Modifier.padding(16.dp), color = colors.onSecondaryContainer)
                        }
                        itemsIndexed(sources, key = { _, item -> item.key }) { index, item ->
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp).revealRow(index, elapsed)
                                    .toggleable(item.enabled, enabled = open, role = Role.Checkbox) {
                                        haptics.select()
                                        onToggle(item.key, it)
                                    }.padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                selector.item(this, item)
                            }
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().height(48.dp).revealRow(sources.size, elapsed)
                            .clickable(enabled = open && !manage, role = Role.Button) {
                                haptics.tap()
                                manage = true
                                onExpandedChange(false)
                            }.padding(horizontal = 18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(Icons.Filled.Settings, null, tint = colors.onSecondaryContainer)
                        Text("管理漫画源", color = colors.onSecondaryContainer)
                    }
                }
            }
        }
    }
}

private fun Modifier.revealRow(index: Int, elapsed: () -> Float) = graphicsLayer {
    // Stagger the visible rows on a linear clock, independent of the container easing.
    val delay = index.coerceAtMost(6) * RowDelayMillis
    val t = ((elapsed() * OpenMillis - delay) / 170f).coerceIn(0f, 1f)
    alpha = t
    translationY = (1f - t) * 8.dp.toPx()
}

internal fun sourceFanSpread(reduce: Boolean, progress: () -> Float): Float =
    if (reduce) 0f else progress()

@Composable
private fun SourceTitle(
    selector: HomeSourceSelectorView,
    sources: List<HomeSourceItem>,
    updates: Int,
    enabled: Boolean,
    expanded: Boolean,
    progress: () -> Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.fillMaxWidth().height(SourceHeaderHeight)
            .semantics { stateDescription = if (expanded) "已展开" else "已收起" }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        selector.title(this, sources, updates, expanded, progress)
    }
}

@Composable
private fun RowScope.DefaultSourceItem(item: HomeSourceItem) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(28.dp).background(colors.tertiaryContainer, CircleShape)
        .clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        Text(item.name.take(1), color = colors.onTertiaryContainer)
    }
    Text(item.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
        color = colors.onSecondaryContainer)
    Checkbox(checked = item.enabled, onCheckedChange = null)
}

@Composable
private fun RowScope.DefaultSourceTitle(sources: List<HomeSourceItem>, updates: Int, progress: () -> Float) {
    val colors = MaterialTheme.colorScheme
    val reduce = LocalReduceMotion.current
    val count = sources.count { it.enabled }
    val names = when {
        sources.isEmpty() -> "暂无已安装漫画源"
        count == 0 -> "选择漫画源"
        else -> sources.asSequence().filter { it.enabled }.take(2).joinToString("、") { it.name }
    }
    val badge = if (sources.isEmpty()) null else "$count/${sources.size}"
    BookFan { sourceFanSpread(reduce, progress) }
    Text("漫画源", color = colors.onSecondaryContainer, maxLines = 1, style = MaterialTheme.typography.titleSmall)
    if (badge != null) Badge(containerColor = colors.tertiary, contentColor = colors.onTertiary) { Text(badge) }
    Column(Modifier.weight(1f)) {
        Text(names, color = colors.onSecondaryContainer, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium)
        if (updates > 0) Text("$updates 个更新", color = colors.onSecondaryContainer,
            style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    Icon(Icons.Filled.KeyboardArrowDown, null, Modifier.graphicsLayer { rotationZ = progress() * 180f },
        tint = colors.onSecondaryContainer)
}
