package com.github.gwx90.revenera.feature.library.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenu
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenuAction
import com.github.gwx90.revenera.core.designsystem.ReVeneraRadii
import com.github.gwx90.revenera.core.designsystem.ReVeneraSourceBadge
import com.github.gwx90.revenera.core.designsystem.pressFeedback
import com.github.gwx90.revenera.core.designsystem.sharedComicCover
import com.github.gwx90.revenera.core.model.ComicDisplayMode
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.feature.details.ui.ComicCover

/**
 * Cover + title tile used by both the history and the favorites grids.
 *
 * Tap runs [onClick]; a long press runs [onLongClick] (details page); [onDelete]
 * adds a remove action alongside the source below the cover.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ComicTile(
    coverUrl: String,
    sourceKey: String,
    comicId: String,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    aspectRatio: Float = 0.7f,
    subtitle: String? = null,
    onLongClick: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    sharedKey: String = "",
    deleteEnabled: Boolean = true,
    selecting: Boolean = false,
    enabled: Boolean = true,
    menu: (@Composable () -> Unit)? = null,
) {
    val haptics = LocalReVeneraHaptics.current
    Column(
        modifier = modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
            .comicGestures(enabled, selecting, onClick, onLongClick),
    ) {
        // Keep the tile ratio outside the shared layer so its content follows each animated bound.
        Box(Modifier.fillMaxWidth().aspectRatio(aspectRatio.coerceIn(0.55f, 1.6f))) {
            CollectionCover(coverUrl, sourceKey, comicId, sharedKey)
        }
        Spacer(modifier = Modifier.height(4.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ReVeneraSourceBadge(sourceKey, Modifier.weight(1f, fill = false))
            menu?.invoke()
            if (onDelete != null) {
                IconButton(onClick = { haptics.tap(); onDelete() }, enabled = deleteEnabled, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.Filled.Close, contentDescription = "移除", modifier = Modifier.size(18.dp))
                }
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = title.ifBlank { "未命名漫画" },
            style = MaterialTheme.typography.titleSmallEmphasized,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun Modifier.comicGestures(
    enabled: Boolean, selecting: Boolean, tap: () -> Unit, hold: (() -> Unit)?,
): Modifier {
    if (!enabled) return this
    val haptics = LocalReVeneraHaptics.current
    return pressFeedback().combinedClickable(
        hapticFeedbackEnabled = false,
        onClick = {
            if (selecting) haptics.select() else haptics.tap()
            tap()
        },
        onLongClick = hold?.let { { haptics.longPress(); it() } },
    )
}

@Composable
private fun CollectionCover(url: String, sourceKey: String, comicId: String, sharedKey: String) {
    val radius = ReVeneraRadii.DetailedComicCover
    ComicCover(
        url = url, sourceKey = sourceKey, comicId = comicId, cornerRadius = radius,
        modifier = Modifier.sharedComicCover(sharedKey, RoundedCornerShape(radius)).fillMaxSize(),
    )
}

/** Both layouts share actions and cover identity. Only single-column rows can be swiped. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ComicCollectionItem(
    index: Int, count: Int, brief: Boolean,
    coverUrl: String, sourceKey: String, comicId: String, sharedKey: String,
    title: String, subtitle: String, metadata: String,
    selected: Boolean, selecting: Boolean,
    onClick: () -> Unit, onLongClick: () -> Unit, onDetails: () -> Unit,
    onSelect: () -> Unit, onDelete: () -> Unit,
    modifier: Modifier = Modifier, sorting: Boolean = false,
    onRefresh: (() -> Unit)? = null, refreshEnabled: Boolean = true,
    itemKey: String = sharedKey,
) {
    val shape = if (brief) MaterialTheme.shapes.medium else ListItemDefaults.segmentedShapes(index, count).shape
    val interactive = !selecting && !sorting
    val decoration = Modifier.semantics { this.selected = selected }.then(
        if (selected) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape) else Modifier,
    )
    val menu: @Composable () -> Unit = {
        if (interactive) {
            val haptics = LocalReVeneraHaptics.current
            var open by remember { mutableStateOf(false) }
            Box {
                IconButton(
                    onClick = { haptics.tap(); open = true },
                    modifier = Modifier.size(48.dp), shapes = IconButtonDefaults.shapes(),
                ) {
                    Icon(Icons.Filled.MoreVert, "$title 更多操作")
                }
                ReVeneraMenu(open, { open = false }) {
                    ReVeneraMenuAction("查看详情", { open = false; onDetails() })
                    ReVeneraMenuAction("多选", { open = false; onSelect() })
                    if (onRefresh != null) {
                        ReVeneraMenuAction("刷新信息", { open = false; onRefresh() }, enabled = refreshEnabled)
                    }
                    ReVeneraMenuAction("删除", { open = false; onDelete() })
                }
            }
        }
    }
    if (brief) {
        ComicTile(
            coverUrl, sourceKey, comicId, title, onClick, modifier.then(decoration),
            aspectRatio = 2f / 3f, subtitle = metadata, sharedKey = sharedKey,
            selecting = selecting, enabled = !sorting, onLongClick = onLongClick, menu = menu,
        )
        return
    }
    SwipeRemoval(onRemove = onDelete, enabled = interactive, shape = shape, modifier = modifier, itemKey = itemKey) {
        Row(
            Modifier.fillMaxWidth().then(decoration).clip(shape)
                .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer)
                .comicGestures(!sorting, selecting, onClick, onLongClick)
                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.size(56.dp, 84.dp)) { CollectionCover(coverUrl, sourceKey, comicId, sharedKey) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title.ifBlank { "未命名漫画" }, style = MaterialTheme.typography.titleMediumEmphasized,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    ReVeneraSourceBadge(sourceKey, Modifier.align(Alignment.CenterVertically))
                    Text(metadata, modifier = Modifier.align(Alignment.CenterVertically), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            menu()
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ComicDisplayToggle(mode: ComicDisplayMode, change: (ComicDisplayMode) -> Unit) {
    val brief = mode == ComicDisplayMode.BRIEF
    val haptics = LocalReVeneraHaptics.current
    IconButton(shapes = IconButtonDefaults.shapes(), onClick = {
        haptics.select()
        change(if (brief) ComicDisplayMode.DETAILED else ComicDisplayMode.BRIEF)
    }) {
        if (brief) Icon(Icons.AutoMirrored.Filled.List, "切换为详细列表")
        else {
            val color = LocalContentColor.current
            Canvas(Modifier.size(24.dp).semantics { contentDescription = "切换为简洁网格" }) {
                val cell = size.width / 3f
                repeat(4) { i ->
                    val offset = Offset((3 + 10 * (i % 2)).dp.toPx(), (3 + 10 * (i / 2)).dp.toPx())
                    drawRoundRect(color, offset, Size(cell, cell), CornerRadius(2.dp.toPx()))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ComicSelectionBar(removal: RemovalController, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        RemovalFab(removal)
        HorizontalFloatingToolbar(
            expanded = true, colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors(),
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
        ) {
            actions()
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ComicSelectionAction(label: String, onClick: () -> Unit) {
    val haptics = LocalReVeneraHaptics.current
    TextButton(
        onClick = { haptics.tap(); onClick() },
        shapes = ButtonDefaults.shapes(),
        colors = ButtonDefaults.textButtonColors(contentColor = LocalContentColor.current),
        contentPadding = PaddingValues(horizontal = 4.dp),
    ) { Text(label, maxLines = 1) }
}

/** 1-based progress label, e.g. "第 3 组 第 12 话 · 第 7 页". */
fun historyProgressLabel(record: HistoryRecord): String {
    val chapter = if (record.chapterGroup != null) {
        "第 ${record.chapterGroup} 组 第 ${record.ep} 话"
    } else {
        "第 ${record.ep} 话"
    }
    return "$chapter · 第 ${record.page} 页"
}
