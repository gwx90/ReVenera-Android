package com.github.gwx90.revenera.core.storage

import com.github.gwx90.revenera.core.database.entity.HistoryEntity
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.rustbridge.BackupException
import com.github.gwx90.revenera.core.rustbridge.BackupPlan
import com.github.gwx90.revenera.core.rustbridge.backupPlan
import com.github.gwx90.revenera.core.datastore.AppSettings
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.model.*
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
    put("chapter", identity("", eid.orEmpty()))
    put("page", page)
    put("total", maxPage?.takeIf { it >= page } ?: 0)
    putJsonObject("android") {
        put("key", sourceKey)
        put("id", comicId)
        put("title", title)
        put("eid", eid.orEmpty())
        put("ep", ep)
        chapterGroup?.let { put("group", it) }
        put("read", readEpisodes)
    }
}

// Metadata-only visits change timestamps and may fill in the default group.
// Keep the pending position until a real page or chapter changes.
internal fun HistoryRecord?.positionStamp() = identity(
    "${this?.ep ?: 1}:${this?.page ?: 1}:${if (this?.eid.isNullOrEmpty()) 0 else chapterGroup ?: 0}",
    this?.eid.orEmpty(),
)

internal fun JsonObject.isPendingFor(record: HistoryRecord?): Boolean =
    if ("baseline" in this) str("baseline") == record.positionStamp()
    else record == null || record.updatedAtEpochMs <= getValue("importedAt").jsonPrimitive.long

private fun findPortableChapter(details: ComicDetails, chapter: String): Triple<Int, Int, String>? {
    val groups = when (val chapters = details.chapters) {
        is ComicChapters.Grouped -> chapters.groups
        is ComicChapters.Flat -> mapOf("" to chapters.chapters)
        null -> mapOf("" to mapOf("" to ""))
    }
    val directory = groups.flatMap { (group, entries) -> entries.keys.map { group to it } }
    var offset = ReaderRules.portableChapter(directory, chapter) ?: return null
    groups.values.forEachIndexed { index, entries ->
        if (offset < entries.size) return Triple(index + 1, offset + 1, entries.keys.elementAt(offset))
        offset -= entries.size
    }
    return null
}

// A foreign digest has no ordinal. Only resolve against the full directory.
// A direct reader launch must not turn an unresolved position into page one.
suspend fun resolvePortableProgress(
    store: AppSettingsStore, history: HistoryRepository, details: ComicDetails, direct: Boolean = false,
): HistoryRecord? {
    val pending = store.pendingBookmarks()
    if (pending.isEmpty()) return null
    return withContext(Dispatchers.Default) {
        val key = identity(details.sourceKey, details.id)
        val marks = Json.parseToJsonElement(pending).jsonArray.map { it.jsonObject }
        val point = marks.firstOrNull { it.str("book") == key } ?: return@withContext null
        val old = history.find(details.id, details.sourceKey)
        val restored = if (point.isPendingFor(old)) {
            val match = findPortableChapter(details, point.str("chapter"))
            if (match == null) {
                if (direct) throw BackupProblem("无法确认原章节，请从详情页手动选章")
                return@withContext null
            }
            val (group, ep, eid) = match
            HistoryRecord(
                details.id, details.title, details.cover, System.currentTimeMillis(), details.sourceKey,
                details.subtitle.orEmpty(), ep, point.number("page")!!, group.takeIf { details.chapters is ComicChapters.Grouped },
                old?.readEpisodes.orEmpty(), point.number("total")?.takeIf { it > 0 }, eid.ifEmpty { null },
            ).also { history.recordVisit(it) }
        } else null
        val rest = marks.filterNot { it.str("book") == key }
        store.consumeBookmarks(pending, if (rest.isEmpty()) "" else JsonArray(rest).toString())
        restored
    }
}

/** Only keep identities between a successful merge and one conditional PUT. */
class PortableReplacement internal constructor(
    internal val tag: String, plan: PortablePreview, private val excluded: Set<String>,
) {
    private val copies = plan.mapped.mapValues { it.value.name }
    private val marks = plan.host.rows("local").associate { copies.getValue(it.str("id")) to it.str("digest") }
    private val online = plan.host.rows("online").map { it.str("book") }.toSet()
    private val downloads = plan.data.rows("downloads").map { it.downloadKey() }.toSet()
    private val favorites = plan.data.rows("favorites").map { it.favoriteKey(copies) }.toSet()
    private val folders = plan.data["folders"]?.jsonArray.orEmpty().toSet()
    private val fields = plan.host["preferences"]?.jsonObject.orEmpty().filterValues { it.jsonPrimitive.content.isNotEmpty() }.keys

    // Room cannot queue a second job for an already queued book. Verify
    // the actual export, even when the source looked complete in preview.
    internal fun checkExport(data: JsonObject, settings: AppSettings) {
        val host = data.getValue("host").jsonObject
        val present = host.rows("local").associate { it.str("id") to it.str("digest") }
        if (excluded != settings.customSyncExcludedKeys ||
            !host["preferences"]?.jsonObject.orEmpty().keys.containsAll(fields) ||
            !data["folders"]?.jsonArray.orEmpty().toSet().containsAll(folders) ||
            marks.any { (name, hash) -> name !in present || hash.isNotEmpty() && present[name] != hash } ||
            !host.rows("online").map { it.str("book") }.toSet().containsAll(online) ||
            !data.rows("favorites").map { it.favoriteKey(emptyMap()) }.toSet().containsAll(favorites) ||
            !data.rows("downloads").map { it.downloadKey() }.toSet().containsAll(downloads)
        ) throw BackupProblem("同步范围已变化或书库未完整合并，已保留远端文件。请核对后重新下载")
    }

    private fun JsonObject.favoriteKey(names: Map<String, String>): Triple<String, String, String> {
        val book = getValue("book").jsonObject
        val id = book.str("id")
        return Triple(str("folder"), book.str("key"), if (book.str("key") == LOCAL) names[id] ?: id else id)
    }

    private fun JsonObject.downloadKey(): List<String> {
        val book = getValue("book").jsonObject
        val chapter = getValue("chapter").jsonObject
        return listOf(book.str("key"), book.str("id"), chapter.str("group"), chapter.str("id"))
    }
}
