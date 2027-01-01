package com.github.gwx90.revenera.core.storage

import android.content.Context
import androidx.room.withTransaction
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.database.entity.*
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.datastore.*
import com.github.gwx90.revenera.core.model.SourceKeys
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
    settings: AppSettings, private val remoteTag: String,
) {
    internal val host = data.getValue("host").jsonObject
    val online = host.rows("online").map { it.str("book") }.distinct().size
    val local = host.rows("local").mapNotNull { mapped[it.str("id")]?.row?.comicId }.distinct().size
    val favorites = data.rows("favorites").count {
        val book = it.getValue("book").jsonObject
        book.str("key") != LOCAL || book.str("id") in mapped
    }
    val downloads = data.rows("downloads").size
    val skipped = host.rows("local").size - local + data.rows("favorites").size - favorites +
        host.rows("pictures").size + data.rows("pictures").size +
        (host.rows("online").size - online) + settings.skippedPreferences(data)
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
            "SELECT comic_id,source_key,updated_at,ep,page,chapter_group,read_episodes,max_page,eid FROM history ORDER BY source_key,comic_id",
            "SELECT * FROM favorite_folders ORDER BY folder_name",
            "SELECT folder_name,source_key,comic_id,display_order FROM favorite_items ORDER BY folder_name,source_key,comic_id",
            "SELECT source_key,comic_id,directory FROM local_comics ORDER BY source_key,comic_id",
            "SELECT task_id,source_key,comic_id FROM download_tasks ORDER BY task_id",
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
        val data = file.backupObject()
        data.validatePortable()
        val marks = data.getValue("host").jsonObject.rows("local").associateBy { it.str("id") }
        val localIds = data.rows("favorites").map { it.getValue("book").jsonObject }
            .filter { it.str("key") == LOCAL }.map { it.str("id") }
        val stamp = db.withTransaction { revision() }
        val books = PortableBooks(context, local.bySource(SourceKeys.LOCAL), job)
        val map = (marks.keys + localIds).mapNotNull { name ->
            books.match(name, marks[name]?.str("digest").orEmpty())?.let { name to it }
        }.toMap()
        return PortablePreview(data, stamp, map, settings.current(), remoteTag)
    }

    suspend fun content(replacement: PortableReplacement? = null): String {
        val job = currentCoroutineContext().job
        val books = PortableBooks(context, local.bySource(SourceKeys.LOCAL), job)
        val stamp = db.withTransaction { revision() }
        val prefs = settings.current()
        val global = prefs.portableSettings()
        val pending = settings.pendingBookmarks()
        val unresolved = if (pending.isEmpty()) emptyMap() else Json.parseToJsonElement(pending).jsonArray
            .map { it.jsonObject }.associateBy { it.str("book") }
        val online = linkedMapOf<String, JsonObject>()
        val localRows = linkedMapOf<String, JsonObject>()
        for (row in history.observeAll().first()) {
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
                val key = identity(row.sourceKey, row.comicId)
                if (unresolved[key]?.isPendingFor(row.toModel()) != true) online[key] = row.portableRow()
            }
        }
        for ((key, point) in unresolved) {
            online.putIfAbsent(key, JsonObject(point - "importedAt" - "baseline"))
        }
        val saved = buildJsonArray {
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
        val plans = tasks.observeAll().first().flatMap { it.transfers(savedPlans.rows(it.taskId)) }
        val folders = favorites.observeFolders().first()
        val data = buildJsonObject {
            put("format", PORTABLE)
            put("version", 1)
            putJsonObject("host") {
                put("local", JsonArray(localRows.values.toList()))
                put("online", JsonArray(online.values.toList()))
                put("preferences", global.getValue("preferences"))
            }
            for (key in listOf("order", "insert")) global[key]?.let { put(key, it) }
            put("favorites", saved)
            put("downloads", JsonArray(plans))
            putJsonArray("folders") { folders.forEach { add(it.folderName) } }
        }
        data.validatePortable()
        replacement?.checkExport(data, prefs)
        if (stamp != db.withTransaction { revision() }) throw BackupProblem("导出期间书库有变化，请重试")
        return data.toString().also { require(it.toByteArray().size <= TEXT_LIMIT) }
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

    /** The journal is private and exists only until both Room and DataStore commit. */
    suspend fun apply(plan: PortablePreview, previous: File, pending: File) {
        val job = currentCoroutineContext().job
        val dbRows = setOf("history", "favorite_folders", "favorite_items")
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
        val foreign = if (before.isBlank()) linkedMapOf() else Json.parseToJsonElement(before).jsonArray
            .map { it.jsonObject }.associateByTo(linkedMapOf()) { it.str("book") }
        val online = plan.host.rows("online").distinctBy { it.str("book") }
        check(previous.mkdirs())
        db.withTransaction {
            if (revision() != plan.revision) throw BackupProblem("书库已变化，请重新预览后导入")
            db.openHelper.writableDatabase.snapshotRows(previous.resolve(NATIVE_DB), dbRows, job::ensureActive)
            addFavorites(plan)
            history.upsertAll(localHistory)
            val baselines = if (online.none { "android" !in it }) emptyMap() else
                history.observeAll().first().associate { identity(it.sourceKey, it.comicId) to it.toModel().positionStamp() }
            for ((index, point) in online.withIndex()) {
                job.ensureActive()
                val a = point["android"]?.jsonObject
                if (a == null) {
                    val key = point.str("book")
                    foreign[key] = JsonObject(point + ("baseline" to JsonPrimitive(baselines[key] ?: null.positionStamp())))
                } else {
                    val old = history.find(a.str("id"), a.str("key"))
                    history.upsert(HistoryEntity(
                        a.str("id"), a.str("key"), a.str("title"), old?.subtitle.orEmpty(), old?.cover.orEmpty(),
                        now - index, a.number("ep")!!, point.number("page")!!, a.number("group"), a.str("read"),
                        point.number("total")?.takeIf { it > 0 }, a.str("eid").ifEmpty { null },
                    ))
                    foreign.remove(point.str("book"))
                }
            }
            val beforePlans = settings.portablePlans()
            val live = tasks.ids().toSet()
            val plans = beforePlans.asPlans().filterKeys { it in live }.toMutableMap()
            val added = addDownloads(plan, plans)
            val savedPlans = if (plans.isEmpty()) "" else JsonObject(plans).toString()
            require(savedPlans.toByteArray().size <= TEXT_LIMIT)
            val undo = buildJsonObject {
                oldPrefs.portableSettings(true).forEach { (key, value) -> put(key, value) }
                put("pending", before)
                put("plans", beforePlans)
                putJsonArray("tasks") { added.forEach { add(it) } }
                putJsonObject("layers") {
                    for (key in overrides.keys) put(key, oldPrefs.comicSpecificSettings[key]?.let(::JsonObject) ?: JsonNull)
                }
            }
            val bytes = undo.toString().toByteArray()
            require(bytes.size <= TEXT_LIMIT && foreign.size <= 2048)
            previous.resolve(APP_DATA).outputStream().use { it.write(bytes); it.fd.sync() }
            check(pending.createNewFile())
            val global = JsonObject(plan.data + ("preferences" to (plan.host["preferences"] ?: JsonObject(emptyMap()))))
            val marksJson = if (foreign.isEmpty()) "" else JsonArray(foreign.values.toList()).toString()
            settings.applyPortable(marksJson, savedPlans) { current ->
                current.mergePortable(global, overrides)
            }
            job.ensureActive()
        }
        check(pending.delete())
    }
}
