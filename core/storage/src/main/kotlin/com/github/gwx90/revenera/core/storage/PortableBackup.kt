package com.github.gwx90.revenera.core.storage

import android.content.Context
import androidx.room.withTransaction
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.database.entity.*
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.datastore.*
import com.github.gwx90.revenera.core.model.SourceKeys
import com.github.gwx90.revenera.core.rustbridge.BackupPlan
import com.github.gwx90.revenera.core.rustbridge.ReaderEntry
import com.github.gwx90.revenera.core.rustbridge.readerHistory
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import okio.ByteString.Companion.toByteString

/** The approved bytes live in memory, never reopen a potentially changed document URI. */
class PortablePreview internal constructor(
    internal val data: JsonObject, internal val revision: String, internal val mapped: Map<String, PortableBooks.Copy>,
    settings: AppSettings, private val remoteTag: String, internal val scope: Set<String>, plan: BackupPlan,
) {
    val unsupportedPictures = plan.unsupportedPictures
    internal val host = data.getValue("host").jsonObject
    internal val rollback = plan.rollback
    val online = plan.online
    val pendingChapters = host.rows("online").count { "android" !in it }
    val local = host.rows("local").count { it.str("id") in mapped }
    val pictures = host.rows("pictures").count { it.str("id") in mapped }
    val favorites = plan.favorites - data.rows("favorites").count {
        val book = it.getValue("book").jsonObject
        book.str("key") == LOCAL && book.str("id") !in mapped
    }
    val downloads = plan.downloads
    val unmatched = plan.local - local + plan.favorites - favorites + host.rows("pictures").size - pictures
    val skippedSettings = settings.skippedPreferences(data)
    val skipped = plan.skipped + unmatched + skippedSettings
    private val excluded = settings.customSyncExcludedKeys

    // An incomplete local copy must not authorize replacing a richer remote one.
    internal fun replacement() = if (skipped == 0 && remoteTag.isNotEmpty())
        PortableReplacement(remoteTag, this, excluded) else null
}

