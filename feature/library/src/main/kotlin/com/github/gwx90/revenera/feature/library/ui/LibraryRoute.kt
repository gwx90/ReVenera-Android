@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.library.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.github.gwx90.revenera.core.database.entity.LocalComicEntity
import com.github.gwx90.revenera.core.designsystem.LocalFloatingDockInset
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraButtonGroup
import com.github.gwx90.revenera.core.designsystem.ReVeneraEmptyState
import com.github.gwx90.revenera.core.designsystem.ReVeneraListItem
import com.github.gwx90.revenera.core.designsystem.ReVeneraLoadingIndicator
import com.github.gwx90.revenera.core.designsystem.ReVeneraRadii
import com.github.gwx90.revenera.core.designsystem.ReVeneraSearchField
import com.github.gwx90.revenera.core.designsystem.ReVeneraTextField
import com.github.gwx90.revenera.core.designsystem.ReVeneraTopBar
import com.github.gwx90.revenera.core.designsystem.effectsSpec
import com.github.gwx90.revenera.core.designsystem.spatialSpec
import com.github.gwx90.revenera.core.storage.BookFormat
import com.github.gwx90.revenera.core.storage.ShelfImport
import com.github.gwx90.revenera.feature.details.ui.rememberComicImageLoader
import java.io.File

