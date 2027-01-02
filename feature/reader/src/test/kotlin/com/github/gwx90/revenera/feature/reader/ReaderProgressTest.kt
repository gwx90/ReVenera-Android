package com.github.gwx90.revenera.feature.reader

import com.github.gwx90.revenera.core.database.entity.LocalComicEntity
import com.github.gwx90.revenera.core.model.ComicChapters
import com.github.gwx90.revenera.core.model.ComicDetails
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.core.model.ReaderRules
import com.github.gwx90.revenera.feature.details.data.loadDetails
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class ReaderProgressTest : ReaderFixture() {
    @Test fun repeatedIdsResumeTheirOwnPageFromHistoryAndDirectoryAfterReordering() = runBlocking {
        install("{B:{b:'B'}, A:{b:'A'}}")
        val old = ComicDetails("id", "reader_test", "Book", "",
            chapters = ComicChapters.Grouped(linkedMapOf("A" to linkedMapOf("b" to "A"), "B" to linkedMapOf("b" to "B"))))
        vm.start("reader_test", "id", 1, 1, 1, detailEid = "b", initialDetails = old)
        val first = awaitChapter()
        vm.seek(3)
        awaitProgress(1, 3)
        vm.select(ReaderStateMachine.Target(first.book.resolve(1, 2)))
        assertEquals(1, awaitChapter().page)
        vm.seek(2)
        awaitProgress(1, 2)
        vm.select(ReaderStateMachine.Target(first.chapter))
        assertEquals(3, awaitChapter().page)
        val latest = history.observeRecent(1).first().single()
        assertEquals("A", latest.groupName)
        assertEquals(1, history.observeAll().first().size)
        newEntry()
        vm.start(latest.sourceKey, latest.comicId, latest.ep, latest.page, latest.chapterGroup)
        val resumed = awaitChapter()
        assertEquals(2, resumed.chapter.group)
        assertEquals("A", resumed.chapter.groupName)
        assertEquals(3, resumed.page)
        assertTrue(resumed.book.chapters.all { it.isRead(resumed.history) })
        vm.select(ReaderStateMachine.Target(resumed.book.resolve(1, 1)))
        assertEquals(2, awaitChapter().page)
        assertEquals("B", history.find("id", "reader_test")?.groupName)
        assertEquals(2, history.positions("id", "reader_test").size)
    }

    @Test fun crossingIntoTheNextChapterOpensItsFirstPageEvenAfterAReaderVisit() = runBlocking {
        settings.update { it.copy(showChapterCommentsAtEnd = false) }
        val first = open()
        vm.seek(3)
        awaitProgress(1, 3)
        vm.select(ReaderStateMachine.Target(first.book.resolve(2, 2)))
        assertEquals("c", awaitChapter().chapter.id)
        vm.seek(2)
        awaitProgress(2, 2)
        vm.select(ReaderStateMachine.Target(first.chapter))
        assertEquals(3, awaitChapter().page)
        vm.turn(1)
        val next = awaitChapter()
        assertEquals("c", next.chapter.id)
        assertEquals(1, next.page)
    }

    @Test fun aMissingVolumeCannotDonateItsPageToTheSameIdInAnotherVolume() = runBlocking {
        install("{B:{b:'Different'}}")
        val old = HistoryRecord("id", "Book", "", 1, "reader_test", chapterGroup = 1,
            groupName = "A", eid = "b", page = 3)
        history.recordVisit(old)
        vm.start("reader_test", "id", 1, 3, 1)
        assertTrue(withTimeout(5000) { vm.state.first { it !is ReaderState.Loading } } is ReaderState.Error)
        assertEquals(old, history.find("id", "reader_test"))
    }

    private suspend fun downloadA() {
        val dir = context.filesDir.resolve("local/downloaded")
        val folder = dir.resolve("images/1").apply { mkdirs() }
        for (n in 1..2) folder.resolve("$n.png").writeBytes(png)
        dir.resolve("record.json").writeText("""{"title":"Book","chapterIds":["b"]}""")
        db.localComicDao().upsert(LocalComicEntity("id", "reader_test", "Book", directory = dir.path,
            cover = "", createdAt = 0, chaptersJson = """{"A":{"b":"A"}}""",
            downloadedChaptersJson = """["b"]"""))
    }

    @Test fun aDifferentVolumeOnDiskCannotServeTheSelectedOnlineChapter() = runBlocking {
        downloadA()
        val details = install("{A:{b:'A'}, B:{b:'B'}}").loadDetails("id")
        vm.start("reader_test", "id", 1, 3, 2, detailEid = "b", initialDetails = details)
        val state = awaitChapter()
        assertEquals("https://reader.invalid/b/3", state.pages.key(state.page))
        newEntry()
        vm.start("reader_test", "id", 1, 1, null, resume = true)
        val shelf = awaitChapter()
        assertEquals("A", shelf.chapter.groupName)
        assertEquals(1, shelf.page)
        assertEquals("", shelf.pages.key(1))
        assertEquals(3, history.positions("id", "reader_test").single { it.groupName == "B" }.page)
    }

    @Test fun downloadedVolumeCanResumeItsDigestWithoutAConnectedSource() = runBlocking {
        downloadA()
        val book = ReaderRules.identity("reader_test", "id")
        val chapter = ReaderRules.identity("A", "b")
        settings.applyPortable("""[{"book":"$book","chapter":"$chapter","page":2,"total":2,"importedAt":1}]""") { it }
        vm.start("reader_test", "id", 1, 1, null, resume = true)
        val state = awaitChapter()
        assertEquals(2, state.page)
        assertEquals("A", state.history.groupName)
        assertEquals("", state.pages.key(2))
        assertEquals("", settings.pendingBookmarks())
    }

    @Test fun privateReaderResumesTwoPendingVolumesWithoutConsumingTheirDigests() = runBlocking {
        install("{A:{b:'A'}, B:{b:'B'}}")
        val book = ReaderRules.identity("reader_test", "id")
        val first = ReaderRules.identity("A", "b")
        val last = ReaderRules.identity("B", "b")
        val pending = """[
            {"book":"$book","chapter":"$last","page":3,"total":3,"importedAt":2},
            {"book":"$book","chapter":"$first","page":2,"total":3,"importedAt":1}
        ]"""
        settings.applyPortable(pending) { it.copy(privateReading = true) }
        vm.start("reader_test", "id", 1, 1, null)
        val state = awaitChapter()
        assertEquals("B", state.chapter.groupName)
        assertEquals(3, state.page)
        assertTrue(state.book.chapters.all { it.isRead(state.history) })
        vm.select(ReaderStateMachine.Target(state.book.resolve(1, 1)))
        assertEquals(2, awaitChapter().page)
        assertTrue(history.positions("id", "reader_test").isEmpty())
        assertEquals(pending, settings.pendingBookmarks())
    }

    @Test fun privateChapterSwitchesAndPageTurnsHaveNoPersistentEffects() = runBlocking {
        val details = install().loadDetails("id")
        val old = HistoryRecord("id", "Book", "", 5, "reader_test", chapterGroup = 2,
            groupName = "B", eid = "b", page = 3)
        history.recordVisit(old)
        settings.update { it.copy(privateReading = true) }
        vm.start("reader_test", "id", 2, 1, 2, detailEid = "c", initialDetails = details)
        val state = awaitChapter()
        vm.seek(2)
        vm.select(ReaderStateMachine.Target(state.book.resolve(1, 2)))
        assertEquals(3, awaitChapter().page)
        vm.seek(1)
        assertTrue(entryState.keys().isEmpty())
        assertEquals(listOf(old), history.positions("id", "reader_test"))
        assertFalse("privateReading" in settings.backupSnapshot().toString())
    }

    @Test fun aRestoredLegacyOrdinalCanStillSavePageTurnsAfterTheChapterIdIsKnown() = runBlocking {
        val state = open()
        val legacy = state.history.copy(eid = null, groupName = null)
        history.recordVisit(legacy)
        store.clear()
        vm.start("reader_test", "id", 1, 1, 2)
        assertEquals("b", awaitChapter().chapter.id)
        assertEquals(legacy, history.find("id", "reader_test"))
        vm.seek(3)
        assertEquals(2, awaitProgress(1, 3).chapterGroup)
    }

    @Test fun aLatePageTurnCannotRecreateDeletedHistory() = runBlocking {
        open()
        history.delete("id", "reader_test")
        vm.seek(3)
        assertTrue(history.positions("id", "reader_test").isEmpty())
    }

    @Test fun localChaptersRememberIndependentPagesAcrossShelfReopens() = runBlocking {
        val dir = context.filesDir.resolve("local/book")
        for (ep in 1..2) {
            val folder = dir.resolve("images/$ep").apply { mkdirs() }
            for (n in 1..3) folder.resolve("$n.png").writeBytes(png)
        }
        dir.resolve("record.json").writeText("""{"title":"Book","chapterIds":["b","c"]}""")
        db.localComicDao().upsert(LocalComicEntity("id", "local", "Book", directory = dir.path,
            cover = "", createdAt = 0, chaptersJson = """{"b":"B","c":"C"}""",
            downloadedChaptersJson = """["b","c"]"""))
        vm.start("local", "id", 1, 1, null, resume = true)
        val first = awaitChapter()
        vm.seek(2)
        awaitProgress(1, 2)
        vm.select(ReaderStateMachine.Target(first.book.resolve(2, null)))
        assertEquals(1, awaitChapter().page)
        vm.seek(3)
        awaitProgress(2, 3)
        newEntry()
        vm.start("local", "id", 1, 1, null, resume = true)
        assertEquals("c", awaitChapter().chapter.id)
        assertEquals(3, awaitChapter().page)
        vm.select(ReaderStateMachine.Target(first.chapter))
        assertEquals(2, awaitChapter().page)
        assertEquals(listOf("b", "c"), history.positions("id", "local").map { it.eid })
    }
}
