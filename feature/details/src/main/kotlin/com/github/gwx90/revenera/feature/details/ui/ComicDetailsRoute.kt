@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.details.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.OpenComic
import com.github.gwx90.revenera.core.designsystem.ReVeneraCountText
import com.github.gwx90.revenera.core.designsystem.ReVeneraFavoriteIcon
import com.github.gwx90.revenera.core.designsystem.ReVeneraLikeIcon
import com.github.gwx90.revenera.core.designsystem.ReVeneraListItem
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenu
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenuAction
import com.github.gwx90.revenera.core.designsystem.ReVeneraReactionPop
import com.github.gwx90.revenera.core.designsystem.ReVeneraSourceBadge
import com.github.gwx90.revenera.core.designsystem.ReVeneraSplitButton
import com.github.gwx90.revenera.core.designsystem.ReVeneraTagButton
import com.github.gwx90.revenera.core.designsystem.ReVeneraTextField
import com.github.gwx90.revenera.core.designsystem.ReVeneraTopBar
import com.github.gwx90.revenera.core.designsystem.ReVeneraWavyProgressIndicator
import com.github.gwx90.revenera.core.designsystem.sharedComicCover
import com.github.gwx90.revenera.core.designsystem.sharedCoverKey
import com.github.gwx90.revenera.core.image.ComicImage
import com.github.gwx90.revenera.core.model.ComicChapters
import com.github.gwx90.revenera.core.model.ComicDetails
import com.github.gwx90.revenera.feature.details.data.ChapterItem
import com.github.gwx90.revenera.feature.details.data.ComicDownload
import com.github.gwx90.revenera.feature.details.data.TagGroup
import com.github.gwx90.revenera.feature.details.data.TagJump
import com.github.gwx90.revenera.feature.details.data.chapterItems
import com.github.gwx90.revenera.feature.details.data.isCurrent
import com.github.gwx90.revenera.feature.details.data.isRead

