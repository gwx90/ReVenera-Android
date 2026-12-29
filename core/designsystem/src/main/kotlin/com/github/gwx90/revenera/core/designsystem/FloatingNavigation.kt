package com.github.gwx90.revenera.core.designsystem

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

val LocalDockSearchShown = compositionLocalOf { false }

/** Total bottom clearance for scrolling content and floating actions, including the navigation bar. */
val LocalFloatingDockInset = compositionLocalOf { 0.dp }

private val TrayPadding = 4.dp
private val SearchGap = 8.dp

internal data class DockWidths(
    val margin: Dp,
    val gap: Dp,
    val search: Dp,
    val button: Dp,
    val expansion: Dp,
)

// Budget in pixels: at 420dpi each 4dp gap rounds up to 11px, stealing 3px from five targets.
internal fun Density.dockWidths(widthPx: Int, count: Int, hasSearch: Boolean): DockWidths {
    val target = 48.dp.roundToPx()
    val pad = TrayPadding.roundToPx()
    val paired = if (hasSearch) target + SearchGap.roundToPx() else 0
    val free = (widthPx - 2 * pad - count * target - paired).coerceAtLeast(0)
    val gap = minOf(pad, free / maxOf(1, count - 1))
    val spare = free - gap * (count - 1)
    val margin = minOf(12.dp.roundToPx(), spare / 2)
    val room = spare - 2 * margin
    val expanded = minOf(32.dp.roundToPx(), room)
    val search = if (hasSearch) minOf(56.dp.roundToPx(), target + room - expanded) else 0
    val buttons = count * target + room - (search - target).coerceAtLeast(0)
    val extra = if (expanded >= 24.dp.roundToPx()) expanded else 0
    return DockWidths(margin.toDp(), gap.toDp(), search.toDp(), (buttons - extra).toDp() / count, extra.toDp())
}

@Composable
fun <T : Any> FloatingNavigation(
    tabs: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    label: (T) -> String,
    modifier: Modifier = Modifier,
    onSearch: ((Rect) -> Unit)? = null,
    icon: @Composable (T, Boolean) -> Unit,
) {
    require(selected in tabs)
    val haptics = LocalReVeneraHaptics.current
    val colors = MaterialTheme.colorScheme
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
                shape = CircleShape, color = colors.surfaceContainerHigh,
                shadowElevation = 3.dp,
            ) {
                // Clip the whole row: a narrow button would shrink a 28dp radius to half its width.
                Row(
                    Modifier.padding(TrayPadding).clip(CircleShape).selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(widths.gap),
                ) {
                    tabs.forEachIndexed { index, tab ->
                        key(tab) {
                            val active = tab == selected
                            val expansion by animateFloatAsState(
                                if (active) 1f else 0f, spatialSpec(MotionPace.FAST), label = "Tab",
                            )
                            val fraction = expansion.coerceIn(0f, 1f)
                            DockTab(
                                title = label(tab), active = active, expanded = active && widths.expansion > 0.dp,
                                first = index == 0, last = index == tabs.lastIndex, expansion = fraction,
                                modifier = Modifier.weight(widths.button.value + widths.expansion.value * fraction),
                                onClick = { if (!active) { haptics.select(); onSelect(tab) } },
                            ) { icon(tab, active) }
                        }
                    }
                }
            }
            if (onSearch != null) {
                // Block hits through the gap, leaving the outer margins available to the content.
                Spacer(Modifier.width(SearchGap).height(64.dp).pointerInput(Unit) {})
                Box(Modifier.size(widths.search)) { FlowerSearchButton(onSearch) }
            }
        }
    }
}

@Composable
private fun DockTab(
    title: String,
    active: Boolean,
    expanded: Boolean,
    first: Boolean,
    last: Boolean,
    expansion: Float,
    modifier: Modifier,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val inner by animateDpAsState(
        if (pressed) 18.dp else if (active) 28.dp else 8.dp,
        spatialSpec(MotionPace.FAST), label = "TabCorner",
    )
    val start = if (first) 0.dp else inner
    val end = if (last) 0.dp else inner
    val colors = MaterialTheme.colorScheme
    val background by animateColorAsState(
        if (active) colors.secondaryContainer else colors.surfaceContainerLowest,
        effectsSpec(MotionPace.FAST), label = "TabBackground",
    )
    val tint by animateColorAsState(
        if (active) colors.onSecondaryContainer else colors.onSurfaceVariant,
        effectsSpec(MotionPace.FAST), label = "TabColor",
    )
    Row(
        modifier.fillMaxHeight().clip(RoundedCornerShape(start, end, end, start)).background(background)
            .semantics { if (!expanded) contentDescription = title }
            .selectable(
                selected = active, interactionSource = source, indication = ripple(), role = Role.Tab, onClick = onClick,
            ),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(LocalContentColor provides tint) {
            val largeText = with(LocalDensity.current) { 12.sp.toDp() > 14.dp }
            Box(Modifier.size(if (largeText) 21.dp else 23.dp)
                .graphicsLayer { scaleX = 1f + .1f * expansion; scaleY = scaleX }) {
                icon()
            }
            if (expanded) Text(
                title, Modifier.weight(1f, fill = false).padding(start = 6.dp, end = 4.dp)
                    .graphicsLayer { alpha = expansion },
                style = MaterialTheme.typography.labelMediumEmphasized.copy(lineHeight = TextUnit.Unspecified),
                maxLines = 1, softWrap = false,
                autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 12.sp),
            )
        }
    }
}
