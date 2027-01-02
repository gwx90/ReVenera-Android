package com.github.gwx90.revenera.core.storage

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.github.gwx90.revenera.core.rustbridge.legacyPosition
import java.io.File
import kotlinx.serialization.json.*

private fun Cursor.field(vararg names: String): String? {
    for (name in names) {
        val index = getColumnIndex(name)
        if (index >= 0 && !isNull(index)) return getString(index)
    }
    return null
}

private fun Cursor.number(vararg names: String) = field(*names)?.toLong()

private fun Cursor.sourceNumber(pica: Boolean): Int {
    val raw = number("type") ?: if (pica) return 0 else error("备份缺少漫画源")
    // Some SQLite exports store the unsigned form of the same 32-bit Dart value.
    require(raw in Int.MIN_VALUE.toLong()..0xffffffffL)
    return raw.toInt()
}

internal fun Cursor.legacyMark(pica: Boolean) = requireNotNull(legacyPosition(
    number("ep"), number("page"), number("chapter_group", "chapterGroup"),
    field("readEpisode", "read_episodes", "readEpisodes"), number("max_page", "maxPage"), field("eid"), pica,
)) { "备份中的章节或页码超出范围" }

private fun Cursor.tags(column: String): String {
    val text = field(column)?.trim().orEmpty()
    if (text.startsWith('[')) return Json.parseToJsonElement(text).jsonArray.toString()
    return JsonArray(text.split(',').filter { it.isNotEmpty() }.map(::JsonPrimitive)).toString()
}

private fun sourceKey(key: String) = if (key == "htmanga") "wnacg" else key

private fun JsonObject.value(vararg names: String) =
    names.firstNotNullOfOrNull { (get(it) as? JsonPrimitive)?.contentOrNull }