internal class PortableBackup(
    private val context: Context, private val db: ReVeneraDatabase, private val settings: AppSettingsStore,
) {
    private val local = db.localComicDao()
    private val favorites = db.favoriteDao()
    private val history = db.historyDao()
    private val pictures = db.imageFavoriteDao()
    private val tasks = db.downloadTaskDao()

    // Do not hash covers, saved URLs, cookies or sources. Every field we replace
    // and every existing identity we merge against participates in the check.
    private suspend fun revision(): String {
        val value = MessageDigest.getInstance("SHA-256")
        fun append(text: String?) {
            val bytes = text?.toByteArray()
            value.update((bytes?.size ?: -1).toString().toByteArray())
            value.update(':'.code.toByte())
            if (bytes != null) value.update(bytes)
        }
        val sql = db.openHelper.writableDatabase
        for (query in listOf(
            "SELECT comic_id,source_key,updated_at,ep,page,chapter_group,read_episodes,max_page,eid,group_name FROM history ORDER BY source_key,comic_id",
            "SELECT * FROM chapter_progress ORDER BY source_key,comic_id,chapter_key",
            "SELECT * FROM favorite_folders ORDER BY folder_name",
            "SELECT folder_name,source_key,comic_id,display_order FROM favorite_items ORDER BY folder_name,source_key,comic_id",
            "SELECT source_key,comic_id,directory FROM local_comics ORDER BY source_key,comic_id",
            "SELECT task_id,source_key,comic_id,requested_chapters_json FROM download_tasks ORDER BY task_id",
            "SELECT comic_id,source_key,eid,ep,page,is_auto_favorite FROM image_favorite_items ORDER BY source_key,comic_id,eid,ep,page",
        )) {
            append(query)
            sql.query(query).use { c ->
                while (c.moveToNext()) {
                    for (i in 0 until c.columnCount) {
                        append(c.getString(i))
                    }
                }
            }
        }
        val current = settings.current()
        append(current.disableSyncFields)
        append(settings.portableExclusions.first().sorted().joinToString(","))
        append(current.portableSettings().toString())
        append(current.comicSpecificSettings.toString())
        append(settings.pendingBookmarks())
        append(settings.portablePlans())
        return value.digest().toByteString().hex()
    }

    suspend fun inspect(input: InputStream, work: File, remoteTag: String = ""): PortablePreview {
        val job = currentCoroutineContext().job
        val file = work.resolve("exchange.json")
        file.outputStream().use { input.transfer(it, TEXT_LIMIT, checkActive = job::ensureActive) }
        val scope = settings.portableExclusions.first()
        val plan = planPortable(file.backupText(), scope)
        val data = Json.parseToJsonElement(plan.content).jsonObject
        val stamp = db.withTransaction { revision() }
        val books = PortableBooks(context, local.bySource(SourceKeys.LOCAL), job)
        val map = books.matches(data, plan.fileHints)
        if (scope != settings.portableExclusions.first()) throw BackupProblem("传输范围已变化，请重新预览")
        return PortablePreview(data, stamp, map, settings.current(), remoteTag, scope, plan)
    }

    suspend fun content(replacement: PortableReplacement? = null): String {
        val job = currentCoroutineContext().job
        val books = PortableBooks(context, local.bySource(SourceKeys.LOCAL), job)
        val stamp = db.withTransaction { revision() }
        val scope = settings.portableExclusions.first()
        val prefs = settings.current()
        val global = prefs.portableSettings()
        val pending = settings.pendingBookmarks()
        val unresolved = pending.bookmarks().groupBy { it.str("book") }
        val online = mutableListOf<JsonObject>()
        val entries = mutableListOf<ReaderEntry>()
        val byBook = mutableMapOf<String, HistoryEntity>()
        fun append(row: HistoryEntity, current: Boolean) {
            val point = row.portableRow()
            val key = point.str("book")
            if (current) {
                byBook[key] = row
                // Merely opening details can create a placeholder row. It is
                // not a new chapter in addition to the unresolved positions.
                if (unresolved[key]?.first()?.isPendingFor(row.toModel()) == true &&
                    row.eid == null && row.ep == 1 && row.page == 1) return
            }
            entries.add(point.entry(row.updatedAt))
            online.add(point)
        }
        val localRows = linkedMapOf<String, JsonObject>()
        if ("history" !in scope) for (row in history.observeAll().first()) {
            job.ensureActive()
            if (row.sourceKey == SourceKeys.LOCAL) {
                val copy = books.byId(row.comicId) ?: continue
                val layer = prefs.comicSpecificSettings[settings.comicSettingsKey(row.comicId, row.sourceKey)]
                val mode = if (layer?.get(AppSettingsStore.ENABLED)?.jsonPrimitive?.booleanOrNull == true &&
                    AppSettingsKeys.COMIC_SPECIFIC_SETTINGS !in prefs.customSyncExcludedKeys &&
                    AppSettingsKeys.READER_MODE !in prefs.customSyncExcludedKeys
                ) modeName(layer[AppSettingsKeys.READER_MODE]?.jsonPrimitive?.content.orEmpty()) else null
                localRows[copy.name] = copy.mark(row, mode)
            } else {
                append(row, current = true)
            }
        }
        if ("history" !in scope) {
            for (chapter in history.onlineChapters()) {
                job.ensureActive()
                val book = byBook[identity(chapter.sourceKey, chapter.comicId)]
                    ?: throw BackupProblem("导出期间书库有变化，请重试")
                // The parent owns both the read set and the resume position.
                // Clock skew in an older import cannot promote its siblings.
                append(chapter.withBook(book).copy(
                    readEpisodes = "", updatedAt = minOf(chapter.updatedAt, book.updatedAt),
                ), current = false)
            }
            val unique = readerHistory(entries, 0, false, emptyList())
            if (unique.positions.size != entries.size) {
                throw BackupProblem("旧记录缺少可区分的分卷或章节编号，请先打开对应章节再导出")
            }
            for ((key, points) in unresolved) {
                val saved = byBook[key]
                for ((index, point) in points.withIndex()) {
                    val order = if (index == 0 && saved != null && point.isPendingFor(saved.toModel())) {
                        maxOf(point.importTime, saved.updatedAt + 1)
                    } else point.importTime
                    entries.add(point.entry(order))
                    online.add(JsonObject(point - "importedAt" - "baseline"))
                }
            }
        }
        val order = readerHistory(entries, 0, false, emptyList()).positions
        if (order.size > 2048) throw BackupProblem("在线进度超过跨平台书库的 2048 章上限，未导出任何内容")
        val marks = if ("pictures" in scope) emptyList() else pictures.allItems()
            .filter { it.sourceKey == SourceKeys.LOCAL && !it.isAutoFavorite }
            .groupBy { it.comicId }.flatMap { (id, rows) -> books.byId(id)?.pictureMarks(rows).orEmpty() }
        val saved = buildJsonArray {
            if ("favorites" in scope) return@buildJsonArray
            for (f in favorites.observeAllItems().first()) {
                val book = if (f.sourceKey == SourceKeys.LOCAL) {
                    val copy = books.byId(f.comicId) ?: continue
                    portableBook(LOCAL, copy.name, f.name, f.author)
                } else portableBook(f.sourceKey, f.comicId, f.name, f.author)
                addJsonObject {
                    put("folder", f.folderName)
                    put("book", JsonObject(book + ("tags" to Json.parseToJsonElement(f.tagsJson))))
                    put("updated", f.hasNewUpdate)
                    put("latest", f.lastUpdateTime.orEmpty())
                }
            }
        }
        val savedPlans = settings.portablePlans().asPlans()
        val plans = if ("downloads" in scope) emptyList() else tasks.observeAll().first().flatMap { it.transfers(savedPlans.rows(it.taskId)) }
        val folders = favorites.observeFolders().first()
        val data = buildJsonObject {
            put("format", PORTABLE)
            put("version", 1)
            putJsonObject("host") {
                put("local", JsonArray(localRows.values.toList()))
                put("pictures", JsonArray(marks))
                put("online", JsonArray(order.map(online::get)))
                put("preferences", global.getValue("preferences"))
            }
            for (key in listOf("order", "insert")) global[key]?.let { put(key, it) }
            put("favorites", saved)
            put("downloads", JsonArray(plans))
            putJsonArray("folders") { folders.forEach { add(it.folderName) } }
        }
        val result = planPortable(data.toString(), scope)
        replacement?.checkExport(Json.parseToJsonElement(result.content).jsonObject, prefs, scope)
        if (stamp != db.withTransaction { revision() }) throw BackupProblem("导出期间书库有变化，请重试")
        return result.content
    }

    private suspend fun addFavorites(plan: PortablePreview) {
        for (f in plan.data["folders"]?.jsonArray.orEmpty()) favorites.ensureFolderAtomic(f.jsonPrimitive.content)
        val date = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
        for (entry in plan.data.rows("favorites")) {
            val b = entry.getValue("book").jsonObject
            val row = if (b.str("key") == LOCAL) plan.mapped[b.str("id")]?.row ?: continue else null
            favorites.addItemAtomic(FavoriteItemEntity(
                entry.str("folder"), row?.comicId ?: b.str("id"), row?.sourceKey ?: b.str("key"),
                row?.title ?: b.str("title"), row?.subtitle ?: b.str("subtitle"),
                b["tags"]?.toString() ?: "[]", coverPath = row?.cover.orEmpty(), addedTime = date,
                hasNewUpdate = entry["updated"]?.jsonPrimitive?.booleanOrNull == true,
            ))
        }
    }

    private fun String.asPlans() = if (isBlank()) JsonObject(emptyMap()) else Json.parseToJsonElement(this).jsonObject

    private suspend fun addDownloads(plan: PortablePreview, plans: MutableMap<String, JsonElement>): List<String> {
        var order = tasks.maxQueueOrder()
        val ids = mutableListOf<String>()
        val grouped = plan.data.rows("downloads").groupBy {
            val book = it.getValue("book").jsonObject
            book.str("key") to book.str("id")
        }
        for ((identity, rows) in grouped) {
            val (key, id) = identity
            if (tasks.contains(key, id)) continue
            val ordered = rows.sortedBy { it.number("position") }
            val chapters = ordered.map { it.getValue("chapter").jsonObject.str("id") }.distinct()
            val token = UUID.randomUUID().toString()
            tasks.upsert(DownloadTaskEntity(
                token, "IMAGES", id, key, rows.first().getValue("book").jsonObject.str("title"),
                queueOrder = ++order, status = "PAUSED",
                requestedChaptersJson = buildJsonArray { chapters.forEach { add(it) } }.toString(),
            ))
            // Android queues keep only IDs. Until the source supplies a real
            // directory, keep the imported chapter metadata by queue UUID.
            plans[token] = JsonArray(ordered.map { JsonObject(it - "book") })
            ids.add(token)
        }
        return ids
    }

    private suspend fun mergeOnline(
        incoming: List<JsonObject>, before: String, now: Long, job: Job,
    ): String {
        val all = incoming + before.bookmarks()
        val order = readerHistory(all.map { it.entry(0L) }, incoming.size, false, emptyList())
        val pending = mutableListOf<JsonObject>()
        val saved = history.observeAll().first().associateBy { identity(it.sourceKey, it.comicId) }
        for ((book, indices) in order.positions.groupBy { all[it].str("book") }) {
            job.ensureActive()
            val current = saved[book]
            val resolved = indices.mapNotNull { i ->
                val point = all[i]
                val a = point["android"]?.jsonObject ?: return@mapNotNull null
                HistoryEntity(
                    a.str("id"), a.str("key"), a.str("title"), current?.subtitle.orEmpty(), current?.cover.orEmpty(),
                    now - i, a.number("ep")!!, point.number("page")!!, a.number("group"), a.str("read"),
                    point.number("total")?.takeIf { it > 0 }, a.str("eid").ifEmpty { null },
                    a["groupName"]?.jsonPrimitive?.content,
                )
            }
            if (resolved.isNotEmpty()) history.mergePositions(resolved, replaceCurrent = true)
            val baseline = (resolved.firstOrNull() ?: current)?.toModel().positionStamp()
            for (i in indices) {
                val point = all[i]
                if ("android" in point) continue
                if (i >= incoming.size) pending.add(point) else pending.add(buildJsonObject {
                    point.forEach { (key, value) -> put(key, value) }
                    put("importedAt", now - i)
                    put("baseline", if (i == indices.first()) baseline else "")
                })
            }
        }
        return pending.pendingJson()
    }

    /** The journal is private and exists only until both Room and DataStore commit. */
    suspend fun apply(plan: PortablePreview, previous: File, pending: File) {
        val job = currentCoroutineContext().job
        plan.mapped.values.forEach { it.verify(job) }
        val dbRows = portableTables(plan.rollback)
        val pages = plan.host.rows("pictures").groupBy { it.str("id") }.flatMap { (id, rows) ->
            plan.mapped[id]?.restorePictures(rows).orEmpty()
        }
        val overrides = mutableMapOf<String, String>()
        val marks = plan.host.rows("local")
        val now = System.currentTimeMillis()
        val localHistory = marks.mapIndexedNotNull { i, mark ->
            val copy = plan.mapped[mark.str("id")] ?: return@mapIndexedNotNull null
            if (mark.str("mode").isNotEmpty()) {
                overrides[settings.comicSettingsKey(copy.row.comicId, copy.row.sourceKey)] = mark.str("mode")
            }
            copy.history(mark, now - i, history.find(copy.row.comicId, copy.row.sourceKey))
        }
        val oldPrefs = settings.current()
        val before = settings.pendingBookmarks()
        val online = plan.host.rows("online")
        check(previous.mkdirs())
        db.withTransaction {
            if (revision() != plan.revision || plan.scope != settings.portableExclusions.first()) {
                throw BackupProblem("书库或传输范围已变化，请重新预览后导入")
            }
            db.openHelper.writableDatabase.snapshotRows(previous.resolve(NATIVE_DB), dbRows, job::ensureActive)
            addFavorites(plan)
            if (pages.isNotEmpty()) pictures.mergePictures(pages, now)
            history.upsertAll(localHistory)
            val marksJson = if (online.isEmpty()) before else mergeOnline(online, before, now - localHistory.size, job)
            val beforePlans = settings.portablePlans()
            val live = tasks.ids().toSet()
            val plans = beforePlans.asPlans().filterKeys { it in live }.toMutableMap()
            val added = addDownloads(plan, plans)
            val savedPlans = if (added.isEmpty()) beforePlans else JsonObject(plans).toString()
            require(savedPlans.toByteArray().size <= TEXT_LIMIT)
            val undo = buildJsonObject {
                putJsonArray("sections") { plan.rollback.forEach { add(it) } }
                if ("preferences" in plan.rollback) oldPrefs.portableSettings(true).forEach { (key, value) -> put(key, value) }
                put("pending", before)
                put("plans", beforePlans)
                putJsonArray("tasks") { added.forEach { add(it) } }
                putJsonObject("layers") {
                    for (key in overrides.keys) put(key, oldPrefs.comicSpecificSettings[key]?.let(::JsonObject) ?: JsonNull)
                }
            }
            val bytes = undo.toString().toByteArray()
            require(bytes.size <= TEXT_LIMIT && marksJson.toByteArray().size <= TEXT_LIMIT)
            previous.resolve(APP_DATA).outputStream().use { it.write(bytes); it.fd.sync() }
            check(pending.createNewFile())
            val global = JsonObject(plan.data + ("preferences" to (plan.host["preferences"] ?: JsonObject(emptyMap()))))
            settings.applyPortable(marksJson, savedPlans) { current ->
                current.mergePortable(global, overrides)
            }
            job.ensureActive()
        }
        check(pending.delete())
    }
}

// The core describes which sections may change. Only Room knows their tables
// and the parent-before-child order. Download insertions are undone by UUID.
internal fun portableTables(sections: List<String>): Set<String> = buildSet {
    if ("history" in sections) {
        add("history")
        add("chapter_progress")
    }
    if ("favorites" in sections) {
        add("favorite_folders")
        add("favorite_items")
    }
    if ("pictures" in sections) {
        add("image_favorite_comics")
        add("image_favorite_items")
    }
}
