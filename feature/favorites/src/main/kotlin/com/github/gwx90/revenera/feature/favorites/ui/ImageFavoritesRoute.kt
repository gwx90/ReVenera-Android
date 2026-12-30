@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.favorites.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.gwx90.revenera.core.common.text.EhTagAssetLoader
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.LocalSourceNames
import com.github.gwx90.revenera.core.designsystem.ReVeneraButtonGroup
import com.github.gwx90.revenera.core.designsystem.ReVeneraEmptyState
import com.github.gwx90.revenera.core.designsystem.ReVeneraLoadingIndicator
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenu
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenuOption
import com.github.gwx90.revenera.core.designsystem.ReVeneraRadii
import com.github.gwx90.revenera.core.designsystem.ReVeneraSearchField
import com.github.gwx90.revenera.core.designsystem.ReVeneraTagButton
import com.github.gwx90.revenera.core.designsystem.ReVeneraTopBar
import com.github.gwx90.revenera.core.designsystem.effectsSpec
import com.github.gwx90.revenera.core.designsystem.sourceDisplayName
import com.github.gwx90.revenera.core.designsystem.spatialSpec
import com.github.gwx90.revenera.core.model.ImageFavoriteItem
import com.github.gwx90.revenera.feature.details.data.tagVariantFor
import com.github.gwx90.revenera.feature.library.ui.ProvideSwipeNeighbors
import com.github.gwx90.revenera.feature.library.ui.RemovalFab
import com.github.gwx90.revenera.feature.library.ui.SwipeRemoval
import com.github.gwx90.revenera.feature.library.ui.rememberRemovalTimeout
import com.github.gwx90.revenera.feature.library.ui.rememberUndoAnchor
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun ImageFavoritesRoute(onBack: () -> Unit, onRead: (ImageFavoriteItem) -> Unit) {
    ImageFavoritesRoute(onBack, onRead, hiltViewModel())
}

