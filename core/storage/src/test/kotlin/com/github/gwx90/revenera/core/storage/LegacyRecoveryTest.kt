package com.github.gwx90.revenera.core.storage

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.database.entity.HistoryEntity
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.model.ComicChapters
import com.github.gwx90.revenera.core.model.ReaderRules
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LegacyRecoveryTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val db = DatabaseModule.provideDatabase(app)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val implicit = ImplicitDataStore(PreferenceDataStoreFactory.create(scope = scope) {
        app.filesDir.resolve("implicit.preferences_pb")
    })
    private val settings = AppSettingsStore(PreferenceDataStoreFactory.create(scope = scope) {
        app.filesDir.resolve("test.preferences_pb")
    })
    private val saved = HistoryEntity("007", "jm", "原书名", cover = "", updatedAt = 6,
        ep = 2, page = 4, chapterGroup = 2, readEpisodes = "2-1,2-2", maxPage = 21, eid = "last")

    private fun service(after: suspend () -> Unit = {}) =
        LibraryBackup(app, db, settings, implicit, { emptyList() }, after) { emptyMap() }

    @After fun close() {
        scope.cancel()
        db.close()
    }

    private fun legacy(schema: String, rows: String): ByteArray {
        val file = app.cacheDir.resolve("legacy.db")
        stageRows(file) {
            execSQL("CREATE TABLE history($schema)")
            execSQL("INSERT INTO history VALUES $rows")
        }
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use {
            it.putNextEntry(ZipEntry("history.db"))
            file.inputStream().use { input -> input.copyTo(it) }
            it.closeEntry()
        }
        return bytes.toByteArray()
    }

    @Test fun titleOnlyNeverErasesAMatchingPositionOrBorrowsAnotherSourcesPosition() = runBlocking {
        val input = legacy("id,type,title,time",
            "('007',769844263,'书',20), ('007',264196719,'书',20), ('008',769844263,'书',20)")
        db.historyDao().upsert(saved)
        repeat(2) { service().import(input.inputStream(), false) }
        val current = checkNotNull(db.historyDao().find("007", "jm"))
        assertEquals(saved.copy(title = "书", updatedAt = 20), current)
        val chapters = ComicChapters.Grouped(linkedMapOf(
            "上卷" to linkedMapOf("last" to "另一章"),
            "下卷" to linkedMapOf("first" to "开篇", "last" to "归途"),
        ))
        assertEquals(2, ReaderRules.locate(chapters, current.toModel())?.group)
        assertEquals(1, db.historyDao().find("007", "nhentai")?.page)
        assertNull(db.historyDao().find("008", "jm")?.eid)
        assertEquals(3, db.historyDao().count())

        val native = service().exportTo { it.readBytes() }
        db.historyDao().clear()
        service().import(native.inputStream(), false)
        assertEquals(current, db.historyDao().find("007", "jm"))
    }

    @Test fun titleOnlyPreservesTheCurrentVolumeAndOtherChaptersAcrossRepeatedRestore() = runBlocking {
        val input = legacy("id,type,title", "('007',769844263,'新标题')")
        val other = saved.copy(groupName = "上卷", chapterGroup = 1, page = 2)
        db.historyDao().upsert(other)
        db.historyDao().upsert(saved.copy(groupName = "下卷"))
        repeat(2) { service().import(input.inputStream(), false) }
        val rows = db.historyDao().positions("007", "jm")
        assertEquals(listOf("下卷" to 4, "上卷" to 2), rows.map { it.groupName to it.page })
        assertTrue(rows.all { it.title == "新标题" })
    }

    @Test fun tamperedChapterIdentityAbortsTheWholeNativeRestore() = runBlocking {
        val dir = app.cacheDir.resolve("native-bad-key").apply { mkdirs() }
        db.historyDao().upsert(saved.copy(groupName = "上卷", chapterGroup = 1, page = 2))
        db.historyDao().upsert(saved.copy(groupName = "下卷"))
        val before = db.historyDao().positions("007", "jm")
        service().exportTo { BackupBudget {}.unpack(it, dir, false) }
        stageRows(dir.resolve(NATIVE_DB)) { execSQL("UPDATE chapter_progress SET chapter_key='forged'") }
        val file = dir.resolve("forged.venera")
        BackupBudget {}.pack(dir, dir.resolve(SOURCES), false, file)
        val error = runCatching { file.inputStream().use { service().import(it, false) } }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertEquals(before, db.historyDao().positions("007", "jm"))
    }

    @Test fun preV4NativeRestoreDropsOldChildrenAndFailureRestoresBothTables() = runBlocking {
        val dir = app.cacheDir.resolve("native-v3").apply { mkdirs() }
        db.historyDao().upsert(saved)
        service().exportTo { BackupBudget {}.unpack(it, dir, false) }
        stageRows(dir.resolve(NATIVE_DB)) {
            execSQL("DROP TABLE chapter_progress")
            execSQL("ALTER TABLE history RENAME TO old")
            execSQL("CREATE TABLE history AS SELECT comic_id,source_key,title,subtitle,cover,updated_at," +
                "ep,page,chapter_group,read_episodes,max_page,eid FROM old")
            execSQL("DROP TABLE old")
        }
        val archive = dir.resolve("v3.venera")
        BackupBudget {}.pack(dir, dir.resolve(SOURCES), false, archive)
        db.historyDao().upsert(saved.copy(groupName = "上卷", chapterGroup = 1, page = 2))
        val before = db.historyDao().positions("007", "jm")
        assertEquals(2, before.size)
        val broken = service { throw IOException("publish") }
        assertTrue(runCatching { archive.inputStream().use { broken.import(it, false) } }.exceptionOrNull() is IOException)
        assertEquals(before, db.historyDao().positions("007", "jm"))
        archive.inputStream().use { service().import(it, false) }
        assertEquals(listOf(saved), db.historyDao().positions("007", "jm"))
    }

    @Test fun explicitPageOneWinsAndGroupedFieldsSurviveReimport() = runBlocking {
        val input = legacy("id,type,title,ep,page,chapterGroup,read_episodes,maxPage,eid",
            "('007',769844263,'书',1,1,0,'1',12,NULL), ('008',769844263,'书',3,7,2,'2-3',30,'g/3')")
        db.historyDao().upsert(saved)
        service().import(input.inputStream(), false)
        assertEquals(1, db.historyDao().find("007", "jm")?.page)
        assertNull(db.historyDao().find("007", "jm")?.chapterGroup)
        val grouped = checkNotNull(db.historyDao().find("008", "jm"))
        assertEquals(2, grouped.chapterGroup)
        assertEquals(3, grouped.ep)
        assertEquals("g/3", grouped.eid)
        assertEquals(7, grouped.page)
        assertEquals(30, grouped.maxPage)
        assertEquals("2-3", grouped.readEpisodes)
    }

    @Test fun overflowingPageFailsBeforeReplacingHistory() = runBlocking {
        val input = legacy("id,type,ep,page", "('new',769844263,2,4294967297)")
        db.historyDao().upsert(saved)
        assertTrue(runCatching { service().import(input.inputStream(), false) }.isFailure)
        assertEquals(saved, db.historyDao().find("007", "jm"))
        assertEquals(1, db.historyDao().count())
    }

    @Test fun overflowingNativePositionCannotCommitAfterDeletingOldRows() = runBlocking {
        val dir = app.cacheDir.resolve("native-copy").apply { mkdirs() }
        db.historyDao().upsert(saved)
        service().exportTo { BackupBudget {}.unpack(it, dir, false) }
        stageRows(dir.resolve(NATIVE_DB)) { execSQL("UPDATE history SET ep=4294967297") }
        val file = dir.resolve("invalid.venera")
        BackupBudget {}.pack(dir, dir.resolve(SOURCES), false, file)
        val error = runCatching { file.inputStream().use { service().import(it, false) } }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertEquals(saved, db.historyDao().find("007", "jm"))
        assertFalse(app.noBackupFilesDir.resolve("library-restore").exists())
    }

    @Test fun failureWhilePublishingRestoresHistorySettingsAndUploadIntent() = runBlocking {
        val input = legacy("id,type,ep,page", "('new',769844263,2,4)")
        db.historyDao().upsert(saved)
        settings.update { it.copy(language = "en-US") }
        implicit.markWebdavUpload()
        val token = implicit.webdavPendingUpload.first()
        val broken = service {
            check(db.historyDao().find("new", "jm")?.page == 4)
            settings.update { it.copy(language = "zh-CN") }
            throw IOException("publishing failed")
        }
        val error = runCatching { broken.import(input.inputStream(), false) }.exceptionOrNull()
        assertTrue(error is IOException)
        service().recover()
        assertEquals(saved, db.historyDao().find("007", "jm"))
        assertEquals(1, db.historyDao().count())
        assertEquals("en-US", settings.current().language)
        assertEquals(token, implicit.webdavPendingUpload.first())
        assertFalse(app.noBackupFilesDir.resolve("library-restore").exists())
    }

    @Test fun restartRequiresTheWholeSnapshotBeforeTouchingLiveRows() = runBlocking(Dispatchers.IO) {
        val root = app.noBackupFilesDir.resolve("library-restore")
        val previous = root.resolve("previous").apply { mkdirs() }
        val marker = root.resolve("pending")
        val old = previous.resolve(SOURCES).apply { mkdirs() }
        val sources = app.filesDir.resolve(SOURCES).apply { mkdirs() }
        sources.resolve("changed.js").writeText("new")
        sources.resolve("added.js").writeText("added")
        db.historyDao().upsert(saved)
        db.openHelper.writableDatabase.snapshotRows(previous.resolve(NATIVE_DB), setOf("history")) {}
        previous.resolve(APP_DATA).writeText(
            """{"tables":["history"],"replace":["changed.js"],"dataVersion":8,"hadUpload":true}""",
        )
        previous.resolve("added.json").writeText("""["added.js"]""")
        marker.createNewFile()
        val incomplete = saved.copy(page = 2)
        db.historyDao().upsert(incomplete)

        assertTrue(runCatching { service().recover() }.isFailure)
        assertEquals(incomplete, db.historyDao().find("007", "jm"))
        assertEquals("new", sources.resolve("changed.js").readText())
        assertTrue(sources.resolve("added.js").exists())
        assertTrue(marker.exists())

        old.resolve("changed.js").writeText("old")
        repeat(2) { service().recover() }
        assertEquals(saved, db.historyDao().find("007", "jm"))
        assertEquals("old", sources.resolve("changed.js").readText())
        assertFalse(sources.resolve("added.js").exists())
        assertEquals(8, settings.current().dataVersion)
        assertNotNull(implicit.webdavPendingUpload.first())
        assertFalse(root.exists())
    }

    @Test fun priorVersionJournalWithoutExplicitProjectionStillReplays() = runBlocking(Dispatchers.IO) {
        val root = app.noBackupFilesDir.resolve("library-restore")
        val previous = root.resolve("previous").apply { mkdirs() }
        db.historyDao().upsert(saved)
        db.openHelper.writableDatabase.snapshotRows(previous.resolve(NATIVE_DB), setOf("history")) {}
        previous.resolve(APP_DATA).writeText("""{"dataVersion":5}""")
        previous.resolve("added.json").writeText("[]")
        root.resolve("pending").createNewFile()
        db.historyDao().clear()
        service().recover()
        assertEquals(saved, db.historyDao().find("007", "jm"))
        assertEquals(5, settings.current().dataVersion)
        assertFalse(root.exists())
    }
}
