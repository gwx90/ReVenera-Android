package com.github.gwx90.revenera.feature.home.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.gwx90.revenera.core.designsystem.ReVeneraBreakpoints
import com.github.gwx90.revenera.core.designsystem.ReVeneraWindowClass
import com.github.gwx90.revenera.core.designsystem.sharedComicCover
import com.github.gwx90.revenera.core.designsystem.sharedCoverKey
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.feature.details.ui.ComicCard
import com.github.gwx90.revenera.feature.details.ui.ComicCover

@Composable
internal fun HomePackageContent(module: PackageHomeModule, host: HomeModuleHost, modifier: Modifier) {
    var choosing by remember(module.slot) { mutableStateOf(false) }
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(vertical = 8.dp)) {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(module.title, style = MaterialTheme.typography.titleMedium)
                    val status = if (module.granted) "已授权" else "未授权"
                    Text("v${module.version} · $status", style = MaterialTheme.typography.bodySmall)
                }
                if (!host.editing) TextButton(onClick = { choosing = true },
                    modifier = Modifier.semantics { contentDescription = "配置${module.title}" }) { Text("配置") }
            }
            when {
                host.editing -> Note("完成编辑后可配置这一份模块。")
                !module.granted -> Note("点按「配置」选择内容和显示方式，并为这一份授权。")
                else -> when (module.provider.capability) {
                    "data.shortcut-counts" -> ShortcutsModule.Strip(host, Modifier.fillMaxWidth(), module)
                    "data.recent-reading" -> RecentBooks(module, host)
                    "data.daily-recommendations" -> DailyBooks(module, host)
                    "data.source-ranking" -> Ranking(module, host)
                }
            }
        }
    }
    if (choosing && !host.editing) HomeInstanceDialog(module, host.packages) { choosing = false }
}

