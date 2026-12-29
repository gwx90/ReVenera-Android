@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.details.ui

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.fromHtml
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.gwx90.revenera.core.designsystem.LocalReduceMotion
import com.github.gwx90.revenera.core.designsystem.MotionPace
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraCountText
import com.github.gwx90.revenera.core.designsystem.ReVeneraLikeIcon
import com.github.gwx90.revenera.core.designsystem.ReVeneraReactionPop
import com.github.gwx90.revenera.core.designsystem.ReVeneraTextField
import com.github.gwx90.revenera.core.designsystem.ReVeneraWavyProgressIndicator
import com.github.gwx90.revenera.core.designsystem.effectsSpec
import com.github.gwx90.revenera.core.designsystem.spatialSpec
import com.github.gwx90.revenera.core.model.Comment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@Composable
internal fun CommentPreview(actions: BookInteractions, open: () -> Unit) {
    if (!actions.canLoad && actions.previewComments.isEmpty()) return
    val haptics = LocalReVeneraHaptics.current
    val show = { haptics.tap(); open() }
    val thread by actions.thread.collectAsStateWithLifecycle()
    if (actions.previewComments.isEmpty() && thread.page == 0 && thread.parent == null) {
        LaunchedEffect(actions) { actions.loadComments() }
    }
    val preview = if (thread.parent == null && thread.page > 0) thread.rows.take(5) else actions.previewComments
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("评论", Modifier.weight(1f), style = MaterialTheme.typography.titleMediumEmphasized)
            if (actions.canLoad) {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = show) {
                    Text(actions.book.commentCount?.let { "全部评论 ($it)" } ?: "全部评论")
                }
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(preview) { row ->
                Surface(
                    Modifier.width(270.dp).clickable(enabled = actions.canLoad, onClick = show),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(row.userName, style = MaterialTheme.typography.labelLargeEmphasized)
                        CommentBody(row.content, actions.book.sourceKey, actions.book.id, preview = true)
                    }
                }
            }
        }
    }
}

@Composable
internal fun CommentPanel(actions: BookInteractions, dismiss: () -> Unit) {
    val haptics = LocalReVeneraHaptics.current
    val state by actions.thread.collectAsStateWithLifecycle()
    val parent = state.parent
    val title = parent?.let { "回复 ${it.userName}" } ?: "全部评论"
    LaunchedEffect(actions) {
        if (state.page == 0) actions.loadComments()
    }
    DetailsDrawer(dismiss, popReply = if (parent != null) actions::back else null) { back ->
        Column(Modifier.safeDrawingPadding().imePadding().padding(horizontal = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilledTonalButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); back() }) {
                    Text(if (parent == null) "关闭" else "返回")
                }
                Spacer(Modifier.width(12.dp))
                Text(title, Modifier.semantics { paneTitle = title }, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLargeEmphasized)
            }
            key(actions.book.sourceKey, actions.book.id, parent?.id) {
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (parent != null) item {
                        CommentCard(MaterialTheme.colorScheme.surfaceContainerHigh) {
                            CommentBody(parent.content, actions.book.sourceKey, actions.book.id)
                        }
                    }
                    items(state.rows) { row ->
                        key(row.id) {
                            CommentCard(MaterialTheme.colorScheme.surfaceContainer) { CommentRow(actions, row, state) }
                        }
                    }
                    item {
                        when {
                            state.loading -> ReVeneraWavyProgressIndicator(Modifier.fillMaxWidth())
                            state.more && state.error == null -> LaunchedEffect(state.page) { actions.loadComments() }
                            state.rows.isEmpty() && state.error == null -> Text("暂无评论")
                        }
                    }
                }
            }
            state.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, maxLines = 2)
                if (state.more) TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); actions.loadComments() }) { Text("重新加载") }
            }
            if (actions.canPost) Row(verticalAlignment = Alignment.CenterVertically) {
                ReVeneraTextField(
                    value = state.draft,
                    onValueChange = { value -> actions.thread.update { it.copy(draft = value) } },
                    modifier = Modifier.weight(1f), enabled = !state.sending, maxLines = 4,
                    placeholder = { Text(if (parent == null) "发表评论" else "回复") },
                )
                Button(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); actions.send() }, enabled = !state.loading && !state.sending &&
                    state.draft.isNotBlank() && state.busy.isEmpty()) { Text("发送") }
            }
        }
    }
}

