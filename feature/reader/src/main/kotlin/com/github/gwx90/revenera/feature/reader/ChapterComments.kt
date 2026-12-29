@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.reader

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.staggeredgrid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.gwx90.revenera.core.designsystem.ReVeneraTextField
import com.github.gwx90.revenera.core.designsystem.ReVeneraWavyProgressIndicator
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.model.Comment
import com.github.gwx90.revenera.feature.details.data.call
import com.github.gwx90.revenera.feature.details.data.hasComicMethod
import com.github.gwx90.revenera.feature.details.data.parseCommentPage
import com.github.gwx90.revenera.feature.details.ui.CommentBody
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal data class ChapterDiscussion(
    val parent: Comment? = null,
    val rows: List<Comment> = emptyList(),
    val page: Int = 0,
    val more: Boolean = true,
    val loading: Boolean = false,
    val loadError: String? = null,
    val draft: String = "",
    val sending: Boolean = false,
    val sendError: String? = null,
)

/** UI events and the chapter scope run on Main. Both surfaces may compose the same footer. */
internal class ChapterThread(
    private val source: ComicSource,
    val comicId: String,
    private val eid: String,
    private val blocked: List<String>,
    private val scope: CoroutineScope,
) {
    val sourceKey = source.key
    val canPost = source.hasComicMethod("sendChapterComment")
    private val current = MutableStateFlow(ChapterDiscussion())
    val state = current.asStateFlow()
    private val parents = ArrayDeque<ChapterDiscussion>()
    private var loadJob: Job? = null

    fun loadNext() {
        val before = current.value
        if (before.loading || before.sending || !before.more || !scope.isActive) return
        val page = before.page + 1
        current.value = before.copy(loading = true, loadError = null)
        loadJob = scope.launch {
            try {
                val result = source.call("comic.loadChapterComments", listOf(comicId, eid, page, before.parent?.id)) {
                    parseCommentPage(it, page, blocked)
                }
                ensureActive()
                current.update {
                    it.copy(rows = it.rows + result.rows, page = page, more = result.more, loading = false)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ensureActive()
                current.update { it.copy(loading = false, loadError = failure.message ?: "加载失败") }
            }
        }
    }

    fun replies(row: Comment) {
        val before = current.value
        if (row.id == null || before.sending || !scope.isActive) return
        loadJob?.cancel()
        parents.addLast(before.copy(loading = false))
        current.value = ChapterDiscussion(parent = row)
        loadNext()
    }

    fun back() {
        if (current.value.sending || parents.isEmpty()) return
        loadJob?.cancel()
        current.value = parents.removeLast()
    }

    fun edit(text: String) {
        current.update { if (it.sending) it else it.copy(draft = text, sendError = null) }
    }

    fun send() {
        val before = current.value
        if (!canPost || before.sending || before.loading || before.draft.isBlank() || !scope.isActive) return
        current.value = before.copy(sending = true, sendError = null)
        scope.launch {
            try {
                source.call("comic.sendChapterComment", listOf(comicId, eid, before.draft.trim(), before.parent?.id)) {
                    check(it != false) { "发送失败" }
                }
                ensureActive()
                current.value = ChapterDiscussion(parent = before.parent)
                loadNext()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                ensureActive()
                current.update { it.copy(sending = false, sendError = failure.message ?: "发送失败") }
            }
        }
    }
}

@Composable
internal fun ChapterComments(thread: ChapterThread, close: (() -> Unit)? = null) {
    val state = thread.state.collectAsStateWithLifecycle().value
    val parent = state.parent
    val wide = close == null && LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    BackHandler(enabled = parent != null && !state.sending, onBack = thread::back)
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (parent != null) TextButton(
                shapes = ButtonDefaults.shapes(),
                onClick = readerTap(thread::back), enabled = !state.sending,
            ) { Text("返回") }
            Text(parent?.let { "回复 ${it.userName}" } ?: "章节评论", Modifier.weight(1f),
                style = MaterialTheme.typography.titleLargeEmphasized, maxLines = 1)
            if (close != null) TextButton(shapes = ButtonDefaults.shapes(), onClick = readerTap(close)) { Text("关闭") }
        }
        key(thread, parent?.id) {
            LazyVerticalStaggeredGrid(
                columns = StaggeredGridCells.Fixed(if (wide) 2 else 1),
                modifier = Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalItemSpacing = 10.dp,
            ) {
                if (parent != null) item(span = StaggeredGridItemSpan.FullLine) {
                    ChapterCommentCard(MaterialTheme.colorScheme.surfaceContainerHigh) {
                        CommentBody(parent.content, thread.sourceKey, thread.comicId)
                    }
                }
                items(state.rows) { row ->
                    ChapterCommentCard(MaterialTheme.colorScheme.surfaceContainer) {
                        Text(row.userName, style = MaterialTheme.typography.titleSmallEmphasized)
                        row.time?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
                        CommentBody(row.content, thread.sourceKey, thread.comicId)
                        if (row.id != null && (thread.canPost || row.replyCount != 0)) {
                            TextButton(
                                shapes = ButtonDefaults.shapes(),
                                onClick = readerTap { thread.replies(row) }, enabled = !state.sending,
                            ) {
                                Text("回复 " + (row.replyCount ?: ""))
                            }
                        }
                    }
                }
                item(span = StaggeredGridItemSpan.FullLine) {
                    when {
                        state.loading -> ReVeneraWavyProgressIndicator(Modifier.fillMaxWidth())
                        state.loadError != null -> Column {
                            Text(state.loadError, color = MaterialTheme.colorScheme.error, maxLines = 2)
                            TextButton(
                                shapes = ButtonDefaults.shapes(),
                                onClick = readerTap(thread::loadNext), enabled = !state.sending,
                            ) { Text("重新加载") }
                        }
                        state.more && !state.sending -> LaunchedEffect(state.page) {
                            val latest = thread.state.value
                            if (latest.parent?.id == parent?.id && latest.page == state.page && latest.loadError == null) {
                                thread.loadNext()
                            }
                        }
                        state.rows.isEmpty() && !state.sending -> Text("暂无评论")
                    }
                }
            }
        }
        state.sendError?.let { Text(it, color = MaterialTheme.colorScheme.error, maxLines = 2) }
        if (thread.canPost) Row(verticalAlignment = Alignment.CenterVertically) {
            ReVeneraTextField(
                state.draft, thread::edit, Modifier.weight(1f), enabled = !state.sending, maxLines = 4,
                placeholder = { Text(if (parent == null) "发表评论" else "回复") },
            )
            TextButton(
                shapes = ButtonDefaults.shapes(),
                onClick = readerTap(thread::send), enabled = !state.loading && !state.sending && state.draft.isNotBlank(),
            ) {
                Text(if (state.sending) "发送中" else if (state.sendError != null) "重试" else "发送")
            }
        }
    }
}

@Composable
private fun ChapterCommentCard(color: Color, content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = color) {
        Column(Modifier.padding(12.dp), content = content)
    }
}
