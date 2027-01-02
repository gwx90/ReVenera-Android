@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.explore.ui

import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.gwx90.revenera.core.designsystem.LocalDockSearchShown
import com.github.gwx90.revenera.core.designsystem.LocalFloatingDockInset
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.LocalSourceNames
import com.github.gwx90.revenera.core.designsystem.OpenComic
import com.github.gwx90.revenera.core.designsystem.ReVeneraEmptyState
import com.github.gwx90.revenera.core.designsystem.ReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraListItem
import com.github.gwx90.revenera.core.designsystem.ReVeneraLoadingIndicator
import com.github.gwx90.revenera.core.designsystem.ReVeneraTopBar
import com.github.gwx90.revenera.core.designsystem.pixelSpatialSpec
import com.github.gwx90.revenera.core.designsystem.sourceDisplayName
import com.github.gwx90.revenera.core.designsystem.spatialSpec
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.feature.details.data.TagJump
import com.github.gwx90.revenera.feature.details.data.viewMoreJump
import com.github.gwx90.revenera.feature.details.ui.ComicGridFooter
import com.github.gwx90.revenera.feature.details.ui.ComicSectionSpec
import com.github.gwx90.revenera.feature.details.ui.ComicSectionsGrid
import com.github.gwx90.revenera.feature.details.ui.ComicTabs
import com.github.gwx90.revenera.feature.details.ui.comicGridColumns
import com.github.gwx90.revenera.feature.explore.R
import kotlinx.coroutines.launch

@Composable
internal fun sourceLabel(key: String, fallback: String): String {
    val names = LocalSourceNames.current
    return if (key == "local" || !names[key].isNullOrBlank()) sourceDisplayName(key, names) else fallback
}

/** Explore: one tab per configured source page, paged where the source paginates. */
@Composable
fun ExploreRoute(
    onOpenComic: OpenComic,
    onOpenCategory: (sourceKey: String, category: String, param: String?, options: List<String>) -> Unit,
    onOpenSearch: (sourceKey: String?, query: String, options: List<String>) -> Unit,
    viewModel: ExploreViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val haptics = LocalReVeneraHaptics.current
    val language = Locale.current.toLanguageTag()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val spring = spatialSpec<Float>()
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }
    var manageTabs by remember { mutableStateOf(false) }
    val tabs = state.tabs
    val tabIds = tabs.map { it.tab.id }
    // A page index is only meaningful within the order that produced it.
    val pagerState = remember(tabIds) {
        PagerState(currentPage = state.selected) { tabIds.size }
    }
    LaunchedEffect(pagerState, pagerState.currentPage) {
        viewModel.select(pagerState.currentPage, tabIds)
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            ReVeneraTopBar(
                title = "发现",
                subtitle = tabs.getOrNull(pagerState.currentPage)?.tab?.let { sourceLabel(it.sourceKey, it.sourceName) },
                scrollBehavior = scrollBehavior,
            ) {
                if (!LocalDockSearchShown.current) {
                    IconButton(shapes = IconButtonDefaults.shapes(), onClick = { haptics.tap(); onOpenSearch(null, "", emptyList()) }) {
                        Icon(Icons.Filled.Search, contentDescription = "搜索")
                    }
                }
                IconButton(
                    shapes = IconButtonDefaults.shapes(),
                    onClick = { haptics.tap(); viewModel.refresh(pagerState.currentPage) },
                    enabled = tabs.isNotEmpty(),
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = "刷新")
                }
                IconButton(
                    shapes = IconButtonDefaults.shapes(),
                    enabled = !state.loading,
                    onClick = { haptics.tap(); manageTabs = true },
                ) {
                    Icon(painterResource(R.drawable.ic_explore_sort), contentDescription = "管理标签页")
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar, Modifier.offset(y = -LocalFloatingDockInset.current)) },
    ) { padding ->
        Column(
            Modifier
                .padding(padding)
                .fillMaxSize(),
        ) {
            if (state.tabs.isNotEmpty()) {
                ComicTabs(pagerState.currentPage.coerceIn(state.tabs.indices)) {
                    state.tabs.forEachIndexed { index, tab ->
                        val title = tab.tab.entry.title
                        val label = viewModel.source(tab.tab.sourceKey)?.translate(title, language) ?: title
                        Tab(
                            selected = index == pagerState.currentPage,
                            onClick = {
                                haptics.select()
                                scope.launch { pagerState.animateScrollToPage(index, animationSpec = spring) }
                            },
                            text = { Text(label, maxLines = 1, style = MaterialTheme.typography.labelLargeEmphasized) },
                        )
                    }
                }
            }
            when {
                state.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    ReVeneraLoadingIndicator()
                }
                state.tabs.isEmpty() -> ReVeneraEmptyState(
                    title = "点击右上角「管理标签页」添加发现页。若没有可选项，请先安装漫画源。",
                    modifier = Modifier.fillMaxSize(),
                )
                else -> key(pagerState) {
                    HorizontalPager(state = pagerState, key = { tabIds[it] }, modifier = Modifier.fillMaxSize()) { page ->
                        ExploreTabContent(
                            tab = tabs[page],
                            source = viewModel.source(tabs[page].tab.sourceKey),
                            onOpenComic = onOpenComic,
                            onOpenCategory = onOpenCategory,
                            onOpenSearch = onOpenSearch,
                            onRefresh = { viewModel.refresh(page) },
                            onLoadMore = { viewModel.loadMore(page) },
                            onRetry = { viewModel.retry(page) },
                        )
                    }
                }
            }
        }
    }

    if (manageTabs) {
        ExploreTabDialog(
            currentTabs = state.tabs.map { it.tab },
            available = viewModel.availableTabs(),
            source = viewModel::source,
            onDismiss = { manageTabs = false },
            onConfirm = {
                manageTabs = false
                viewModel.saveTabs(it)
            },
        )
    }
}

