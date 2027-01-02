package com.github.gwx90.revenera.feature.library.ui

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.database.entity.FavoriteItemEntity
import com.github.gwx90.revenera.core.database.entity.HistoryEntity
import com.github.gwx90.revenera.core.database.entity.LocalComicEntity
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.model.ReaderRules
import com.github.gwx90.revenera.core.storage.ShelfFiles
import com.github.gwx90.revenera.core.storage.ShelfImport
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShelfDeletionTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val db = DatabaseModule.provideDatabase(app)
    private val dao = db.localComicDao()
    private val root = app.filesDir.resolve("local")
    private val dir = root.resolve("dl-${UUID.randomUUID()}")
    private val row = LocalComicEntity("comic", "remote", "Title", directory = dir.path,
        chaptersJson = """{"a":"First","b":"Second"}""", downloadedChaptersJson = """["a","b"]""",
        cover = "thumbnail", createdAt = 123L)

    @After fun close() = db.close()

    private suspend fun seed() {
        for (i in 1..2) {
            val folder = dir.resolve("images/$i")
            folder.mkdirs()
            folder.resolve("1.png").writeText("page$i")
        }
        dir.resolve("record.json").writeText("""{"download":true,"title":"Title"}""")
        dir.resolve("images/metadata.json").writeText(
            """{"chapters":[{"title":"First","start":1,"end":1},{"title":"Second","start":2,"end":2}]}""")
        dao.upsert(row)
    }

    private suspend fun prepare(chapters: Set<String> = emptySet(), disk: Boolean = true) =
        ShelfCleanup.prepare(app, db, listOf(row), chapters, true, false, disk, 15000)

    @Test fun wholeBookRemovesSelectedAssociationsAcrossFolders() = runBlocking {
        seed()
        val favorites = db.favoriteDao()
        for (folder in listOf("A", "B")) {
            favorites.addItemAtomic(FavoriteItemEntity(folder, "comic", "remote", "Title", coverPath = "", addedTime = "old"))
        }
        db.historyDao().upsert(HistoryEntity("comic", "remote", "Title", cover = "", updatedAt = 1L))
        val file = ShelfCleanup.prepare(app, db, listOf(row), emptySet(), true, true, false, 15_000)
        ShelfCleanup.finish(app, db, file)
        assertNull(dao.find("comic", "remote"))
        assertNull(db.historyDao().find("comic", "remote"))
        for (folder in listOf("A", "B")) assertNull(favorites.findItem(folder, "comic", "remote"))
        assertTrue(dir.isDirectory)
    }

    @Test fun linkedHistoryDeletionClearsOnlyTheSelectedBooksPendingPositions() = runBlocking {
        seed()
        val scope = CoroutineScope(Dispatchers.IO)
        try {
            val settings = AppSettingsStore(PreferenceDataStoreFactory.create(scope = scope) {
                app.cacheDir.resolve("delete.preferences_pb")
            })
            val progress = HistoryRepository(db.historyDao(), settings)
            val initial = HistoryEntity("comic", "remote", "Title", cover = "", updatedAt = 1L, eid = "a")
            db.historyDao().upsert(initial)
            db.historyDao().upsert(initial.copy(eid = "b", updatedAt = 2L))
            val book = ReaderRules.identity("remote", "comic")
            val other = """{"book":"other","chapter":"same"}"""
            settings.applyPortable("""[{"book":"$book","chapter":"same"},$other]""") { it }
            val file = ShelfCleanup.prepare(app, db, listOf(row), emptySet(), false, true, false, 10_000)
            ShelfCleanup.finish(app, db, file, progress)
            assertTrue(progress.positions("comic", "remote").isEmpty())
            assertTrue(db.historyDao().onlineChapters().isEmpty())
            assertEquals("[$other]", settings.pendingBookmarks())
        } finally { scope.cancel() }
    }

    @Test fun linkedDeletePreservesLaterAddsMovesAndCopies() = runBlocking {
        seed()
        val dao = db.favoriteDao()
        val entry = FavoriteItemEntity("A", "comic", "remote", "Title", coverPath = "", addedTime = "old")
        val b = entry.copy(folderName = "B")
        val c = entry.copy(folderName = "C")
        for (item in listOf(entry, b, c)) dao.addItemAtomic(item)
        val file = prepare(disk = false)
        dao.ensureFolderAtomic("Moved")
        dao.ensureFolderAtomic("Copied")
        dao.transfer(listOf(b), "Moved", remove = true)
        dao.transfer(listOf(c), "Copied", remove = false)
        dao.addItemAtomic(entry.copy(folderName = "New"))
        dao.deleteItem("A", "comic", "remote")
        dao.addItemAtomic(entry.copy(addedTime = "new"))

        ShelfCleanup.finish(app, db, file)
        assertNull(dao.findItem("C", "comic", "remote"))
        for (folder in listOf("New", "Moved", "Copied", "A")) {
            assertNotNull(folder, dao.findItem(folder, "comic", "remote"))
        }
    }

    @Test fun preSnapshotJournalKeepsFavorites() = runBlocking {
        seed()
        val file = ShelfCleanup.prepare(app, db, listOf(row), emptySet(), false, false, false, 15000)
        file.writeText(file.readText().replaceFirst("{", """{"favorites":true,"""))
        val entry = FavoriteItemEntity("A", "comic", "remote", "Title", coverPath = "", addedTime = "old")
        db.favoriteDao().addItemAtomic(entry)
        ShelfCleanup.finish(app, db, file)
        assertNull(dao.find("comic", "remote"))
        assertNotNull(db.favoriteDao().findItem("A", "comic", "remote"))
    }

    @Test fun undoAndReplacementPreserveFiles() = runBlocking {
        seed()
        val file = prepare()
        assertTrue(file.isFile && dir.isDirectory)
        ShelfCleanup.undo(file)
        assertFalse(file.exists())
        assertEquals(row, dao.find("comic", "remote"))
        val stale = prepare()
        val replacement = row.copy(createdAt = 124)
        dao.upsert(replacement)
        ShelfCleanup.finish(app, db, stale)
        assertEquals(replacement, dao.find("comic", "remote"))
        assertTrue(dir.isDirectory)
    }

    @Test fun chapterCommitRetainsOriginalIdAndRenumbersPages() = runBlocking {
        seed()
        ShelfCleanup.finish(app, db, prepare(setOf("a")))
        val updated = dao.find("comic", "remote")!!
        assertEquals(mapOf("b" to "Second"), updated.chapterNames())
        ShelfFiles(app).use { files ->
            files.open(dir).use {
                assertEquals(1, it.count)
                assertEquals("Second", it.chapters.single().title)
                assertEquals("page2", it.openPage(1, 1).bufferedReader().use { page -> page.readText() })
            }
            assertTrue(runCatching { files.prepare(ShelfImport.REBUILD) }.isFailure)
            assertTrue(files.skipped.isEmpty())
        }
        assertFalse(dir.resolve("images/2").exists())
    }

    @Test fun partialDownloadKeepsOriginalGroupNumber() {
        val grouped = row.copy(
            chaptersJson = """{"Main":{"a":"First"}," ":{"b":"First","c":"Missing"}}""",
            downloadedChaptersJson = """["b"]""",
        )
        assertEquals(mapOf("b" to "第 2 组 · First"), grouped.chapterNames())
    }

    @Test fun deletingSameNamedChapterUsesEidDespiteReversedDiskOrder() = runBlocking {
        seed()
        dir.resolve("record.json").writeText("""{"download":true,"title":"Title","chapterIds":["b","a"]}""")
        val grouped = row.copy(chaptersJson = """{"Spring":{"a":"First"},"Autumn":{"b":"First","c":"Missing"}}""")
        dao.upsert(grouped)
        val labels = grouped.chapterNames()
        assertEquals(listOf("a" to "Spring · First", "b" to "Autumn · First"), labels.toList())
        val selected = labels.entries.single { it.value == "Autumn · First" }.key
        val journal = ShelfCleanup.prepare(app, db, listOf(grouped), setOf(selected), false, false, true, 15000)
        ShelfCleanup.finish(app, db, journal)
        val updated = dao.find("comic", "remote")!!
        assertEquals(grouped.chaptersJson, updated.chaptersJson)
        assertEquals(mapOf("a" to "Spring · First"), updated.chapterNames())
        ShelfFiles(app).open(dir).use { book ->
            assertEquals(listOf("a"), book.diskChapterIds(setOf("a")))
            assertEquals("page2", book.openPage(1, 1).bufferedReader().use { it.readText() })
        }
    }

    @Test fun failedChapterUpdateRestoresBothPagesAndIndex() = runBlocking(Dispatchers.IO) {
        seed()
        val file = prepare(setOf("a"))
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_update BEFORE UPDATE ON local_comics BEGIN SELECT RAISE(ABORT,'stop'); END")
        assertTrue(runCatching { ShelfCleanup.finish(app, db, file) }.isFailure)
        assertEquals(row, dao.find("comic", "remote"))
        for (i in 1..2) assertEquals("page$i", dir.resolve("images/$i/1.png").readText())
        assertFalse(file.exists())
        assertEquals(listOf(dir), root.listFiles()!!.toList())
    }

    @Test fun downloadFlagIsSkippedEvenWithoutPrefix() {
        val privateBook = root.resolve(UUID.randomUUID().toString())
        privateBook.mkdirs()
        privateBook.resolve("record.json").writeText("""{"download":true}""")
        ShelfFiles(app).use { files ->
            assertTrue(runCatching { files.prepare(ShelfImport.REBUILD) }.isFailure)
            assertTrue(files.skipped.isEmpty())
        }
    }

    @Test fun independentOptionsAreScopedToSource() = runBlocking {
        seed()
        val favorites = db.favoriteDao()
        favorites.ensureFolderAtomic("test")
        for (source in listOf("remote", "other")) {
            favorites.addItemAtomic(FavoriteItemEntity("test", "comic", source, "Title", coverPath = "", addedTime = ""))
        }
        db.historyDao().upsert(HistoryEntity("comic", "remote", "Title", cover = "", updatedAt = 1L))
        ShelfCleanup.finish(app, db, prepare(disk = false))
        assertNull(dao.find("comic", "remote"))
        assertTrue(dir.isDirectory)
        assertNotNull(db.historyDao().find("comic", "remote"))
        assertNull(favorites.findItem("test", "comic", "remote"))
        assertNotNull(favorites.findItem("test", "comic", "other"))
    }

    @Test fun interruptedRenameAndSqlFailureRestoreOriginal() = runBlocking(Dispatchers.IO) {
        seed()
        val file = prepare()
        val old = root.resolve(".removed-${file.nameWithoutExtension}-0")
        check(dir.renameTo(old))
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_delete BEFORE DELETE ON local_comics BEGIN SELECT RAISE(ABORT,'stop'); END")
        assertTrue(runCatching { ShelfCleanup.finish(app, db, file) }.isFailure)
        assertTrue(dir.resolve("record.json").isFile)
        assertEquals(row, dao.find("comic", "remote"))
        assertFalse(old.exists())
        assertFalse(file.exists())
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun startupKeepsUnexpiredJournalAndItsBook() = runBlocking {
        seed()
        val pending = ShelfCleanup.prepare(app, db, listOf(row), emptySet(), false, false, true, 30_000)
        val orphan = pending.resolveSibling("${UUID.randomUUID()}.json")
        pending.copyTo(orphan)
        ShelfCleanup.undo(pending)
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            ShelfCleanup.recover(app, db)
            withTimeout(5000) { while (row.shelfKey !in ShelfCleanup.removals.hidden.value) delay(10) }
            assertTrue(orphan.isFile && dir.isDirectory)
            assertEquals(row, dao.find("comic", "remote"))
            RemovalController().undo()
            withTimeout(5000) { while (orphan.exists()) delay(10) }
            assertTrue(dir.isDirectory)
        } finally { Dispatchers.resetMain() }
    }

    @Test fun startupRecoversExpiredJournalExactlyOnce() = runBlocking {
        seed()
        val pending = ShelfCleanup.prepare(app, db, listOf(row), emptySet(), false, false, true, 0)
        val orphan = pending.resolveSibling("${UUID.randomUUID()}.json")
        pending.copyTo(orphan)
        ShelfCleanup.undo(pending)
        ShelfCleanup.recover(app, db)
        ShelfCleanup.recover(app, db)
        withTimeout(5000) { while (orphan.exists()) delay(20) }
        assertFalse(dir.exists())
        assertNull(dao.find("comic", "remote"))
    }

    @Test fun cleanupDoesNotFollowLinksOrRemoveSharedPaths() = runBlocking {
        seed()
        val external = app.cacheDir.resolve("unrelated").apply { mkdirs() }.resolve("page")
        external.writeText("keep")
        Files.createSymbolicLink(dir.resolve("link").toPath(), external.parentFile!!.toPath())
        dao.upsert(row.copy(comicId = "second", directory = dir.resolve("images").path))
        ShelfCleanup.finish(app, db, prepare())
        assertTrue(dir.exists())
        dao.delete("second", "remote")
        ShelfCleanup.finish(app, db, prepare())
        assertFalse(dir.exists())
        assertEquals("keep", external.readText())
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun reopeningShelfAndUndoingDoesNotLeaveAnOlderJournal() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            seed()
            val first = ShelfViewModel(app, db)
            val second = ShelfViewModel(app, db)
            first.remove(listOf(row), emptySet(), false, false, true, 15_000)
            withTimeout(5000) { while (first.busy.value) delay(10) }
            second.remove(listOf(row), emptySet(), false, false, true, 15_000)
            withTimeout(5000) { while (second.busy.value) delay(10) }
            second.removals.undo()
            withTimeout(5000) { while (first.removals.hidden.value.isNotEmpty()) delay(10) }
            assertEquals(row, dao.find("comic", "remote"))
            assertTrue(dir.isDirectory)
            assertTrue(app.filesDir.resolve("shelf-removals").listFiles().orEmpty().isEmpty())
        } finally { Dispatchers.resetMain() }
    }
}
