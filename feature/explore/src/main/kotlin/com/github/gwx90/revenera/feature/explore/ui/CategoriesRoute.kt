@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.explore.ui

import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.gwx90.revenera.core.designsystem.LocalFloatingDockInset
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.OpenComic
import com.github.gwx90.revenera.core.designsystem.ReVeneraButtonGroup
import com.github.gwx90.revenera.core.designsystem.ReVeneraEmptyState
import com.github.gwx90.revenera.core.designsystem.ReVeneraLoadingIndicator
import com.github.gwx90.revenera.core.designsystem.ReVeneraTagButton
import com.github.gwx90.revenera.core.designsystem.ReVeneraTopBar
import com.github.gwx90.revenera.core.designsystem.spatialSpec
import com.github.gwx90.revenera.feature.details.data.CategoryPartType
import com.github.gwx90.revenera.feature.details.data.TagJump
import com.github.gwx90.revenera.feature.details.data.parsePageJump
import com.github.gwx90.revenera.feature.details.ui.ComicCardGrid
import com.github.gwx90.revenera.feature.details.ui.ComicGridFooter
import com.github.gwx90.revenera.feature.details.ui.ComicOptionChips
import com.github.gwx90.revenera.feature.details.ui.ComicTabs
import com.github.gwx90.revenera.feature.details.ui.comicGridColumns
import kotlinx.coroutines.launch

// The existing category destination already carries source, name and parameter through process recreation.
internal const val RANKING_TITLE = "排行榜"
internal const val RANKING_PARAM = "revenera://ranking"

