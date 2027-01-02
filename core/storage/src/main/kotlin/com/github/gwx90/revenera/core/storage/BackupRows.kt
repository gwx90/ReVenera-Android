package com.github.gwx90.revenera.core.storage

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.github.gwx90.revenera.core.database.dao.newMembershipRevision
import java.io.File

// Explicit projection prevents future private tables and columns from silently joining backups.
internal val backupTables = linkedMapOf(
    "history" to "comic_id,source_key,title,subtitle,cover,updated_at,ep,page,chapter_group,read_episodes,max_page,eid",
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

private fun Cursor.copyRows(check: () -> Unit, nativeHistory: Boolean = false, insert: (ContentValues) -> Unit) {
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
            val rows = source.rawQuery("SELECT ${backupTables.getValue(table)} FROM $table", null)
            rows.copyRows(check, nativeHistory = native && table == "history") {
                if (table == "favorite_items") it.put("rowid", newMembershipRevision())
                insert(table, SQLiteDatabase.CONFLICT_ABORT, it)
            }
        }
    }
}
