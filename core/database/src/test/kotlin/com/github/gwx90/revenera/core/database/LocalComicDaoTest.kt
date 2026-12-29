package com.github.gwx90.revenera.core.database

import com.github.gwx90.revenera.core.database.mapper.toEntity
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.model.ComicChapters
import com.github.gwx90.revenera.core.model.LocalComic
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LocalComicDaoTest {

    private lateinit var db: ReVeneraDatabase

    @Before
    fun setUp() {
        db = TestDatabases.createInMemory()
    }

    @After
    fun tearDown() = db.close()

    private fun flatComic(id: String, createdAt: Long) = LocalComic(
        comicId = id,
        title = "local-$id",
        directory = "local/$id",
        cover = "cover.jpg",
        createdAtEpochMs = createdAt,
        tags = listOf("tag"),
        chapters = ComicChapters.Flat(linkedMapOf("c1" to "1", "c2" to "2")),
        downloadedChapters = setOf("c1"),
    )

    @Test
    fun countTracksBooksAcrossSourcesWithoutCountingMetadataEdits() = runBlocking {
        val dao = db.localComicDao()
        val book = flatComic("same", 1L).toEntity()
        withTimeout(10_000) {
            val counts = dao.observeCount().distinctUntilChanged().produceIn(this)
            assertEquals(0, counts.receive())
            dao.upsert(book)
            assertEquals(1, counts.receive())
            dao.upsert(book.copy(title = "updated"))
            dao.upsert(book.copy(sourceKey = "remote", directory = "downloads/same"))
            assertEquals(2, counts.receive())
            dao.delete(book.comicId, book.sourceKey)
            assertEquals(1, counts.receive())
            counts.cancel()
        }
    }

    @Test
    fun localComicKeepsChapterShapeAndOrder() = runBlocking {
        val dao = db.localComicDao()
        dao.upsert(flatComic("a", 10L).toEntity())
        val stored = dao.find("a", "local")!!.toModel()
        assertEquals(listOf("c1", "c2"), (stored.chapters as ComicChapters.Flat).chapterIds)
        assertEquals(setOf("c1"), stored.downloadedChapters)
        assertEquals(listOf("tag"), stored.tags)
    }

    @Test
    fun groupedChaptersSurviveRoundTrip() = runBlocking {
        val dao = db.localComicDao()
        val grouped = ComicChapters.Grouped(
            linkedMapOf("卷1" to linkedMapOf("e1" to "1", "e2" to "2")),
        )
        dao.upsert(flatComic("b", 20L).copy(chapters = grouped).toEntity())
        val stored = dao.find("b", "local")!!.toModel()
        assertEquals(grouped, stored.chapters)
    }

    @Test
    fun flowOrdersByCreationDescendingAndDownloadedChaptersUpdate() = runBlocking {
        val dao = db.localComicDao()
        dao.upsert(flatComic("older", 1L).toEntity())
        dao.upsert(flatComic("newer", 2L).toEntity())
        val rows = withTimeout(10_000) { dao.observeAll().first() }
        assertEquals(listOf("newer", "older"), rows.map { it.comicId })

        dao.updateDownloadedChapters("older", "local", "[\"c1\",\"c2\"]")
        assertEquals(setOf("c1", "c2"), dao.find("older", "local")!!.toModel().downloadedChapters)
        assertEquals(1, dao.delete("older", "local"))
        assertNull(dao.find("older", "local"))
        assertEquals(1, dao.count())
    }
}
