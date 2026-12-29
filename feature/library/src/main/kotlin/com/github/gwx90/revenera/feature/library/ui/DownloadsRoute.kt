@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.library.ui

import android.text.format.Formatter
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraButtonGroup
import com.github.gwx90.revenera.core.designsystem.ReVeneraEmptyState
import com.github.gwx90.revenera.core.designsystem.ReVeneraListItem
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenu
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenuOption
import com.github.gwx90.revenera.core.designsystem.ReVeneraTopBar
import com.github.gwx90.revenera.core.designsystem.ReVeneraWavyProgressIndicator
import com.github.gwx90.revenera.core.designsystem.effectsSpec
import com.github.gwx90.revenera.core.designsystem.spatialSpec
import com.github.gwx90.revenera.feature.library.download.DownloadQueue
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@HiltViewModel
class DownloadsViewModel @Inject constructor(
    val queue: DownloadQueue,
    private val settings: AppSettingsStore,
) : ViewModel() {
    val threads = settings.settings.map { it.downloadThreads.coerceIn(1, 16) }
    val message = MutableStateFlow<String?>(null)

    fun setThreads(threads: Int) = perform { settings.update { it.copy(downloadThreads = threads) } }

    fun perform(action: suspend DownloadQueue.() -> Unit) {
        viewModelScope.launch {
            try {
                queue.action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = e.message ?: "无法更新下载队列"
            }
        }
    }
}

private enum class QueueFilter(val label: String) {
    ALL("全部"), ACTIVE("进行中"), PAUSED("已暂停"), FAILED("失败"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsRoute(onBack: () -> Unit, viewModel: DownloadsViewModel = hiltViewModel()) {
    val haptics = LocalReVeneraHaptics.current
    val tasks by viewModel.queue.tasks.collectAsStateWithLifecycle(initialValue = emptyList())
    val speed by viewModel.queue.bytesPerSecond.collectAsStateWithLifecycle()
    val threads by viewModel.threads.collectAsStateWithLifecycle(initialValue = 5)
    val message by viewModel.message.collectAsStateWithLifecycle()
    var configure by remember { mutableStateOf(false) }
    var cancelling by remember { mutableStateOf<String?>(null) }
    var filter by rememberSaveable { mutableStateOf(QueueFilter.ALL) }
    val visible = remember(tasks, filter) {
        when (filter) {
            QueueFilter.ALL -> tasks
            QueueFilter.ACTIVE -> tasks.filter { it.status == "RUNNING" || it.status == "QUEUED" }
            QueueFilter.PAUSED -> tasks.filter { it.status == "PAUSED" }
            QueueFilter.FAILED -> tasks.filter { it.status == "ERROR" }
        }
    }
    val context = LocalContext.current
    fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            ReVeneraTopBar(title = "下载队列", scrollBehavior = scrollBehavior, onBack = onBack) {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); configure = true }) { Text("图片并发 $threads") }
                ReVeneraMenu(expanded = configure, onDismissRequest = { configure = false }) {
                    for (n in 1..16) ReVeneraMenuOption(
                        text = "$n", selected = n == threads,
                        onClick = { configure = false; viewModel.setThreads(n) },
                    )
                }
            }
        },
    ) { insets ->
        LazyColumn(Modifier.fillMaxSize().padding(insets), contentPadding = PaddingValues(16.dp)) {
            item {
                ReVeneraButtonGroup(
                    options = QueueFilter.entries,
                    selected = filter,
                    onSelect = { filter = it },
                    label = { it.label },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                )
            }
            message?.let { text -> item {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); viewModel.message.value = null }) { Text(text) }
            } }
            if (visible.isEmpty()) item {
                ReVeneraEmptyState(
                    title = if (tasks.isEmpty()) "暂无下载任务" else "没有符合条件的下载任务",
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            itemsIndexed(visible, key = { _, row -> row.taskId }) { index, row ->
                val id = row.taskId
                val archive = row.taskType == "ARCHIVE"
                val done = if (archive) row.downloadedBytes else row.downloadedCount.toLong()
                val total = if (archive) row.totalBytes ?: 0 else row.totalCount.toLong()
                val status = when (row.status) {
                    "PAUSED" -> "已暂停"
                    "ERROR" -> row.errorMessage ?: "下载失败"
                    "RUNNING" -> "下载中  ${size(speed)}/s"
                    else -> "等待中"
                }
                val count = if (archive) size(done) + if (total > 0) " / ${size(total)}" else ""
                    else "$done / $total 张"
                ReVeneraListItem(
                    index, visible.size,
                    modifier = Modifier.animateItem(
                        fadeInSpec = effectsSpec(), placementSpec = spatialSpec(), fadeOutSpec = effectsSpec(),
                    ),
                ) {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(row.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMediumEmphasized)
                        Text("$count · $status", style = MaterialTheme.typography.bodyMedium)
                        if (total <= 0 && row.status == "RUNNING") {
                            ReVeneraWavyProgressIndicator(Modifier.fillMaxWidth())
                        } else {
                            ReVeneraWavyProgressIndicator(done.toFloat() / maxOf(total, 1), Modifier.fillMaxWidth())
                        }
                        Row(Modifier.horizontalScroll(rememberScrollState())) {
                            if (row.status == "RUNNING" || row.status == "QUEUED") {
                                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); viewModel.perform { pause(id) } }) { Text("暂停") }
                            } else TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); viewModel.perform { resume(id) } }) {
                                Text(if (row.status == "ERROR") "重试" else "继续")
                            }
                            if (row.status != "RUNNING") {
                                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); viewModel.perform { prioritize(id) } }) { Text("置顶") }
                            }
                            TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); cancelling = id }) { Text("取消下载") }
                        }
                    }
                }
            }
        }
    }
    cancelling?.let { id ->
        AlertDialog(onDismissRequest = { cancelling = null }, title = { Text("取消下载？") },
            text = { Text("未完成的下载文件将被清理，已加入书架的内容会保留。") },
            confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = {
                haptics.tap()
                cancelling = null
                viewModel.perform { cancel(id) }
            }) { Text("取消下载") } },
            dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); cancelling = null }) { Text("保留") } })
    }
}
