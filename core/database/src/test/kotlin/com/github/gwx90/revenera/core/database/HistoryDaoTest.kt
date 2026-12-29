package com.github.gwx90.revenera.core.database

import com.github.gwx90.revenera.core.database.mapper.toEntity
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.model.HistoryRecord
import kotlinx.coroutines.flow.first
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
class HistoryDaoTest {

    private lateinit var db: ReVeneraDatabase

    @Before
    fun setUp() {
        db = TestDatabases.createInMemory()
    }

    @After
    fun tearDown() = db.close()

    private fun record(
        id: String,
        sourceKey: String,
        title: String = "t",
        updatedAt: Long = 1_000L,
        ep: Int = 1,
        page: Int = 1,
    ) = HistoryRecord(
        comicId = id,
        title = title,
        cover = "cover",
        updatedAtEpochMs = updatedAt,
        sourceKey = sourceKey,
        ep = ep,
        page = page,
    )

    @Test
    fun sameComicIdFromTwoSourcesCoexist() = runBlocking {
        val dao = db.historyDao()
        dao.upsert(record("42", "picacg", title = "remote").toEntity())
        dao.upsert(record("42", "local", title = "local").toEntity())

        assertEquals(2, dao.count())
        assertEquals("remote", dao.find("42", "picacg")!!.title)
        assertEquals("local", dao.find("42", "local")!!.title)
        assertNull(dao.find("42", "jm"))
    }

    @Test
    fun flowOrdersByUpdatedAtDescending() = runBlocking {
        val dao = db.historyDao()
        dao.upsert(record("a", "local", updatedAt = 100L).toEntity())
        dao.upsert(record("b", "local", updatedAt = 300L).toEntity())
        dao.upsert(record("c", "local", updatedAt = 200L).toEntity())

        val rows = withTimeout(10_000) { dao.observeAll().first() }
        assertEquals(listOf("b", "c", "a"), rows.map { it.comicId })
        val recent = withTimeout(10_000) { dao.observeRecent(2).first() }
        assertEquals(listOf("b", "c"), recent.map { it.comicId })
    }

    @Test
    fun resumePositionRoundTripsWithReadEpisodes() = runBlocking {
        val dao = db.historyDao()
        dao.upsert(
            record("x", "jm", ep = 3, page = 7).copy(
                chapterGroup = 2,
                readEpisodes = setOf("1", "2", "1-3"),
                maxPage = 20,
            ).toEntity(),
        )
        val stored = dao.find("x", "jm")!!.toModel()
        assertEquals(3, stored.ep)
        assertEquals(7, stored.page)
        assertEquals(2, stored.chapterGroup)
        assertEquals(setOf("1", "2", "1-3"), stored.readEpisodes)
        assertEquals(20, stored.maxPage)

        dao.updateProgressRow("x", "jm", ep = 9, page = 1, chapterGroup = null, readEpisodes = "", updatedAt = 5_000L)
        val updated = dao.find("x", "jm")!!.toModel()
        assertEquals(9, updated.ep)
        assertNull(updated.chapterGroup)
        assertEquals(5_000L, updated.updatedAtEpochMs)
    }

    @Test
    fun deletingOneSourceKeepsTheOther() = runBlocking {
        val dao = db.historyDao()
        dao.upsert(record("7", "picacg").toEntity())
        dao.upsert(record("7", "ehentai").toEntity())
        assertEquals(1, dao.delete("7", "picacg"))
        assertEquals(1, dao.count())
        assertEquals("ehentai", dao.observeAll().first().single().sourceKey)
        assertEquals(1, dao.clear())
        assertEquals(0, dao.count())
    }
}