@Composable
internal fun ExploreTabContent(
    tab: ExploreTabState,
    onOpenComic: OpenComic,
    onOpenCategory: (sourceKey: String, category: String, param: String?, options: List<String>) -> Unit,
    onOpenSearch: (sourceKey: String?, query: String, options: List<String>) -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    source: ComicSource? = null,
) {
    val haptics = LocalReVeneraHaptics.current
    val language = Locale.current.toLanguageTag()
    val refresh = rememberPullToRefreshState()
    PullToRefreshBox(
        state = refresh,
        indicator = {
            PullToRefreshDefaults.LoadingIndicator(refresh, tab.refreshing, Modifier.align(Alignment.TopCenter))
        },
        isRefreshing = tab.refreshing,
        onRefresh = { haptics.tap(); onRefresh() },
        modifier = Modifier.fillMaxSize(),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val columns = comicGridColumns(maxWidth)
            if (tab.blocks.isEmpty() && !tab.hasMore) {
                when {
                    tab.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        ReVeneraLoadingIndicator()
                    }
                    tab.error != null -> Column(
                        Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(tab.error, style = MaterialTheme.typography.bodyMedium)
                        FilledTonalButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); onRetry() }) { Text("重试") }
                    }
                    else -> ReVeneraEmptyState(title = "这个源没有内容", modifier = Modifier.fillMaxSize())
                }
            } else {
                ComicSectionsGrid(
                    sections = remember(tab.blocks, tab.tab.id, source, language, onOpenCategory, onOpenSearch) {
                        tab.blocks.map {
                            val label = source?.translate(it.title, language) ?: it.title
                            it.toSection(tab.tab.sourceKey, label, onOpenCategory, onOpenSearch)
                        }
                    },
                    tabId = tab.tab.id,
                    contentPadding = PaddingValues(
                        start = 12.dp, top = 12.dp, end = 12.dp, bottom = 12.dp + LocalFloatingDockInset.current,
                    ),
                    columns = columns,
                    onClick = onOpenComic,
                    footer = { ComicGridFooter(tab.loadingMore, tab.hasMore, onLoadMore) },
                )
            }
        }
    }
}

private fun com.github.gwx90.revenera.feature.details.data.ExploreBlock.toSection(
    sourceKey: String,
    displayTitle: String,
    onOpenCategory: (String, String, String?, List<String>) -> Unit,
    onOpenSearch: (String?, String, List<String>) -> Unit,
): ComicSectionSpec {
    val jump = viewMoreJump()
    return ComicSectionSpec(
        title = title,
        displayTitle = displayTitle,
        comics = comics,
        actionLabel = if (jump != null) "更多" else null,
        onAction = jump?.let {
            {
                when (it.kind) {
                    TagJump.Kind.CATEGORY -> onOpenCategory(sourceKey, it.keyword, it.param, it.options)
                    TagJump.Kind.SEARCH -> onOpenSearch(sourceKey, it.keyword, it.options)
                }
            }
        },
    )
}

