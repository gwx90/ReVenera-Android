package com.github.gwx90.revenera.feature.reader

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.gwx90.revenera.core.database.dao.LocalComicDao
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.ReaderConfigResolver
import com.github.gwx90.revenera.core.image.ComicImage
import com.github.gwx90.revenera.core.image.ImageDownloader
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.jsengine.QuickJsWorkerPool
import com.github.gwx90.revenera.core.model.ComicDetails
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.core.model.ImageFavoriteComic
import com.github.gwx90.revenera.core.model.ImageFavoriteItem
import com.github.gwx90.revenera.core.model.ReaderMode
import com.github.gwx90.revenera.core.model.ReaderRules
import com.github.gwx90.revenera.core.model.SourceKeys
import com.github.gwx90.revenera.core.storage.ShelfFiles
import com.github.gwx90.revenera.core.storage.hasPendingPosition
import com.github.gwx90.revenera.core.storage.resolvePortableProgress
import com.github.gwx90.revenera.core.storage.savedChapterPages
import com.github.gwx90.revenera.feature.details.data.call
import com.github.gwx90.revenera.feature.details.data.hasComicMethod
import com.github.gwx90.revenera.feature.details.data.loadDetails
import com.github.gwx90.revenera.feature.reader.ReaderStateMachine.Target
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class PageFavoriteEvent(val id: Long, val added: Boolean)

internal sealed interface ReaderState {
    data object Loading : ReaderState
    data class Error(val message: String) : ReaderState
    data class Reading(
        val book: ReaderStateMachine,
        val history: HistoryRecord,
        val favoriteComic: ImageFavoriteComic,
        val chapter: Chapter,
        val pages: ChapterPages,
        val config: ReaderConfig,
        val canvas: ReaderCanvas = ReaderCanvas.defaultFor(config.mode),
        val auto: Boolean = false,
        val landscape: Boolean = false,
        val thread: ChapterThread? = null,
        val footer: Boolean = false,
        // Restoring an entry does not rewrite its original Room identity.
        val restoredPosition: HistoryRecord? = null,
    ) : ReaderState {
        val page get() = history.page
        val layout = SpreadLayout(
            pages.count,
            if (landscape) config.landscape else config.portrait,
            config.singleFirst && config.mode.isGallery, config.mode.rtl,
            config.commentsAtEnd && thread != null,
        )
        val screen get() = if (footer && layout.comments) layout.screens else layout.screenFor(page)
        fun item(number: Int) = ImageFavoriteItem(
            history.comicId, history.sourceKey, chapter.id.orEmpty(), book.chapters.indexOf(chapter) + 1,
            chapter.title, number, pages.key(number), pages.count,
        ).forGroup(chapter.groupName.takeIf { chapter.repeated })
    }
}

// Shared source calls map the result before releasing its JS callbacks in a NonCancellable finally.
internal suspend fun ComicSource.loadPages(comicId: String, episodeId: String?): List<ComicImage> =
    call("comic.loadEp", listOf(comicId, episodeId)) { result ->
        val urls = (result as? Map<*, *>)?.get("images") as? List<*> ?: error("漫画源没有返回图片列表")
        require(urls.isNotEmpty()) { "本章暂无图片" }
        urls.mapIndexed { index, url ->
            require(url is String && url.isNotBlank()) { "第 ${index + 1} 页地址无效" }
            ComicImage(url, key, comicId, episodeId)
        }
    }

private const val ENTRY_OPENED = "reader.opened"