/** Host resolves (sourceKey, comicId) via LocalComicDao and opens ShelfFiles on IO. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryRoute(
    onBack: () -> Unit,
    onRead: (sourceKey: String, comicId: String) -> Unit,
    viewModel: ShelfViewModel = hiltViewModel(),
    onOpenDownloads: (() -> Unit)? = null,
) {
    val haptics = LocalReVeneraHaptics.current
    val books by viewModel.books.collectAsStateWithLifecycle(initialValue = emptyList())
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    var dialog by rememberSaveable { mutableStateOf(false) }
    var mode by rememberSaveable { mutableStateOf(ShelfImport.SINGLE) }
    var copy by rememberSaveable { mutableStateOf(true) }
    var folder by rememberSaveable { mutableStateOf("") }
    var database by rememberSaveable { mutableStateOf<Uri?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var byName by rememberSaveable { mutableStateOf(false) }
    var descending by rememberSaveable { mutableStateOf(true) }
    val timeout = rememberRemovalTimeout()
    val loader = rememberComicImageLoader()
    val hidden by viewModel.removals.hidden.collectAsStateWithLifecycle()
    var deleting by remember { mutableStateOf(emptyList<LocalComicEntity>()) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    val rows = remember(books, query, byName, descending, hidden) {
        val term = query.trim()
        val matches = books.filter { it.shelfKey !in hidden &&
            (it.title.contains(term, true) || it.subtitle.contains(term, true)) }
        val sorted = if (byName) matches.sortedBy { it.title.lowercase() } else matches.sortedBy { it.createdAt }
        if (descending) sorted.reversed() else sorted
    }
    val picked = rows.filter { it.shelfKey in selected }
    val tree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) viewModel.load(mode, uri, database, copy, folder)
    }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            if (mode == ShelfImport.EH) {
                database = uri
                tree.launch(null)
            } else viewModel.load(mode, uri, null, true, folder)
        }
    }
    val dockInset = LocalFloatingDockInset.current
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        floatingActionButton = { RemovalFab(viewModel.removals, Modifier.offset(y = -dockInset)) },
        topBar = {
            ReVeneraTopBar(title = "本地漫画", scrollBehavior = scrollBehavior, onBack = onBack) {
                if (onOpenDownloads != null) {
                    IconButton(shapes = IconButtonDefaults.shapes(), onClick = {
                        haptics.tap()
                        onOpenDownloads()
                    }) { Icon(DownloadQueueIcon, contentDescription = "下载队列") }
                }
                TextButton(shapes = ButtonDefaults.shapes(), enabled = !busy, onClick = { haptics.tap(); dialog = true }) { Text("导入") }
            }
        },
    ) { padding ->
        LazyVerticalGrid(
            // Keep two columns at 368.dp with the gap now outside the cards.
            GridCells.Adaptive(168.dp), Modifier.padding(padding).fillMaxSize(),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 96.dp + dockInset),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    if (picked.isEmpty()) {
                        ReVeneraSearchField(
                            value = query, onValueChange = { query = it; selected = emptySet() },
                            placeholder = "搜索书名或作者",
                        )
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            ReVeneraButtonGroup(
                                options = listOf(false, true), selected = byName, onSelect = { byName = it },
                                label = { if (it) "按名称" else "按时间" },
                            )
                            ReVeneraButtonGroup(
                                options = listOf(true, false), selected = descending, onSelect = { descending = it },
                                label = { if (it) "降序" else "升序" },
                            )
                        }
                    } else {
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.select(); selected = emptySet() }) { Text("取消选择 ${picked.size}") }
                            TextButton(shapes = ButtonDefaults.shapes(), enabled = !busy, onClick = { haptics.tap(); deleting = picked }) { Text("删除") }
                            BookFormat.entries.forEach { format ->
                                TextButton(
                                    shapes = ButtonDefaults.shapes(), enabled = !busy,
                                    onClick = { haptics.tap(); viewModel.export(picked, format) },
                                ) { Text("导出 $format") }
                            }
                            if (picked.size == 1) TextButton(
                                shapes = ButtonDefaults.shapes(), enabled = !busy,
                                onClick = { haptics.tap(); viewModel.saveFirstPage(picked.single()) },
                            ) { Text("保存首图") }
                        }
                    }
                    if (busy) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ReVeneraLoadingIndicator()
                            TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); viewModel.cancel() }) { Text("取消操作") }
                        }
                    } else if (message.isNotEmpty()) Text(message)
                    if (rows.isEmpty()) ReVeneraEmptyState(
                        title = if (query.isBlank()) "还没有本地漫画" else "没有匹配的漫画",
                        hint = if (query.isBlank()) "点右上角导入" else "试试其他书名或作者",
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            items(rows, key = { it.shelfKey }) { book ->
                val key = book.shelfKey
                val cardShape = RoundedCornerShape(ReVeneraRadii.DetailedComicCard)
                SwipeRemoval(
                    onRemove = { deleting = listOf(book) },
                    enabled = !busy && picked.isEmpty(),
                    shape = cardShape,
                    confirming = deleting.singleOrNull()?.shelfKey == key,
                    modifier = Modifier.animateItem(
                        fadeInSpec = effectsSpec(), placementSpec = spatialSpec(), fadeOutSpec = effectsSpec(),
                    ).padding(vertical = 4.dp),
                ) {
                    Card(
                        onClick = { haptics.tap(); onRead(book.sourceKey, book.comicId) },
                        shape = cardShape,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    ) {
                        Box(Modifier.padding(4.dp)) {
                            AsyncImage(
                                model = File(book.directory, book.cover), contentDescription = null, imageLoader = loader,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxWidth().aspectRatio(0.8f)
                                    .clip(RoundedCornerShape(ReVeneraRadii.DetailedComicCover)),
                            )
                            Surface(Modifier.align(Alignment.TopEnd), shape = MaterialTheme.shapes.medium) {
                                Checkbox(key in selected, { haptics.select(); selected = if (it) selected + key else selected - key })
                            }
                        }
                        Text(
                            book.title, Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            style = MaterialTheme.typography.titleSmallEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                        if (book.subtitle.isNotBlank()) Text(
                            book.subtitle, Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                            style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
    if (deleting.isNotEmpty()) ShelfDeletionDialog(deleting, { deleting = emptyList() }) { chapters, fav, history, disk ->
        viewModel.remove(deleting, chapters, fav, history, disk, timeout)
        selected = emptySet()
        deleting = emptyList()
    }
    if (dialog) AlertDialog(onDismissRequest = { dialog = false }, title = { Text("导入漫画") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                ShelfImport.entries.forEachIndexed { index, option ->
                    ReVeneraListItem(
                        index, ShelfImport.entries.size,
                        modifier = Modifier.selectable(mode == option, role = Role.RadioButton) {
                            if (mode != option) { haptics.select(); mode = option }
                        },
                        leading = { RadioButton(mode == option, onClick = null) },
                    ) { Text(option.label) }
                }
                if (mode in listOf(ShelfImport.SINGLE, ShelfImport.MULTIPLE, ShelfImport.EH)) {
                    ShelfOption("复制到应用目录", copy) { copy = it }
                }
                if (mode == ShelfImport.EH) Text("先选数据库，再选下载目录")
                ReVeneraTextField(value = folder, onValueChange = { folder = it }, label = { Text("同时加入收藏夹（可选）") })
            }
        },
        confirmButton = {
            TextButton(shapes = ButtonDefaults.shapes(), onClick = {
                haptics.tap()
                dialog = false
                when (mode) {
                    ShelfImport.ARCHIVE, ShelfImport.EH -> file.launch(arrayOf("*/*"))
                    ShelfImport.REBUILD -> viewModel.load(mode, null, null, true, folder)
                    else -> tree.launch(null)
                }
            }) { Text("继续") }
        }, dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); dialog = false }) { Text("取消") } })
}

