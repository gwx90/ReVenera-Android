package com.github.gwx90.revenera.core.database

import android.content.Context
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.github.gwx90.revenera.core.common.di.CommonAssetsModule

object DatabaseMigrations {
    fun fromV1(context: Context) = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            for (column in listOf("job_id INTEGER", "last_scheduled_at INTEGER",
                "downloaded_bytes INTEGER NOT NULL DEFAULT 0", "total_bytes INTEGER")) {
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN $column")
            }
            db.execSQL("CREATE TABLE search_docs (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "kind TEXT NOT NULL, source TEXT NOT NULL, comic TEXT NOT NULL, folder TEXT NOT NULL)")
            db.execSQL("CREATE UNIQUE INDEX index_search_docs_kind_source_comic_folder " +
                "ON search_docs(kind,source,comic,folder)")
            db.execSQL("CREATE VIRTUAL TABLE search_fts USING FTS4(tokens TEXT NOT NULL)")
            install(db, context)
        }
    }

    // Static asset lookup, deliberately independent of Room's clearAllTables user data.
    internal fun install(db: SupportSQLiteDatabase, context: Context) {
        db.execSQL("CREATE TABLE search_cc (cp INTEGER PRIMARY KEY, simplified INTEGER NOT NULL)")
        val cc = CommonAssetsModule.provideOpenCcConverter(context)
        db.compileStatement("INSERT INTO search_cc VALUES (?,?)").use { stmt ->
            cc.forEachTraditionalMapping { cp, simplified ->
                stmt.bindLong(1, cp.toLong())
                stmt.bindLong(2, simplified.toLong())
                stmt.executeInsert()
            }
        }
        db.execSQL("CREATE TABLE search_alias (variant INTEGER PRIMARY KEY, canonical INTEGER NOT NULL)")
        db.compileStatement("INSERT INTO search_alias VALUES (?,?)").use { stmt ->
            cc.forEachSearchAlias { variant, canonical ->
                stmt.bindLong(1, variant.toLong())
                stmt.bindLong(2, canonical.toLong())
                stmt.executeInsert()
            }
        }
        index(db, "history", "title", "subtitle")
        index(db, "favorite_items", "name", "author", "tags_json", "translated_tags_json")
        index(db, "local_comics", "title", "subtitle", "tags_json")
        index(db, "image_favorite_comics", "title", "subtitle", "author", "tags_json", "translated_tags_json")
    }

    // Android 13 SQLite 3.32 lacks JSON1. JsonCodec writes flat string arrays.
    // Protect escaped slashes and quotes with controls forbidden in raw JSON, then
    // take only alternating quoted spans. Neither separators nor brackets are tags.
    private fun tagText(column: String): String = """
        coalesce((WITH RECURSIVE spans(rest,quoted,part) AS (
            SELECT replace(replace($column,'\\',char(1)),'\"',char(2)),0,NULL
            UNION ALL
            SELECT substr(rest,instr(rest,'"')+1),1-quoted,
                CASE WHEN quoted THEN substr(rest,1,instr(rest,'"')-1) END
            FROM spans WHERE instr(rest,'"')>0
        ), tags(txt) AS (SELECT group_concat(part,char(31)) FROM spans)
        SELECT replace(replace(replace(replace(replace(replace(replace(replace(
            txt,'\b',char(8)),'\f',char(12)),'\n',char(10)),'\r',char(13)),
            '\t',char(9)),'\/','/'),char(2),'"'),char(1),'\') FROM tags),'')
    """.trimIndent()

    // Stable document IDs survive VACUUM and isolate equal comic IDs across sources and folders.
    private fun index(db: SupportSQLiteDatabase, table: String, vararg fields: String) {
        val folder = if (table == "favorite_items") "r.folder_name" else "''"
        val columns = fields.toList() + listOf("comic_id", "source_key") +
            if (table == "favorite_items") listOf("folder_name") else emptyList()
        val changed = columns.joinToString(" OR ") { "OLD.$it IS NOT NEW.$it" }
        val key = "kind='$table' AND source=r.source_key AND comic=r.comic_id AND folder=$folder"
        val remove = """
            DELETE FROM search_fts WHERE rowid=(SELECT id FROM search_docs WHERE $key);
            DELETE FROM search_docs WHERE $key;
        """.replace("r.", "OLD.")
        val content = fields.joinToString(" || char(31) || ") { field ->
            if (field.endsWith("_json")) tagText("r.$field") else "r.$field"
        }
        // FTS4 simple tokenizer cannot split CJK. Encode code points in order, including punctuation.
        val insert = """
            INSERT INTO search_docs(kind,source,comic,folder)
            SELECT '$table',r.source_key,r.comic_id,$folder FROM $table r WHERE filterRow;
            INSERT INTO search_fts(rowid,tokens)
            SELECT d.id, (WITH RECURSIVE input(txt) AS (SELECT $content),
            chunks(chunk,tail) AS (
                SELECT substr(txt,1,128),substr(txt,129) FROM input
                UNION ALL SELECT substr(tail,1,128),substr(tail,129) FROM chunks WHERE tail<>''
            )
            SELECT group_concat((WITH RECURSIVE chars(i,n) AS (
                SELECT 1,length(chunk) UNION ALL SELECT i+1,n FROM chars WHERE i<n
            ), points(cp) AS (SELECT unicode(lower(substr(chunk,i,1))) FROM chars)
            SELECT group_concat(printf('%x',coalesce(canonical,simplified,points.cp)), ' ')
            FROM points LEFT JOIN search_cc ON search_cc.cp=points.cp
            LEFT JOIN search_alias ON variant=coalesce(simplified,points.cp)), ' ') FROM chunks)
            FROM $table r JOIN search_docs d ON $key WHERE filterRow;
        """.trimIndent()
        val add = insert.replace("filterRow", "r.rowid=NEW.rowid")
        db.execSQL("CREATE TRIGGER ${table}_add AFTER INSERT ON $table BEGIN $add END")
        db.execSQL("CREATE TRIGGER ${table}_remove AFTER DELETE ON $table BEGIN $remove END")
        db.execSQL("CREATE TRIGGER ${table}_edit AFTER UPDATE OF ${columns.joinToString()} ON $table " +
            "WHEN $changed BEGIN $remove $add END")
        insert.replace("filterRow", "1").split(';').filter { it.isNotBlank() }.forEach { db.execSQL(it) }
    }
}
