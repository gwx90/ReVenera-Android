package com.github.gwx90.revenera.core.database

import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.model.HistoryRecord
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistoryRepositoryTest {

    private lateinit var db: ReVeneraDatabase
    private lateinit var repository: HistoryRepository

    @Before
    fun setUp() {
        db = TestDatabases.createInMemory()
        repository = HistoryRepository(db.historyDao())
    }

    @After
    fun tearDown() = db.close()

    private fun record(
        id: String,
        sourceKey: String = "picacg",
        title: String = "comic-$id",
        updatedAt: Long = 1_000L,
        ep: Int = 1,
        page: Int = 1,
    ) = HistoryRecord(
        comicId = id,
        title = title,
        cover = "https://example.com/$id.jpg",
        updatedAtEpochMs = updatedAt,
        sourceKey = sourceKey,
        ep = ep,
        page = page,
    )

    @Test
    fun observesRecordsNewestFirst() = runBlocking {
        repository.recordVisit(record("a", updatedAt = 100L))
        repository.recordVisit(record("b", updatedAt = 300L))
        repository.recordVisit(record("c", updatedAt = 200L))

        val all = withTimeout(10_000) { repository.observeAll().first() }
        assertEquals(listOf("b", "c", "a"), all.map { it.comicId })
        val recent = withTimeout(10_000) { repository.observeRecent(2).first() }
        assertEquals(listOf("b", "c"), recent.map { it.comicId })
        assertEquals(3, withTimeout(10_000) { repository.observeCount().first() })
        assertEquals("comic-b", all.first().title)
    }

    @Test
    fun crossSourceSameComicIdStayIndependent() = runBlocking {
        repository.recordVisit(record("7", sourceKey = "picacg", title = "remote"))
        repository.recordVisit(record("7", sourceKey = "local", title = "local"))

        assertEquals("remote", repository.find("7", "picacg")!!.title)
        assertEquals("local", repository.find("7", "local")!!.title)
        assertNull(repository.find("7", "jm"))
    }

    @Test
    fun progressWriteUpdatesOnlyTheHotColumns() = runBlocking {
        repository.recordVisit(
            record("x", updatedAt = 10L).copy(maxPage = 40, readEpisodes = setOf("1")),
        )

        repository.updateProgress(
            comicId = "x",
            sourceKey = "picacg",
            ep = 12,
            page = 7,
            chapterGroup = 2,
            readEpisodes = setOf("1", "2", "1-3"),
            updatedAt = 5_000L,
        )

        val stored = repository.find("x", "picacg")!!
        assertEquals(12, stored.ep)
        assertEquals(7, stored.page)
        assertEquals(2, stored.chapterGroup)
        assertEquals(setOf("1", "2", "1-3"), stored.readEpisodes)
        assertEquals(5_000L, stored.updatedAtEpochMs)
        // Metadata written on open is preserved by the progress write.
        assertEquals("comic-x", stored.title)
        assertEquals(40, stored.maxPage)
    }

    @Test
    fun progressOnMissingEntryCreatesPlaceholderThenVisitBackfills() = runBlocking {
        repository.updateProgress(
            comicId = "new",
            sourceKey = "jm",
            ep = 3,
            page = 2,
            chapterGroup = null,
            readEpisodes = emptySet(),
            updatedAt = 2_000L,
            eid = "b",
        )
        val placeholder = repository.find("new", "jm")!!
        assertEquals("", placeholder.title)
        assertEquals(3, placeholder.ep)
        assertEquals(2, placeholder.page)
        assertEquals("b", placeholder.eid)

        // A real visit replaces the placeholder and carries its own resume point.
        repository.recordVisit(record("new", sourceKey = "jm", title = "backfilled", ep = 4))
        val filled = repository.find("new", "jm")!!
        assertEquals("backfilled", filled.title)
        assertEquals(4, filled.ep)
        assertNull(filled.eid)
        assertEquals("https://example.com/new.jpg", filled.cover)
    }

    @Test
    fun metadataVisitPreservesTheReadingPosition() = runBlocking {
        repository.recordVisit(
            record("m", updatedAt = 10L, ep = 3, page = 7).copy(
                eid = "c",
                chapterGroup = 2,
                readEpisodes = setOf("1", "2"),
                maxPage = 40,
            ),
        )

        repository.recordMetadataVisit(
            comicId = "m",
            sourceKey = "picacg",
            title = "new title",
            cover = "cover-2",
            subtitle = "new sub",
            updatedAtEpochMs = 9_000L,
            defaultChapterGroup = 1,
            maxPage = null,
        )

        val stored = repository.find("m", "picacg")!!
        assertEquals("new title", stored.title)
        assertEquals("cover-2", stored.cover)
        assertEquals("new sub", stored.subtitle)
        assertEquals(9_000L, stored.updatedAtEpochMs)
        // Progress columns survive a details-page visit untouched.
        assertEquals("c", stored.eid)
        assertEquals(3, stored.ep)
        assertEquals(7, stored.page)
        assertEquals(2, stored.chapterGroup)
        assertEquals(setOf("1", "2"), stored.readEpisodes)
        assertEquals(40, stored.maxPage)
    }

    @Test
    fun metadataVisitBackfillsOnlyAMissingChapterGroup() = runBlocking {
        repository.recordVisit(record("g", updatedAt = 10L, ep = 5, page = 2))

        repository.recordMetadataVisit(
            comicId = "g",
            sourceKey = "picacg",
            title = "grouped",
            cover = "cover",
            subtitle = "",
            updatedAtEpochMs = 11L,
            defaultChapterGroup = 2,
            maxPage = 30,
        )

        val stored = repository.find("g", "picacg")!!
        assertEquals(2, stored.chapterGroup)
        assertEquals(5, stored.ep)
        assertEquals(2, stored.page)
        assertEquals(30, stored.maxPage)

        // A second visit must not rewrite a group that is already set.
        repository.recordMetadataVisit(
            comicId = "g",
            sourceKey = "picacg",
            title = "grouped",
            cover = "cover",
            subtitle = "",
            updatedAtEpochMs = 12L,
            defaultChapterGroup = 1,
            maxPage = null,
        )
        assertEquals(2, repository.find("g", "picacg")!!.chapterGroup)
    }

    @Test
    fun metadataVisitCreatesTheInitialEntry() = runBlocking {
        repository.recordMetadataVisit(
            comicId = "fresh",
            sourceKey = "jm",
            title = "brand new",
            cover = "cover",
            subtitle = "sub",
            updatedAtEpochMs = 1_000L,
            defaultChapterGroup = 3,
            maxPage = 12,
        )

        val stored = repository.find("fresh", "jm")!!
        assertEquals("brand new", stored.title)
        assertEquals(1, stored.ep)
        assertEquals(1, stored.page)
        assertEquals(3, stored.chapterGroup)
        assertEquals(12, stored.maxPage)
        assertTrue(stored.readEpisodes.isEmpty())
    }

    @Test
    fun metadataVisitNeverOverwritesAKnownMaxPage() = runBlocking {
        // Reader already recorded 31/40; a details page reporting 12 must not win.
        repository.recordVisit(
            record("cap", updatedAt = 10L, ep = 31, page = 7).copy(maxPage = 40),
        )

        repository.recordMetadataVisit(
            comicId = "cap",
            sourceKey = "picacg",
            title = "cap",
            cover = "cover",
            subtitle = "",
            updatedAtEpochMs = 11L,
            defaultChapterGroup = null,
            maxPage = 12,
        )

        val stored = repository.find("cap", "picacg")!!
        assertEquals(40, stored.maxPage)
        assertEquals(31, stored.ep)
        assertEquals(7, stored.page)
    }

    @Test
    fun metadataVisitOnlyFillsAMissingMaxPage() = runBlocking {
        repository.recordVisit(record("nul", updatedAt = 10L).copy(maxPage = null))

        repository.recordMetadataVisit(
            comicId = "nul",
            sourceKey = "picacg",
            title = "nul",
            cover = "cover",
            subtitle = "",
            updatedAtEpochMs = 11L,
            defaultChapterGroup = null,
            maxPage = 12,
        )

        assertEquals(12, repository.find("nul", "picacg")!!.maxPage)
    }

    @Test
    fun readerVisitsStillOwnTheMaxPage() = runBlocking {
        repository.recordVisit(record("own", updatedAt = 10L).copy(maxPage = 40))
        // The reader's full visit is what is allowed to change a known max page.
        repository.recordVisit(record("own", updatedAt = 20L).copy(maxPage = 55))
        assertEquals(55, repository.find("own", "picacg")!!.maxPage)

        repository.recordMetadataVisit(
            comicId = "own",
            sourceKey = "picacg",
            title = "own",
            cover = "cover",
            subtitle = "",
            updatedAtEpochMs = 21L,
            defaultChapterGroup = null,
            maxPage = 12,
        )
        assertEquals(55, repository.find("own", "picacg")!!.maxPage)
    }

    @Test
    fun observeOneIgnoresOtherComicsAndTracksItsOwnRow() = runBlocking {
        repository.recordVisit(record("x", sourceKey = "jm", ep = 1, page = 1))
        val emissions = java.util.concurrent.CopyOnWriteArrayList<HistoryRecord?>()
        val job = launch { repository.observeOne("x", "jm").collect { emissions.add(it) } }
        withTimeout(10_000) { while (emissions.isEmpty()) delay(10) }
        assertEquals(1, emissions.size)

        // A write to another row re-runs the query but must not reach the collector.
        repository.recordVisit(record("y", sourceKey = "jm", updatedAt = 5_000L))
        delay(300)
        assertEquals(1, emissions.size)

        repository.updateProgress(
            comicId = "x",
            sourceKey = "jm",
            ep = 4,
            page = 9,
            chapterGroup = null,
            readEpisodes = emptySet(),
            updatedAt = 6_000L,
        )
        withTimeout(10_000) { while (emissions.lastOrNull()?.ep != 4) delay(10) }
        assertEquals(9, emissions.last()!!.page)
        job.cancel()
    }

    @Test
    fun deleteAndClear() = runBlocking {
        repository.recordVisit(record("a"))
        repository.recordVisit(record("b", sourceKey = "jm"))

        assertTrue(repository.delete("a", "picacg"))
        assertEquals(1, withTimeout(10_000) { repository.observeCount().first() })
        assertEquals("jm", repository.observeAll().first().single().sourceKey)

        repository.clear()
        assertTrue(withTimeout(10_000) { repository.observeAll().first() }.isEmpty())
        assertEquals(0, withTimeout(10_000) { repository.observeCount().first() })
    }
}