private val DownloadQueueIcon = ImageVector.Builder("DownloadQueue", 24.dp, 24.dp, 24f, 24f).apply {
    path(
        stroke = SolidColor(Color.Black), strokeLineWidth = 2f,
        strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
    ) {
        moveTo(12f, 3f)
        verticalLineTo(15f)
        moveTo(7f, 10f)
        lineTo(12f, 15f)
        lineTo(17f, 10f)
        moveTo(4f, 16f)
        verticalLineTo(20f)
        horizontalLineTo(20f)
        verticalLineTo(16f)
    }
}.build()

@Composable
private fun ShelfDeletionDialog(
    books: List<LocalComicEntity>, dismiss: () -> Unit,
    confirm: (Set<String>, Boolean, Boolean, Boolean) -> Unit,
) {
    val haptics = LocalReVeneraHaptics.current
    val chapters = remember(books) { books.singleOrNull()?.chapterNames().orEmpty() }
    var partial by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var favorites by remember { mutableStateOf(false) }
    var history by remember { mutableStateOf(false) }
    var disk by remember { mutableStateOf(false) }
    val whole = !partial || selected.size == chapters.size
    AlertDialog(onDismissRequest = dismiss, title = { Text("删除 " + (books.singleOrNull()?.title ?: "${books.size} 本漫画")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (chapters.isNotEmpty()) {
                    ShelfOption("按章节删除", partial) { partial = it }
                    if (partial) chapters.forEach { (id, title) ->
                        ShelfOption(title, id in selected) { selected = if (it) selected + id else selected - id }
                    }
                }
                if (whole) {
                    ShelfOption("同时移出所有本地收藏夹", favorites) { favorites = it }
                    ShelfOption("同时删除阅读历史", history) { history = it }
                    ShelfOption("同时删除应用内文件", disk) { disk = it }
                }
                Text(if (whole) "撤销期结束后生效。外部原文件会保留。" else "撤销期结束后删除所选章节的应用内文件，保留外部原文件。")
            }
        },
        confirmButton = {
            TextButton(shapes = ButtonDefaults.shapes(), enabled = !partial || selected.isNotEmpty(), onClick = {
                haptics.tap()
                confirm(if (whole) emptySet() else selected, whole && favorites, whole && history, disk)
            }) { Text("删除") }
        },
        dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); dismiss() }) { Text("取消") } })
}

@Composable
private fun ShelfOption(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    val haptics = LocalReVeneraHaptics.current
    ReVeneraListItem(
        0, 1,
        modifier = Modifier.toggleable(checked, role = Role.Checkbox) { haptics.select(); change(it) },
        leading = { Checkbox(checked, onCheckedChange = null) },
    ) { Text(label) }
}
