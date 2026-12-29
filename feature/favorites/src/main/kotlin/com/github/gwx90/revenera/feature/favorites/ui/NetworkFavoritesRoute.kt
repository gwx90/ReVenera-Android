@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.favorites.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.gwx90.revenera.core.designsystem.LocalFloatingDockInset
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.OpenComic
import com.github.gwx90.revenera.core.designsystem.ReVeneraEmptyState
import com.github.gwx90.revenera.core.designsystem.ReVeneraFilterToggle
import com.github.gwx90.revenera.core.designsystem.ReVeneraLoadingIndicator
import com.github.gwx90.revenera.core.designsystem.ReVeneraTextField
import com.github.gwx90.revenera.core.designsystem.ReVeneraTopBar
import com.github.gwx90.revenera.core.designsystem.effectsSpec
import com.github.gwx90.revenera.core.designsystem.sharedCoverKey
import com.github.gwx90.revenera.core.designsystem.spatialSpec
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.feature.library.ui.ComicTile
import com.github.gwx90.revenera.feature.library.ui.RemovalFab
import com.github.gwx90.revenera.feature.library.ui.SwipeRemoval
import com.github.gwx90.revenera.feature.library.ui.rememberRemovalTimeout
import com.github.gwx90.revenera.feature.library.ui.rememberUndoAnchor