@Composable
internal fun ImageFavoritesRoute(onBack: () -> Unit, onRead: (ImageFavoriteItem) -> Unit, vm: ImageFavoriteViewModel) {
    val haptics = LocalReVeneraHaptics.current
    val state by vm.state.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val (filter, groups) = state ?: (ImageFilter() to emptyList())
    val timeout = rememberRemovalTimeout()
    val grid = rememberLazyGridState()
    val anchor = rememberUndoAnchor(grid, groups.firstOrNull()?.key, filter, query)
    val names = LocalSourceNames.current
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var stats by rememberSaveable { mutableStateOf(false) }
    var viewer by rememberSaveable { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    LaunchedEffect(vm) {
        vm.messages.collect { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_SHORT).show() }
    }
    BackHandler(selected.isNotEmpty()) { selected = emptySet() }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            ReVeneraTopBar(
                title = if (selected.isEmpty()) "图片收藏" else "已选 ${selected.size} 张",
                scrollBehavior = scrollBehavior,
                onBack = if (selected.isEmpty()) onBack else null,
                actions = {
                    if (selected.isEmpty()) {
                        TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); stats = true }, enabled = groups.isNotEmpty()) { Text("统计") }
                    } else {
                        TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.select(); selected = emptySet() }) { Text("取消") }
                        TextButton(shapes = ButtonDefaults.shapes(), onClick = {
                            haptics.tap()
                            val items = groups.flatMap { g -> g.pages.filter { it.key in selected } }
                            if (items.isNotEmpty()) {
                                val pages = groups.first().pages
                                val removed = pages.filter { it.key in selected }
                                val position = if (pages.size - removed.size <= filter.minimum) {
                                    anchor?.forPage(removed.first().key)
                                } else null
                                vm.remove(items, timeout, position)
                            }
                            selected = emptySet()
                        }) { Text("删除") }
                    }
                },
            )
        },
        floatingActionButton = { RemovalFab(vm.removal) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (selected.isEmpty()) {
                ReVeneraSearchField(
                    value = query,
                    onValueChange = { vm.query.value = it },
                    placeholder = "搜索标题、作者、标签或编号",
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                ImageFilters(filter, { vm.remember(it) }) { vm.drill.value = null }
            }
            when {
                state == null -> ReVeneraLoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
                groups.isEmpty() -> ReVeneraEmptyState(
                    title = "没有符合条件的图片", modifier = Modifier.fillMaxSize(),
                )
                else -> ProvideSwipeNeighbors(grid) {
                    LazyVerticalGrid(
                        state = grid,
                        columns = GridCells.Fixed(1), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        items(groups, key = { it.key }) { group ->
                            val cardShape = RoundedCornerShape(ReVeneraRadii.Card)
                            SwipeRemoval(
                                itemKey = group.key,
                                onRemove = {
                                    val position = anchor?.takeIf { it.firstKey == group.key }?.forPage(group.pages.first().key)
                                    vm.remove(group.pages, timeout, position)
                                },
                                shape = cardShape,
                                modifier = Modifier.animateItem(
                                    fadeInSpec = effectsSpec(), placementSpec = spatialSpec(), fadeOutSpec = effectsSpec(),
                                ),
                                enabled = selected.isEmpty(),
                            ) {
                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = cardShape,
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                                ) {
                                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text(group.comic.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                                style = MaterialTheme.typography.titleMediumEmphasized)
                                            Text(listOf(group.comic.author, sourceDisplayName(group.comic.sourceKey, names)).filter { it.isNotBlank() }
                                                .joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                                        }
                                        Text("${group.pages.size}/${group.total.takeIf { it > 0 } ?: "?"}")
                                    }
                                    LazyRow(
                                        contentPadding = PaddingValues(12.dp, 0.dp, 12.dp, 12.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        items(group.pages, key = { it.key }) { item ->
                                            val key = item.key
                                            val checked = key in selected
                                            Column(
                                                Modifier.animateItem(
                                                    fadeInSpec = effectsSpec(), placementSpec = spatialSpec(), fadeOutSpec = effectsSpec(),
                                                ).width(108.dp)
                                                    .imageFavoriteGestures(
                                                        selecting = selected.isNotEmpty(),
                                                        onPreview = { viewer = key },
                                                        onToggle = { selected = if (checked) selected - key else selected + key },
                                                    ),
                                            ) {
                                                val shape = MaterialTheme.shapes.large
                                                val border = if (checked) Modifier.border(3.dp, MaterialTheme.colorScheme.primary, shape)
                                                    else Modifier
                                                ImageFavoritePicture(item, vm.media, Modifier.size(108.dp, 148.dp).clip(shape).then(border))
                                                Text(
                                                    "${if (checked) "✓ " else ""}${item.positionLabel}",
                                                    style = MaterialTheme.typography.labelMedium,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (stats) ImageStatistics(groups, vm.tagLoader, { stats = false }) {
        vm.drill.value = it
        stats = false
    }
    viewer?.let { key ->
        groups.firstOrNull { group -> group.pages.any { it.key == key } }?.let { group ->
            ImageFavoriteViewer(group, key, vm.media, { viewer = null }, { vm.save(group.comic.title, it) }) {
                viewer = null
                onRead(it)
            }
        }
    }
}

@Composable
internal fun Modifier.imageFavoriteGestures(
    selecting: Boolean,
    onPreview: () -> Unit,
    onToggle: () -> Unit,
): Modifier {
    val haptics = LocalReVeneraHaptics.current
    return combinedClickable(
        hapticFeedbackEnabled = false,
        onLongClick = {
            haptics.longPress()
            onToggle()
        },
        onClick = {
            if (selecting) {
                haptics.select()
                onToggle()
            } else {
                haptics.tap()
                onPreview()
            }
        },
    )
}

private const val DAY = 86_400_000L

@Composable
private fun ImageFilters(filter: ImageFilter, change: (ImageFilter) -> Unit, clear: () -> Unit) {
    val haptics = LocalReVeneraHaptics.current
    var custom by rememberSaveable { mutableStateOf(false) }
    val ranges = listOf(0, 7, 30, 180, 365).associate { days ->
        (if (days == 0) "" else "null:${days * DAY}") to if (days == 0) "全部时间" else "近 $days 天"
    }
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        filter.drill?.let { bar ->
            item {
                InputChip(
                    selected = true,
                    onClick = { haptics.tap(); clear() },
                    label = { Text(bar.label) },
                    modifier = Modifier.semantics { onClick(label = "清除统计筛选", action = null) },
                    shape = CircleShape,
                    colors = InputChipDefaults.inputChipColors(selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer),
                    border = null,
                    trailingIcon = { Icon(Icons.Filled.Close, null, Modifier.size(InputChipDefaults.IconSize)) },
                )
            }
        }
        item {
            FilterMenu(filter.order, ImageOrder.entries.associateWith { it.label }) { change(filter.copy(order = it)) }
        }
        item {
            FilterMenu(filter.range.takeIf { it in ranges } ?: "custom", ranges + ("custom" to "自定义时间")) {
                if (it == "custom") custom = true else change(filter.copy(range = it))
            }
        }
        item {
            val counts = sortedSetOf(0, 1, 2, 5, 10, 20, 50, 100, filter.minimum)
                .associateWith { if (it == 0) "全部数量" else "> $it 张" }
            FilterMenu(filter.minimum, counts) { change(filter.copy(minimum = it)) }
        }
    }
    if (custom) {
        val dates = rememberDateRangePickerState()
        DatePickerDialog(
            onDismissRequest = { custom = false },
            confirmButton = {
                TextButton(shapes = ButtonDefaults.shapes(), enabled = dates.selectedEndDateMillis != null, onClick = {
                    haptics.tap()
                    fun localStart(utc: Long, extra: Long) = Instant.ofEpochMilli(utc).atZone(ZoneOffset.UTC)
                        .toLocalDate().plusDays(extra).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                    val from = localStart(checkNotNull(dates.selectedStartDateMillis), 0)
                    val until = localStart(checkNotNull(dates.selectedEndDateMillis), 1)
                    change(filter.copy(range = "${until - 1}:${until - from}"))
                    custom = false
                }) { Text("应用") }
            },
            dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); custom = false }) { Text("取消") } },
        ) { DateRangePicker(dates, Modifier.weight(1f)) }
    }
}

@Composable
private fun <T> FilterMenu(selected: T, options: Map<T, String>, select: (T) -> Unit) {
    val label = options.getValue(selected)
    var expanded by remember { mutableStateOf(false) }
    Box {
        ReVeneraTagButton(
            label = label,
            onClick = { expanded = true },
            trailingIcon = { Icon(Icons.Filled.KeyboardArrowDown, null, Modifier.size(ButtonDefaults.ExtraSmallIconSize)) },
        )
        ReVeneraMenu(expanded, { expanded = false }) {
            options.forEach { (key, name) ->
                ReVeneraMenuOption(
                    text = name, selected = key == selected,
                    onClick = { expanded = false; select(key) },
                )
            }
        }
    }
}

@Composable
private fun ImageStatistics(groups: List<ImageGroup>, loader: EhTagAssetLoader, close: () -> Unit, select: (ImageBar) -> Unit) {
    val haptics = LocalReVeneraHaptics.current
    var metric by remember { mutableStateOf(ImageMetric.Tag) }
    val names = LocalSourceNames.current
    val variant = tagVariantFor("system", LocalConfiguration.current.locales[0])
    val bars by produceState(emptyList<ImageBar>(), groups, metric, names, variant) {
        val selected = metric
        val translator = if (selected == ImageMetric.Tag) {
            loader.peek(variant) ?: loader.prewarm(this, variant).await().getOrNull()
        } else null
        value = withContext(Dispatchers.Default) { imageBars(groups, selected, translator, names) }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("图片收藏 · ${groups.sumOf { it.pages.size }} 张") },
        confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); close() }) { Text("关闭") } },
        text = {
            Column {
                ReVeneraButtonGroup(
                    options = ImageMetric.entries,
                    selected = metric,
                    onSelect = { metric = it },
                    label = { it.label },
                )
                if (bars.isEmpty()) Text("暂无统计数据")
                LazyColumn(Modifier.heightIn(max = 400.dp)) {
                    items(bars) { bar ->
                        Column(Modifier.fillMaxWidth().clickable { haptics.select(); select(bar) }.padding(vertical = 10.dp)) {
                            Text("${bar.label} · ${bar.count}${if (bar.metric == ImageMetric.Tag) " 本" else " 张"}")
                            val fraction = bar.count.toFloat() / bars.first().count.coerceAtLeast(1)
                            Box(Modifier.fillMaxWidth().padding(top = 6.dp).height(6.dp)
                                .progressSemantics(fraction).clip(MaterialTheme.shapes.small)
                                .background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                                Box(Modifier.fillMaxWidth(fraction).fillMaxHeight()
                                    .background(MaterialTheme.colorScheme.primary, MaterialTheme.shapes.small))
                            }
                        }
                    }
                }
            }
        },
    )
}
