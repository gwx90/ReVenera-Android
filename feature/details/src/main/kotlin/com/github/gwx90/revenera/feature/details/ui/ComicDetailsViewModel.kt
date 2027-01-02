package com.github.gwx90.revenera.feature.details.ui

import androidx.lifecycle.ViewModel
import com.github.gwx90.revenera.core.database.dao.LocalComicDao
import com.github.gwx90.revenera.core.image.ComicImage
import com.github.gwx90.revenera.feature.details.data.CoverSaver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import androidx.lifecycle.viewModelScope
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.database.repository.LocalFavoritesRepository
import com.github.gwx90.revenera.core.common.text.EhTagAssetLoader
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.model.ComicChapters
import com.github.gwx90.revenera.core.model.ComicDetails
import com.github.gwx90.revenera.core.model.FavoriteFolder
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.core.model.ProgressDirectory
import com.github.gwx90.revenera.core.model.ReaderRules
import com.github.gwx90.revenera.core.storage.hasPendingPosition
import com.github.gwx90.revenera.core.storage.resolvePortableProgress
import com.github.gwx90.revenera.core.storage.savedChapterPages
import com.github.gwx90.revenera.feature.details.data.ChapterItem
import com.github.gwx90.revenera.feature.details.data.TagGroup
import com.github.gwx90.revenera.feature.details.data.TagJump
import com.github.gwx90.revenera.feature.details.data.buildTagGroups
import com.github.gwx90.revenera.feature.details.data.clickTagTarget
import com.github.gwx90.revenera.feature.details.data.likeComic
import com.github.gwx90.revenera.feature.details.data.loadDetails
import com.github.gwx90.revenera.feature.details.data.rateComic
import com.github.gwx90.revenera.feature.details.data.supportsLike
import com.github.gwx90.revenera.feature.details.data.supportsRating
import com.github.gwx90.revenera.feature.details.data.tagVariantFor
import com.github.gwx90.revenera.feature.details.data.startChapterGroup
import com.github.gwx90.revenera.feature.details.data.translatesTags
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Reader entry point: ep, page and chapter group are all 1-based. */
data class ReadingPoint(val ep: Int = 1, val page: Int = 1, val chapterGroup: Int? = null)

internal fun ReadingPoint.atThumbnail(index: Int) = copy(page = index + 1)

/** Source order can change after a visit, including the order of chapter groups. */
private fun HistoryRecord.pointIn(directory: ComicChapters?): ReadingPoint {
    val chapter = ReaderRules.locate(directory, this) ?: return ReadingPoint(ep, page, chapterGroup)
    return ReadingPoint(chapter.ep, page, chapter.group)
}

/** Keep the online directory and raw tags in memory. Only the identity and position belong in navigation. */
typealias OpenDetailsReader = (book: ComicDetails, point: ReadingPoint, eid: String?) -> Unit

internal fun ComicDetails.openReaderAt(chapter: ChapterItem, open: OpenDetailsReader) =
    open(this, ReadingPoint(chapter.ep, 1, chapter.group), chapter.id)

internal fun ComicDetails.openReaderAt(
    point: ReadingPoint = ReadingPoint(chapterGroup = startChapterGroup(chapters)),
    open: OpenDetailsReader,
) {
    val index = point.ep - 1
    val group = point.chapterGroup
    val eid = when (val directory = chapters) {
        is ComicChapters.Flat -> directory.chapters.keys.elementAtOrNull(index)
        is ComicChapters.Grouped -> if (group == null) {
            // Legacy history without a group uses the flattened source order.
            directory.chapterIds.getOrNull(index)
        } else {
            directory.groups.values.elementAtOrNull(group - 1)?.keys?.elementAtOrNull(index)
        }
        null -> null
    }
    open(this, point, eid)
}