@Composable
private fun Note(text: String) {
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun RecentBooks(module: PackageHomeModule, host: HomeModuleHost) {
    if (module.component.capability == "view.continue-reading") {
        ContinueReadingModule.Card(host, Modifier.fillMaxWidth(), module)
        return
    }
    val books = host.state.recent.map {
        Comic(it.comicId, it.title, it.sourceKey, it.cover, subtitle = "第${it.ep}话 · 第${it.page}页")
    }
    if (books.isEmpty()) return Note("阅读后，会在这里显示最近读过的漫画。")
    val details = "open-details" in module.provider.actions
    BookGroup(module, books, details || "resume" in module.provider.actions) { key ->
        host.dispatch(if (details) HomeAction.OpenRecent(key, module) else HomeAction.Resume(key, module))
    }
}

@Composable
private fun DailyBooks(module: PackageHomeModule, host: HomeModuleHost) {
    val state = host.state
    when {
        !state.dailySelection.enabled -> Note("每日推荐已关闭，可在内置每日推荐中开启。")
        state.daily.isEmpty() -> Note(if (state.dailyLoading) "正在加载每日推荐" else "暂无推荐，请检查漫画源或筛选条件。")
        else -> Books(module, state.daily, state.dailySources, state.dailyBatch,
            tagLabel = { key, tag -> state.dailyLabels?.poster(tag, key, state.translator) ?: tag }) { key ->
            host.dispatch(HomeAction.OpenDaily(state.dailyBatch, key, module))
        }
    }
}

@Composable
private fun Ranking(module: PackageHomeModule, host: HomeModuleHost) {
    val runtime = host.packages
    val sources by runtime.sources.collectAsStateWithLifecycle()
    if ("query-ranking" !in module.provider.actions) return Note("模块未声明查询排行操作。")
    if (module.config.sourceKey !in sources) return Note("漫画源不可用，请启用原漫画源或点按「配置」换源。")
    val query = module.query(sources) ?: return Note("请点按「配置」选择该源提供的排行周期。")
    val source = query.origin
    val feeds by runtime.rankings.collectAsStateWithLifecycle()
    val feed = feeds[module.slot]?.takeIf { it.query == query }
    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        val period = query.origin.spec.periods.getValue(query.period).ifBlank { query.period }
        Text("${source.name} · $period", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        if (feed != null) TextButton(onClick = { runtime.refresh(feed) }, enabled = !feed.loading) { Text("刷新") }
    }
    if (feed == null) return Note("正在加载排行")
    val blocked by runtime.blockedWords.collectAsStateWithLifecycle()
    val books = remember(feed.items, blocked) { runtime.visibleBooks(feed, blocked) }
    if (books.isNotEmpty()) key(query) {
        Books(module, books, mapOf(source.key to source.name), 0, tagLabel = { _, tag -> tag }) {
            host.dispatch(HomeAction.OpenRanked(module, feed, it))
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        when {
            feed.loading -> Note("正在加载排行")
            feed.failure != null -> {
                Note(feed.failure.label)
                if (feed.failure.account) {
                    TextButton(onClick = { host.dispatch(HomeAction.SourceAccount(feed)) }) { Text("去登录") }
                }
                TextButton(onClick = { runtime.loadMore(feed) }) { Text("重试") }
            }
            feed.hasMore -> TextButton(onClick = { runtime.loadMore(feed) }) { Text("加载更多") }
            books.isEmpty() -> Note("暂无排行")
        }
    }
}

@Composable
private fun Books(
    module: PackageHomeModule, books: List<Comic>, names: Map<String, String>, batch: Int,
    tagLabel: (String, String) -> String, open: (Pair<String, String>) -> Unit,
) {
    val canOpen = "open-details" in module.provider.actions
    if (module.component.capability == "view.comic-carousel") {
        var selected by remember(module.slot, batch) { mutableStateOf<Pair<String, String>?>(null) }
        DailyCarousel(books, names, batch, selected, tagLabel, loading = false, editing = false,
            origin = module.origin, canOpen = canOpen, onSettled = { _, key -> selected = key }) { book, _ ->
            open(book.sourceKey to book.id)
        }
    } else BookGroup(module, books, canOpen, open)
}

// Keep the home list as the only vertical scroller, even for unbounded cursor feeds.
private const val GROUP_SIZE = 6

@Composable
private fun BookGroup(
    module: PackageHomeModule, books: List<Comic>, canOpen: Boolean, open: (Pair<String, String>) -> Unit,
) {
    var index by remember(module.slot, books.first()) { mutableIntStateOf(0) }
    val last = books.lastIndex / GROUP_SIZE
    val group = index.coerceAtMost(last)
    val start = group * GROUP_SIZE
    val items = books.subList(start, minOf(books.size, start + GROUP_SIZE))
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        val list = module.component.capability == "view.ranked-list"
        val columns = if (list) 1 else when (ReVeneraBreakpoints.classify(maxWidth)) {
            ReVeneraWindowClass.COMPACT -> 2
            ReVeneraWindowClass.MEDIUM -> 4
            ReVeneraWindowClass.EXPANDED -> 6
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((row, chunk) in items.chunked(columns).withIndex()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (book in chunk) {
                        val key = sharedCoverKey(module.origin, book.sourceKey, book.id)
                        val id = book.sourceKey to book.id
                        if (list) {
                            val interaction = if (canOpen) Modifier.clickable { open(id) } else Modifier
                            Row(Modifier.fillMaxWidth().then(interaction), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text((start + row + 1).toString(), color = MaterialTheme.colorScheme.primary)
                                ComicCover(book.cover, book.sourceKey, book.id, Modifier.sharedComicCover(key).size(44.dp, 60.dp))
                                Text(book.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        } else ComicCard(book, key, if (canOpen) { _, _, _, _, _ -> open(id) } else null, Modifier.weight(1f))
                    }
                    repeat(columns - chunk.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
    if (last > 0) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically) {
        TextButton(enabled = group > 0, onClick = { index = group - 1 }) { Text("上一组") }
        Text("${group + 1} / ${last + 1}")
        TextButton(enabled = group < last, onClick = { index = group + 1 }) { Text("下一组") }
    }
}