@Composable
internal fun DetailsDrawer(
    dismiss: () -> Unit,
    popReply: (() -> Boolean)? = null,
    content: @Composable (back: () -> Unit) -> Unit,
) {
    val haptics = LocalReVeneraHaptics.current
    val shown = remember { Animatable(0f) }
    val enter = spatialSpec<Float>()
    val exit = spatialSpec<Float>(MotionPace.FAST)
    val reduce = LocalReduceMotion.current
    var closing by remember { mutableStateOf(false) }
    val back = {
        if (!closing && popReply?.invoke() != true) closing = true
    }
    Dialog(
        onDismissRequest = back,
        properties = DialogProperties(
            dismissOnBackPress = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
        ),
    ) {
        val scope = rememberCoroutineScope()
        LaunchedEffect(closing) {
            if (closing) {
                shown.animateTo(0f, exit)
                dismiss()
            } else {
                shown.animateTo(1f, enter)
            }
        }
        val opacity = animateFloatAsState(if (closing) 0f else 1f, effectsSpec(MotionPace.FAST))
        Box(Modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.CenterRight) {
            Box(Modifier.fillMaxSize().clickable(interactionSource = null, indication = null, onClick = { haptics.tap(); back() }))
            Surface(
                Modifier.widthIn(max = 500.dp).fillMaxSize().graphicsLayer {
                    alpha = opacity.value
                    translationX = size.width * (1f - shown.value.coerceIn(0f, 1f))
                },
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                content(back)
            }
        }
        PredictiveBackHandler(enabled = !closing) { events ->
            // Replies pop within the same panel. Only the root gesture moves the window content.
            val slide = popReply == null && !reduce
            val start = shown.value
            try {
                events.collect { if (slide) shown.snapTo(start * (1f - it.progress)) }
                back()
            } catch (cancelled: CancellationException) {
                if (slide && !closing) scope.launch { shown.animateTo(1f, enter) }
                throw cancelled
            }
        }
    }
}

@Composable
private fun CommentCard(color: Color, content: @Composable ColumnScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = color) {
        Column(Modifier.padding(12.dp), content = content)
    }
}

@Composable
private fun CommentRow(actions: BookInteractions, row: Comment, state: ThreadState) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(row.userName, Modifier.weight(1f), style = MaterialTheme.typography.titleSmallEmphasized)
        row.time?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
    }
    CommentBody(row.content, actions.book.sourceKey, actions.book.id)
    if (row.id != null) {
        val haptics = LocalReVeneraHaptics.current
        val enabled = row.id !in state.busy && !state.sending
        Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            if (actions.canPost || (row.replyCount ?: 0) > 0) {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); actions.openReplies(row) }, enabled = enabled) {
                    Text("回复 " + (row.replyCount ?: ""))
                }
            }
            if (actions.canLike) {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.select(); actions.react(row, null) }, enabled = enabled) {
                    ReVeneraLikeIcon(liked = row.isLiked == true, iconSize = 18.dp, contentDescription = null)
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(if (row.isLiked == true) "取消赞" else "赞")
                }
            }
            row.score?.let { ReVeneraCountText(count = it) }
            if (actions.canVote) for (vote in listOf(1, -1)) {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.select(); actions.react(row, vote) }, enabled = enabled) {
                    val active = row.voteStatus == vote
                    ReVeneraReactionPop(active = active) {
                        Text((if (active) "取消" else "") + if (vote == 1) "支持" else "反对")
                    }
                }
            }
        }
    }
}

private val imageTag = Regex("""(?i)<img\b[^>]*?\bsrc\s*=\s*["']?([^"'\s>]+)[^>]*>""")

/** Render text runs around images in document order. Coil loads only visible comments. */
@Composable
fun CommentBody(html: String, sourceKey: String, comicId: String, preview: Boolean = false) {
    val handler = LocalUriHandler.current
    val haptics = LocalReVeneraHaptics.current
    val parts = remember(html) {
        buildList {
            var start = 0
            for (match in imageTag.findAll(html)) {
                add(html.substring(start, match.range.first))
                add(match.groupValues[1].replace("&amp;", "&"))
                start = match.range.last + 1
            }
            add(html.substring(start))
        }
    }
    parts.forEachIndexed { i, part ->
        if (part.isBlank() || preview && i > 1) return@forEachIndexed
        if (i % 2 == 1) {
            ComicCover(part, sourceKey, comicId, Modifier.size(if (preview) 72.dp else 132.dp))
        } else {
            val text = remember(part, handler, haptics) {
                AnnotatedString.fromHtml(part, linkInteractionListener = { link ->
                    val url = (link as? LinkAnnotation.Url)?.url.orEmpty()
                    if (url.startsWith("https://") || url.startsWith("http://")) {
                        haptics.tap()
                        runCatching { handler.openUri(url) }
                    }
                })
            }
            Text(text, maxLines = if (preview) 3 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
        }
    }
}
