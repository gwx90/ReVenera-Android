package com.github.gwx90.revenera.core.storage

import com.github.gwx90.revenera.core.database.entity.HistoryEntity
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.rustbridge.BackupException
import com.github.gwx90.revenera.core.rustbridge.BackupPlan
import com.github.gwx90.revenera.core.rustbridge.ReaderEntry
import com.github.gwx90.revenera.core.rustbridge.readerHistory
import com.github.gwx90.revenera.core.rustbridge.readerMergeRead
import com.github.gwx90.revenera.core.rustbridge.backupPlan
import com.github.gwx90.revenera.core.datastore.AppSettings
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.model.*
import com.github.gwx90.revenera.core.rustbridge.syncCovers
import com.github.gwx90.revenera.core.rustbridge.syncInventory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

internal const val PORTABLE = "revenera.portable"
internal const val LOCAL = "@local"
internal fun identity(first: String, second: String): String =
    ReaderRules.identity(first, second)

internal fun JsonObject.rows(key: String): List<JsonObject> = this[key]?.jsonArray?.map { it.jsonObject }.orEmpty()
internal fun JsonObject.str(key: String): String = this[key]?.jsonPrimitive?.also { require(it.isString) }?.content.orEmpty()
internal fun JsonObject.number(key: String): Int? = this[key]?.jsonPrimitive?.also { require(!it.isString) }?.int
internal fun planPortable(content: String, scope: Set<String>): BackupPlan = try {
    backupPlan(content, scope.toList(), true)
} catch (e: BackupException) {
    throw BackupProblem(when (e) {
        is BackupException.Limit -> "跨平台书库超过大小或条目限制"
        is BackupException.Unsupported -> "不支持的跨平台书库版本"
        else -> "跨平台书库格式有误，请检查阅读进度和文件内容"
    })
}

internal fun HistoryEntity.portableRow() = buildJsonObject {
    put("book", identity(sourceKey, comicId))
    put("chapter", identity(groupName.orEmpty(), eid.orEmpty()))
    put("page", page)
    put("total", maxPage?.takeIf { it >= page } ?: 0)
    putJsonObject("android") {
        put("key", sourceKey)
        put("id", comicId)
        put("title", title)
        put("eid", eid.orEmpty())
        put("ep", ep)
        chapterGroup?.let { put("group", it) }
        groupName?.let { put("groupName", it) }
        put("read", readEpisodes)
    }
}

// Metadata-only visits change timestamps and may fill in the default group.
// Keep the pending position until a real page or chapter changes.
internal fun HistoryRecord?.positionStamp() = identity(
    "${this?.ep ?: 1}:${this?.page ?: 1}:${if (this?.eid.isNullOrEmpty()) 0 else chapterGroup ?: 0}",
    if (this?.groupName == null) this?.eid.orEmpty() else identity(groupName.orEmpty(), eid.orEmpty()),
)

internal fun JsonObject.isPendingFor(record: HistoryRecord?): Boolean =
    if ("baseline" in this) str("baseline") == record.positionStamp()
    else record == null || record.updatedAtEpochMs <= getValue("importedAt").jsonPrimitive.long

internal fun String.bookmarks(): List<JsonObject> = if (isBlank()) emptyList()
    else Json.parseToJsonElement(this).jsonArray.map { it.jsonObject }

internal val JsonObject.importTime get() = get("importedAt")?.jsonPrimitive?.long ?: 0L

internal fun JsonObject.entry(order: Long = importTime) = ReaderEntry(str("book"), str("chapter"), order)

internal fun List<JsonObject>.pendingJson(): String {
    if (isEmpty()) return ""
    val order = readerHistory(map { it.entry() }, 0, false, emptyList())
    if (order.positions.size > 2048) throw BackupProblem("待核对的在线进度超过 2048 章，请先打开对应作品核对目录")
    return JsonArray(order.positions.map(::get)).toString()
}

suspend fun hasPendingPosition(store: AppSettingsStore, details: ComicDetails, saved: HistoryRecord?): Boolean {
    val key = identity(details.sourceKey, details.id)
    return store.pendingBookmarks().bookmarks().firstOrNull { it.str("book") == key }?.isPendingFor(saved) == true
}

