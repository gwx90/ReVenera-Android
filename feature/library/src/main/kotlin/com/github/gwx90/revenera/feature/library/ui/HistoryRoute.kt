@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.library.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FabPosition
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.gwx90.revenera.core.designsystem.ComicGridSpec
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.OpenComic
import com.github.gwx90.revenera.core.designsystem.ReVeneraEmptyState
import com.github.gwx90.revenera.core.designsystem.ReVeneraLoadingIndicator
import com.github.gwx90.revenera.core.designsystem.ReVeneraTopBar
import com.github.gwx90.revenera.core.designsystem.effectsSpec
import com.github.gwx90.revenera.core.designsystem.sharedCoverKey
import com.github.gwx90.revenera.core.designsystem.spatialSpec
import com.github.gwx90.revenera.core.model.ComicDisplayMode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryRoute(
    onBack: (() -> Unit)? = null,
    onOpenComic: OpenComic,
    onResumeComic: (sourceKey: String, comicId: String, ep: Int, page: Int, chapterGroup: Int?) -> Unit,
    viewModel: HistoryViewModel = hiltViewModel(),
) {
    val haptics = LocalReVeneraHaptics.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val timeout = rememberRemovalTimeout()
    val selecting = state.selected.isNotEmpty()
    val host = remember { SnackbarHostState() }
    val grid = rememberLazyGridState()
    val anchor = rememberUndoAnchor(grid, state.records.firstOrNull()?.key, state.displayMode)
    val brief = state.displayMode == ComicDisplayMode.BRIEF
    BackHandler(enabled = selecting) { viewModel.deselect() }
    LaunchedEffect(state.message) {
        state.message?.let {
            host.showSnackbar(it)
            viewModel.dismissMessage()
        }
    }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        floatingActionButtonPosition = if (selecting) FabPosition.Center else FabPosition.End,
        floatingActionButton = {
            if (!selecting) RemovalFab(viewModel.removals)
            else ComicSelectionBar(viewModel.removals) {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.select(); viewModel.selectAll() }) { Text("全选") }
                IconButton(shapes = IconButtonDefaults.shapes(), onClick = {
                    haptics.tap()
                    viewModel.delete(state.records.filter { it.key in state.selected }, timeout, anchor = anchor)
                }) { Icon(Icons.Filled.Delete, "删除所选") }
            }
        },
        snackbarHost = { SnackbarHost(host) },
        topBar = {
            ReVeneraTopBar(
                title = if (selecting) "已选 ${state.selected.size}" else "阅读历史",
                scrollBehavior = scrollBehavior,
                onBack = if (onBack != null || selecting) ({
                    if (selecting) viewModel.deselect() else onBack?.invoke()
                }) else null,
                actions = {
                    if (!selecting && state.records.isNotEmpty()) {
                        ComicDisplayToggle(state.displayMode, viewModel::setDisplayMode)
                        val progress = state.refreshing
                        if (progress != null) Text(progress)
                        else IconButton(shapes = IconButtonDefaults.shapes(), onClick = { haptics.tap(); viewModel.refresh() }) {
                            Icon(Icons.Filled.Refresh, "刷新全部信息")
                        }
                        IconButton(shapes = IconButtonDefaults.shapes(), onClick = { haptics.tap(); viewModel.requestClear() }) {
                            Icon(Icons.Filled.Delete, "清空阅读历史")
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when {
                state.loading -> ReVeneraLoadingIndicator(modifier = Modifier.align(Alignment.Center))
                state.records.isEmpty() -> ReVeneraEmptyState(
                    icon = Icons.Filled.DateRange,
                    title = "还没有阅读记录",
                    hint = "打开任意漫画，阅读章节和页码会自动记录在这里",
                    modifier = Modifier.align(Alignment.Center),
                )
                else -> BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    ProvideSwipeNeighbors(grid, enabled = !brief) {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(if (brief) ComicGridSpec.brief(maxWidth, state.tileScale).columns else 1),
                            state = grid,
                            contentPadding = PaddingValues(12.dp, 12.dp, 12.dp, if (selecting) 92.dp else 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(if (brief) 12.dp else 2.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            itemsIndexed(state.records, key = { _, row -> row.key }) { index, record ->
                                val sharedKey = remember(record.sourceKey, record.comicId) {
                                    sharedCoverKey("history", record.sourceKey, record.comicId)
                                }
                                val details = { onOpenComic(record.sourceKey, record.comicId, record.title, record.cover, sharedKey) }
                                val toggle = { viewModel.toggle(record) }
                                ComicCollectionItem(
                                    index, state.records.size, brief, record.cover, record.sourceKey, record.comicId, sharedKey,
                                    record.title, record.subtitle, historyProgressLabel(record),
                                    itemKey = record.key,
                                    selected = record.key in state.selected, selecting = selecting,
                                    onClick = {
                                        if (selecting) toggle()
                                        else onResumeComic(record.sourceKey, record.comicId, record.ep, record.page, record.chapterGroup)
                                    },
                                    onLongClick = if (selecting || brief) toggle else details,
                                    onSelect = toggle, onDetails = details,
                                    onDelete = { viewModel.delete(listOf(record), timeout, anchor = anchor) },
                                    onRefresh = if (record.isLocal) null else ({ viewModel.refresh(record) }),
                                    refreshEnabled = state.refreshing == null,
                                    modifier = Modifier.animateItem(
                                        fadeInSpec = effectsSpec(), placementSpec = spatialSpec(), fadeOutSpec = effectsSpec(),
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (state.confirmClear) {
        AlertDialog(
            onDismissRequest = viewModel::dismissClear,
            title = { Text("清空阅读历史？") },
            text = { Text("将删除所选范围的阅读记录和进度，可在 ${timeout / 1000} 秒内撤销。") },
            confirmButton = {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); viewModel.clear(timeout, true) }) { Text("清空未收藏") }
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); viewModel.clear(timeout, false) }) { Text("清空全部") }
            },
            dismissButton = {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); viewModel.dismissClear() }) { Text("取消") }
            },
        )
    }
}
