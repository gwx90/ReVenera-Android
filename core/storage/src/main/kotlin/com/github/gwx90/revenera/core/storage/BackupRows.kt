package com.github.gwx90.revenera.core.storage

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.github.gwx90.revenera.core.database.dao.newMembershipRevision
import com.github.gwx90.revenera.core.database.entity.HistoryEntity
import java.io.File

// Explicit projection prevents future private tables and columns from silently joining backups.
internal val backupTables = linkedMapOf(
    "history" to "comic_id,source_key,title,subtitle,cover,updated_at,ep,page,chapter_group,read_episodes,max_page,eid,group_name",
    "chapter_progress" to "comic_id,source_key,chapter_key,updated_at,ep,page,chapter_group,max_page,eid,group_name",
    "image_favorite_comics" to "comic_id,source_key,title,subtitle,author,tags_json,translated_tags_json,updated_at,max_page,other_json",
    "image_favorite_items" to "comic_id,source_key,eid,ep,ep_name,ep_max_page,page,image_key,is_auto_favorite",
    "favorite_folders" to "folder_name,order_value,sync_source_key,sync_source_folder",
    "favorite_items" to "folder_name,comic_id,source_key,name,author,tags_json,translated_tags_json,cover_path,added_time,display_order,last_update_time,has_new_update,last_check_time,last_remote_update",
    "cookies" to "name,value,domain,path,expires,secure,http_only",
)

internal fun File.readOnlyDb(): SQLiteDatabase = SQLiteDatabase.openDatabase(
    path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
)

internal fun SQLiteDatabase.tables(): Set<String> =
    rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { cursor ->
        buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
    }

private fun ContentValues.checkWidth() {
    var bytes = 128
    for ((_, value) in valueSet()) {
        bytes += if (value is String) value.toByteArray().size else 8
        require(bytes < 1024 * 1024) { "一条备份记录超过 1 MiB" }
    }
}

internal fun Cursor.eachRow(check: () -> Unit, consume: Cursor.() -> Unit) = use {
    while (moveToNext()) {
        check()
        consume()
    }
}

internal fun Cursor.copyRows(check: () -> Unit, nativeHistory: Boolean = false, insert: (ContentValues) -> Unit) {
    val names = columnNames
    eachRow(check) {
        val row = ContentValues(names.size)
        names.forEachIndexed { i, name ->
            when (getType(i)) {
                Cursor.FIELD_TYPE_NULL -> row.putNull(name)
                Cursor.FIELD_TYPE_INTEGER -> row.put(name, getLong(i))
                Cursor.FIELD_TYPE_STRING -> row.put(name, getString(i))
                else -> error("备份字段类型不符")
            }
        }
        row.checkWidth()
        if (nativeHistory) {
            // A native v1 row already has one-based ordinals. Reject a malformed
            // external file before SQLite can narrow a 64-bit value in Room.
            val mark = legacyMark(false)
            require(mark.ep.toLong() == row.getAsLong("ep") && mark.page.toLong() == row.getAsLong("page"))
            val name = row.getAsString("group_name")
            require(name == null || mark.group != null)
            if (row.containsKey("chapter_key")) {
                require(row.getAsString("chapter_key") == HistoryEntity.chapterKey(mark.ep, mark.group, mark.eid, name)) {
                    "备份中的分卷与章节编号不符"
                }
            }
        }
        insert(row)
    }
}

internal fun stageRows(file: File, write: SQLiteDatabase.() -> Unit) {
    SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
        db.beginTransaction()
        try {
            db.write()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }
    require(file.length() <= MEMBER_LIMIT) { "备份数据库超过 256 MiB" }
}

internal fun SQLiteDatabase.createTable(table: String) {
    execSQL("CREATE TABLE $table (${backupTables.getValue(table)})")
}

internal fun SQLiteDatabase.row(table: String, vararg values: Any?) {
    val columns = backupTables.getValue(table).split(',')
    require(columns.size == values.size)
    val row = ContentValues(values.size)
    columns.forEachIndexed { i, name ->
        when (val v = values[i]) {
            null -> row.putNull(name)
            is Number -> row.put(name, v.toLong())
            is String -> row.put(name, v)
            else -> error("备份字段类型不符")
        }
    }
    row.checkWidth()
    insertOrThrow(table, null, row)
}

internal fun SupportSQLiteDatabase.snapshotRows(file: File, tables: Set<String>, check: () -> Unit) {
    stageRows(file) {
        for (table in tables) {
            createTable(table)
            this@snapshotRows.query("SELECT ${backupTables.getValue(table)} FROM $table").copyRows(check) {
                insertOrThrow(table, null, it)
            }
        }
    }
}

internal fun SupportSQLiteDatabase.replaceRows(
    file: File, tables: Set<String>, native: Boolean = false, check: () -> Unit,
) {
    file.readOnlyDb().use { source ->
        for (table in tables.reversed()) execSQL("DELETE FROM $table")
        for (table in tables) {
            var columns = backupTables.getValue(table)
            if (table == "history") {
                // Native v1 archives and pre-v4 undo journals do not have volume names.
                source.rawQuery("SELECT * FROM history LIMIT 0", null).use {
                    if (it.getColumnIndex("group_name") < 0) columns = columns.substringBeforeLast(',')
                }
            }
            val rows = source.rawQuery("SELECT $columns FROM $table", null)
            rows.copyRows(check, nativeHistory = native && (table == "history" || table == "chapter_progress")) {
                if (table == "favorite_items") it.put("rowid", newMembershipRevision())
                insert(table, SQLiteDatabase.CONFLICT_ABORT, it)
            }
        }
        if (native && "chapter_progress" in tables) {
            query("""
                SELECT 1 FROM chapter_progress c JOIN history h USING (comic_id, source_key)
                WHERE c.eid IS h.eid AND c.group_name IS h.group_name
                  AND (c.group_name IS NOT NULL OR c.chapter_group IS h.chapter_group)
                  AND (c.eid IS NOT NULL OR c.ep = h.ep) LIMIT 1
            """).use { require(!it.moveToFirst()) { "备份中的当前章节重复" } }
        }
    }
}
