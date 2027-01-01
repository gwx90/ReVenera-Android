package com.github.gwx90.revenera.core.storage

import com.github.gwx90.revenera.core.database.entity.HistoryEntity
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.datastore.AppSettings
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okio.ByteString.Companion.encodeUtf8

internal const val PORTABLE = "revenera.portable"
internal const val LOCAL = "@local"
internal fun identity(first: String, second: String): String =
    ("${first.toByteArray().size}:$first$second").encodeUtf8().sha256().hex()

internal fun JsonObject.rows(key: String): List<JsonObject> = this[key]?.jsonArray?.map { it.jsonObject }.orEmpty()
internal fun JsonObject.str(key: String): String = this[key]?.jsonPrimitive?.also { require(it.isString) }?.content.orEmpty()
internal fun JsonObject.number(key: String): Int? = this[key]?.jsonPrimitive?.also { require(!it.isString) }?.int
private fun JsonObject.only(vararg fields: String) = require(fields.toSet().containsAll(keys))
private val digest = Regex("[a-f0-9]{64}")
private fun localName(id: String) = require(id.toByteArray().size <= 1024 && safeName(id) == id && '/' !in id && ':' !in id)

private fun JsonObject.validateBook() {
    only("key", "id", "title", "subtitle", "tags", "details")
    for (key in listOf("key", "id", "title", "subtitle")) {
        val value = str(key)
        require(value.toByteArray().size <= 8192 && (key == "subtitle" || value.isNotBlank()) && '\u0000' !in value)
    }
    require(str("key") != SourceKeys.LOCAL)
    if (str("key") == LOCAL) localName(str("id"))
    this["tags"]?.jsonArray?.let { list ->
        require(list.size <= 256 && list.all { it.jsonPrimitive.isString && it.jsonPrimitive.content.toByteArray().size <= 1024 })
    }
}

internal fun JsonObject.validatePortable() {
    if (str("format") != PORTABLE || number("version") != 1) throw BackupProblem("不支持的跨平台书库版本")
    only("format", "version", "host", "folders", "favorites", "downloads", "pictures", "order", "insert")
    require(str("order") in listOf("", "first", "last", "keep") && str("insert") in listOf("", "first", "last"))
    val folders = get("folders")?.jsonArray.orEmpty().map {
        require(it.jsonPrimitive.isString)
        it.jsonPrimitive.content.also { name ->
            require(name.isNotBlank() && name.length <= 128 && name == name.trim() && !name.any(Char::isISOControl))
        }
    }
    val names = folders.toSet()
    require(names.size == folders.size && names.size <= 4096)
    require(rows("favorites").size <= 100000 && rows("downloads").size <= 65536)
    val seen = mutableSetOf<Triple<String, String, String>>()
    for (row in rows("favorites")) {
        row.only("folder", "book", "updated", "latest")
        val book = row.getValue("book").jsonObject
        book.validateBook()
        require(row.str("folder") in names && seen.add(Triple(row.str("folder"), book.str("key"), book.str("id"))))
    }
    for (row in rows("downloads")) {
        row.only("book", "chapter", "position")
        val book = row.getValue("book").jsonObject
        book.validateBook()
        val chapter = row.getValue("chapter").jsonObject
        chapter.only("group", "id", "title")
        require(book.str("key") != LOCAL && row.number("position") in 0..65535)
        require("id" in chapter && "title" in chapter && chapter.keys.all { chapter.str(it).toByteArray().size <= 8192 })
    }
    val host = getValue("host").jsonObject
    host.only("online", "local", "preferences", "pictures")
    host["preferences"]?.jsonObject?.let {
        it.only("mode", "start", "theme")
        require(it.str("theme") in listOf("", "system", "dark", "light"))
        require(it.str("mode") in modeKeys && it.str("start") in startKeys)
    }
    for (kind in listOf("online", "local", "pictures")) {
        val rows = host.rows(kind)
        require(rows.size <= if (kind == "online") 2048 else 10000)
        for (r in rows) {
            val page = requireNotNull(r.number("page"))
            val total = r.number("total") ?: 0
            require(page > 0 && (total == 0 || total >= page))
            if (kind == "online") {
                r.only("book", "chapter", "page", "total", "android")
                require(r.str("book").matches(digest) && r.str("chapter").matches(digest))
                r["android"]?.jsonObject?.let { a ->
                    a.only("key", "id", "title", "eid", "ep", "group", "read")
                    for (k in listOf("key", "id", "title", "eid", "read")) {
                        require(k in a && '\u0000' !in a.str(k) && a.str(k).toByteArray().size <= if (k == "read") 262144 else 8192)
                    }
                    require(a.str("key").trim() !in listOf("", "local", LOCAL) && a.str("id").isNotBlank())
                    require((a.number("ep") ?: 0) > 0 && (a.number("group") ?: 1) > 0)
                    require(identity(a.str("key"), a.str("id")) == r.str("book") && identity("", a.str("eid")) == r.str("chapter"))
                }
            } else {
                r.only("id", "title", "digest", "group", "chapter", "mode", "page", "pageKey", "total")
                localName(r.str("id"))
                require(r.str("digest").isEmpty() || r.str("digest").matches(digest))
                require(r.str("mode") in modeKeys)
                for (k in listOf("title", "group", "chapter", "pageKey")) require(r.str(k).toByteArray().size <= 8192)
            }
        }
    }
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
    var fallback: Triple<Int, Int, String>? = null
    var duplicates = false
    for ((index, entry) in groups.entries.withIndex()) {
        for ((ep, eid) in entry.value.keys.withIndex()) {
            if (entry.key.isNotEmpty() && identity(entry.key, eid) == chapter) return Triple(index + 1, ep + 1, eid)
            if (identity("", eid) == chapter) {
                if (fallback != null) duplicates = true
                fallback = Triple(index + 1, ep + 1, eid)
            }
        }
    }
    return fallback.takeUnless { duplicates }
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
