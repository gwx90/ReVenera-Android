@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.explore.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.gwx90.revenera.core.designsystem.LocalDockSearchShown
import com.github.gwx90.revenera.core.designsystem.LocalFloatingDockInset
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.LocalSourceNames
import com.github.gwx90.revenera.core.designsystem.OpenComic
import com.github.gwx90.revenera.core.designsystem.ReVeneraEmptyState
import com.github.gwx90.revenera.core.designsystem.ReVeneraListItem
import com.github.gwx90.revenera.core.designsystem.ReVeneraLoadingIndicator
import com.github.gwx90.revenera.core.designsystem.ReVeneraTopBar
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
            if (tab.blocks.isEmpty()) {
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
private fun ExploreTabDialog(
    currentTabs: List<ExploreTab>,
    available: List<ExploreTab>,
    source: (String) -> ComicSource?,
    onDismiss: () -> Unit,
    onConfirm: (List<ExploreTab>) -> Unit,
) {
    val haptics = LocalReVeneraHaptics.current
    val language = Locale.current.toLanguageTag()
    var draft by remember(currentTabs, available) { mutableStateOf(exploreTabDraft(currentTabs, available)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("管理标签页") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (draft.order.isEmpty()) Text("没有可用的发现页")
                draft.order.forEachIndexed { index, tab ->
                    key(tab.id) {
                        val checked = tab.id in draft.checked
                        val title = source(tab.sourceKey)?.translate(tab.entry.title, language) ?: tab.entry.title
                        ReVeneraListItem(
                            index = index,
                            count = draft.order.size,
                            selected = checked,
                            onClick = { draft = draft.toggle(tab.id) },
                            leading = { Checkbox(checked = checked, onCheckedChange = null) },
                            supporting = { Text(sourceLabel(tab.sourceKey, tab.sourceName)) },
                            trailing = {
                                Row {
                                    for (step in listOf(-1, 1)) {
                                        IconButton(
                                            shapes = IconButtonDefaults.shapes(),
                                            enabled = index + step in draft.order.indices,
                                            onClick = { haptics.tap(); draft = draft.move(tab.id, step) },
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
            }
        },
        confirmButton = {
            Button(
                shapes = ButtonDefaults.shapes(),
                enabled = draft.order.isNotEmpty(),
                onClick = { haptics.tap(); onConfirm(draft.visible()) },
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); onDismiss() }) { Text("取消") }
        },
    )
}