/** Convert the three legacy SQLite files to the exact same projections consumed by native restore. */
internal class LegacyBackup(
    private val keys: LegacySourceKeys,
    private val pica: Boolean,
    private val library: SupportSQLiteDatabase,
    private val check: () -> Unit,
) {
    // A title-only row can refresh metadata, but only the exact same source
    // and book may supply its position. A real (1, 1) is an explicit reset.
    private fun priorPosition(id: String, source: String) = library.query(
        "SELECT ep,page,chapter_group,read_episodes,max_page,eid,group_name FROM history WHERE comic_id=? AND source_key=?",
        arrayOf(id, source),
    ).use { if (it.moveToFirst()) it.legacyMark(false) to it.field("group_name") else null }

    private fun SQLiteDatabase.keepChapters(id: String, source: String) {
        val columns = backupTables.getValue("chapter_progress")
        library.query("SELECT $columns FROM chapter_progress WHERE comic_id=? AND source_key=?", arrayOf(id, source))
            .copyRows(check) { insertOrThrow("chapter_progress", null, it) }
    }

    fun convert(dir: File) = stageRows(dir.resolve(NATIVE_DB)) {
        val target = this
        fun read(file: String, consume: (SQLiteDatabase) -> Unit) {
            dir.resolve(file).takeIf { it.isFile }?.readOnlyDb()?.use(consume)
        }
        read("history.db") { db ->
            val tables = db.tables()
            require("history" in tables || "image_favorites" in tables)
            if ("history" in tables) {
                createTable("history")
                createTable("chapter_progress")
                db.rawQuery("SELECT * FROM history", null).eachRow(check) {
                    val id = requireNotNull(field("id", "target")?.takeIf { it.isNotBlank() })
                    val source = keys.resolve(sourceNumber(pica), pica, true)
                    val point = legacyMark(pica)
                    val prior = if (point.metadataOnly) priorPosition(id, source) else null
                    if (prior != null) target.keepChapters(id, source)
                    val mark = prior?.first ?: point
                    row("history", id, source, field("title", "name").orEmpty(), field("subtitle", "sub_title").orEmpty(),
                        field("cover", "cover_path").orEmpty(), number("time") ?: 0,
                        mark.ep, mark.page, mark.group, mark.read, mark.total, mark.eid, prior?.second)
                }
            }
            if ("image_favorites" in tables) {
                createTable("image_favorite_comics")
                createTable("image_favorite_items")
                val seen = HashSet<Pair<String, String>>()
                db.rawQuery("SELECT * FROM image_favorites", null).eachRow(check) {
                    val raw = requireNotNull(field("id"))
                    val source = sourceKey(field("source_key") ?: raw.substringBefore('-', "picacg"))
                    val id = if (field("source_key") == null) raw.substringAfter('-') else raw
                    if (seen.add(source to id)) {
                        row("image_favorite_comics", id, source, field("title").orEmpty(),
                            field("sub_title", "subtitle").orEmpty(), field("author").orEmpty(),
                            tags("tags"), tags("translated_tags"), number("time") ?: 0, number("max_page") ?: 0,
                            field("other")?.takeIf { it.isNotBlank() } ?: "{}")
                    }
                    if (getColumnIndex("image_favorites_ep") == -1) {
                        val ep = maxOf(1, number("ep") ?: 1)
                        row("image_favorite_items", id, source, field("eid") ?: ep.toString(), ep, "", 0,
                            maxOf(1, number("page") ?: 1), field("image_key").orEmpty(), 0)
                    } else {
                        val episodes = Json.parseToJsonElement(field("image_favorites_ep") ?: "[]").jsonArray
                        for (entry in episodes) target.images(id, source, entry.jsonObject)
                    }
                }
            }
        }
        read("local_favorite.db") { db -> target.favorites(db) }
        read("cookie.db") { db ->
            createTable("cookies")
            db.rawQuery("SELECT * FROM cookies", null).eachRow(check) {
                row("cookies", requireNotNull(field("name")), field("value").orEmpty(), requireNotNull(field("domain")),
                    field("path")?.ifBlank { "/" } ?: "/", number("expires"), number("secure") ?: 0,
                    number("httpOnly") ?: number("http_only") ?: 0)
            }
        }
    }

    private fun SQLiteDatabase.images(id: String, source: String, episode: JsonObject) {
        val ep = maxOf(1, episode.value("ep")?.toInt() ?: 1)
        val images = episode["images"] ?: episode["imageFavorites"] ?: episode["image_favorites"]
        for (element in requireNotNull(images) { "图收缺少图片明细" }.jsonArray) {
            check()
            val image = element.jsonObject
            val auto = image.value("isAutoFavorite", "is_auto_favorite")
            row("image_favorite_items", id, source, image.value("eid") ?: episode.value("eid") ?: ep.toString(),
                ep, episode.value("epName", "ep_name", "name").orEmpty(),
                episode.value("maxPage", "max_page")?.toInt() ?: 0, requireNotNull(image.value("page")).toInt(),
                image.value("imageKey", "image_key").orEmpty(), if (auto == "true" || auto == "1") 1 else 0)
        }
    }

    private fun SQLiteDatabase.favorites(db: SQLiteDatabase) {
        val tables = db.tables()
        val order = linkedMapOf<String, Long>()
        val links = mutableMapOf<String, Pair<String?, String?>>()
        if ("folder_order" in tables) db.rawQuery("SELECT * FROM folder_order", null).eachRow(check) {
            order[requireNotNull(field("folder_name", "name"))] = number("order_value") ?: 0
        }
        if ("folder_sync" in tables) db.rawQuery("SELECT * FROM folder_sync", null).eachRow(check) {
            val sync = field("sync_data")?.let { Json.parseToJsonElement(it).jsonObject }
            val key = field("source_key", "key") ?: sync?.value("key")
            links[requireNotNull(field("folder_name", "name"))] =
                key?.let(::sourceKey) to (field("source_folder") ?: sync?.value("folderId"))
        }
        createTable("favorite_folders")
        createTable("favorite_items")
        for (name in tables) {
            if (name.startsWith("sqlite_") || name in setOf("android_metadata", "folder_order", "folder_sync")) continue
            val link = links[name]
            row("favorite_folders", name, order[name] ?: 0, link?.first, link?.second)
            val quoted = name.replace("\"", "\"\"")
            db.rawQuery("SELECT * FROM \"$quoted\"", null).eachRow(check) {
                val source = keys.resolve(sourceNumber(pica), pica, false)
                row("favorite_items", name, requireNotNull(field("id", "target")), source,
                    field("name", "title").orEmpty(), field("author").orEmpty(), tags("tags"), tags("translated_tags"),
                    field("cover_path", "cover").orEmpty(), field("time").orEmpty(), number("display_order") ?: 0,
                    field("last_update_time"), number("has_new_update") ?: 0, number("last_check_time"), number("last_remote_update"))
            }
        }
    }
}
