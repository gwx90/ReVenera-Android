package com.github.gwx90.revenera.feature.reader

import android.view.KeyEvent
import com.github.gwx90.revenera.core.database.entity.LocalComicEntity
import com.github.gwx90.revenera.core.model.ComicChapters
import com.github.gwx90.revenera.core.model.ComicDetails
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.core.model.ReaderMode
import com.github.gwx90.revenera.feature.details.data.chapterItems
import com.github.gwx90.revenera.feature.details.data.isRead
import com.github.gwx90.revenera.feature.details.data.loadDetails
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class ReaderContractTest : ReaderFixture() {
    @Test
    fun directReadingResolvesImportedChapterBeforeRecordingTheFirstPage() = runBlocking {
        install()
        val book = "a9bd6fc8ae28815cfcc6f9b545342802ebd7b9e6a97ee28e68194ad903841e43"
        val chapter = "6fbd32a573adc72e365e25d98f88cce2ab586fe3ec0544d5c1748d6fda85ffef"
        val mark = """[{"book":"$book","chapter":"$chapter","page":2,"total":3,"importedAt":1}]"""
        settings.applyPortable(mark) { it }
        vm.start("reader_test", "id", 1, 1, null)
        val restored = awaitChapter()
        assertEquals("c", restored.chapter.id)
        assertEquals(2, restored.page)
        assertEquals("https://reader.invalid/c/2", restored.pages.key(restored.page))
        assertEquals(2, awaitProgress(2, 2).chapterGroup)
        assertEquals("", settings.pendingBookmarks())
    }

    @Test
    fun imageFavoriteRestoresOriginalPageAcrossRotationModeCanvasAndDiscussion() = runBlocking {
        install()
        settings.update { it.copy(
            readerMode = ReaderMode.GALLERY_RIGHT_TO_LEFT,
            readerScreenPicNumberForLandscape = 2, readerScreenPicNumberForPortrait = 1,
            showSingleImageOnFirstPage = true, showChapterCommentsAtEnd = true,
        ) }
        vm.start("reader_test", "id", 2, 3, null, favoriteEid = "b")
        val portrait = awaitChapter()
        assertEquals("b", portrait.chapter.id)
        assertEquals(2, portrait.item(3).ep)
        assertEquals(2, awaitProgress(1, 3).chapterGroup)
        vm.rotate(true)
        vm.visible(portrait, 1)
        val wide = awaitChapter()
        assertEquals(2..3, wide.layout.images(wide.screen))
        assertEquals(3, wide.layout.at(wide.screen, .1f))
        vm.mode(ReaderMode.CONTINUOUS_TOP_TO_BOTTOM)
        assertEquals(3, awaitChapter().screen)
        vm.mode(ReaderMode.GALLERY_RIGHT_TO_LEFT)
        vm.canvas(ReaderCanvas.NATIVE_RECYCLER_SUBSAMPLING)
        assertEquals(wide.layout, awaitChapter().layout)
        vm.turn(1)
        val footer = awaitChapter()
        assertTrue(footer.footer)
        assertSame(wide.thread, footer.thread)
        assertEquals(3, history.find("id", "reader_test")?.page)
        vm.turn(-1)
        vm.rotate(false)
        assertEquals(3, awaitChapter().screen)
        assertFalse(awaitChapter().footer)
    }

    private suspend fun downloadB(flatPair: Boolean = false) {
        val dir = context.filesDir.resolve("local/partial")
        val ids = if (flatPair) """["a","b"]""" else """["b"]"""
        for (ep in 1..(if (flatPair) 2 else 1)) {
            val folder = dir.resolve("images/$ep").apply { mkdirs() }
            for (n in 1..2) folder.resolve("$n.png").writeBytes(png)
        }
        dir.resolve("record.json").writeText("""{"title":"Book","chapterIds":$ids}""")
        db.localComicDao().upsert(LocalComicEntity(
            "id", "reader_test", "Book", subtitle = "Pen", tagsJson = """["Ink"]""",
            directory = dir.path, cover = "cover", createdAt = 1,
            chaptersJson = if (flatPair) """{"a":"A","b":"B"}""" else """{"A":{"a":"A"},"B":{"b":"B"}}""",
            downloadedChaptersJson = ids,
        ))
    }

    @Test
    fun selectedOnlineChapterMissingFromOldIndexUsesItsActualEid() = runBlocking {
        downloadB()
        val details = install().loadDetails("id")
        val selected = chapterItems(checkNotNull(details.chapters), groupIndex = 1).last()
        assertEquals("c", selected.id)
        vm.start("reader_test", "id", 2, 1, 2, detailEid = selected.id, initialDetails = details)
        val state = awaitChapter()
        assertEquals("c", state.chapter.id)
        assertEquals("https://reader.invalid/c/1", state.pages.key(1))
        assertEquals(2, awaitProgress(2, 1).chapterGroup)
        assertEquals(3, state.item(1).ep)
    }

    @Test
    fun restoredSelectionResolvesEidAgainstFreshIndexAndKeepsPage() = runBlocking {
        downloadB()
        install()
        vm.start("reader_test", "id", 1, 2, 2, detailEid = "c")
        val state = awaitChapter()
        assertEquals("https://reader.invalid/c/2", state.pages.key(state.page))
        assertEquals(2, awaitProgress(2, 2).chapterGroup)
    }

    @Test
    fun removedEidNeverSubstitutesNeighbourOrWritesProgress() = runBlocking {
        downloadB()
        install()
        vm.start("reader_test", "id", 1, 1, 2, detailEid = "gone")
        assertTrue(withTimeout(5000) { vm.state.first { it !is ReaderState.Loading } } is ReaderState.Error)
        assertNull(history.find("id", "reader_test"))
        assertTrue(entryState.keys().isEmpty())
    }

    @Test
    fun changingChapterPreservesOnlyTheKnownLegacyIdAcrossInsertions() = runBlocking {
        val details = install("{a:'A', x:'X', b:'B', c:'C'}").loadDetails("id")
        history.recordVisit(HistoryRecord("id", "Book", "", 1, "reader_test", ep = 2,
            eid = "b", readEpisodes = setOf("2")))
        vm.start("reader_test", "id", 4, 1, null, detailEid = "c", initialDetails = details)
        val state = awaitChapter()
        val saved = history.find("id", "reader_test")!!
        assertEquals(listOf("b", "c"), state.book.chapters.filter { it.isRead(saved) }.map { it.id })
        val latest = ComicChapters.Flat(linkedMapOf("a" to "A", "x" to "X", "y" to "Y", "b" to "B", "c" to "C"))
        assertEquals(listOf("b", "c"), chapterItems(latest, null).filter { it.isRead(saved) }.map { it.id })
    }

    @Test
    fun repeatedIdsMarkOnlyTheSelectedGroup() = runBlocking {
        val details = install("{A:{b:'First'}, B:{b:'Second'}}").loadDetails("id")
        vm.start("reader_test", "id", 1, 1, 2, detailEid = "b", initialDetails = details)
        val state = awaitChapter()
        val saved = history.find("id", "reader_test")!!
        assertEquals(2, saved.chapterGroup)
        assertEquals(listOf(2), state.book.chapters.filter { it.isRead(saved) }.map { it.group })
        val chapters = checkNotNull(details.chapters)
        assertFalse(chapterItems(chapters, 0).single().isRead(saved))
        assertTrue(chapterItems(chapters, 1).single().isRead(saved))
    }

    @Test
    fun reorderedOnlineSelectionUsesDownloadedBytesButOnlinePosition() = runBlocking {
        downloadB()
        val details = ComicDetails("id", "reader_test", "Book", "",
            chapters = ComicChapters.Flat(linkedMapOf("a" to "A", "c" to "C", "b" to "B")))
        vm.start("reader_test", "id", 3, 2, null, detailEid = "b", initialDetails = details)
        val state = awaitChapter()
        assertEquals("b", state.chapter.id)
        assertEquals("", state.pages.key(2))
        assertNull(awaitProgress(3, 2).chapterGroup)
        assertEquals(3, state.item(2).ep)
        newEntry()
        vm.start("reader_test", "id", 3, 2, null)
        val resumed = awaitChapter()
        assertEquals("b", resumed.chapter.id)
        assertNull(resumed.history.chapterGroup)
        assertEquals(marks("b"), resumed.history.readEpisodes)
    }

    @Test
    fun resumeFromHomeAndHistoryReopensCWithoutMarkingBRead() = runBlocking {
        downloadB(flatPair = true)
        val details = install("{a:'A', b:'B', c:'C'}").loadDetails("id")
        vm.start("reader_test", "id", 3, 1, null, detailEid = "c", initialDetails = details)
        assertEquals("c", awaitChapter().chapter.id)
        for (records in listOf(history.observeRecent(1), history.observeAll())) {
            newEntry()
            val saved = records.first().single()
            vm.start(saved.sourceKey, saved.comicId, saved.ep, saved.page, saved.chapterGroup)
            val restored = awaitChapter()
            assertEquals("c", restored.chapter.id)
            assertEquals("https://reader.invalid/c/1", restored.pages.key(restored.page))
            val row = history.find("id", "reader_test")!!
            assertEquals("c", row.eid)
            assertEquals(3, row.ep)
            assertEquals(1, row.page)
            assertEquals(marks("c"), row.readEpisodes)
        }
    }

    @Test
    fun resumeMissingOnlineChapterPreservesTheLastGoodRow() = runBlocking {
        downloadB(flatPair = true)
        install("{a:'A', b:'B'}")
        val saved = HistoryRecord("id", "Book", "", 1, "reader_test", ep = 3, page = 2,
            readEpisodes = setOf("3"), eid = "c")
        history.recordVisit(saved)
        vm.start(saved.sourceKey, saved.comicId, saved.ep, saved.page, saved.chapterGroup)
        assertTrue(withTimeout(5000) { vm.state.first { it !is ReaderState.Loading } } is ReaderState.Error)
        assertEquals(saved, history.find("id", "reader_test"))
    }

    private suspend fun readReorderedB() {
        downloadB(flatPair = true)
        val details = ComicDetails("id", "reader_test", "Book", "",
            chapters = ComicChapters.Flat(linkedMapOf("a" to "A", "c" to "C", "b" to "B")))
        vm.start("reader_test", "id", 3, 1, null, detailEid = "b", initialDetails = details)
        assertEquals("b", awaitChapter().chapter.id)
        vm.turn(1)
        assertEquals("b", awaitProgress(3, 2).eid)
    }

    @Test
    fun resumeShelfAfterInsertionKeepsDownloadedBPageAndOnlineOrdinal() = runBlocking {
        readReorderedB()
        newEntry()
        vm.start("reader_test", "id", 1, 1, null, resume = true)
        val restored = awaitChapter()
        assertEquals("b", restored.chapter.id)
        assertEquals(2, restored.page)
        assertEquals("", restored.pages.key(2))
        val row = history.find("id", "reader_test")!!
        assertEquals("b", row.eid)
        assertEquals(3, row.ep)
        assertEquals(2, row.page)
        assertEquals(marks("b"), row.readEpisodes)
    }

    @Test
    fun resumeDetailsAfterProcessDeathKeepsOnlinePositionOnOlderDisk() = runBlocking {
        readReorderedB()
        store.clear()
        vm.start("reader_test", "id", 3, 1, null, detailEid = "b")
        val restored = awaitChapter()
        assertEquals("b", restored.chapter.id)
        val row = history.find("id", "reader_test")!!
        assertEquals(3, row.ep)
        assertEquals(2, row.page)
        assertEquals(marks("b"), row.readEpisodes)
    }

    @Test
    fun restoredDetailEntryDoesNotReplayInitialChapter() = runBlocking {
        checkChapterRestore(fromFavorite = false)
    }

    @Test
    fun restoredImageFavoriteEntryDoesNotReplayInitialChapter() = runBlocking {
        checkChapterRestore(fromFavorite = true)
    }

    private suspend fun checkChapterRestore(fromFavorite: Boolean) {
        downloadB(flatPair = true)
        val details = ComicDetails("id", "reader_test", "Book", "",
            chapters = ComicChapters.Flat(linkedMapOf("a" to "A", "b" to "B")))
        fun openA(snapshot: ComicDetails? = null) {
            if (fromFavorite) vm.start("reader_test", "id", 1, 1, null, favoriteEid = "a")
            else vm.start("reader_test", "id", 1, 1, null, detailEid = "a", initialDetails = snapshot)
        }

        openA(details)
        val first = awaitChapter()
        assertEquals("a", first.chapter.id)
        vm.select(ReaderStateMachine.Target(first.book.resolve(2, null)))
        assertEquals("b", awaitChapter().chapter.id)
        vm.seek(2)
        val saved = awaitProgress(2, 2)
        assertEquals("b", saved.eid)
        assertEquals(marks("a", "b"), saved.readEpisodes)

        store.clear()
        openA()
        val restored = awaitChapter()
        assertEquals("b", restored.chapter.id)
        assertEquals(2, restored.page)
        assertEquals(saved, history.find("id", "reader_test"))

        newEntry()
        openA(details)
        val selected = awaitChapter()
        assertEquals("a", selected.chapter.id)
        assertEquals(1, selected.page)
        assertEquals("a", awaitProgress(1, 1).eid)
    }

    @Test
    fun restoredEntryWithoutEidUsesSavedGroupAndPage() = runBlocking {
        install("{A: {b:'B'}, B: {c:'C'}}")
        vm.start("reader_test", "id", 1, 1, 1)
        val first = awaitChapter()
        vm.select(ReaderStateMachine.Target(first.book.resolve(1, 2), 2))
        val legacy = awaitChapter().history.copy(eid = null)
        history.recordVisit(legacy)
        store.clear()
        vm.start("reader_test", "id", 1, 1, 1)
        val restored = awaitChapter()
        assertEquals("c", restored.chapter.id)
        assertEquals(2, restored.page)
        assertEquals(legacy, history.find("id", "reader_test"))
    }

    @Test
    fun firstShelfOpenReadsOnlyDownloadedChapterWithoutSource() = runBlocking {
        downloadB()
        vm.start("reader_test", "id", 1, 1, null, resume = true)
        val state = awaitChapter()
        assertEquals("b", state.chapter.id)
        assertEquals(2, awaitProgress(1, 1).chapterGroup)
        assertEquals(2, state.pages.count)
        state.pages.bindFirst().first.close()
        assertFavorite("Pen", listOf("Ink"))
    }

    @Test
    fun shelfAfterDetailsVisitSkipsUndownloadedChapter() = runBlocking {
        downloadB()
        history.recordMetadataVisit("id", "reader_test", "Book", "", "", 1, 1)
        vm.start("reader_test", "id", 1, 1, null, resume = true)
        assertEquals("b", awaitChapter().chapter.id)
        assertEquals(marks("b"), awaitProgress(1, 1).readEpisodes)
    }

    @Test
    fun missingResumeChapterCannotTransferItsPageToFallback() = runBlocking {
        downloadB()
        history.recordVisit(HistoryRecord("id", "Book", "", 1, "reader_test", ep = 2, page = 2, chapterGroup = 2))
        vm.start("reader_test", "id", 1, 1, null, resume = true)
        val state = awaitChapter()
        assertEquals("b", state.chapter.id)
        assertEquals(1, state.page)
        assertEquals(2, awaitProgress(1, 1).chapterGroup)
    }

    @Test
    fun validShelfResumePreservesDownloadedPage() = runBlocking {
        downloadB()
        history.recordVisit(HistoryRecord("id", "Book", "", 1, "reader_test", page = 2, chapterGroup = 2))
        vm.start("reader_test", "id", 1, 1, null, resume = true)
        val state = awaitChapter()
        assertEquals("b", state.chapter.id)
        assertEquals(2, state.page)
    }

    @Test
    fun volumeTurnsPagesAndChaptersAndProgressIsAOneRowWalUpdate() = runBlocking {
        assertFalse(volume.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN)))
        val first = open()
        assertEquals("b", first.chapter.id)
        db.openHelper.readableDatabase.query("PRAGMA journal_mode").use {
            assertTrue(it.moveToFirst())
            assertEquals("wal", it.getString(0))
        }
        val saved = preferences.readBytes()
        volume.listener = vm::turn
        fun press(code: Int) {
            assertTrue(volume.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, code)))
            assertTrue(volume.dispatch(KeyEvent(KeyEvent.ACTION_UP, code)))
        }
        assertFalse(volume.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
        press(KeyEvent.KEYCODE_VOLUME_DOWN)
        val record = awaitProgress(1, 2)
        assertEquals("Book", record.title)
        assertEquals(2, record.chapterGroup)
        assertEquals(3, record.maxPage)
        assertEquals(marks("b"), record.readEpisodes)
        press(KeyEvent.KEYCODE_VOLUME_DOWN)
        press(KeyEvent.KEYCODE_VOLUME_DOWN)
        assertEquals("c", awaitChapter().chapter.id)
        vm.visible(first, 3)
        assertEquals(1, awaitChapter().page)
        assertEquals(marks("b", "c"), awaitProgress(2, 1).readEpisodes)
        press(KeyEvent.KEYCODE_VOLUME_UP)
        assertEquals(3, awaitChapter().page)
        awaitProgress(1, 3)
        assertTrue(saved.contentEquals(preferences.readBytes()))
    }

    @Test
    fun autoHonorsDelayAndStopsAtTheLastPage() = runBlocking {
        open()
        vm.auto(0)
        main.scheduler.advanceTimeBy(999)
        assertEquals(1, awaitChapter().page)
        main.scheduler.advanceTimeBy(1002)
        assertEquals(3, awaitChapter().page)
        assertFalse(awaitChapter().auto)
        main.scheduler.advanceTimeBy(60000)
        assertEquals("b", awaitChapter().chapter.id)
        awaitProgress(1, 3)
        Unit
    }
}