data class ComicDetailsUiState(
    val interactions: BookInteractions? = null,
    val loading: Boolean = true,
    val error: String? = null,
    val details: ComicDetails? = null,
    val history: HistoryRecord? = null,
    /** True once the single-row history flow emitted, so continue never uses a guess. */
    val historyReady: Boolean = false,
    val missingAt: Long? = null,
    val privateProgress: HistoryRecord? = null,
    val folders: List<FavoriteFolder> = emptyList(),
    val favoriteFolders: Set<String> = emptySet(),
    val favoritesReady: Boolean = false,
    val liked: Boolean = false,
    /** Reset the icon animation when the source reports an existing like. */
    val likeSyncVersion: Int = 0,
    val likesCount: Int? = null,
    val stars: Double = 0.0,
    val likeEnabled: Boolean = false,
    val ratingEnabled: Boolean = false,
    val tagGroups: List<TagGroup> = emptyList(),
    val selectedGroup: Int = 0,
    val reversed: Boolean = false,
    val showAllChapters: Boolean = false,
    val busy: Boolean = false,
    val message: String? = null,
    val tagJump: TagJump? = null,
) {
    val progress get() = privateProgress ?: history
    val missingProgress get() = missingAt != null && missingAt == (history?.updatedAtEpochMs ?: 0L)

    /** Continue reading point; a fresh grouped comic starts at chapter 1 of group 1. */
    val readingPoint: ReadingPoint
        get() = progress?.pointIn(details?.chapters)
            ?: ReadingPoint(1, 1, startChapterGroup(details?.chapters))

    internal fun resumeReading(open: OpenDetailsReader, thumbnailIndex: Int? = null) {
        val book = details ?: return
        val point = readingPoint
        val target = if (thumbnailIndex == null) point else point.atThumbnail(thumbnailIndex)
        // A removed chapter must reach the reader as missing, never as its replacement.
        val id = progress?.eid?.takeIf { it.isNotBlank() }
        if (id != null) open(book, target, id) else book.openReaderAt(target, open)
    }

    val isFavorite: Boolean get() = favoriteFolders.isNotEmpty()
}

private val alreadyLikedMessages = listOf(
    "已经评价", "已經評價", "已经点过赞", "已經按讚", "已点赞", "已點讚", "already liked", "already rated",
)

