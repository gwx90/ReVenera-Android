package com.github.gwx90.revenera.feature.reader

import com.github.gwx90.revenera.core.database.dao.ImageFavoriteDao
import com.github.gwx90.revenera.core.database.entity.LocalComicEntity
import com.github.gwx90.revenera.core.database.repository.LocalFavoritesRepository
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.model.MoveFavoriteAfterRead
import com.github.gwx90.revenera.feature.details.data.chapterItems
import com.github.gwx90.revenera.feature.details.data.isCurrent
import com.github.gwx90.revenera.feature.details.data.isRead
import com.github.gwx90.revenera.feature.details.data.loadDetails
import com.github.gwx90.revenera.feature.details.data.searchPage
import com.github.gwx90.revenera.feature.details.ui.ComicDetailsUiState
import com.github.gwx90.revenera.feature.details.ui.toComic
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class ReaderFavoritesTest : ReaderFixture() {
    @Test
    fun pageFavoriteOnlyEmitsCompletedChangesAndDoesNotReplay() = runBlocking {
        open()
        val events = async(start = CoroutineStart.UNDISPATCHED) { vm.favoriteEvents.take(2).toList() }
        vm.favorite(0)
        vm.favorite(1)
        assertEquals("已收藏图片", withTimeout(5000) { vm.messages.first() })
        vm.favorite(1)
        assertEquals("已取消图片收藏", withTimeout(5000) { vm.messages.first() })
        assertEquals(listOf(PageFavoriteEvent(1, true), PageFavoriteEvent(2, false)),
            withTimeout(5000) { events.await() })
        vm.rotate(true)
        assertTrue(vm.favoriteEvents.replayCache.isEmpty())
        val next = async(start = CoroutineStart.UNDISPATCHED) { vm.favoriteEvents.first() }
        vm.favorite(1)
        assertEquals(PageFavoriteEvent(3, true), withTimeout(5000) { next.await() })
    }

    @Test
    fun pageFavoriteSkipsErrorsAndCancelledChapterReads() = runBlocking {
        val dao = favoriteDao
        val started = CompletableDeferred<Unit>()
        favoriteDao = object : ImageFavoriteDao by dao {
            var attempt = 0
            override fun observeItems(comicId: String, sourceKey: String) = when (++attempt) {
                1 -> error("读取失败")
                2 -> flow<Nothing> { started.complete(Unit); awaitCancellation() }
                else -> dao.observeItems(comicId, sourceKey)
            }
        }
        val first = open()
        val result = async(start = CoroutineStart.UNDISPATCHED) { vm.favoriteEvents.first() }
        vm.favorite(1)
        assertEquals("读取失败", withTimeout(5000) { vm.messages.first() })
        vm.favorite(1)
        withTimeout(5000) { started.await() }
        vm.select(ReaderStateMachine.Target(first.book.resolve(2, 2)))
        assertEquals("c", awaitChapter().chapter.id)
        vm.favorite(1)
        assertEquals(PageFavoriteEvent(1, true), withTimeout(5000) { result.await() })
        assertEquals("已收藏图片", withTimeout(5000) { vm.messages.first() })
    }

    @Test
    fun firstFavoriteKeepsSourceArtistAndNamespacedTags() = runBlocking {
        open()
        assertFavorite("Ink", listOf("Artist:Ink"))
    }

    @Test
    fun offlineFavoriteUsesPhysicalOrderAndExtractionOutlivesChapterWhenTiled() = runBlocking {
        val dir = context.filesDir.resolve("local/book")
        for (ep in 1..2) {
            val folder = dir.resolve("images/$ep").apply { mkdirs() }
            folder.resolve("1.png").writeBytes(if (ep == 1) png else png + 1.toByte())
        }
        dir.resolve("record.json").writeText("""{"title":"Book","chapterIds":["b","a"]}""")
        db.localComicDao().upsert(LocalComicEntity(
            "book", "offline", "Book", directory = dir.path, cover = "cover", createdAt = 1,
            chaptersJson = """{"a":"One","b":"Two"}""", downloadedChaptersJson = """["a","b"]""",
        ))
        vm.start("offline", "book", 2, 1, null, favoriteEid = "b")
        val state = awaitChapter()
        assertEquals(2, state.chapter.ep)
        val (_, image) = state.pages.bindFirst()
        val temp = checkNotNull(image.file)
        val tile = checkNotNull(image.lease.acquire())
        store.clear()
        assertTrue(temp.inputStream().use { it.readNBytes(png.size + 1) }.contentEquals(png))
        tile.close()
        assertFalse(temp.exists())
    }

    @Test
    fun readingMovesOnlyMatchingFavoritesOncePerEntry() = runBlocking {
        val favorites = LocalFavoritesRepository(db.favoriteDao())
        val book = Comic("id", "Book", "reader_test")
        val other = book.copy(sourceKey = "other")
        val last = book.copy(id = "last")
        for (folder in listOf("A", "B")) {
            for (comic in listOf(other, book, last)) favorites.addToFolder(folder, comic)
        }
        suspend fun order(folder: String) = favorites.folderItems(folder).map { it.sourceKey to it.comicId }
        val original = order("A")
        settings.update { it.copy(moveFavoriteAfterRead = MoveFavoriteAfterRead.START) }
        install()
        vm.start("reader_test", "id", 1, 1, 1) // The test source cannot load chapter A.
        assertTrue(withTimeout(5000) { vm.state.first { it !is ReaderState.Loading } } is ReaderState.Error)
        assertEquals(original, order("A"))

        newEntry()
        vm.start("reader_test", "id", 1, 1, 2)
        val first = awaitChapter()
        for (folder in listOf("A", "B")) assertEquals(listOf(original[1], original[0], original[2]), order(folder))

        settings.update { it.copy(moveFavoriteAfterRead = MoveFavoriteAfterRead.END) }
        vm.seek(2)
        awaitProgress(1, 2)
        vm.select(ReaderStateMachine.Target(first.book.resolve(2, 2)))
        assertEquals("c", awaitChapter().chapter.id)
        store.clear()
        vm.start("reader_test", "id", 1, 1, 2)
        assertEquals("c", awaitChapter().chapter.id)
        assertEquals(original[1], order("A").first())

        newEntry()
        vm.start("reader_test", "id", 2, 1, 2)
        awaitChapter()
        for (folder in listOf("A", "B")) assertEquals(listOf(original[0], original[2], original[1]), order(folder))

        settings.update { it.copy(moveFavoriteAfterRead = MoveFavoriteAfterRead.NONE) }
        val before = favorites.folderItems("A")
        newEntry()
        vm.start("reader_test", "id", 2, 1, 2)
        awaitChapter()
        assertEquals(before, favorites.folderItems("A"))
    }

    @Test
    fun favoriteResumesTheGroupedChapterSelectedFromSearchDetails() = runBlocking {
        val source = install()
        val hit = source.searchPage("Book", emptyList(), 1).comics.single()
        val details = source.loadDetails(hit.id)
        val favorites = LocalFavoritesRepository(db.favoriteDao())
        val folder = favorites.quickFavorite(details.toComic())
        val chapters = checkNotNull(details.chapters)
        val selected = chapterItems(chapters, groupIndex = 1).first()
        val firstReader = vm
        firstReader.start(hit.sourceKey, hit.id, selected.ep, 1, selected.group)
        assertEquals(selected.id, awaitChapter().chapter.id)
        firstReader.turn(1)
        awaitProgress(1, 2)
        newEntry()

        val favorite = favorites.observeItems(folder).first().single()
        val saved = checkNotNull(history.find(favorite.comicId, favorite.sourceKey))
        assertEquals(marks("b"), saved.readEpisodes)
        assertTrue(selected.isRead(saved))
        assertTrue(selected.isCurrent(saved))
        assertFalse(chapterItems(chapters, groupIndex = 0).first().isRead(saved))
        val point = ComicDetailsUiState(history = saved).readingPoint
        assertNotSame(firstReader, vm)
        vm.start(favorite.sourceKey, favorite.comicId, point.ep, point.page, point.chapterGroup)
        val resumed = awaitChapter()
        assertEquals("b", resumed.chapter.id)
        assertEquals(2, resumed.page)
    }
}
