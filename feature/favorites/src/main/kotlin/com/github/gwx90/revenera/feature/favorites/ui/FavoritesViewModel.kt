package com.github.gwx90.revenera.feature.favorites.ui

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.gwx90.revenera.core.database.LibrarySearch
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.database.repository.LocalFavoritesRepository
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.model.ComicDisplayMode
import com.github.gwx90.revenera.core.model.FavoriteClickAction
import com.github.gwx90.revenera.core.model.FavoriteComic
import com.github.gwx90.revenera.core.model.FavoriteFolder
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.feature.details.data.loadDetails
import com.github.gwx90.revenera.feature.library.download.DownloadQueue
import com.github.gwx90.revenera.feature.library.ui.RemovalController
import com.github.gwx90.revenera.feature.library.ui.UndoAnchor
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class FolderEditorMode { CREATE, RENAME }

/** Folder name dialog state; the rename dialog also carries delete. */
data class FolderEditor(
    val mode: FolderEditorMode,
    val originalName: String? = null,
    val value: String = "",
)

enum class FavoriteProgress(val label: String) { ALL("全部"), UNFINISHED("未读完"), COMPLETE("已读完") }

data class FavoritesUiState(
    val loading: Boolean = true,
    val folders: List<FavoriteFolder> = emptyList(),
    /** null selects the virtual "全部" folder. */
    val selectedFolder: String? = null,
    val items: List<FavoriteComic> = emptyList(),
    val displayMode: ComicDisplayMode = ComicDisplayMode.DETAILED,
    val tileScale: Float = 1f,
    val editor: FolderEditor? = null,
    val pendingDeleteFolder: String? = null,
    val message: String? = null,
    val clickAction: FavoriteClickAction = FavoriteClickAction.VIEW_DETAIL,
    val refreshing: Boolean = false,
) {
    val showingAll: Boolean get() = selectedFolder == null
}

