@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.core.designsystem

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.material3.toPath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import kotlin.math.hypot
import kotlin.math.roundToInt

val LocalDockSearchShown = compositionLocalOf { false }

/** Total bottom clearance for scrolling content and floating actions, including the navigation bar. */
val LocalFloatingDockInset = compositionLocalOf { 0.dp }

private val TrayPadding = 4.dp
private val SearchGap = 8.dp
private val MinLabelSize = 9.sp

internal data class DockWidths(val margin: Dp, val search: Dp, val button: Dp, val expansion: Dp)

// Round the actual pixel budget, not each item's width, even at fractional densities.
internal fun Density.dockWidths(widthPx: Int, count: Int, hasSearch: Boolean): DockWidths {
    val target = 48.dp.roundToPx()
    val available = widthPx - 2 * TrayPadding.roundToPx() - if (hasSearch) SearchGap.roundToPx() else 0
    val search = if (hasSearch) minOf(64.dp.roundToPx(), maxOf(target, available - count * target)) else 0
    val free = (available - search - count * target).coerceAtLeast(0)
    val preferredMargin = 12.dp.roundToPx()
    val room = free - 2 * preferredMargin
    // Two scaled CJK glyphs plus tracking and rounding. Borrow from the margins only when needed.
    val minLabel = (MinLabelSize.toDp() * 2 + 4.dp).roundToPx()
    val extra = if (room >= 24.dp.roundToPx() && free >= minLabel) {
        maxOf(minLabel, minOf(32.dp.roundToPx(), room))
    } else 0
    val margin = minOf(preferredMargin, (free - extra) / 2)
    return DockWidths(margin.toDp(), search.toDp(), (available - search - 2 * margin - extra).toDp() / count, extra.toDp())
}

// Keep the intermediate outline when retargeting. Use the cubic geometry directly, independent
// of display density and platform path flattening. Repeated interruptions stay bounded at 96 points.
private fun Morph.snapshot(progress: Float): RoundedPolygon {
    val curves = asCubics(progress)
    val ends = FloatArray(curves.size)
    var length = 0f
    curves.forEachIndexed { i, c ->
        length += hypot(c.anchor1X - c.anchor0X, c.anchor1Y - c.anchor0Y)
        ends[i] = length
    }
    val vertices = FloatArray(96 * 2)
    var segment = 0
    repeat(vertices.size / 2) { i ->
        val distance = length * i / (vertices.size / 2)
        while (ends[segment] <= distance) segment++
        val start = if (segment == 0) 0f else ends[segment - 1]
        val point = curves[segment].split((distance - start) / (ends[segment] - start)).second
        vertices[2 * i] = point.anchor0X
        vertices[2 * i + 1] = point.anchor0Y
    }
    return RoundedPolygon(vertices, centerX = .5f, centerY = .5f)
}

private class DockMotion<T : Any>(val tabs: List<T>, selected: T, shape: RoundedPolygon) {
    private val start = FloatArray(tabs.size) { if (tabs[it] == selected) 1f else 0f }
    private val fraction = Animatable(1f)
    private var destination = selected
    private var end = shape
    private var morph by mutableStateOf(Morph(shape, shape))
    val progress get() = fraction.value.coerceIn(0f, 1f)

    fun weight(i: Int) = start[i] * (1f - progress) + if (tabs[i] == destination) progress else 0f

    suspend fun move(tab: T, target: RoundedPolygon, spec: FiniteAnimationSpec<Float>) {
        if (tab == destination) return
        val from = if (progress == 1f) end else morph.snapshot(progress)
        for (i in start.indices) start[i] = weight(i)
        end = target
        destination = tab
        morph = Morph(from, target)
        fraction.snapTo(0f)
        fraction.animateTo(1f, spec)
    }

    fun outline(path: Path) = morph.toPath(progress, path)
}