private enum class RemoteAction { Create, Delete, Remove, Transfer }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NetworkFavoritesRoute(
    onBack: () -> Unit,
    onOpenComic: OpenComic,
    vm: NetworkFavoritesViewModel = hiltViewModel(),
) {
    val haptics = LocalReVeneraHaptics.current
    val api = vm.selected
    val folder = vm.folder
    val active = !vm.busy
    val timeout = rememberRemovalTimeout()
    val hidden by vm.removal.hidden.collectAsStateWithLifecycle()
    val visible = remember(vm.comics, folder, hidden) { vm.comics.filterNot { vm.itemKey(it) in hidden } }
    val grid = key(api?.source?.key, folder) { rememberLazyGridState() }
    val anchor = rememberUndoAnchor(grid, visible.firstOrNull()?.let(vm::itemKey), api, folder)
    var action by remember(api, folder) { mutableStateOf<RemoteAction?>(null) }
    var target by remember { mutableStateOf<Comic?>(null) }
    val dockInset = LocalFloatingDockInset.current
    val refresh = rememberPullToRefreshState()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        floatingActionButton = { RemovalFab(vm.removal, Modifier.offset(y = -dockInset)) },
        topBar = {
            ReVeneraTopBar(
                title = "网络收藏",
                scrollBehavior = scrollBehavior,
                onBack = onBack,
                actions = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); vm.refresh() }, enabled = active) { Text("刷新") } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            FavoritesModeSwitch(network = true, onSwitch = onBack)
            LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(vm.sources, key = { it.source.key }) { source ->
                    ReVeneraFilterToggle(
                        checked = api == source, onCheckedChange = { vm.select(source) },
                        label = source.source.name, enabled = active,
                    )
                }
            }
            if (api != null) {
                if (api.multi) {
                    LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(vm.folders.keys.toList(), key = { it }) { id ->
                            ReVeneraFilterToggle(
                                checked = id == folder, onCheckedChange = { vm.selectFolder(id) },
                                label = vm.folders[id].orEmpty(), enabled = active,
                            )
                        }
                    }
                }
                LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!api.multi || folder != null) item {
                        TextButton(shapes = ButtonDefaults.shapes(), enabled = active, onClick = { haptics.tap(); action = RemoteAction.Transfer }) {
                            Text("转为本地收藏夹")
                        }
                    }
                    if (api.canCreate) item {
                        TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); action = RemoteAction.Create }, enabled = active) { Text("新建文件夹") }
                    }
                    if (api.canDelete && folder != null && folder != api.allId) item {
                        TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); action = RemoteAction.Delete }, enabled = active) { Text("删除文件夹") }
                    }
                }
            }
            if (vm.busy && !vm.isRefreshing) ReVeneraLoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
            PullToRefreshBox(
                isRefreshing = vm.isRefreshing,
                onRefresh = vm::refresh,
                enabled = active || vm.isRefreshing,
                modifier = Modifier.fillMaxSize(),
                state = refresh,
                indicator = {
                    PullToRefreshDefaults.LoadingIndicator(refresh, vm.isRefreshing, Modifier.align(Alignment.TopCenter))
                },
            ) {
                key(api?.source?.key, folder) {
                    LazyVerticalGrid(
                        GridCells.Adaptive(132.dp), state = grid,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(12.dp, 12.dp, 12.dp, 12.dp + dockInset),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        vm.failure?.let { error ->
                            item(span = { GridItemSpan(maxLineSpan) }) { Text(error) }
                        }
                        if (active && vm.failure == null && visible.isEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                ReVeneraEmptyState(title = when {
                                    api == null -> "没有支持网络收藏的漫画源"
                                    api.multi && folder == null -> "暂无网络收藏夹"
                                    else -> "暂无收藏"
                                })
                            }
                        }
                        items(visible, key = { it.id }) { comic ->
                            // Pages merge by ID in the ViewModel. Appending a page must not re-key earlier covers.
                            val sharedKey = remember(folder, comic.sourceKey, comic.id) {
                                val origin = if (folder == null) "favorites.network" else "favorites.network:$folder"
                                sharedCoverKey(origin, comic.sourceKey, comic.id)
                            }
                            val removable = api?.canRemove == true
                            SwipeRemoval(
                                onRemove = { vm.remove(comic, timeout, anchor) }, enabled = active && removable,
                                modifier = Modifier.animateItem(
                                    fadeInSpec = effectsSpec(), placementSpec = spatialSpec(), fadeOutSpec = effectsSpec(),
                                ),
                            ) {
                                ComicTile(
                                    comic.cover, comic.sourceKey, comic.id, comic.title,
                                    sharedKey = sharedKey,
                                    onClick = { onOpenComic(comic.sourceKey, comic.id, comic.title, comic.cover, sharedKey) },
                                    subtitle = comic.subtitle,
                                    deleteEnabled = active,
                                    onDelete = if (removable) ({
                                        target = comic
                                        action = RemoteAction.Remove
                                    }) else null,
                                )
                            }
                        }
                        if (vm.more) item(span = { GridItemSpan(maxLineSpan) }) {
                            TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); vm.next() }, enabled = active) { Text("加载更多") }
                        }
                    }
                }
            }
        }
    }
    val choice = action ?: return
    val dismiss = { action = null }
    val name = vm.folders[folder] ?: api?.source?.name.orEmpty()
    if (choice == RemoteAction.Transfer && api != null) {
        FolderSyncEditor(name, api, folder, dismiss)
        return
    }
    var input by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(when (choice) {
            RemoteAction.Create -> "新建网络收藏夹"
            RemoteAction.Delete -> "删除网络收藏夹「$name」及其中的收藏？"
            else -> "从网络收藏中移出「${target?.title}」？"
        }) },
        text = if (choice == RemoteAction.Create) ({
            ReVeneraTextField(value = input, onValueChange = { input = it }, singleLine = true, label = { Text("名称") })
        }) else null,
        confirmButton = {
            TextButton(shapes = ButtonDefaults.shapes(), enabled = choice != RemoteAction.Create || input.isNotBlank(), onClick = {
                haptics.tap()
                dismiss()
                when (choice) {
                    RemoteAction.Create -> vm.create(input.trim())
                    RemoteAction.Delete -> vm.delete()
                    RemoteAction.Remove -> target?.let { vm.remove(it, timeout, anchor) }
                    RemoteAction.Transfer -> Unit
                }
            }) { Text("确定") }
        },
        dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); dismiss() }) { Text("取消") } },
    )
}
