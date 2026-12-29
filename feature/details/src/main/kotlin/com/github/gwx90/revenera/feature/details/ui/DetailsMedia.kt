@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package com.github.gwx90.revenera.feature.details.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.github.gwx90.revenera.core.designsystem.ReVeneraFilterToggle
import com.github.gwx90.revenera.core.designsystem.ReVeneraListItem
import com.github.gwx90.revenera.core.designsystem.ReVeneraLoadingIndicator
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraWavyProgressIndicator
import com.github.gwx90.revenera.core.image.ComicImage
import com.github.gwx90.revenera.core.image.request
import com.github.gwx90.revenera.core.model.ComicChapters
import com.github.gwx90.revenera.feature.details.data.ComicDownload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@Composable
internal fun Thumbnails(actions: BookInteractions, enabled: Boolean, onClick: (Int) -> Unit) {
    val haptics = LocalReVeneraHaptics.current
    val state by actions.previews.collectAsStateWithLifecycle()
    val book = actions.book
    if (state.urls.isEmpty() && !state.more) return
    Text("页面预览", style = MaterialTheme.typography.titleMedium)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        itemsIndexed(state.urls) { index, url ->
            Column(Modifier.clickable(enabled = enabled) { haptics.tap(); onClick(index) }, horizontalAlignment = Alignment.CenterHorizontally) {
                val context = LocalContext.current
                val request = remember(context, book.sourceKey, book.id, url) {
                    ComicImage(url, book.sourceKey, book.id, thumbnail = true).request(context)
                }
                AsyncImage(
                    model = request, contentDescription = "第 ${index + 1} 页",
                    imageLoader = rememberComicImageLoader(), contentScale = ContentScale.Fit,
                    modifier = Modifier.width(104.dp).height(150.dp),
                )
                Text((index + 1).toString(), style = MaterialTheme.typography.labelMedium)
            }
        }
        if (state.more) item {
            when {
                state.loading -> ReVeneraLoadingIndicator(Modifier.size(32.dp))
                state.error != null -> TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); actions.loadPreviews() }) { Text("重试预览") }
                else -> LaunchedEffect(state.cursor) { actions.loadPreviews() }
            }
        }
    }
}

@Composable
internal fun CoverViewer(image: ComicImage, dismiss: () -> Unit, save: () -> Unit) {
    val haptics = LocalReVeneraHaptics.current
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            var scale by remember { mutableFloatStateOf(1f) }
            var offset by remember { mutableStateOf(Offset.Zero) }
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                AsyncImage(
                    model = image, contentDescription = "封面", imageLoader = rememberComicImageLoader(),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().pointerInput(image) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            scale = (scale * zoom).coerceIn(1f, 3f)
                            val dx = size.width * (scale - 1) / 2
                            val dy = size.height * (scale - 1) / 2
                            offset = Offset((offset.x + pan.x).coerceIn(-dx, dx), (offset.y + pan.y).coerceIn(-dy, dy))
                        }
                    }.graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
                )
                FilledTonalButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); dismiss() }, modifier = Modifier.align(Alignment.TopStart)) { Text("关闭") }
                FilledTonalButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); save(); dismiss() }, modifier = Modifier.align(Alignment.TopEnd)) { Text("保存原图") }
            }
        }
    }
}

internal fun ComicChapters.downloadLabels(): Map<String, String> = when (this) {
    is ComicChapters.Flat -> chapters
    is ComicChapters.Grouped -> buildMap {
        groups.entries.forEachIndexed { index, (name, chapters) ->
            val group = name.ifBlank { "第 ${index + 1} 组" }
            chapters.forEach { (eid, title) -> putIfAbsent(eid, "$group · $title") }
        }
    }
}

@Composable
internal fun DownloadSheet(
    actions: BookInteractions,
    enqueue: (suspend (ComicDownload) -> Unit)?,
    dismiss: () -> Unit,
) {
    val book = actions.book
    val scope = rememberCoroutineScope()
    var choices by remember { mutableStateOf<DownloadChoices?>(null) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var archive by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(actions) {
        try {
            choices = actions.choices()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.message ?: "无法加载下载信息"
        }
    }
    val haptics = LocalReVeneraHaptics.current
    ModalBottomSheet(onDismissRequest = dismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("下载漫画", Modifier.weight(1f), style = MaterialTheme.typography.titleLargeEmphasized)
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); dismiss() }) { Text("关闭") }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            val options = choices
            if (options == null) {
                if (error == null) ReVeneraWavyProgressIndicator(Modifier.fillMaxWidth())
                return@Column
            }
            if (options.queued) {
                Text("已在下载队列中", Modifier.padding(vertical = 16.dp))
                return@Column
            }
            val chapters = book.chapters
            val labels = remember(chapters) { chapters?.downloadLabels().orEmpty() }
            val ids = remember(chapters) { labels.keys.toList() }
            val downloaded = options.downloaded.orEmpty()
            if (options.downloaded != null && (ids.isEmpty() || downloaded.isEmpty())) {
                Text("已下载")
                return@Column
            }
            val available = remember(options) { ids.toSet() - downloaded }
            options.archiveError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (options.archives.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        ReVeneraFilterToggle(
                            checked = archive == null, onCheckedChange = { archive = null },
                            label = "按页下载", enabled = !busy,
                        )
                    }
                    items(options.archives, key = { it.id }) { item ->
                        ReVeneraFilterToggle(
                            checked = archive == item.id, onCheckedChange = { archive = item.id },
                            label = "归档 · ${item.title}", enabled = !busy,
                        )
                    }
                }
            }
            if (archive != null) {
                Text(options.archives.first { it.id == archive }.description)
            } else if (ids.isNotEmpty()) {
                TextButton(shapes = ButtonDefaults.shapes(), enabled = !busy && available.isNotEmpty(), onClick = {
                    haptics.select()
                    selected = if (selected == available) emptySet() else available
                }) { Text(if (selected == available) "取消全选" else "全选未下载章节") }
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    itemsIndexed(ids, key = { _, id -> id }) { index, id ->
                        val done = id in downloaded
                        val checked = done || id in selected
                        ReVeneraListItem(
                            index = index, count = ids.size, selected = checked,
                            onClick = if (busy || done) null else ({
                                selected = if (checked) selected - id else selected + id
                            }),
                            leading = { Checkbox(checked, null, enabled = !busy && !done) },
                            trailing = if (done) ({ Text("已下载") }) else null,
                        ) { Text(labels.getValue(id)) }
                    }
                }
            }
            val canSubmit = archive != null || ids.isEmpty() || selected.isNotEmpty()
            Button(
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.fillMaxWidth(),
                enabled = enqueue != null && canSubmit && !busy,
                onClick = {
                    if (enqueue == null || busy) return@Button
                    haptics.tap()
                    busy = true
                    error = null
                    scope.launch {
                        try {
                            val request = actions.download(selected, archive)
                            ensureActive()
                            enqueue(request)
                            dismiss()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            error = failure.message ?: "加入下载队列失败"
                        } finally {
                            busy = false
                        }
                    }
                },
            ) {
                Text(when {
                    enqueue == null -> "下载服务尚未接入"
                    archive != null -> "下载归档"
                    ids.isEmpty() -> "下载全本"
                    else -> "下载所选（${selected.size}）"
                })
            }
        }
    }
}
