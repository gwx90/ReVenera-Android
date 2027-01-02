package com.github.gwx90.revenera.core.database

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.common.di.CommonAssetsModule
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.database.entity.HistoryEntity
import com.github.gwx90.revenera.core.database.mapper.JsonCodec
import com.github.gwx90.revenera.core.database.mapper.toEntity
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MigrationSearchTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private inline fun ReVeneraDatabase.use(block: (ReVeneraDatabase) -> Unit) {
        try { block(this) } finally { close() }
    }
    private fun search(db: ReVeneraDatabase) = LibrarySearch(db) { CommonAssetsModule.provideOpenCcConverter(context) }

    private fun createOldDatabase(version: Int, seed: (SQLiteDatabase) -> Unit) {
        val schema = File("schemas/${ReVeneraDatabase::class.java.name}/$version.json")
        val entities = JSONObject(schema.readText()).getJSONObject("database").getJSONArray("entities")
        context.openOrCreateDatabase(ReVeneraDatabase.NAME, 0, null).use { old ->
            repeat(entities.length()) { i ->
                val entity = entities.getJSONObject(i)
                fun create(obj: JSONObject) = old.execSQL(
                    obj.getString("createSql").replace("\${TABLE_NAME}", entity.getString("tableName")),
                )
                create(entity)
                entity.optJSONArray("indices")?.let { indices ->
                    repeat(indices.length()) { create(indices.getJSONObject(it)) }
                }
            }
            seed(old)
            old.version = version
        }
    }

    @Test
    fun favoriteMembershipSurvivesReopenAndKeepsSearchAndRollbackWorking() = runBlocking {
        DatabaseModule.provideDatabase(context).use { db ->
            val old = db.openHelper.writableDatabase
            assertEquals(ReVeneraDatabase.VERSION, old.version)
            old.execSQL("INSERT INTO favorite_folders(folder_name) VALUES('A')")
            old.execSQL("INSERT INTO favorite_items(rowid,folder_name,comic_id,source_key,name,cover_path,added_time," +
                "display_order,has_new_update,last_remote_update) VALUES(42,'A','1','s','AutumnBook','','old',-2,1,100)")
        }
        DatabaseModule.provideDatabase(context).use { db ->
            val dao = db.favoriteDao()
            val row = dao.folderItems("A").single()
            assertEquals(42L, dao.followPage("A", null, null).single().membershipRevision)
            assertEquals(-2, row.displayOrder)
            assertTrue(row.hasNewUpdate)
            assertEquals(100L, row.lastRemoteUpdate)
            dao.deleteItem("A", "1", "s")
            dao.addItemAtomic(row)
            val inserted = dao.followPage("A", null, null).single()
            assertTrue(inserted.membershipRevision < -1)
            assertEquals("1", search(db).search("AutumnBook", "favorite_items").single().comic)
            dao.refreshMetadata(row.copy(name = "WinterBook"))
            assertEquals(inserted.membershipRevision, dao.followPage("A", null, null).single().membershipRevision)
            assertTrue(search(db).search("AutumnBook").isEmpty())
        }
        DatabaseModule.provideDatabase(context).use { db ->
            val sql = db.openHelper.readableDatabase
            assertEquals(ReVeneraDatabase.VERSION, sql.version)
            val oldSchema = File("schemas/${ReVeneraDatabase::class.java.name}/${ReVeneraDatabase.VERSION}.json")
            val identity = JSONObject(oldSchema.readText()).getJSONObject("database").getString("identityHash")
            sql.query("SELECT identity_hash FROM room_master_table WHERE id=42").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(identity, cursor.getString(0))
            }
            assertEquals("A", search(db).search("WinterBook", "favorite_items").single().folder)
            db.favoriteDao().deleteFolder("A")
            assertTrue(search(db).search("WinterBook").isEmpty())
        }
    }

    @Test
    fun v3KeepsTheLastPageAcrossChapterSwitchesAndCascadesOnlyTheDeletedBook() = runBlocking {
        createOldDatabase(3) { old ->
            old.execSQL("INSERT INTO history(comic_id,source_key,title,cover,updated_at,ep,page,chapter_group,eid,read_episodes) " +
                "VALUES('id','s','Book','',1,3,7,2,'old','2-3')")
        }
        DatabaseModule.provideDatabase(context).use { db ->
            val repo = HistoryRepository(db.historyDao())
            val old = checkNotNull(repo.find("id", "s"))
            assertEquals(7, old.page)
            assertEquals(setOf("2-3"), old.readEpisodes)
            assertNull(old.groupName)
            for (source in listOf("s", "other")) {
                repo.recordVisit(old.copy(sourceKey = source))
                repo.recordVisit(old.copy(sourceKey = source, groupName = "下", ep = 1, eid = "one", page = 4))
                repo.recordVisit(old.copy(sourceKey = source, groupName = "上", chapterGroup = 1, ep = 1, eid = "one", page = 2))
            }
        }
        DatabaseModule.provideDatabase(context).use { db ->
            val repo = HistoryRepository(db.historyDao())
            assertEquals(2, repo.observeAll().first().size)
            val recent = checkNotNull(repo.find("id", "s"))
            assertEquals("上", recent.groupName)
            assertEquals(2, recent.page)
            val positions = db.historyDao().chapters("id", "s")
            assertEquals(mapOf(null to 7, "下" to 4), positions.associate { it.groupName to it.page })
            repo.deleteSnapshot(listOf(recent), onlyUnfavorited = true)
            assertTrue(db.historyDao().chapters("id", "s").isEmpty())
            assertEquals(2, db.historyDao().chapters("id", "other").size)
            repo.clear()
            assertTrue(db.historyDao().onlineChapters().isEmpty())
        }
    }

    @Test
    fun migrateV2AndReopenWithStableChapterId() = runBlocking {
        createOldDatabase(2) { old ->
            old.execSQL("INSERT INTO history(comic_id,source_key,title,cover,updated_at,ep,page,read_episodes) " +
                "VALUES('book','s','AutumnBook','',1,3,1,'3')")
        }
        DatabaseModule.provideDatabase(context).use { db ->
            val history = HistoryRepository(db.historyDao())
            val legacy = checkNotNull(history.find("book", "s"))
            assertNull(legacy.eid)
            assertEquals(3, legacy.ep)
            assertEquals(setOf("3"), legacy.readEpisodes)
            history.recordVisit(legacy.copy(eid = "c"))
        }
        DatabaseModule.provideDatabase(context).use { db ->
            val history = HistoryRepository(db.historyDao())
            val recent = history.observeRecent(1).first().single()
            assertEquals("c", recent.eid)
            assertEquals(recent, history.observeAll().first().single())
            assertEquals(3, recent.ep)
            assertEquals(1, recent.page)
            assertEquals("3", db.historyDao().find("book", "s")!!.readEpisodes)

            // In [a, c, b], the third chapter is now b. Its ID changes even though ep does not.
            history.updateProgress("book", "s", 3, 2, null, setOf("3"), 2L, eid = "b")
        }
        DatabaseModule.provideDatabase(context).use { db ->
            val saved = checkNotNull(HistoryRepository(db.historyDao()).find("book", "s"))
            assertEquals("b", saved.eid)
            assertEquals(3, saved.ep)
            assertEquals(2, saved.page)
            assertEquals(setOf("3"), saved.readEpisodes)
        }
    }

    @Test
    fun migrateRealV1AndReopen() = runBlocking {
        createOldDatabase(1) { old ->
            old.execSQL("INSERT INTO history(comic_id,source_key,title,cover,updated_at,page,max_page) VALUES('1','s','漫畫龍','','1',31,40)")
            old.execSQL("INSERT INTO favorite_folders(folder_name) VALUES('A')")
            old.execSQL("INSERT INTO favorite_items(folder_name,comic_id,source_key,name,cover_path,added_time) VALUES('A','1','s','漫画龙','','1')")
            old.execSQL("INSERT INTO download_tasks(task_id,task_type,comic_id,source_key,title,queue_order,status,archive_url,current_image_index) VALUES('t','ARCHIVE','1','s','A',2,'PAUSED','url',8)")
            old.execSQL("INSERT INTO local_comics(comic_id,source_key,title,directory,cover,created_at) VALUES('1','s','書庫','dir','',1)")
            old.execSQL("INSERT INTO image_favorite_comics(comic_id,source_key,title,author,updated_at) VALUES('1','s','A','书库',1)")
            val raw = JsonCodec.encodeStringList(listOf("a\"b", "C:\\foo", "開戰"))
            for (table in listOf("favorite_items", "local_comics", "image_favorite_comics")) {
                old.execSQL("UPDATE $table SET tags_json=?", arrayOf(raw))
            }
        }
        DatabaseModule.provideDatabase(context).use { db ->
            val task = db.downloadTaskDao().find("t")!!
            assertEquals("url", task.archiveUrl)
            assertEquals(8, task.currentImageIndex)
            assertEquals(0L, task.downloadedBytes)
            for (type in listOf("IMAGES", "ARCHIVE")) {
                val row = task.copy(taskId = type, taskType = type, jobId = 333,
                    lastScheduledAt = 1797891234567L, downloadedBytes = 5000000123L, totalBytes = 9100000000L)
                db.downloadTaskDao().upsert(row.toModel().copy(queueOrder = 9).toEntity())
            }
            val index = search(db)
            for (query in listOf("a\"b", "C:\\foo", "开战")) assertEquals(3, index.search(query).size)
            assertTrue(index.search("[").isEmpty())
            assertEquals(setOf("local_comics", "image_favorite_comics"),
                search(db).search("书库").map { it.kind }.toSet())
            assertNull(db.historyDao().find("1", "s")!!.eid)
            assertEquals(31, db.historyDao().find("1","s")!!.page)
            assertEquals(2, search(db).search("画龙").size)
            db.favoriteDao().renameFolder("A","B")
            assertEquals("B", search(db).search("畫龍","favorite_items").single().folder)
            db.favoriteDao().deleteFolder("B")
        }
        DatabaseModule.provideDatabase(context).use { db ->
            for (type in listOf("IMAGES", "ARCHIVE")) {
                val row = db.downloadTaskDao().find(type)!!
                assertEquals(type, row.taskType)
                assertEquals(9, row.queueOrder)
                assertEquals(333, row.jobId)
                assertEquals(1797891234567L, row.lastScheduledAt)
                assertEquals(5000000123L, row.downloadedBytes)
                assertEquals(9100000000L, row.totalBytes)
            }
            assertEquals("history", search(db).search("漫畫").single().kind)
        }
    }

    @Test
    fun freshInsertUpdateDeleteAndRollback() = runBlocking {
        DatabaseModule.provideDatabase(context).use { db ->
            val dao = db.historyDao()
            val index = search(db)
            val row = HistoryEntity("1","s","漫畫ABC+龍",cover="", updatedAt=1)
            dao.upsert(row)
            val id = index.search("画abc+龙").single().id
            dao.updateReadEpisodes("1","s","1")
            assertEquals(id, index.search("畫").single().id)
            dao.upsert(row.copy(title="汉语"))
            assertTrue(index.search("龙").isEmpty())
            assertEquals(1, index.search("漢語").size)
            val sql = db.openHelper.writableDatabase
            sql.beginTransaction()
            try {
                sql.execSQL("DELETE FROM history")
            } finally {
                sql.endTransaction()
            }
            assertEquals(1, index.search("漢語").size)
            dao.clear()
            assertTrue(index.search("漢語").isEmpty())
        }
    }

    @Test
    fun literalTagsSurviveLimitAndChunkBoundary() = runBlocking {
        DatabaseModule.provideDatabase(context).use { db ->
            val sql = db.openHelper.writableDatabase
            repeat(101) {
                sql.execSQL("INSERT INTO local_comics(comic_id,source_key,title,directory,cover,created_at) " +
                    "VALUES(?,'s','x','','',1)", arrayOf(it.toString()))
            }
            val tags = listOf("龍".repeat(124) + "[開戰]", "a\"b", "C:\\foo")
            sql.execSQL("UPDATE local_comics SET tags_json=? WHERE comic_id='100'",
                arrayOf(JsonCodec.encodeStringList(tags)))
            val index = search(db)
            for (query in listOf("[", "龙[开战]", "a\"b", "C:\\foo")) {
                assertEquals("100", index.search(query).single().comic)
            }
            assertTrue(index.search("\",\"").isEmpty())
        }
    }

    @Test
    fun allDictionaryPairsShareSearchKeys() {
        val converter = CommonAssetsModule.provideOpenCcConverter(context)
        val pairs = context.assets.open("opencc.txt").bufferedReader().useLines { lines ->
            lines.map { it.trim() }.filter { !it.startsWith("#") && it.codePointCount(0, it.length) == 2 }
                .onEach { pair ->
                    val split = pair.offsetByCodePoints(0, 1)
                    assertEquals(pair, converter.normalizeSearch(pair.take(split)), converter.normalizeSearch(pair.drop(split)))
                }.count()
        }
        assertEquals(3980, pairs)
    }
}
