@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.search.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.OpenComic
import com.github.gwx90.revenera.core.designsystem.ReVeneraEmptyState
import com.github.gwx90.revenera.core.designsystem.ReVeneraListItem
import com.github.gwx90.revenera.core.designsystem.ReVeneraLoadingIndicator
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenu
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenuOption
import com.github.gwx90.revenera.core.designsystem.ReVeneraSearchField
import com.github.gwx90.revenera.core.designsystem.ReVeneraTopBar
import com.github.gwx90.revenera.core.designsystem.ReVeneraWavyProgressIndicator
import com.github.gwx90.revenera.feature.details.ui.ComicCard
import com.github.gwx90.revenera.feature.details.ui.ComicCardGrid
import com.github.gwx90.revenera.feature.details.ui.ComicGridFooter
import com.github.gwx90.revenera.feature.details.ui.ComicOptionChips
import com.github.gwx90.revenera.feature.details.ui.comicGridColumns
import com.github.gwx90.revenera.feature.details.ui.sharedCoverKeys

/** Shared text enters aggregate search without changing the saved default source. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchRoute(
    onBack: () -> Unit,
    onOpenComic: OpenComic,
    initialSourceKey: String? = null,
    initialQuery: String = "",
    initialOptions: List<String> = emptyList(),
    viewModel: SearchViewModel = hiltViewModel(),
    sharedText: String? = null,
) {
    LaunchedEffect(initialSourceKey, initialQuery, initialOptions, sharedText) {
        if (sharedText.isNullOrBlank()) viewModel.start(initialSourceKey, initialQuery, initialOptions)
        else viewModel.start(AGGREGATED, sharedText.trim())
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val haptics = LocalReVeneraHaptics.current
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.error) {
        state.error?.let {
            snackbar.showSnackbar(it)
            viewModel.dismissError()
        }
    }
    var confirmClear by remember { mutableStateOf(false) }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            ReVeneraTopBar(title = "搜索", scrollBehavior = scrollBehavior, onBack = onBack) {
                SearchSourceMenu(state.sources, state.sourceKey) { viewModel.selectSource(it) }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            ReVeneraSearchField(
                value = state.query,
                onValueChange = viewModel::setQuery,
                placeholder = "搜索漫画",
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                onSearch = viewModel::submit,
                clearDescription = "清空输入",
            )
            val source = state.optionSource
            val language = state.language
            if (source != null && state.groups.isNotEmpty()) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ComicOptionChips(
                        state.groups, state.selection, viewModel::selectOption,
                        translate = { source.translate(it, language) },
                    )
                }
            }
            when {
                state.direct.isNotEmpty() || state.suggestions.isNotEmpty() -> LazyColumn(
                    Modifier.padding(horizontal = 12.dp),
                ) {
                    itemsIndexed(state.direct, key = { _, link -> "direct:${link.source.key}:${link.id}" }) { i, link ->
                        ReVeneraListItem(
                            index = i,
                            count = state.direct.size,
                            onClick = { onOpenComic(link.source.key, link.id, "", "", "") },
                            supporting = { Text(link.id) },
                        ) { Text("打开 ${link.source.name}", style = MaterialTheme.typography.bodyLargeEmphasized) }
                    }
                    itemsIndexed(state.suggestions, key = { _, tag -> "tag:${tag.raw}" }) { i, tag ->
                        ReVeneraListItem(
                            index = i,
                            count = state.suggestions.size,
                            onClick = { viewModel.useTag(tag) },
                            supporting = if (tag.translation == tag.raw) null else ({ Text(tag.raw) }),
                        ) { Text(tag.translation, style = MaterialTheme.typography.bodyLargeEmphasized) }
                    }
                }
                state.sections.isNotEmpty() -> LazyColumn(Modifier.padding(horizontal = 12.dp)) {
                    items(state.sections, key = { it.source.key }) { row ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(row.source.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMediumEmphasized)
                            TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); viewModel.expand(row.source.key) }) { Text("展开") }
                        }
                        when {
                            row.loading -> ReVeneraWavyProgressIndicator(Modifier.fillMaxWidth())
                            row.error != null -> {
                                Text(row.error, maxLines = 2, color = MaterialTheme.colorScheme.error)
                                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); viewModel.retry(row) }) {
                                    Text(if (row.challenge != null) "Cloudflare 验证并重试" else "重试")
                                }
                            }
                            row.comics.isEmpty() -> Text("没有结果")
                            else -> {
                                val keys = remember(row.source.key, row.comics) {
                                    row.comics.sharedCoverKeys("search.aggregate." + row.source.key)
                                }
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    itemsIndexed(row.comics, key = { i, _ -> keys[i] }) { i, comic ->
                                        ComicCard(comic, keys[i], onOpenComic, Modifier.width(116.dp))
                                    }
                                }
                            }
                        }
                    }
                }
                state.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    ReVeneraLoadingIndicator()
                }
                !state.submitted && state.history.isNotEmpty() -> HistorySection(
                    history = state.history,
                    onUse = viewModel::useHistory,
                    onDelete = viewModel::deleteHistory,
                    onClear = { confirmClear = true },
                )
                !state.submitted -> ReVeneraEmptyState(title = "输入漫画名、链接或 ID", modifier = Modifier.fillMaxSize())
                state.results.isEmpty() && !state.hasMore -> ReVeneraEmptyState(title = "没有结果", modifier = Modifier.fillMaxSize())
                else -> BoxWithConstraints(Modifier.fillMaxSize()) {
                    ComicCardGrid(
                        comics = state.results,
                        origin = "search.single",
                        columns = comicGridColumns(maxWidth),
                        onClick = onOpenComic,
                        footer = { ComicGridFooter(state.loadingMore, state.hasMore, viewModel::loadMore) },
                    )
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("清空搜索历史") },
            text = { Text("确定清空全部搜索历史吗？") },
            confirmButton = {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = {
                    haptics.tap()
                    confirmClear = false
                    viewModel.clearHistory()
                }) { Text("清空") }
            },
            dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); confirmClear = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun HistorySection(
    history: List<String>,
    onUse: (String) -> Unit,
    onDelete: (String) -> Unit,
    onClear: () -> Unit,
) {
    val haptics = LocalReVeneraHaptics.current
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("搜索历史", style = MaterialTheme.typography.labelLargeEmphasized, modifier = Modifier.weight(1f))
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); onClear() }) { Text("清空") }
            }
        }
        itemsIndexed(history, key = { _, keyword -> keyword }) { index, keyword ->
            ReVeneraListItem(
                index = index,
                count = history.size,
                onClick = { onUse(keyword) },
                trailing = {
                    IconButton(shapes = IconButtonDefaults.shapes(), onClick = { haptics.tap(); onDelete(keyword) }) {
                        Icon(Icons.Filled.Clear, contentDescription = "删除 $keyword")
                    }
                },
            ) { Text(keyword) }
        }
    }
}

@Composable
private fun SearchSourceMenu(sources: List<SearchSource>, selected: String, onSelect: (String) -> Unit) {
    val haptics = LocalReVeneraHaptics.current
    var expanded by remember { mutableStateOf(false) }
    val options = remember(sources) { listOf(SearchSource(AGGREGATED, "聚合搜索")) + sources }
    Box {
        FilledTonalButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); expanded = true }) {
            Text(
                options.firstOrNull { it.key == selected }?.name ?: "选择搜索源",
                modifier = Modifier.widthIn(max = 120.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelLargeEmphasized,
            )
            Icon(Icons.Filled.ArrowDropDown, contentDescription = "切换搜索源")
        }
        ReVeneraMenu(expanded, onDismissRequest = { expanded = false }) {
            options.forEach { source ->
                ReVeneraMenuOption(
                    text = source.name,
                    selected = source.key == selected,
                    onClick = {
                        expanded = false
                        if (source.key != selected) onSelect(source.key)
                    },
                )
            }
        }
    }
}
