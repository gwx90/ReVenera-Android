@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.favorites.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.gwx90.revenera.core.designsystem.ComicGridSpec
import com.github.gwx90.revenera.core.designsystem.LocalFloatingDockInset
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.OpenComic
import com.github.gwx90.revenera.core.designsystem.ReVeneraBreakpoints
import com.github.gwx90.revenera.core.designsystem.ReVeneraButtonGroup
import com.github.gwx90.revenera.core.designsystem.ReVeneraEmptyState
import com.github.gwx90.revenera.core.designsystem.ReVeneraFilterToggle
import com.github.gwx90.revenera.core.designsystem.ReVeneraListItem
import com.github.gwx90.revenera.core.designsystem.ReVeneraLoadingIndicator
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenu
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenuAction
import com.github.gwx90.revenera.core.designsystem.ReVeneraSearchField
import com.github.gwx90.revenera.core.designsystem.ReVeneraTextField
import com.github.gwx90.revenera.core.designsystem.ReVeneraTopBar
import com.github.gwx90.revenera.core.designsystem.effectsSpec
import com.github.gwx90.revenera.core.designsystem.sharedCoverKey
import com.github.gwx90.revenera.core.designsystem.spatialSpec
import com.github.gwx90.revenera.core.model.ComicDisplayMode
import com.github.gwx90.revenera.core.model.FavoriteClickAction
import com.github.gwx90.revenera.core.model.FavoriteComic
import com.github.gwx90.revenera.feature.library.ui.ComicCollectionItem
import com.github.gwx90.revenera.feature.library.ui.ComicDisplayToggle
import com.github.gwx90.revenera.feature.library.ui.ComicSelectionAction
import com.github.gwx90.revenera.feature.library.ui.ComicSelectionBar
import com.github.gwx90.revenera.feature.library.ui.ProvideSwipeNeighbors
import com.github.gwx90.revenera.feature.library.ui.RemovalFab
import com.github.gwx90.revenera.feature.library.ui.rememberRemovalTimeout
import com.github.gwx90.revenera.feature.library.ui.rememberUndoAnchor
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FavoritesRoute(
    onOpenComic: OpenComic,
    onResumeComic: (sourceKey: String, comicId: String, ep: Int, page: Int, chapterGroup: Int?) -> Unit,
    viewModel: FavoritesViewModel = hiltViewModel(),
) {
    var network by rememberSaveable { mutableStateOf(false) }
    if (network) {
        BackHandler { network = false }
        NetworkFavoritesRoute({ network = false }, onOpenComic)
        return
    }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val hidden by viewModel.removal.hidden.collectAsStateWithLifecycle()
    val query by viewModel.query.collectAsStateWithLifecycle()
    val progress by viewModel.progress.collectAsStateWithLifecycle()
    val folder = state.folders.find { it.folderName == state.selectedFolder }
    val books = remember(state.items, hidden) { state.items.filterNot { it.itemKey in hidden } }
    var selection by remember(state.selectedFolder, query, progress) { mutableStateOf(FavoriteSelection()) }
    val selected = remember(books, selection) { books.filter { it.itemKey in selection.keys } }
    LaunchedEffect(books, selection) {
        if (selected.size != selection.keys.size) {
            val keys = selected.mapTo(mutableSetOf()) { it.itemKey }
            selection = FavoriteSelection(keys, selection.anchor?.takeIf { it in keys })
        }
    }
    val choosing = selected.isNotEmpty()
    val grid = rememberLazyGridState()
    val anchor = rememberUndoAnchor(grid, books.firstOrNull()?.itemKey, state.selectedFolder, query, progress, state.displayMode)
    val sortable = folder != null && query.isBlank() && progress == FavoriteProgress.ALL && hidden.isEmpty()
    var sorting by remember(state.selectedFolder, sortable) { mutableStateOf(false) }
    var move by remember { mutableStateOf<Boolean?>(null) }
    var sync by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val timeout = rememberRemovalTimeout()
    val haptics = LocalReVeneraHaptics.current
    var resumeJob by remember { mutableStateOf<Job?>(null) }
    val resolver = LocalContext.current.contentResolver
    var exportName by rememberSaveable { mutableStateOf<String?>(null) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) exportName?.let { viewModel.exportFolder(resolver, uri, it) }
        exportName = null
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importFolder(resolver, uri)
    }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            viewModel.clearMessage()
        }
    }
    BackHandler(choosing || sorting) {
        selection = FavoriteSelection()
        sorting = false
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = ReVeneraBreakpoints.isDualPane(maxWidth)
        val aboveDock = Modifier.offset(y = -LocalFloatingDockInset.current)
        val sidebar: @Composable () -> Unit = {
            FavoriteFolderList(state, viewModel) {
                viewModel.selectFolder(it)
                if (!wide) scope.launch { drawer.close() }
            }
        }
        val body: @Composable () -> Unit = {
            Scaffold(
                modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
                topBar = {
                    ReVeneraTopBar(
                        title = folder?.folderName ?: "全部收藏",
                        scrollBehavior = scrollBehavior,
                        actions = {
                            if (!wide) IconButton(shapes = IconButtonDefaults.shapes(), onClick = { haptics.tap(); scope.launch { drawer.open() } }) {
                                Icon(Icons.Default.Menu, "收藏夹")
                            }
                            if (!sorting && !choosing) ComicDisplayToggle(state.displayMode, viewModel::setDisplayMode)
                            IconButton(shapes = IconButtonDefaults.shapes(), onClick = { haptics.tap(); viewModel.openCreateDialog() }) {
                                Icon(Icons.Default.Add, "新建收藏夹")
                            }
                            Box {
                                IconButton(shapes = IconButtonDefaults.shapes(), onClick = { haptics.tap(); menu = true }) { Icon(Icons.Default.MoreVert, "收藏操作") }
                                ReVeneraMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                    ReVeneraMenuAction(text = "导入收藏夹 JSON", onClick = {
                                        menu = false
                                        importer.launch(arrayOf("application/json", "text/plain"))
                                    })
                                    if (folder != null) {
                                        ReVeneraMenuAction(text = "重命名或删除收藏夹", enabled = hidden.isEmpty(), onClick = {
                                            menu = false
                                            viewModel.openRenameDialog(folder)
                                        })
                                        ReVeneraMenuAction(text = "导出收藏夹 JSON", enabled = hidden.isEmpty(), onClick = {
                                            menu = false
                                            exportName = folder.folderName
                                            export.launch("${folder.folderName}.json")
                                        })
                                        ReVeneraMenuAction(text = "同步网络收藏夹", onClick = {
                                            menu = false
                                            sync = folder.folderName
                                        })
                                        ReVeneraMenuAction(text = "长按拖拽排序", enabled = sortable && !choosing, onClick = {
                                            menu = false
                                            sorting = true
                                        })
                                        ReVeneraMenuAction(text = "反转顺序", enabled = sortable && !choosing && !sorting, onClick = {
                                            menu = false
                                            viewModel.orderItems(folder.folderName, books.reversed())
                                        })
                                    }
                                    ReVeneraMenuAction(text = "刷新当前列表", enabled = !state.refreshing, onClick = {
                                        menu = false
                                        viewModel.refresh(books)
                                    })
                                    ReVeneraMenuAction(
                                        text = if (state.clickAction == FavoriteClickAction.READ) "点击行为：直接阅读" else "点击行为：查看详情",
                                        onClick = {
                                            menu = false
                                            viewModel.toggleClickAction()
                                        },
                                    )
                                }
                            }
                        },
                    )
                },
                snackbarHost = { SnackbarHost(snackbar, aboveDock) },
                floatingActionButtonPosition = if (choosing) FabPosition.Center else FabPosition.End,
                floatingActionButton = {
                    if (!choosing) RemovalFab(viewModel.removal, aboveDock)
                    else ComicSelectionBar(viewModel.removal, aboveDock) {
                        ComicSelectionAction("移动") { move = true }
                        ComicSelectionAction("复制") { move = false }
                        ComicSelectionAction("下载") { viewModel.download(selected) }
                        ComicSelectionAction("删除") {
                            viewModel.stageRemoval(selected, timeout, anchor)
                            selection = FavoriteSelection()
                        }
                    }
                },
            ) { padding ->
                Row(Modifier.fillMaxSize().padding(padding)) {
                    if (wide) {
                        sidebar()
                        VerticalDivider()
                    }
                    Column(Modifier.weight(1f)) {
                        FavoritesModeSwitch(network = false, onSwitch = { network = true })
                        if (state.refreshing) ReVeneraLoadingIndicator(Modifier.align(Alignment.CenterHorizontally))
                        when {
                            sorting -> TextButton(
                                onClick = { haptics.tap(); sorting = false },
                                modifier = Modifier.padding(horizontal = 12.dp),
                                shapes = ButtonDefaults.shapes(),
                            ) { Text("长按拖拽排序 · 完成") }
                            choosing -> Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.select(); selection = FavoriteSelection() }) { Text("取消 (${selected.size})") }
                                TextButton(shapes = ButtonDefaults.shapes(), onClick = {
                                    haptics.select()
                                    selection = FavoriteSelection(books.mapTo(mutableSetOf()) { it.itemKey })
                                }) { Text("全选") }
                                TextButton(
                                    shapes = ButtonDefaults.shapes(), enabled = !state.refreshing,
                                    onClick = { haptics.tap(); viewModel.refresh(selected) },
                                ) { Text("刷新") }
                            }
                            else -> {
                                ReVeneraSearchField(
                                    value = query,
                                    onValueChange = { viewModel.query.value = it },
                                    placeholder = "搜索标题、作者或标签",
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                )
                                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FavoriteProgress.entries.forEach { filter ->
                                        ReVeneraFilterToggle(
                                            checked = progress == filter,
                                            onCheckedChange = { viewModel.progress.value = filter },
                                            label = filter.label,
                                        )
                                    }
                                }
                            }
                        }
                        FavoriteGrid(state, books, grid, selection, sorting, onOrder = { ordered ->
                            folder?.let { viewModel.orderItems(it.folderName, ordered) }
                        }, onRemove = { viewModel.stageRemoval(listOf(it), timeout, anchor) }, onDetails = { comic, key ->
                            onOpenComic(comic.sourceKey, comic.comicId, comic.name, comic.coverPath, key)
                        }, onLongPress = {
                            selection = selection.extend(books, it.itemKey)
                        }, onTap = { comic, sharedKey ->
                            resumeJob?.cancel()
                            when {
                                choosing -> selection = selection.toggle(comic.itemKey)
                                state.clickAction == FavoriteClickAction.READ -> resumeJob = scope.launch {
                                    val record = viewModel.resolveResume(comic)
                                    onResumeComic(comic.sourceKey, comic.comicId, record?.ep ?: 1,
                                        record?.page ?: 1, record?.chapterGroup)
                                }
                                else -> onOpenComic(comic.sourceKey, comic.comicId, comic.name, comic.coverPath, sharedKey)
                            }
                        })
                    }
                }
            }
        }
        if (wide) body() else ModalNavigationDrawer(
            drawerState = drawer,
            drawerContent = { ModalDrawerSheet { sidebar() } },
            gesturesEnabled = drawer.isOpen || (!sorting && !choosing),
            content = body,
        )
    }
    sync?.let { FolderSyncDialog(it) { sync = null } }
    move?.let { moving ->
        AlertDialog(
            onDismissRequest = { move = null },
            title = { Text(if (moving) "移动到" else "复制到") },
            text = {
                LazyColumn {
                    itemsIndexed(state.folders) { _, target ->
                        TextButton(shapes = ButtonDefaults.shapes(), enabled = selected.any { it.folderName != target.folderName }, onClick = {
                            haptics.tap()
                            viewModel.transfer(selected, target.folderName, moving)
                            selection = FavoriteSelection()
                            move = null
                        }) { Text(target.folderName) }
                    }
                }
            },
            confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); move = null }) { Text("取消") } },
        )
    }
    FolderEditorDialog(state.editor, viewModel::updateEditorValue, viewModel::dismissEditor,
        viewModel::submitEditor, viewModel::requestDeleteFolder)
    state.pendingDeleteFolder?.let { name ->
        AlertDialog(
            onDismissRequest = viewModel::dismissDeleteFolder,
            title = { Text("删除收藏夹「$name」？") },
            text = { Text("收藏夹里的漫画记录会一并删除，此操作无法撤销。") },
            confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); viewModel.confirmDeleteFolder() }) { Text("删除") } },
            dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); viewModel.dismissDeleteFolder() }) { Text("取消") } },
        )
    }
}