@HiltViewModel
class ComicDetailsViewModel @Inject constructor(
    private val manager: ComicSourceManager,
    private val history: HistoryRepository,
    private val favorites: LocalFavoritesRepository,
    private val settings: AppSettingsStore,
    private val tagLoader: EhTagAssetLoader,
    private val local: LocalComicDao,
    private val coverSaver: dagger.Lazy<CoverSaver>,
) : ViewModel() {
    private val _state = MutableStateFlow(ComicDetailsUiState())
    val state: StateFlow<ComicDetailsUiState> = _state.asStateFlow()

    private var bookScope: CoroutineScope? = null
    private var saveJob: Job? = null

    fun load(sourceKey: String, comicId: String) {
        bookScope?.cancel()
        viewModelScope.launch {
            bookScope = this
            _state.value = ComicDetailsUiState()
            manager.initialize()
            val source = manager.find(sourceKey)
            if (source == null) {
                _state.update { it.copy(loading = false, error = "源不存在") }
                return@launch
            }
            try {
                val details = source.loadDetails(comicId)
                ensureActive()
                val imported = resolvePortableProgress(settings, history, details)
                val appSettings = settings.current()
                if (!appSettings.privateReading) recordVisit(details)
                val privateProgress = imported.takeIf { appSettings.privateReading }
                val saved = privateProgress ?: history.find(comicId, sourceKey)
                val chapter = saved?.let { ReaderRules.locate(details.chapters, it) }
                val missing = !saved?.eid.isNullOrBlank() && chapter == null ||
                    imported == null && hasPendingPosition(settings, details, saved)
                val tagGroups = withContext(Dispatchers.IO) {
                    val language = appSettings.language
                    val variant = if (translatesTags(language)) tagVariantFor(language) else null
                    val translator = if (variant != null && source.translatesTags() && details.tags.isNotEmpty()) {
                        tagLoader.peek(variant) ?: tagLoader.prewarm(this, variant).await().getOrNull()
                    } else {
                        null
                    }
                    buildTagGroups(details.tags, translator, variant) { source.translate(it, language) }
                }
                ensureActive()
                val actions = BookInteractions(this, details, source, local, appSettings.blockedCommentWords)
                _state.update {
                    it.copy(
                        loading = false,
                        details = details,
                        interactions = actions,
                        selectedGroup = chapter?.group?.minus(1) ?: 0,
                        missingAt = if (missing) saved?.updatedAtEpochMs ?: 0L else null,
                        privateProgress = privateProgress,
                        liked = details.isLiked == true,
                        likesCount = details.likesCount,
                        stars = details.stars?.takeIf { value -> value.isFinite() }?.coerceIn(0.0, 5.0) ?: 0.0,
                        likeEnabled = source.supportsLike(),
                        ratingEnabled = source.supportsRating(),
                        tagGroups = tagGroups,
                        reversed = appSettings.reverseChapterOrder,
                    )
                }
                observeProgress(sourceKey, comicId)
                observeFavorites(sourceKey, comicId)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                ensureActive()
                _state.update { it.copy(loading = false, error = error.message ?: "加载失败") }
            }
        }
    }

    fun saveCover(url: String) {
        val book = state.value.details ?: return
        if (saveJob?.isActive == true || url.isBlank()) return
        saveJob = bookScope?.launch {
            try {
                coverSaver.get().save(ComicImage(url, book.sourceKey, book.id, thumbnail = true), book.title)
                notify("封面已保存到相册")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                notify(failure.message ?: "封面保存失败")
            }
        }
    }

    /** Tag chip click: the source decides between a category and a search jump. */
    fun openTag(namespace: String, tag: String) {
        val source = manager.find(_state.value.details?.sourceKey.orEmpty()) ?: return
        bookScope?.launch {
            val jump = try {
                source.clickTagTarget(namespace, tag)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                notify(error.message ?: "标签跳转失败")
                null
            }
            ensureActive()
            val fallback = if (namespace.isBlank()) tag else namespace + ":" + tag
            _state.update { it.copy(tagJump = jump ?: TagJump(TagJump.Kind.SEARCH, fallback)) }
        }
    }

    fun consumeTagJump() = _state.update { it.copy(tagJump = null) }

    internal fun openChapter(chapter: ChapterItem, open: OpenDetailsReader) {
        val details = state.value.details ?: return
        bookScope?.launch {
            val pages = savedChapterPages(settings, history, ProgressDirectory(details.chapters), details.id, details.sourceKey)
            val page = pages[chapter.group to chapter.ep]
            open(details, ReadingPoint(chapter.ep, page ?: 1, chapter.group), chapter.id)
        }
    }

    fun selectGroup(index: Int) = _state.update { it.copy(selectedGroup = index, showAllChapters = false) }

    fun toggleReverse() = _state.update { it.copy(reversed = !it.reversed) }

    fun toggleShowAll() = _state.update { it.copy(showAllChapters = !it.showAllChapters) }

    fun toggleFolder(folderName: String) {
        val details = _state.value.details ?: return
        val comic = details.toComic()
        bookScope?.launch {
            try {
                if (folderName in _state.value.favoriteFolders) {
                    favorites.removeFromFolder(folderName, comic.id, comic.sourceKey)
                } else {
                    favorites.addToFolder(folderName, comic)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                notify(error.message ?: "收藏失败")
            }
        }
    }

    fun createFolder(name: String, addComic: Boolean) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return notify("请输入文件夹名称")
        val comic = _state.value.details?.toComic()
        bookScope?.launch {
            try {
                if (!favorites.createFolder(trimmed)) {
                    notify("文件夹已存在")
                    return@launch
                }
                if (addComic && comic != null) favorites.addToFolder(trimmed, comic)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                notify(error.message ?: "创建失败")
            }
        }
    }

    fun quickFavorite() {
        val comic = _state.value.details?.toComic() ?: return
        bookScope?.launch {
            try {
                val folder = favorites.quickFavorite(comic, settings.current().quickFavorite)
                notify("已收藏到 " + folder)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                notify(error.message ?: "收藏失败")
            }
        }
    }

    fun toggleLike() {
        val current = state.value
        if (!current.likeEnabled) return
        val target = !current.liked
        val failure = if (target) "点赞失败" else "取消点赞失败"
        submitReaction(failure, { likeComic(it, target) }, onError = { text ->
            when {
                alreadyLikedMessages.none { text.contains(it, ignoreCase = true) } -> copy(message = text)
                !target -> copy(message = "当前漫画源不支持取消点赞")
                else -> copy(liked = true, likeSyncVersion = likeSyncVersion + 1, message = "已点赞过该作品")
            }
        }) {
            copy(
                liked = target,
                likesCount = ((likesCount ?: 0) + if (target) 1 else -1).coerceAtLeast(0),
            )
        }
    }

    fun rate(rating: Int) {
        if (!state.value.ratingEnabled || rating !in 1..10) return
        submitReaction("评分失败", { rateComic(it, rating) }) {
            copy(stars = rating / 2.0, message = "评分已提交")
        }
    }

    private fun submitReaction(
        failure: String,
        request: suspend ComicSource.(String) -> Boolean,
        onError: ComicDetailsUiState.(String) -> ComicDetailsUiState = { copy(message = it) },
        success: ComicDetailsUiState.() -> ComicDetailsUiState,
    ) {
        val current = state.value
        if (current.busy) return
        val details = current.details ?: return
        val source = manager.find(details.sourceKey) ?: return
        val scope = bookScope ?: return
        _state.update { it.copy(busy = true) }
        scope.launch {
            try {
                val accepted = source.request(details.id)
                ensureActive()
                _state.update { if (accepted) it.success() else it.copy(message = failure) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                ensureActive()
                _state.update { it.onError(error.message ?: failure) }
            } finally {
                if (bookScope === scope) _state.update { it.copy(busy = false) }
            }
        }
    }

    fun consumeMessage() = _state.update { it.copy(message = null) }

    private fun notify(text: String) = _state.update { it.copy(message = text) }

    private suspend fun recordVisit(details: ComicDetails) {
        history.recordMetadataVisit(
            comicId = details.id,
            sourceKey = details.sourceKey,
            title = details.title,
            cover = details.cover,
            subtitle = details.uploader ?: details.subtitle.orEmpty(),
            updatedAtEpochMs = System.currentTimeMillis(),
            defaultChapterGroup = startChapterGroup(details.chapters),
            maxPage = details.maxPage,
        )
    }

    private fun CoroutineScope.observeProgress(sourceKey: String, comicId: String) {
        launch {
            history.observeOne(comicId, sourceKey).collect { record ->
                _state.update { it.copy(history = record, historyReady = true) }
            }
        }
    }

    private fun CoroutineScope.observeFavorites(sourceKey: String, comicId: String) {
        launch {
            favorites.observeFolders().collect { folders ->
                _state.update { it.copy(folders = folders) }
            }
        }
        launch {
            favorites.observeFoldersContaining(comicId, sourceKey).collect { names ->
                _state.update { it.copy(favoriteFolders = names, favoritesReady = true) }
            }
        }
    }
}

/** Favorite record payload built from the loaded detail page. */
fun ComicDetails.toComic(): Comic = Comic(
    id = id,
    title = title,
    sourceKey = sourceKey,
    cover = cover,
    subtitle = subtitle,
    tags = tags.values.flatten(),
    description = description.orEmpty(),
    maxPage = maxPage,
    stars = stars,
)
