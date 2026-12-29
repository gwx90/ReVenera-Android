package com.github.gwx90.revenera.feature.details.ui

import com.github.gwx90.revenera.core.database.dao.LocalComicDao
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.model.ArchiveInfo
import com.github.gwx90.revenera.core.model.ComicDetails
import com.github.gwx90.revenera.core.model.Comment
import com.github.gwx90.revenera.feature.details.data.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal data class PreviewState(
    val urls: List<String>,
    val more: Boolean,
    val cursor: String? = null,
    val loading: Boolean = false,
    val error: String? = null,
)

internal data class ThreadState(
    val parent: Comment? = null,
    val rows: List<Comment> = emptyList(),
    val page: Int = 0,
    val more: Boolean = true,
    val loading: Boolean = false,
    val sending: Boolean = false,
    val busy: Set<String> = emptySet(),
    val error: String? = null,
    val draft: String = "",
)

internal data class DownloadChoices(
    // null = absent. A saved single volume has an empty set of chapter IDs.
    val downloaded: Set<String>?,
    val queued: Boolean,
    val archives: List<ArchiveInfo>,
    val archiveError: String?,
)

/** A fresh instance and child scope per (source, book, subId). Old results cannot mutate the next book. */
class BookInteractions internal constructor(
    private val scope: CoroutineScope,
    internal val book: ComicDetails,
    private val source: ComicSource,
    private val local: LocalComicDao,
    private val blocked: List<String>,
) {
    internal val previews = MutableStateFlow(PreviewState(book.thumbnails.orEmpty(), source.hasComicMethod("loadThumbnails")))
    internal val previewComments = book.comments.visibleToReader(blocked).take(5)
    internal val canLoad = source.hasComicMethod("loadComments")
    internal val canPost = source.hasComicMethod("sendComment")
    internal val canLike = source.hasComicMethod("likeComment")
    internal val canVote = source.hasComicMethod("voteComment")
    internal val thread = MutableStateFlow(ThreadState())
    private val parents = ArrayDeque<ThreadState>()
    private var threadJob = SupervisorJob(scope.coroutineContext.job)
    private val threadScope get() = CoroutineScope(scope.coroutineContext + threadJob)

    internal fun loadPreviews() {
        val current = previews.value
        if (current.loading || !current.more) return
        previews.value = current.copy(loading = true, error = null)
        scope.launch {
            try {
                val result = source.thumbnails(book.id, current.cursor)
                ensureActive()
                previews.value = PreviewState(current.urls + result.urls, result.next != null, result.next)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                previews.value = current.copy(error = failure.message ?: "加载失败")
            }
        }
    }

    internal fun openReplies(parent: Comment) {
        if (parent.id == null || !canLoad) return
        parents.addLast(thread.value.copy(loading = false, sending = false, busy = emptySet()))
        changeThread(ThreadState(parent = parent))
        loadComments()
    }

    internal fun back(): Boolean {
        val previous = parents.removeLastOrNull() ?: return false
        changeThread(previous)
        return true
    }

    private fun changeThread(value: ThreadState) {
        threadJob.cancel()
        threadJob = SupervisorJob(scope.coroutineContext.job)
        thread.value = value
    }

    internal fun loadComments() {
        val current = thread.value
        if (!canLoad || current.loading || !current.more || current.sending) return
        thread.value = current.copy(loading = true, error = null)
        threadScope.launch {
            try {
                val result = source.comments(book, current.page + 1, current.parent?.id, blocked)
                ensureActive()
                thread.update { it.copy(rows = it.rows + result.rows, page = current.page + 1, more = result.more, loading = false) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ensureActive()
                thread.update { it.copy(loading = false, error = failure.message ?: "加载失败") }
            }
        }
    }

    internal fun send() {
        val current = thread.value
        if (!canPost || current.sending || current.loading || current.draft.isBlank() || current.busy.isNotEmpty()) return
        thread.value = current.copy(sending = true, error = null)
        threadScope.launch {
            try {
                source.post(book, current.draft.trim(), current.parent?.id)
                ensureActive()
                thread.value = ThreadState(parent = current.parent)
                loadComments()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ensureActive()
                thread.update { it.copy(sending = false, error = failure.message ?: "发送失败") }
            }
        }
    }

    internal fun react(row: Comment, direction: Int?) {
        val id = row.id ?: return
        if (id in thread.value.busy || thread.value.sending) return
        thread.update { it.copy(busy = it.busy + id, error = null) }
        threadScope.launch {
            try {
                val changed = source.react(book, row, direction)
                ensureActive()
                thread.update { state ->
                    state.copy(rows = state.rows.map { if (it.id == id) changed else it }, busy = state.busy - id)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ensureActive()
                thread.update { it.copy(busy = it.busy - id, error = failure.message ?: "操作失败") }
            }
        }
    }

    internal suspend fun choices(): DownloadChoices {
        val saved = local.find(book.id, book.sourceKey)?.toModel()
        val queued = local.hasDownload(book.id, book.sourceKey)
        var error: String? = null
        val archives = if (!queued && saved == null && source.hasComicMethod("archive")) {
            try {
                source.archives(book.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = failure.message ?: "归档加载失败"
                emptyList()
            }
        } else emptyList()
        return DownloadChoices(saved?.downloadedChapters, queued, archives, error)
    }

    internal suspend fun download(selected: Set<String>, archive: String?): ComicDownload {
        check(!local.hasDownload(book.id, book.sourceKey)) { "已在下载队列" }
        val saved = local.find(book.id, book.sourceKey)?.toModel()
        if (saved != null) {
            check(archive == null) { "书架已有该漫画，不能覆盖为归档" }
            check(book.chapters?.isEmpty == false && saved.downloadedChapters.isNotEmpty()) { "已下载" }
        }
        if (archive != null) return source.archiveDownload(book, archive)
        return checkNotNull(book.imageDownload(selected, saved?.downloadedChapters.orEmpty())) { "请选择未下载章节" }
    }
}