@Composable
fun <T : Any> FloatingNavigation(
    tabs: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: (T) -> String,
    shape: (T) -> RoundedPolygon,
    modifier: Modifier = Modifier,
    onSearch: ((Rect) -> Unit)? = null,
    icon: @Composable (T, Boolean) -> Unit,
) {
    require(selected in tabs)
    val haptics = LocalReVeneraHaptics.current
    val colors = MaterialTheme.colorScheme
    val reduce = LocalReduceMotion.current
    val motion = remember(tabs, reduce, if (reduce) selected else null) { DockMotion(tabs, selected, shape(selected)) }
    val spec = spatialSpec<Float>(MotionPace.SLOW)
    LaunchedEffect(motion, selected) { motion.move(selected, shape(selected), spec) }
    var requested by remember { mutableStateOf<T?>(null) }
    LaunchedEffect(selected, requested) {
        if (requested == selected) haptics.select()
        requested = null
    }
    BoxWithConstraints(
        modifier.fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .navigationBarsPadding().padding(vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        val widths = LocalDensity.current.dockWidths(constraints.maxWidth, tabs.size, onSearch != null)
        Row(Modifier.padding(horizontal = widths.margin), verticalAlignment = Alignment.CenterVertically) {
            Surface(
                Modifier.weight(1f).height(64.dp),
                shape = CircleShape, color = colors.surfaceContainerHigh, shadowElevation = 3.dp,
            ) {
                Layout(
                    modifier = Modifier.padding(TrayPadding).selectableGroup(),
                    content = {
                        val path = remember { Path() }
                        Canvas(Modifier) {
                            var stretch = 1f
                            for (i in tabs.indices) {
                                val w = motion.weight(i)
                                stretch += .24f * w * (1f - w)
                            }
                            scale(stretch, 1f / stretch) {
                                scale(size.width, size.height, Offset.Zero) {
                                    drawPath(motion.outline(path), colors.tertiary)
                                }
                            }
                        }
                        tabs.forEachIndexed { i, tab ->
                            key(tab) {
                                val active = selected == tab
                                val title = label(tab)
                                val source = remember { MutableInteractionSource() }
                                Row(
                                    Modifier.fillMaxHeight().clipToBounds().semantics {
                                        if (!active || widths.expansion == 0.dp) contentDescription = title
                                    }
                                        .selectable(active, source, indication = null, role = Role.Tab) {
                                            if (!active) {
                                                requested = tab
                                                onSelect(tab)
                                            }
                                        },
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(Modifier.width(widths.button), contentAlignment = Alignment.Center) {
                                        val marked by remember(motion, i) { derivedStateOf { motion.weight(i) > .75f } }
                                        val tint = if (marked) colors.onTertiary else colors.onSurfaceVariant
                                        Box(
                                            Modifier.size(48.dp).pressFeedback().clip(CircleShape).indication(source, ripple()),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            CompositionLocalProvider(LocalContentColor provides tint) { icon(tab, active) }
                                        }
                                    }
                                    // Keep text measured at its final width and reveal it inside the growing slot.
                                    if (widths.expansion > 0.dp) Text(
                                        title, Modifier.clipToBounds().requiredWidth(widths.expansion)
                                            .then(if (active) Modifier else Modifier.clearAndSetSemantics {})
                                            .graphicsLayer { alpha = ((motion.weight(i) - .5f) * 2f).coerceIn(0f, 1f) },
                                        color = colors.onSurface, style = MaterialTheme.typography.labelLargeEmphasized,
                                        maxLines = 1, softWrap = false,
                                        autoSize = TextAutoSize.StepBased(minFontSize = MinLabelSize, maxFontSize = 14.sp),
                                    )
                                }
                            }
                        }
                    },
                ) { children, constraints ->
                    val width = constraints.maxWidth
                    val height = constraints.maxHeight
                    val side = 48.dp.roundToPx()
                    val mark = children.first().measure(Constraints.fixed(side, side))
                    val extra = widths.expansion.roundToPx()
                    val base = (width - extra).toFloat() / tabs.size
                    var start = 0
                    var cumulative = 0f
                    var center = 0f
                    val items = List(tabs.size) { i ->
                        val w = motion.weight(i)
                        cumulative += w
                        val end = ((i + 1) * base + cumulative * extra).roundToInt()
                        center += (start + widths.button.roundToPx() / 2f) * w
                        children[i + 1].measure(Constraints.fixed(end - start, height)).also { start = end }
                    }
                    layout(width, height) {
                        mark.placeRelative((center - side / 2f).roundToInt(), (height - side) / 2)
                        var left = 0
                        for (item in items) {
                            item.placeRelative(left, 0)
                            left += item.width
                        }
                    }
                }
            }
            if (onSearch != null) {
                Spacer(Modifier.width(SearchGap).height(64.dp).pointerInput(Unit) {})
                Box(Modifier.size(widths.search)) { FlowerSearchButton(onSearch) }
            }
        }
    }
}