@Composable
internal fun FavoritesModeSwitch(network: Boolean, onSwitch: () -> Unit) {
    ReVeneraButtonGroup(
        options = listOf(false, true),
        selected = network,
        onSelect = { onSwitch() },
        label = { if (it) "网络收藏" else "本地收藏" },
        modifier = Modifier.padding(horizontal = 12.dp),
    )
}

@Composable
private fun FavoriteFolderList(state: FavoritesUiState, viewModel: FavoritesViewModel, select: (String?) -> Unit) {
    val haptics = LocalReVeneraHaptics.current
    LazyColumn(
        Modifier.width(256.dp).fillMaxHeight(),
        contentPadding = PaddingValues(12.dp, 8.dp, 12.dp, 8.dp + LocalFloatingDockInset.current),
    ) {
        val count = state.folders.size + 1
        item {
            ReVeneraListItem(0, count, selected = state.showingAll, onClick = { select(null) }) { Text("全部") }
        }
        itemsIndexed(state.folders, key = { _, folder -> folder.folderName }) { index, folder ->
            ReVeneraListItem(
                index = index + 1,
                count = count,
                modifier = Modifier.animateItem(
                    fadeInSpec = effectsSpec(), placementSpec = spatialSpec(), fadeOutSpec = effectsSpec(),
                ),
                selected = state.selectedFolder == folder.folderName,
                onClick = { select(folder.folderName) },
                trailing = {
                    Row {
                        for (step in listOf(-1, 1)) {
                            val target = index + step
                            IconButton(shapes = IconButtonDefaults.shapes(), enabled = target in state.folders.indices, onClick = {
                                haptics.select()
                                val order = state.folders.map { it.folderName }.toMutableList()
                                order.add(target, order.removeAt(index))
                                viewModel.orderFolders(order)
                            }) {
                                if (step < 0) Icon(Icons.Default.KeyboardArrowUp, "上移")
                                else Icon(Icons.Default.KeyboardArrowDown, "下移")
                            }
                        }
                    }
                },
            ) { Text(folder.folderName, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun FavoriteGrid(
    state: FavoritesUiState,
    books: List<FavoriteComic>,
    grid: LazyGridState,
    selection: FavoriteSelection,
    sorting: Boolean,
    onOrder: (List<FavoriteComic>) -> Unit,
    onDetails: (FavoriteComic, String) -> Unit,
    onRemove: (FavoriteComic) -> Unit,
    onLongPress: (FavoriteComic) -> Unit,
    onTap: (FavoriteComic, String) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (state.loading) return@BoxWithConstraints ReVeneraLoadingIndicator()
        if (books.isEmpty()) return@BoxWithConstraints ReVeneraEmptyState(
            title = "暂无收藏", hint = "检查筛选条件或在详情页加入收藏", icon = Icons.Default.Favorite,
        )
        val brief = state.displayMode == ComicDisplayMode.BRIEF
        val haptics = LocalReVeneraHaptics.current
        val reserve = if (selection.keys.isEmpty()) 0.dp else 80.dp
        var dragging by remember(books, sorting) { mutableIntStateOf(-1) }
        var offset by remember(books, sorting) { mutableStateOf(Offset.Zero) }
        val drag = if (!sorting) Modifier else Modifier.pointerInput(books) {
            fun at(point: Offset) = grid.layoutInfo.visibleItemsInfo.firstOrNull {
                point.x >= it.offset.x && point.x < it.offset.x + it.size.width &&
                    point.y >= it.offset.y && point.y < it.offset.y + it.size.height
            }?.index
            var start = Offset.Zero
            detectDragGesturesAfterLongPress(
                onDragStart = {
                    start = it
                    offset = Offset.Zero
                    dragging = at(it) ?: -1
                    if (dragging >= 0) haptics.longPress()
                },
                onDragCancel = { dragging = -1 },
                onDragEnd = {
                    val target = at(start + offset)
                    if (target != null && target in books.indices && dragging in books.indices && dragging != target) {
                        haptics.select()
                        onOrder(books.toMutableList().apply { add(target, removeAt(dragging)) })
                    }
                    dragging = -1
                },
            ) { change, delta ->
                change.consume()
                offset += delta
            }
        }
        ProvideSwipeNeighbors(grid, enabled = !brief) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(if (brief) ComicGridSpec.brief(maxWidth, state.tileScale).columns else 1),
                state = grid,
                contentPadding = PaddingValues(12.dp, 12.dp, 12.dp, 12.dp + LocalFloatingDockInset.current + reserve),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(if (brief) 12.dp else 2.dp),
                modifier = Modifier.fillMaxSize().then(drag),
            ) {
                itemsIndexed(books, key = { _, comic -> comic.itemKey }) { index, comic ->
                    val selected = comic.itemKey in selection.keys
                    val moving = index == dragging
                    val sharedKey = remember(state.showingAll, comic.folderName, comic.sourceKey, comic.comicId) {
                        val section = if (state.showingAll) "favorites.all" else "favorites.folder"
                        sharedCoverKey("$section:${comic.folderName}", comic.sourceKey, comic.comicId)
                    }
                    ComicCollectionItem(
                        index, books.size, brief, comic.coverPath, comic.sourceKey, comic.comicId, sharedKey,
                        comic.name, comic.author, comic.folderName,
                        itemKey = comic.itemKey,
                        selected = selected, selecting = selection.keys.isNotEmpty(), sorting = sorting,
                        onClick = { onTap(comic, sharedKey) }, onLongClick = { onLongPress(comic) },
                        onDetails = { onDetails(comic, sharedKey) },
                        onSelect = { onLongPress(comic) }, onDelete = { onRemove(comic) },
                        modifier = Modifier.animateItem(
                            fadeInSpec = effectsSpec(), placementSpec = spatialSpec(), fadeOutSpec = effectsSpec(),
                        )
                            .zIndex(if (moving) 1f else 0f)
                            .graphicsLayer {
                                translationX = if (moving) offset.x else 0f
                                translationY = if (moving) offset.y else 0f
                            },
                    )
                }
            }
        }
    }
}

@Composable
private fun FolderEditorDialog(
    editor: FolderEditor?,
    onValueChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onSubmit: () -> Unit,
    onRequestDelete: (String) -> Unit,
) {
    val haptics = LocalReVeneraHaptics.current
    if (editor == null) return
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(if (editor.mode == FolderEditorMode.CREATE) "新建收藏夹" else "重命名收藏夹")
        },
        text = {
            Column {
                ReVeneraTextField(
                    value = editor.value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    label = { Text("收藏夹名称") },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (editor.mode == FolderEditorMode.RENAME) {
                    TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); editor.originalName?.let(onRequestDelete) }) {
                        Text("删除收藏夹", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); onSubmit() }, enabled = editor.value.isNotBlank()) { Text("保存") }
        },
        dismissButton = {
            TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); onDismiss() }) { Text("取消") }
        },
    )
}