/** Category index: chips of tags per source part, random parts refreshable. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CategoriesRoute(
    onOpenCategory: (sourceKey: String, category: String, param: String?, options: List<String>) -> Unit,
    onOpenSearch: (sourceKey: String?, query: String, options: List<String>) -> Unit,
    viewModel: CategoriesViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val haptics = LocalReVeneraHaptics.current
    val language = Locale.current.toLanguageTag()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.syncSources() }
    var selectedKey by rememberSaveable { mutableStateOf<String?>(null) }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            ReVeneraTopBar(title = "分类", scrollBehavior = scrollBehavior)
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (state.loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ReVeneraLoadingIndicator() }
                return@Column
            }
            if (state.sources.isEmpty()) {
                LaunchedEffect(Unit) { selectedKey = null }
                ReVeneraEmptyState(title = "还没有支持分类的源。", modifier = Modifier.fillMaxSize())
                return@Column
            }
            val sources = state.sources
            val keys = sources.map { it.sourceKey }
            // Scroll positions survive pager disposal and source reordering, not removal.
            val scrolls = keys.map { key(it) { rememberScrollState() } }
            val pager = remember(keys) {
                PagerState(currentPage = keys.indexOf(selectedKey).coerceAtLeast(0)) { keys.size }
            }
            val scope = rememberCoroutineScope()
            val spring = spatialSpec<Float>()
            LaunchedEffect(pager) {
                snapshotFlow { pager.settledPage }.collect { page ->
                    if (keys == viewModel.state.value.sources.map { it.sourceKey }) selectedKey = keys[page]
                }
            }
            ComicTabs(pager.currentPage) {
                sources.forEachIndexed { index, item ->
                    Tab(
                        selected = index == pager.currentPage,
                        onClick = {
                            haptics.select()
                            scope.launch { pager.animateScrollToPage(index, animationSpec = spring) }
                        },
                        text = { Text(sourceLabel(item.sourceKey, item.sourceName), maxLines = 1, style = MaterialTheme.typography.labelLargeEmphasized) },
                    )
                }
            }
            key(pager) {
                HorizontalPager(
                    state = pager,
                    modifier = Modifier.fillMaxSize(),
                    key = { keys[it] },
                    userScrollEnabled = keys.size > 1,
                ) { page ->
                    val current = sources[page]
                    val source = viewModel.source(current.sourceKey)
                    fun label(text: String) = source?.translate(text, language) ?: text
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(scrolls[page])
                            .padding(12.dp)
                            .padding(bottom = LocalFloatingDockInset.current),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(label(current.title), style = MaterialTheme.typography.titleMediumEmphasized)
                        if (current.hasRanking) {
                            FilledTonalButton(
                                shapes = ButtonDefaults.shapes(),
                                onClick = {
                                    haptics.tap()
                                    onOpenCategory(current.sourceKey, RANKING_TITLE, RANKING_PARAM, emptyList())
                                },
                            ) { Text(label(RANKING_TITLE), style = MaterialTheme.typography.labelLargeEmphasized) }
                        }
                        current.error?.let {
                            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                        current.parts.forEachIndexed { partIndex, part ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(label(part.name), style = MaterialTheme.typography.labelLargeEmphasized, modifier = Modifier.weight(1f))
                                when (part.type) {
                                    CategoryPartType.RANDOM -> IconButton(
                                        shapes = IconButtonDefaults.shapes(),
                                        onClick = { haptics.tap(); viewModel.refreshRandom(current.sourceKey, partIndex) },
                                    ) {
                                        Icon(Icons.Filled.Refresh, contentDescription = "换一批")
                                    }
                                    CategoryPartType.DYNAMIC -> if (part.loading) {
                                        ReVeneraLoadingIndicator(Modifier.size(32.dp))
                                    } else {
                                        IconButton(shapes = IconButtonDefaults.shapes(), onClick = { haptics.tap(); viewModel.loadDynamic(current.sourceKey) }) {
                                            Icon(Icons.Filled.Refresh, contentDescription = "重新加载")
                                        }
                                    }
                                    CategoryPartType.FIXED -> Unit
                                }
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                part.items.forEach { item ->
                                    ReVeneraTagButton(
                                        onClick = {
                                            val jump = parsePageJump(item.target, item.label)
                                            when (jump.kind) {
                                                TagJump.Kind.SEARCH ->
                                                    onOpenSearch(current.sourceKey, jump.keyword, jump.options)
                                                TagJump.Kind.CATEGORY ->
                                                    onOpenCategory(current.sourceKey, jump.keyword, jump.param, jump.options)
                                            }
                                        },
                                        label = label(item.label),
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

/** Comics of one category; up to 8 option groups as chips, more behind dropdowns. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CategoryComicsRoute(
    sourceKey: String,
    category: String,
    param: String?,
    onBack: () -> Unit,
    onOpenComic: OpenComic,
    initialOptions: List<String> = emptyList(),
    viewModel: CategoryComicsViewModel = hiltViewModel(),
) {
    val ranking = category == RANKING_TITLE && param == RANKING_PARAM
    LaunchedEffect(sourceKey, category, param, initialOptions) {
        if (ranking) viewModel.loadRanking(sourceKey)
        else viewModel.load(sourceKey, category, param, initialOptions)
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val haptics = LocalReVeneraHaptics.current
    val language = Locale.current.toLanguageTag()
    val source = viewModel.source(sourceKey)
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            ReVeneraTopBar(
                title = source?.translate(category, language) ?: category,
                scrollBehavior = scrollBehavior,
                onBack = onBack,
            ) {
                IconButton(shapes = IconButtonDefaults.shapes(), onClick = { haptics.tap(); viewModel.reload() }) {
                    Icon(Icons.Filled.Refresh, contentDescription = "刷新")
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (state.periods.isNotEmpty()) {
                val periods = state.periods
                ReVeneraButtonGroup(
                    options = periods.keys.toList(),
                    selected = state.selection.single(),
                    onSelect = { viewModel.selectOption(0, it) },
                    label = { key -> periods.getValue(key).let { source?.translate(it, language) ?: it } },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                )
            } else if (source != null && state.groups.isNotEmpty()) {
                val modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                val spacing = Arrangement.spacedBy(6.dp)
                if (state.groups.size <= 8) {
                    FlowRow(modifier, horizontalArrangement = spacing) {
                        ComicOptionChips(
                            state.groups, state.selection, viewModel::selectOption,
                            highlightSelection = true,
                            translate = { source.translate(it, language) },
                        )
                    }
                } else {
                    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = spacing) {
                        ComicOptionChips(
                            state.groups, state.selection, viewModel::selectOption,
                            translate = { source.translate(it, language) },
                        )
                    }
                }
            }
            when {
                state.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    ReVeneraLoadingIndicator()
                }
                state.error != null -> ReVeneraEmptyState(title = state.error.orEmpty(), modifier = Modifier.fillMaxSize())
                state.comics.isEmpty() && !state.hasMore -> ReVeneraEmptyState(title = "该分类下没有漫画", modifier = Modifier.fillMaxSize())
                else -> key(sourceKey, state.selection) {
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        val columns = comicGridColumns(maxWidth)
                        ComicCardGrid(
                            comics = state.comics,
                            origin = if (ranking) "explore.ranking" else "explore.category",
                            columns = columns,
                            onClick = onOpenComic,
                            footer = { ComicGridFooter(state.loadingMore, state.hasMore, viewModel::loadMore) },
                        )
                    }
                }
            }
        }
    }
}