/** Directory taps in private mode can use imported positions without ever
 * writing them to Room or removing digests from the pending list. */
suspend fun savedChapterPages(
    store: AppSettingsStore, history: HistoryRepository, directory: ProgressDirectory,
    id: String, source: String, complete: Boolean = true,
): Map<Pair<Int?, Int>, Int> = withContext(Dispatchers.Default) {
    val rows = history.positions(id, source)
    val local = directory.savedPages(rows, complete)
    val pending = store.pendingBookmarks()
    if (pending.isEmpty() || !store.current().privateReading) return@withContext local
    val key = identity(source, id)
    val points = pending.bookmarks().filter { it.str("book") == key }
    if (points.isEmpty()) return@withContext local
    val preferred = directory.preferred(points.map { it.str("chapter") }, complete)
    val imported = preferred.entries.associate { (chapter, index) ->
        (chapter.group to chapter.ep) to checkNotNull(points[index].number("page"))
    }
    if (points.first().isPendingFor(rows.firstOrNull())) local + imported else imported + local
}

// Keep unmatched digests. Only a complete directory can promote an old
// ungrouped ID. An older sibling may never replace the latest missing chapter.
suspend fun resolvePortableProgress(
    store: AppSettingsStore, history: HistoryRepository, details: ComicDetails,
    direct: Boolean = false, complete: Boolean = true,
): HistoryRecord? {
    val pending = store.pendingBookmarks()
    if (pending.isEmpty()) return null
    return withContext(Dispatchers.Default) {
        val key = identity(details.sourceKey, details.id)
        val marks = pending.bookmarks()
        val book = marks.filter { it.str("book") == key }
        if (book.isEmpty()) return@withContext null
        val old = history.find(details.id, details.sourceKey)
        val resume = book.first().isPendingFor(old)
        val directory = ProgressDirectory(details.chapters)
        val keys = book.map { it.str("chapter") }
        val matches = directory.match(keys, complete)
        if (resume && matches.first() == null && direct) {
            throw BackupProblem("无法确认原章节，请从详情页手动选章")
        }
        val replace = resume && matches.first() != null
        if (matches.none { it != null }) return@withContext null
        val preferred = directory.preferred(keys, complete)
        val resolved = book.filterIndexed { i, _ -> matches[i] != null }.toSet()
        val repeated = details.chapters.repeatedChapterIds()
        val rows = matches.filterNotNull().distinct().map { chapter ->
            val point = book[preferred.getValue(chapter)]
            val read = ReaderRules.markRead(emptySet(), RuleChapter(chapter.id, chapter.ep, chapter.group),
                chapter.id in repeated, name = chapter.name)
            HistoryRecord(
                details.id, details.title, details.cover, point.importTime, details.sourceKey,
                details.subtitle.orEmpty(), chapter.ep, point.number("page")!!, chapter.group,
                read, point.number("total")?.takeIf { it > 0 }, chapter.id, chapter.name,
            )
        }
        if (store.current().privateReading) {
            if (!replace) return@withContext null
            val read = readerMergeRead(old?.readEpisodes.orEmpty().toList(), rows.flatMap { it.readEpisodes })
            return@withContext rows.first().copy(readEpisodes = read.toSet())
        }
        history.mergePositions(rows, replace)
        val rest = marks.filterNot { it in resolved }
        store.consumeBookmarks(pending, rest.pendingJson())
        history.find(details.id, details.sourceKey).takeIf { replace }
    }
}

/** Only keep identities between a successful merge and one conditional PUT. */
class PortableReplacement internal constructor(
    internal val tag: String, plan: PortablePreview, private val excluded: Set<String>,
) {
    private val inventory = requireNotNull(syncInventory(
        plan.data.toString(), plan.mapped.mapValues { it.value.name }, plan.scope.toList(),
    ))

    // Room cannot queue a second job for an already queued book. Verify
    // the actual export, even when the source looked complete in preview.
    internal fun checkExport(data: JsonObject, settings: AppSettings, scope: Set<String> = emptySet()) {
        if (excluded != settings.customSyncExcludedKeys ||
            !syncCovers(inventory, data.toString(), scope.toList())
        ) throw BackupProblem("同步范围已变化或书库未完整合并，已保留远端文件。请核对后重新下载")
    }
}