@HiltViewModel
class ReaderViewModel @Inject internal constructor(
    private val sources: ComicSourceManager,
    private val downloader: ImageDownloader,
    internal val settings: AppSettingsStore,
    private val resolver: ReaderConfigResolver,
    private val history: HistoryRepository,
    internal val volumeKeys: ReaderVolumeKeyBus,
    @param:ApplicationContext private val context: Context,
    private val local: LocalComicDao,
    private val workers: dagger.Lazy<QuickJsWorkerPool>,
    internal val actions: ReaderPageActions,
    private val savedState: SavedStateHandle,
) : ViewModel() {
    private val current = MutableStateFlow<ReaderState>(ReaderState.Loading)
    internal val state = current.asStateFlow()
    private val reading get() = current.value as? ReaderState.Reading
    private var loading: Job? = null
    private var timer: Job? = null
    private val writes = Mutex()
    private var retryLoad: (suspend () -> Unit)? = null

    private val notices = Channel<String>(Channel.CONFLATED)
    internal val messages = notices.receiveAsFlow()
    private val favorites = MutableSharedFlow<PageFavoriteEvent>(replay = 0)
    internal val favoriteEvents = favorites.asSharedFlow()
    private var favoriteId = 0L
    private var landscape = false
    // Once private, the current session must not leak its temporary marks
    // if the preference changes in another window.
    private var privateSession = false
    private var completeDirectory = true

    internal fun start(
        key: String, id: String, ep: Int, page: Int, group: Int?,
        resume: Boolean = false, favoriteEid: String? = null,
        detailEid: String? = null, initialDetails: ComicDetails? = null,
    ) {
        if (loading != null) return
        load {
            val row = local.find(id, key)?.toModel()
            // The shelf may only contain part of the source directory.
            // It can confirm a volume digest but cannot prove an ID unique.
            val partial = if (row != null && key != SourceKeys.LOCAL &&
                initialDetails == null && detailEid == null && favoriteEid == null
            ) ComicDetails(id, key, row.title, row.cover, row.subtitle, chapters = row.chapters) else null
            val matched = partial?.let { resolvePortableProgress(settings, history, it, complete = false) }
            val stored = matched ?: history.find(id, key)
            val unresolved = partial != null && matched == null && hasPendingPosition(settings, partial, stored)
            val previous = stored.takeUnless { unresolved }
            // Navigation replays the original selection after process death, even after a chapter change.
            val restoring = previous != null && savedState.get<Boolean>(ENTRY_OPENED) == true
            val selectedEid = detailEid.takeUnless { restoring }
            val snapshot = initialDetails.takeUnless { restoring }
            val favorite = favoriteEid?.takeUnless { restoring }?.let { ImageFavoriteItem(id, key, it, ep, "", page, "") }
            val saved = previous?.takeIf { favorite == null && snapshot == null && selectedEid == null }
            // Only the shelf can substitute another download for a missing chapter.
            val requestedEid = selectedEid ?: saved?.eid?.takeUnless { it.isBlank() || (resume && row != null) }
            val details = snapshot ?: if (row == null || (unresolved && !resume) ||
                (requestedEid != null && !row.hasDownload(requestedEid)) ||
                (requestedEid != null && saved?.groupName != null && ReaderRules.locate(row.chapters, saved) == null) ||
                (favorite != null && favorite.positionIn(row.chapters) == null)
            ) {
                check(key != SourceKeys.LOCAL) { "本地漫画或章节已删除" }
                withContext(Dispatchers.IO) {
                    sources.initialize()
                    source(key).loadDetails(id)
                }
            } else null
            val imported = if (snapshot == null && favorite == null && selectedEid == null && details != null) {
                resolvePortableProgress(settings, history, details, direct = true)
            } else null
            val chapters = if (details != null) details.chapters else row?.chapters
            val book = ReaderStateMachine(chapters)
            val target = when {
                imported != null -> Target(book.resolve(imported.ep, imported.chapterGroup), imported.page)
                requestedEid != null -> {
                    val selected = book.byId(requestedEid, if (selectedEid != null) group else saved?.chapterGroup,
                        saved?.groupName)
                    Target(checkNotNull(selected) { "找不到选中的章节" }, saved?.page ?: page)
                }
                favorite != null -> {
                    val position = checkNotNull(favorite.positionIn(chapters)) { "找不到收藏的章节" }
                    Target(book.resolve(position.ep, position.group), page)
                }
                resume && row != null -> book.shelfTarget(previous, row)
                (resume || restoring) && previous != null ->
                    Target(book.resolve(previous.ep, previous.chapterGroup), previous.page)
                else -> Target(book.resolve(ep, group), page)
            }
            val record = HistoryRecord(
                comicId = id, sourceKey = key,
                title = details?.title ?: checkNotNull(row).title,
                cover = details?.cover ?: row?.cover.orEmpty(),
                subtitle = details?.uploader ?: details?.subtitle ?: row?.subtitle.orEmpty(),
                updatedAtEpochMs = System.currentTimeMillis(),
                readEpisodes = previous?.readMarks(book.repeatedIds).orEmpty(),
            )
            val author = details?.tags?.firstNotNullOfOrNull { (namespace, tags) ->
                when (namespace.lowercase()) {
                    "author", "authors", "artist", "artists", "作者", "画师" -> tags.firstOrNull(String::isNotBlank)
                    else -> null
                }
            } ?: row?.subtitle.orEmpty()
            val tags = details?.tags?.flatMap { (namespace, values) -> values.map { "$namespace:$it" } }
                .orEmpty().ifEmpty { row?.tags.orEmpty() }
            // Disk order locates the bytes, but can predate an online chapter insertion.
            val chapter = target.chapter
            val position = when {
                details != null -> chapter
                saved?.eid != null && saved.eid == chapter.id &&
                    (saved.groupName == null || saved.groupName == chapter.groupName) ->
                    chapter.copy(ep = saved.ep, group = saved.chapterGroup, groupName = saved.groupName)
                selectedEid != null -> chapter.copy(ep = ep, group = group)
                else -> chapter
            }
            val initial = if (imported == null) record else record.copy(readEpisodes = imported.readMarks(book.repeatedIds))
            completeDirectory = details != null || key == SourceKeys.LOCAL
            open(book, initial, target, ImageFavoriteComic(id, record.title, key, record.subtitle, author, tags),
                position = position, restored = (imported ?: previous).takeIf { restoring })
            if (!restoring && !privateSession) savedState[ENTRY_OPENED] = true
        }
        viewModelScope.launch {
            settings.settings.map {
                if (it.privateReading) privateSession = true
                resolver.readerConfig(it, id, key)
            }.distinctUntilChanged().collect { config ->
                val s = reading ?: return@collect
                if (config != s.config) configure(s, config)
            }
        }
    }

    private fun source(key: String) = sources.find(key) ?: error("漫画源不存在，请先安装")

    private fun load(block: suspend () -> Unit) {
        timer?.cancel()
        loading?.cancel()
        reading?.pages?.close()
        current.value = ReaderState.Loading
        retryLoad = block
        loading = viewModelScope.launch {
            try {
                block()
                retryLoad = null
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                current.value = ReaderState.Error(error.message ?: "章节加载失败")
            }
        }
    }

    internal fun retry() = retryLoad?.let(::load)

    private suspend fun pages(record: HistoryRecord, chapter: Chapter): ChapterPages {
        val key = record.sourceKey
        val id = record.comicId
        val row = local.find(id, key)?.toModel()
        if (row != null && row.hasDownload(chapter)) {
            var pending: AutoCloseable? = null
            try {
                val (book, ep) = withContext(Dispatchers.IO) {
                    val archive = ShelfFiles(context).use { it.open(File(row.directory)) }
                    pending = archive
                    val disk = archive.diskChapterIds(row.downloadedChapters)
                    archive to (chapter.id?.let { disk.indexOf(it) + 1 } ?: 1)
                }
                return ChapterPages.offline(viewModelScope, book, ep, context.cacheDir)
            } catch (failure: Throwable) {
                pending?.close()
                throw failure
            }
        }
        check(key != SourceKeys.LOCAL) { "本地章节已删除" }
        val images = withContext(Dispatchers.IO) {
            sources.initialize()
            source(key).loadPages(id, chapter.id)
        }
        return ChapterPages(viewModelScope, images, downloader::load)
    }

    private suspend fun open(
        book: ReaderStateMachine, previous: HistoryRecord, target: Target,
        favoriteComic: ImageFavoriteComic, from: ReaderState.Reading? = null,
        position: Chapter = target.chapter, restored: HistoryRecord? = null,
    ) {
        val chapter = target.chapter
        val restoring = restored != null
        val pages = pages(previous, chapter)
        try {
            val prefs = settings.current()
            if (prefs.privateReading) privateSession = true
            val config = from?.config ?: resolver.readerConfig(prefs, previous.comicId, previous.sourceKey)
            val record = previous.copy(
                eid = chapter.id, ep = position.ep, chapterGroup = position.group,
                groupName = position.groupName?.takeIf { position.group != null },
                page = target.pageIn(pages.count), maxPage = pages.count,
                readEpisodes = if (restoring) previous.readEpisodes else position.markRead(previous.readEpisodes),
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            val thread = chapter.id?.let { eid ->
                sources.find(record.sourceKey)?.takeIf { it.hasComicMethod("loadChapterComments") }?.let {
                    ChapterThread(it, record.comicId, eid, prefs.blockedCommentWords, pages.scope)
                }
            }
            if (!restoring) writes.withLock {
                history.recordVisit(record, prefs.moveFavoriteAfterRead, firstVisit = from == null,
                    privateReading = privateSession)
            }
            currentCoroutineContext().ensureActive()
            val original = restored?.takeIf {
                // A shelf fallback belongs to another chapter, never to the old row.
                when {
                    it.eid == null -> it.ep == position.ep && it.chapterGroup == position.group
                    it.eid != chapter.id -> false
                    it.groupName != null -> it.groupName == chapter.groupName
                    else -> !chapter.repeated || it.chapterGroup == chapter.group
                }
            }
            val state = ReaderState.Reading(book, record, favoriteComic, chapter, pages, config,
                from?.canvas ?: ReaderCanvas.defaultFor(config.mode), landscape = landscape, thread = thread,
                restoredPosition = original)
            configure(state, config)
        } catch (failure: Throwable) {
            pages.close()
            throw failure
        }
    }

    internal fun rotate(wide: Boolean) {
        landscape = wide
        reading?.let { s ->
            if (s.landscape != wide) {
                s.pages.resetJump()
                current.value = s.copy(landscape = wide)
            }
        }
    }

    private fun configure(s: ReaderState.Reading, config: ReaderConfig) {
        val canvas = if (s.config.mode == config.mode) s.canvas else ReaderCanvas.defaultFor(config.mode)
        if (s.pages.processor == null || s.config.script != config.script) {
            s.pages.processor = config.script?.takeIf(String::isNotBlank)?.let { script ->
                PageProcessor(workers.get(), context.cacheDir, script, s.history.comicId, s.chapter.id.orEmpty(),
                    s.history.sourceKey) { notices.trySend(it) }
            }
        }
        val next = s.copy(config = config, canvas = canvas)
        if (next.layout != s.layout || config.mode != s.config.mode) s.pages.resetJump()
        current.value = if (!next.layout.comments && next.footer) next.copy(footer = false) else next
        if (!next.footer) s.pages.preload(next.page, config.preload)
    }

    internal fun favorite(page: Int) {
        val s = reading ?: return
        if (s.footer || page !in 1..s.pages.count) return
        if (s.config.mode.isGallery && page !in s.layout.images(s.screen)) return
        val comic = s.favoriteComic.copy(maxPage = s.pages.count)
        s.pages.scope.launch {
            try {
                val added = actions.toggle(comic, s.item(page), s.pages.key(1))
                ensureActive()
                if (reading?.pages !== s.pages) return@launch
                notices.trySend(if (added) "已收藏图片" else "已取消图片收藏")
                favorites.emit(PageFavoriteEvent(++favoriteId, added))
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                ensureActive()
                notices.trySend(error.message ?: "收藏失败")
            }
        }
    }

    internal fun select(target: Target, resumeChapter: Boolean = true) {
        val s = reading ?: return
        if (s.chapter == target.chapter) {
            if (!resumeChapter || target.page != 1) seek(target.pageIn(s.pages.count))
        } else load {
            // A directory tap resumes that chapter. Crossing a page boundary
            // explicitly requests the first or last page instead.
            val chosen = if (resumeChapter && !target.last && target.page == 1) {
                val pages = savedChapterPages(settings, history, s.book.progress, s.history.comicId,
                    s.history.sourceKey, completeDirectory)
                target.copy(page = pages[target.chapter.group to target.chapter.ep] ?: 1)
            } else target
            open(s.book, s.history, chosen, s.favoriteComic, s)
        }
    }

    internal fun turn(delta: Int) {
        val s = reading ?: return
        val target = s.book.step(s.chapter, s.screen, s.layout.screens, delta) ?: return
        if (target.chapter != s.chapter) select(target, resumeChapter = false)
        else {
            visible(s, target.page)
            s.pages.jumpTo(target.page)
        }
    }

    internal fun seek(page: Int) {
        val s = reading ?: return
        val target = page.coerceIn(1, s.pages.count)
        progress(s, target)
        s.pages.jumpTo(s.layout.screenFor(target))
    }

    internal fun visible(source: ReaderState.Reading, page: Int) {
        val s = reading ?: return
        // A departing pager can still publish its settled page until the next composition.
        val pages = s.pages
        if (pages !== source.pages || s.canvas != source.canvas || s.config.mode != source.config.mode) return
        if (s.layout != source.layout || page !in 1..s.layout.screens || page == s.screen) return
        if (page > s.layout.imageScreens) {
            stopAuto()
            current.value = s.copy(footer = true, auto = false)
        } else {
            val row = s.layout.images(page)
            progress(s, s.page.takeIf { it in row } ?: row.first)
        }
    }

    private fun progress(s: ReaderState.Reading, page: Int) {
        if (page == s.page) {
            if (s.footer) current.value = s.copy(footer = false)
            return
        }
        val pages = s.pages
        val record = s.history.copy(page = page, updatedAtEpochMs = System.currentTimeMillis())
        current.value = s.copy(history = record, footer = false)
        if (s.auto && s.layout.screenFor(page) == s.layout.imageScreens) stopAuto()
        pages.preload(page, s.config.preload)
        if (privateSession) return
        // Enqueue in UI order. Only an already requested Room write may finish after exit.
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                writes.withLock {
                    history.turnPage(s.restoredPosition?.copy(page = page, updatedAtEpochMs = record.updatedAtEpochMs)
                        ?: record)
                }
            }
        }
    }

    internal fun mode(mode: ReaderMode) {
        val s = reading ?: return
        configure(s, s.config.copy(mode = mode))
    }

    internal fun canvas(canvas: ReaderCanvas) {
        val s = reading ?: return
        s.pages.resetJump()
        current.value = s.copy(canvas = canvas)
    }

    internal fun auto(seconds: Int) {
        val s = reading ?: return
        if (s.auto || s.screen >= s.layout.imageScreens) return stopAuto()
        val config = s.config.copy(seconds = seconds.coerceIn(1, 20))
        current.value = s.copy(config = config, auto = true)
        timer = viewModelScope.launch {
            while (true) {
                delay(config.seconds * 1000L)
                val now = reading ?: break
                val next = now.book.step(now.chapter, now.screen, now.layout.imageScreens, 1, auto = true) ?: break
                seek(now.layout.images(next.page).first)
            }
            stopAuto()
        }
    }

    internal fun stopAuto() {
        timer?.cancel()
        timer = null
        reading?.takeIf { it.auto }?.let { current.value = it.copy(auto = false) }
    }

    override fun onCleared() {
        reading?.pages?.close()
    }
}