/** Local favorite folders page: create / rename / delete folders and un-favorite. */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class FavoritesViewModel @Inject constructor(
    private val favorites: LocalFavoritesRepository,
    private val history: HistoryRepository,
    private val settings: AppSettingsStore,
) : ViewModel() {

    @Inject internal lateinit var search: LibrarySearch
    @Inject internal lateinit var sources: ComicSourceManager
    @Inject internal lateinit var downloads: DownloadQueue

    val removal = RemovalController(RemovalController.Target.FAVORITES)
    internal val query = MutableStateFlow("")
    internal val progress = MutableStateFlow(FavoriteProgress.ALL)

    private val _state = MutableStateFlow(FavoritesUiState())
    val state: StateFlow<FavoritesUiState> = _state.asStateFlow()

    private val selected = MutableStateFlow<String?>(null)
    // Room may publish the new list before the suspend call to rename returns.
    private val pendingRename = MutableStateFlow<Pair<String, String>?>(null)

    init {
        viewModelScope.launch {
            favorites.ensureDefaultFolder()
            combine(favorites.observeFolders(), settings.settings) { folders, appSettings ->
                folders to appSettings
            }.collect { (folders, preferences) ->
                val current = selected.value
                val rename = pendingRename.value
                val stillValid = when {
                    current == null || folders.any { it.folderName == current } -> current
                    rename?.first == current && folders.any { it.folderName == rename.second } -> rename.second
                    else -> null
                }
                if (rename != null && folders.none { it.folderName == rename.first }) {
                    pendingRename.compareAndSet(rename, null)
                }
                if (stillValid != current) selected.value = stillValid
                _state.update {
                    it.copy(
                        loading = false,
                        folders = folders,
                        selectedFolder = stillValid,
                        displayMode = preferences.comicDisplayMode,
                        tileScale = preferences.comicTileScale,
                        clickAction = preferences.onClickFavorite,
                    )
                }
            }
        }
        viewModelScope.launch {
            val books = combine(selected, progress) { name, filter -> name to filter }
                .flatMapLatest { (name, filter) ->
                    when {
                        filter != FavoriteProgress.ALL -> favorites.observeProgress(name, filter == FavoriteProgress.COMPLETE)
                        name == null -> favorites.observeAllItems()
                        else -> favorites.observeItems(name)
                    }
                }
            combine(books, query) { items, text -> items to text.trim() }
                .mapLatest { (items, text) ->
                    if (text.isEmpty()) return@mapLatest items
                    delay(200)
                    try {
                        withContext(Dispatchers.Default) {
                            text.split(Regex("\\s+")).distinct().fold(items) { remaining, term ->
                                val matches = search.search(term, "favorite_items", Int.MAX_VALUE)
                                    .mapTo(hashSetOf()) { Triple(it.folder, it.source, it.comic) }
                                remaining.filter { Triple(it.folderName, it.sourceKey, it.comicId) in matches }
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        notify("收藏搜索失败")
                        emptyList()
                    }
                }.collect { items -> _state.update { it.copy(items = items) } }
        }
    }

    private fun perform(action: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notify("操作失败，请检查数据或文件权限后重试")
            }
        }
    }

    internal fun setDisplayMode(mode: ComicDisplayMode) = perform {
        settings.update { it.copy(comicDisplayMode = mode) }
    }

    internal fun toggleClickAction() = perform {
        settings.update {
            it.copy(onClickFavorite = if (it.onClickFavorite == FavoriteClickAction.READ) {
                FavoriteClickAction.VIEW_DETAIL
            } else FavoriteClickAction.READ)
        }
    }

    internal fun orderFolders(names: List<String>) = perform { favorites.orderFolders(names) }

    internal fun orderItems(folder: String, books: List<FavoriteComic>) = perform {
        favorites.orderItems(folder, books)
    }

    internal fun transfer(books: List<FavoriteComic>, target: String, move: Boolean) = perform {
        favorites.transfer(books, target, move)
        notify(if (move) "已移动至「$target」" else "已复制至「$target」")
    }

    internal fun stageRemoval(books: List<FavoriteComic>, timeout: Long, anchor: UndoAnchor? = null) {
        val repository = favorites
        removal.stage(books.mapTo(mutableSetOf()) { it.itemKey }, timeout, anchor = anchor) {
            repository.transfer(books, target = null, remove = true)
            notify("已移出收藏")
        }
    }

    internal fun download(books: List<FavoriteComic>) = perform {
        val remote = books.filterNot { it.isLocal }.distinctBy { it.sourceKey to it.comicId }
        if (remote.isEmpty()) return@perform notify("本地漫画无需下载")
        downloads.enqueueFavorites(remote)
        notify("已提交下载任务")
    }

    internal fun refresh(books: List<FavoriteComic>) {
        if (state.value.refreshing) return
        _state.update { it.copy(refreshing = true) }
        perform {
            try {
                val remote = books.filterNot { it.isLocal }
                withContext(Dispatchers.IO) { sources.initialize() }
                val count = refreshFavorites(remote) { book ->
                    val info = checkNotNull(sources.find(book.sourceKey)).loadDetails(book.comicId)
                    favorites.refreshMetadata(book.copy(
                        name = info.title,
                        author = info.subtitle.orEmpty(),
                        coverPath = info.cover,
                        tags = info.tags.values.flatten(),
                    ))
                }
                notify("刷新成功 $count，失败 ${remote.size - count}")
            } finally {
                _state.update { it.copy(refreshing = false) }
            }
        }
    }

    internal fun importFolder(resolver: ContentResolver, uri: Uri) = perform {
        val name = withContext(Dispatchers.IO) {
            val catalog = sources.catalogs().ifEmpty { sources.loadBuiltInCatalogs() }
            val keys = sources.all().map { it.key } + catalog.map { it.key }
            val (name, items) = checkNotNull(resolver.openInputStream(uri)).use {
                FavoriteFolderJson.decode(it, keys.toSet())
            }
            favorites.importFolder(name, items)
        }
        selectFolder(name)
        notify("已导入「$name」")
    }

    internal fun exportFolder(resolver: ContentResolver, uri: Uri, name: String) = perform {
        withContext(Dispatchers.IO) {
            val json = FavoriteFolderJson.encode(name, favorites.folderItems(name))
            checkNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(json) }
        }
        notify("已导出「$name」")
    }

    fun selectFolder(name: String?) {
        if (selected.value == name) return
        _state.update { it.copy(selectedFolder = name, items = emptyList()) }
        selected.value = name
    }

    fun openCreateDialog() = _state.update { it.copy(editor = FolderEditor(FolderEditorMode.CREATE)) }

    fun openRenameDialog(folder: FavoriteFolder) = _state.update {
        it.copy(editor = FolderEditor(FolderEditorMode.RENAME, folder.folderName, folder.folderName))
    }

    fun updateEditorValue(value: String) = _state.update {
        it.copy(editor = it.editor?.copy(value = value))
    }

    fun dismissEditor() = _state.update { it.copy(editor = null) }

    fun submitEditor() {
        val editor = _state.value.editor ?: return
        _state.update { it.copy(editor = null) }
        perform {
            val value = editor.value.trim()
            if (value.isNotEmpty() && !LocalFavoritesRepository.validFolderName(value)) {
                return@perform notify("收藏夹名不能超过 128 个字符")
            }
            when (editor.mode) {
                FolderEditorMode.CREATE -> {
                    val created = favorites.createFolder(value)
                    notify(if (created) "已创建收藏夹「$value」" else "收藏夹名为空或已存在")
                }
                FolderEditorMode.RENAME -> {
                    val old = editor.originalName ?: return@perform
                    val change = old to value
                    pendingRename.value = change
                    var renamed = false
                    try {
                        renamed = favorites.renameFolder(old, value)
                    } finally {
                        if (!renamed) pendingRename.compareAndSet(change, null)
                    }
                    if (renamed) {
                        notify("已重命名为「$value」")
                    } else {
                        notify("重命名失败：名称为空、重复或收藏夹不存在")
                    }
                }
            }
        }
    }

    fun requestDeleteFolder(name: String) = _state.update {
        it.copy(pendingDeleteFolder = name, editor = null)
    }

    fun dismissDeleteFolder() = _state.update { it.copy(pendingDeleteFolder = null) }

    fun confirmDeleteFolder() {
        val name = _state.value.pendingDeleteFolder
        _state.update { it.copy(pendingDeleteFolder = null, editor = null) }
        if (name == null) return
        perform {
            if (favorites.deleteFolder(name)) {
                if (selected.value == name) selectFolder(null)
                notify("已删除收藏夹「$name」")
            } else {
                notify("收藏夹不存在")
            }
        }
    }

    /**
     * Resolves the persisted reading position on demand. The favorites page keeps
     * no history subscription by default: a page flip in the reader writes one Room row and
     * must not re-read / recompose this page.
     */
    suspend fun resolveResume(comic: FavoriteComic): HistoryRecord? =
        history.find(comic.comicId, comic.sourceKey)

    fun clearMessage() = _state.update { it.copy(message = null) }

    private fun notify(message: String) = _state.update { it.copy(message = message) }
}

internal suspend fun refreshFavorites(
    books: List<FavoriteComic>,
    refresh: suspend (FavoriteComic) -> Unit,
): Int = coroutineScope {
    // Four workers pull from one iterator on the caller dispatcher, even for large folders.
    val pending = books.iterator()
    List(minOf(4, books.size)) {
        async {
            var successes = 0
            while (true) {
                val book = synchronized(pending) { if (pending.hasNext()) pending.next() else null } ?: break
                try {
                    refresh(book)
                    successes++
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // A missing source or failed request must not abort unrelated comics.
                }
            }
            successes
        }
    }.awaitAll().sum()
}