/** Comic detail page: header, actions, tags, chapters and recommendations. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ComicDetailsRoute(
    sourceKey: String,
    comicId: String,
    onBack: () -> Unit,
    onOpenReader: OpenDetailsReader,
    onOpenComic: OpenComic,
    onSearchTag: (sourceKey: String, tag: String, options: List<String>) -> Unit,
    onOpenCategory: (sourceKey: String, category: String, param: String?, options: List<String>) -> Unit =
        { _, _, _, _ -> },
    initialTitle: String = "",
    initialCoverUrl: String = "",
    viewModel: ComicDetailsViewModel = hiltViewModel(),
    onDownload: (suspend (ComicDownload) -> Unit)? = null,
    sharedKey: String = "",
) {
    LaunchedEffect(sourceKey, comicId) { viewModel.load(sourceKey, comicId) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    val haptics = LocalReVeneraHaptics.current
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }
    LaunchedEffect(state.tagJump) {
        val jump = state.tagJump ?: return@LaunchedEffect
        when (jump.kind) {
            TagJump.Kind.CATEGORY -> onOpenCategory(sourceKey, jump.keyword, jump.param, jump.options)
            TagJump.Kind.SEARCH -> onSearchTag(sourceKey, jump.keyword, jump.options)
        }
        viewModel.consumeTagJump()
    }
    var menuOpen by remember { mutableStateOf(false) }
    var folderSheet by remember { mutableStateOf(false) }
    var ratingDialog by remember(sourceKey, comicId) { mutableStateOf(false) }
    var startMenu by remember { mutableStateOf(false) }
    var newFolder by rememberSaveable { mutableStateOf("") }
    val details = state.details?.takeIf { it.sourceKey == sourceKey && it.id == comicId }
    val actions = state.interactions
    var coverOpen by remember(actions) { mutableStateOf(false) }
    var commentsOpen by remember(actions) { mutableStateOf(false) }
    var downloadsOpen by remember(actions) { mutableStateOf(false) }
    val title = details?.title ?: initialTitle
    val cover = details?.cover?.ifBlank { initialCoverUrl } ?: initialCoverUrl
    if (actions != null && details != null) {
        if (coverOpen) CoverViewer(
            ComicImage(cover, sourceKey, comicId, thumbnail = true),
            { coverOpen = false }, { viewModel.saveCover(cover) },
        )
        if (commentsOpen) CommentPanel(actions) { commentsOpen = false }
        if (downloadsOpen) DownloadSheet(actions, onDownload) { downloadsOpen = false }
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            ReVeneraTopBar(
                title = title,
                scrollBehavior = scrollBehavior,
                onBack = onBack,
                actions = {
                    if (details != null && !details.isLocal) {
                        TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); downloadsOpen = true }) { Text("下载") }
                    }
                    Box {
                        IconButton(shapes = IconButtonDefaults.shapes(), onClick = { haptics.tap(); menuOpen = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = "更多")
                        }
                        ReVeneraMenu(menuOpen, { menuOpen = false }) {
                            fun copy(value: String) {
                                menuOpen = false
                                copyText(context, value)
                            }
                            ReVeneraMenuAction(
                                text = "复制标题", onClick = { copy(title) },
                                shape = MenuDefaults.leadingItemShape,
                            )
                            ReVeneraMenuAction(
                                text = "复制 ID", onClick = { copy(comicId) },
                                shape = MenuDefaults.middleItemShape,
                            )
                            ReVeneraMenuAction(
                                text = "复制链接", onClick = { copy(details?.url.orEmpty()) },
                                enabled = !details?.url.isNullOrBlank(),
                                shape = MenuDefaults.trailingItemShape,
                            )
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // The destination must exist before the source replies, including on a slow connection.
            if (details != null || cover.isNotBlank() || sharedKey.isNotBlank()) {
                item(key = "header") {
                    DetailsHeader(
                        sourceKey, comicId, title, cover, sharedKey, details, state,
                        open = { haptics.tap(); coverOpen = true },
                        save = { haptics.longPress(); viewModel.saveCover(cover) },
                        onRate = { haptics.tap(); ratingDialog = true },
                    )
                }
            }
            if (state.loading) {
                item { ReVeneraWavyProgressIndicator(Modifier.fillMaxWidth()) }
            } else if (details == null) {
                item { Text(state.error ?: "加载失败") }
            } else {
                item {
                    ActionBar(
                        state = state,
                        onRead = { state.resumeReading(onOpenReader) },
                        onStartOver = { details.openReaderAt(open = onOpenReader) },
                        startMenuOpen = startMenu,
                        onStartMenu = { startMenu = it },
                        onFavoriteClick = { folderSheet = true },
                        onFavoriteLongClick = viewModel::quickFavorite,
                        onLike = viewModel::toggleLike,
                        onRate = { ratingDialog = true },
                    )
                }
                if (state.tagGroups.isNotEmpty()) {
                    item {
                        TagsSection(
                            groups = state.tagGroups,
                            onTagClick = { namespace, value -> viewModel.openTag(namespace, value) },
                            onTagLongClick = { copyText(context, it) },
                        )
                    }
                }
                item {
                    ChaptersSection(
                        details = details,
                        state = state,
                        onSelectGroup = viewModel::selectGroup,
                        onToggleReverse = viewModel::toggleReverse,
                        onToggleShowAll = viewModel::toggleShowAll,
                        onOpenChapter = { chapter -> viewModel.openChapter(chapter, onOpenReader) },
                    )
                }
                if (actions != null) {
                    item { CommentPreview(actions) { commentsOpen = true } }
                    item {
                        Thumbnails(actions, state.historyReady && !state.missingProgress) { index ->
                            state.resumeReading(onOpenReader, index)
                        }
                    }
                }
                if (details.recommend.isNotEmpty()) {
                    item {
                        Column {
                            Text("相关推荐", style = MaterialTheme.typography.titleMediumEmphasized)
                            val keys = remember(sourceKey, comicId, details.recommend) {
                                details.recommend.sharedCoverKeys(sharedCoverKey("details.related", sourceKey, comicId))
                            }
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                itemsIndexed(details.recommend, key = { i, _ -> keys[i] }) { i, comic ->
                                    Column(Modifier.width(104.dp)) {
                                        Box(Modifier.fillMaxWidth().aspectRatio(0.7f)) {
                                            ComicCover(
                                                url = comic.cover,
                                                sourceKey = comic.sourceKey,
                                                comicId = comic.id,
                                                modifier = Modifier
                                                    .sharedComicCover(keys[i], ComicCoverShape)
                                                    .fillMaxSize()
                                                    .clickable {
                                                        haptics.tap()
                                                        onOpenComic(comic.sourceKey, comic.id, comic.title, comic.cover, keys[i])
                                                    },
                                            )
                                        }
                                        Text(
                                            text = comic.title,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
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

    if (folderSheet) {
        ModalBottomSheet(onDismissRequest = { folderSheet = false }) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("收藏到文件夹", style = MaterialTheme.typography.titleMediumEmphasized)
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    itemsIndexed(state.folders, key = { _, folder -> folder.folderName }) { index, folder ->
                        val checked = folder.folderName in state.favoriteFolders
                        ReVeneraListItem(
                            index, state.folders.size, selected = checked,
                            leading = {
                                key(sourceKey, comicId, folder.folderName, state.favoritesReady) {
                                    ReVeneraReactionPop(active = checked) {
                                        Checkbox(checked, onCheckedChange = null)
                                    }
                                }
                            },
                            onClick = { viewModel.toggleFolder(folder.folderName) },
                        ) { Text(folder.folderName) }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ReVeneraTextField(
                        value = newFolder,
                        onValueChange = { newFolder = it },
                        label = { Text("新建文件夹") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        shapes = ButtonDefaults.shapes(),
                        onClick = {
                            haptics.tap()
                            viewModel.createFolder(newFolder, addComic = true)
                            newFolder = ""
                        },
                    ) { Text("添加") }
                }
            }
        }
    }

    if (ratingDialog && details != null && state.ratingEnabled) {
        RatingDialog(state.stars, dismiss = { ratingDialog = false }) { rating ->
            ratingDialog = false
            viewModel.rate(rating)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DetailsHeader(
    sourceKey: String,
    comicId: String,
    title: String,
    cover: String,
    sharedKey: String,
    details: ComicDetails?,
    state: ComicDetailsUiState,
    open: () -> Unit,
    save: () -> Unit,
    onRate: () -> Unit,
) {
    Row(Modifier.fillMaxWidth()) {
        Box(Modifier.size(112.dp, 158.dp)) {
            ComicCover(
                url = cover,
                sourceKey = sourceKey,
                comicId = comicId,
                modifier = Modifier
                    .sharedComicCover(sharedKey, ComicCoverShape)
                    .fillMaxSize()
                    .combinedClickable(
                        enabled = details != null && cover.isNotBlank(),
                        onClick = open,
                        hapticFeedbackEnabled = false,
                        onLongClick = save,
                    ),
            )
        }
        Column(
            modifier = Modifier
                .padding(start = 12.dp)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleLargeEmphasized, maxLines = 2)
            if (details == null) return@Column
            details.subtitle?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
            }
            details.uploader?.let {
                Text("上传者 " + it, style = MaterialTheme.typography.labelMedium)
            }
            details.updateTime?.let {
                Text("更新 " + it, style = MaterialTheme.typography.labelMedium)
            }
            if (state.likeEnabled || details.isLiked != null || state.likesCount != null) {
                ReVeneraCountText(
                    count = state.likesCount ?: 0, prefix = "点赞 ", style = MaterialTheme.typography.labelMedium,
                )
            }
            if (state.ratingEnabled || details.stars != null) {
                val ratingAction = if (state.ratingEnabled) {
                    Modifier.clickable(enabled = !state.busy, onClickLabel = "评分", onClick = onRate)
                        .size(width = 100.dp, height = 48.dp)
                } else Modifier
                StarRow(state.stars, ratingAction.semantics { contentDescription = "当前评分 ${state.stars} 星" })
            }
            ReVeneraSourceBadge(details.sourceKey)
        }
    }
    details?.description?.takeIf { it.isNotBlank() }?.let {
        Text(
            text = it,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

// Give short taps to IconToggleButton. A long press must not also open the folder sheet.
private fun Modifier.quickFavorite(save: () -> Unit): Modifier =
    semantics { onLongClick("快速收藏") { save(); true } }.pointerInput(save) {
        awaitEachGesture {
            val pass = PointerEventPass.Initial
            val down = awaitFirstDown(requireUnconsumed = false, pass = pass)
            val timeout = viewConfiguration.longPressTimeoutMillis
            val finished = withTimeoutOrNull(timeout) {
                val up = waitForUpOrCancellation(pass)
                // An up event can arrive before a delayed timeout callback on a busy main thread.
                if (up != null && up.uptimeMillis - down.uptimeMillis >= timeout) {
                    up.consume()
                    save()
                }
                true
            }
            if (finished == null) {
                save()
                do {
                    val event = awaitPointerEvent(pass)
                    event.changes.forEach { it.consume() }
                } while (event.changes.any { it.pressed })
            }
        }
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ActionBar(
    state: ComicDetailsUiState,
    onRead: () -> Unit,
    onStartOver: () -> Unit,
    startMenuOpen: Boolean,
    onStartMenu: (Boolean) -> Unit,
    onFavoriteClick: () -> Unit,
    onFavoriteLongClick: () -> Unit,
    onLike: () -> Unit,
    onRate: () -> Unit,
) {
    val haptics = LocalReVeneraHaptics.current
    val sourceKey = state.details?.sourceKey
    val comicId = state.details?.id
    val history = state.progress
    val point = remember(state.details, history) { state.readingPoint }
    val totalPages = history?.maxPage ?: 0
    Column {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            ReVeneraSplitButton(
                label = when {
                    !state.historyReady -> "读取进度…"
                    state.missingProgress -> "原章节不可用，请选章"
                    history == null -> "开始阅读"
                    else -> "继续阅读 第${point.ep}话"
                },
                onClick = onRead, enabled = state.historyReady && !state.missingProgress,
                expanded = state.historyReady && startMenuOpen,
                onExpandedChange = { onStartMenu(state.historyReady && it) },
                menuContent = {
                    ReVeneraMenuAction(
                        text = "从头开始",
                        onClick = {
                            onStartMenu(false)
                            onStartOver()
                        },
                    )
                },
            )
            IconToggleButton(
                checked = state.isFavorite,
                shapes = IconButtonDefaults.toggleableShapes(),
                onCheckedChange = { haptics.tap(); onFavoriteClick() },
                modifier = Modifier.quickFavorite { haptics.longPress(); onFavoriteLongClick() },
            ) {
                key(sourceKey, comicId, state.favoritesReady) {
                    ReVeneraFavoriteIcon(favorited = state.isFavorite)
                }
            }
            if (state.likeEnabled) {
                IconToggleButton(
                    checked = state.liked,
                    enabled = !state.busy,
                    shapes = IconButtonDefaults.toggleableShapes(),
                    onCheckedChange = { haptics.select(); onLike() },
                ) {
                    key(sourceKey, comicId, state.likeSyncVersion) {
                        ReVeneraLikeIcon(liked = state.liked)
                    }
                }
            }
            if (state.ratingEnabled) {
                IconButton(
                    shapes = IconButtonDefaults.shapes(), enabled = !state.busy,
                    onClick = { haptics.tap(); onRate() },
                ) { Icon(Icons.Filled.Star, "评分") }
            }
        }
        if (state.historyReady && !state.missingProgress && history != null && history.page > 0 && totalPages > 0) {
            ReVeneraWavyProgressIndicator(progress = history.page.toFloat() / totalPages, modifier = Modifier.fillMaxWidth())
            Text(
                text = "第${point.ep}话 · ${point.page}/$totalPages",
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagsSection(
    groups: List<TagGroup>,
    onTagClick: (namespace: String, value: String) -> Unit,
    onTagLongClick: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        groups.forEach { group ->
            Text(
                text = group.title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                group.tags.forEach { chip ->
                    ReVeneraTagButton(
                        label = chip.label,
                        onClick = { onTagClick(chip.namespace, chip.value) },
                        onLongClick = { onTagLongClick(chip.raw) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChaptersSection(
    details: ComicDetails,
    state: ComicDetailsUiState,
    onSelectGroup: (Int) -> Unit,
    onToggleReverse: () -> Unit,
    onToggleShowAll: () -> Unit,
    onOpenChapter: (ChapterItem) -> Unit,
) {
    val haptics = LocalReVeneraHaptics.current
    val chapters = details.chapters ?: return
    val grouped = chapters as? ComicChapters.Grouped
    val groupIndex = if (grouped != null) state.selectedGroup.coerceIn(0, (grouped.groupNames.size - 1).coerceAtLeast(0)) else null
    val items = remember(chapters, groupIndex, state.reversed) {
        val list = chapterItems(chapters, groupIndex)
        if (state.reversed) list.reversed() else list
    }
    val visible = if (state.showAllChapters) items else items.take(CHAPTER_PREVIEW)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("章节 (" + chapters.chapterCount + ")", style = MaterialTheme.typography.titleMediumEmphasized)
            Spacer(Modifier.width(8.dp))
            TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.select(); onToggleReverse() }) {
                Text(if (state.reversed) "正序" else "倒序")
            }
            if (items.size > CHAPTER_PREVIEW) {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); onToggleShowAll() }) {
                    Text(if (state.showAllChapters) "收起" else "展开全部")
                }
            }
        }
        if (grouped != null && grouped.groupNames.isNotEmpty()) {
            ComicTabs(groupIndex ?: 0) {
                grouped.groupNames.forEachIndexed { index, name ->
                    Tab(
                        selected = index == (groupIndex ?: 0),
                        onClick = {
                            if (index != groupIndex) haptics.select()
                            onSelectGroup(index)
                        },
                        text = { Text(name, maxLines = 1, style = MaterialTheme.typography.labelLargeEmphasized) },
                    )
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            visible.forEach { chapter ->
                val current = !state.missingProgress && chapter.isCurrent(state.progress)
                val read = chapter.isRead(state.progress)
                ReVeneraTagButton(
                    label = (if (read) "✓ " else "") + chapter.title,
                    onClick = { onOpenChapter(chapter) },
                    emphasized = current,
                    italic = read,
                )
            }
        }
    }
}

private const val CHAPTER_PREVIEW = 32

private fun copyText(context: Context, text: String) {
    if (text.isBlank()) return
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    manager.setPrimaryClip(ClipData.newPlainText("ReVenera", text))
}