@Composable
internal fun ExploreTabDialog(
    currentTabs: List<ExploreTab>,
    available: List<ExploreTab>,
    source: (String) -> ComicSource?,
    onDismiss: () -> Unit,
    onConfirm: (List<ExploreTab>) -> Unit,
) {
    val haptics = LocalReVeneraHaptics.current
    val language = Locale.current.toLanguageTag()
    val list = rememberLazyListState()
    val editor = remember(list, currentTabs, available, haptics) {
        TabEditor(list, exploreTabDraft(currentTabs, available), haptics)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("管理标签页") },
        text = {
            val draft = editor.draft
            val placement = pixelSpatialSpec(IntOffset.VisibilityThreshold)
            val edge = with(LocalDensity.current) { 48.dp.toPx() }
            LaunchedEffect(editor, editor.draggedId, edge) {
                if (editor.draggedId != null) editor.autoScroll(edge)
            }
            LazyColumn(
                state = list,
                modifier = Modifier.pointerInput(editor) {
                    // Keep one gesture owner while the rows swap places and scroll out of view.
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val press = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                        if (!editor.start(press.position.y)) return@awaitEachGesture
                        try {
                            while (true) {
                                val change = awaitPointerEvent(PointerEventPass.Initial).changes
                                    .firstOrNull { it.id == press.id } ?: break
                                // Consume the up even for a stationary hold, before row/arrow clicks.
                                change.consume()
                                if (!change.pressed) break
                                editor.dragTo(change.position.y)
                            }
                        } finally {
                            editor.stop()
                        }
                    }
                },
            ) {
                if (draft.order.isEmpty()) item { Text("没有可用的发现页") }
                itemsIndexed(draft.order, key = { _, tab -> tab.id }) { index, tab ->
                    val motion = if (editor.draggedId == tab.id) {
                        Modifier.zIndex(1f).graphicsLayer { translationY = editor.translation() }
                    } else Modifier.animateItem(null, placement, null)
                    val checked = tab.id in draft.checked
                    val title = source(tab.sourceKey)?.translate(tab.entry.title, language) ?: tab.entry.title
                    ReVeneraListItem(
                        index = index,
                        count = draft.order.size,
                        modifier = motion,
                        selected = checked,
                        onClick = { editor.toggle(tab.id) },
                        leading = { Checkbox(checked = checked, onCheckedChange = null) },
                        supporting = { Text(sourceLabel(tab.sourceKey, tab.sourceName)) },
                        trailing = {
                            Row {
                                for (step in listOf(-1, 1)) {
                                    IconButton(
                                        shapes = IconButtonDefaults.shapes(),
                                        enabled = index + step in draft.order.indices,
                                        onClick = { editor.onArrow(tab.id, step) },
                                    ) {
                                        if (step < 0) Icon(Icons.Filled.KeyboardArrowUp, "上移$title")
                                        else Icon(Icons.Filled.KeyboardArrowDown, "下移$title")
                                    }
                                }
                            }
                        },
                    ) { Text(title, style = MaterialTheme.typography.bodyLargeEmphasized) }
                }
            }
        },
        confirmButton = {
            Button(
                shapes = ButtonDefaults.shapes(),
                enabled = editor.draft.order.isNotEmpty(),
                onClick = { haptics.tap(); onConfirm(editor.draft.visible()) },
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); onDismiss() }) { Text("取消") }
        },
    )
}

/** Track the pointer in list coordinates and read its per-frame offset only in the graphics layer. */
private class TabEditor(
    private val list: LazyListState,
    initial: ExploreTabDraft,
    private val haptics: ReVeneraHaptics,
) {
    var draft by mutableStateOf(initial)
        private set
    var draggedId by mutableStateOf<String?>(null)
        private set
    private var pointerY by mutableFloatStateOf(0f)
    private var grip = 0f

    fun toggle(id: String) {
        if (draggedId == null) draft = draft.toggle(id)
    }

    fun onArrow(id: String, step: Int) {
        if (draggedId != null) return
        haptics.tap()
        move(id, step)
    }

    private fun move(id: String, step: Int) {
        val next = draft.move(id, step)
        val first = list.firstVisibleItemIndex
        if (draft.order.getOrNull(first)?.id != next.order.getOrNull(first)?.id) {
            // Anchor the viewport instead of following the old first key through the swap.
            list.requestScrollToItem(first, list.firstVisibleItemScrollOffset)
        }
        draft = next
    }

    fun start(y: Float): Boolean {
        val item = list.layoutInfo.visibleItemsInfo.firstOrNull { y >= it.offset && y < it.offset + it.size }
            ?: return false
        draggedId = item.key as? String ?: return false
        pointerY = y
        grip = y - item.offset
        haptics.longPress()
        return true
    }

    fun stop() {
        draggedId = null
    }

    fun translation(): Float {
        val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == draggedId } ?: return 0f
        return pointerY - grip - item.offset
    }

    fun dragTo(y: Float) {
        val id = draggedId ?: return
        pointerY = y
        val visible = list.layoutInfo.visibleItemsInfo
        val item = visible.firstOrNull { it.key == id } ?: return
        // A second event can arrive before the list has measured the previous swap.
        if (draft.order.getOrNull(item.index)?.id != id) return
        val top = y - grip
        val step = if (top > item.offset) 1 else -1
        val target = visible.firstOrNull { it.index == item.index + step } ?: return
        if (draft.order.getOrNull(target.index)?.id != target.key) return
        val midpoint = target.offset + target.size / 2f
        val crossed = if (step > 0) top + item.size > midpoint else top < midpoint
        if (!crossed) return
        move(id, step)
        haptics.select()
    }

    suspend fun autoScroll(edge: Float) {
        var last = withFrameNanos { it }
        while (draggedId != null) {
            val now = withFrameNanos { it }
            val info = list.layoutInfo
            val band = minOf(edge, info.viewportSize.height / 4f)
            val distance = when {
                pointerY < info.viewportStartOffset + band && list.canScrollBackward ->
                    pointerY - info.viewportStartOffset - band
                pointerY > info.viewportEndOffset - band && list.canScrollForward ->
                    pointerY - info.viewportEndOffset + band
                else -> 0f
            }
            if (distance != 0f) {
                val seconds = (now - last).coerceAtMost(50_000_000L) / 1e9f
                list.scrollBy(distance.coerceIn(-band, band) * 12f * seconds)
            }
            last = now
            dragTo(pointerY)
        }
    }
}
