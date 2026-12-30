package com.github.gwx90.revenera.core.database

import com.github.gwx90.revenera.core.database.mapper.toEntity
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.model.ImageFavoriteComic
import com.github.gwx90.revenera.core.model.ImageFavoriteItem
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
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
class ImageFavoriteDaoTest {

    private lateinit var db: ReVeneraDatabase

    @Before
    fun setUp() {
        db = TestDatabases.createInMemory()
    }

    @After
    fun tearDown() = db.close()

    private fun comic(sourceKey: String = "picacg") = ImageFavoriteComic(
        comicId = "123",
        title = "title",
        sourceKey = sourceKey,
        subtitle = "sub",
        author = "author",
        tags = listOf("a", "b"),
        translatedTags = listOf("甲", "乙"),
        updatedAtEpochMs = 42L,
        maxPage = 88,
        other = mapOf("key" to JsonPrimitive("value")),
    )

    private fun item(page: Int, eid: String = "e1", ep: Int = 1) = ImageFavoriteItem(
        comicId = "123",
        sourceKey = "picacg",
        eid = eid,
        ep = ep,
        epName = "chapter $ep",
        page = page,
        imageKey = "img-$page",
        epMaxPage = 20,
        isAutoFavorite = page == 2,
    )

    @Test fun reorderedDuplicatesCountOnceAndRemovalKeepsOtherChaptersAndBooks() = runBlocking {
        val dao = db.imageFavoriteDao()
        val original = item(2, "b", 2)
        val moved = original.copy(ep = 3, imageKey = "renewed")
        val others = listOf(
            original.copy(eid = "a"), original.copy(eid = ""), moved.copy(eid = ""),
            original.copy(comicId = "456"), original.copy(sourceKey = "other"),
        )
        dao.upsertComic(comic().toEntity())
        dao.upsertComic(comic().copy(comicId = "456").toEntity())
        dao.upsertComic(comic("other").toEntity())
        dao.upsertItems((others + original + moved).map { it.toEntity() })
        assertEquals(6, dao.observeCount().first())
        assertEquals(4, dao.observeItemCount("123", "picacg").first())
        dao.removePages(listOf(original.toEntity()))
        assertEquals(others.toSet(), dao.allItems().map { it.toModel() }.toSet())
        val legacy = original.copy(eid = "")
        dao.removePages(listOf(legacy.toEntity()))
        assertEquals(others.toSet() - legacy, dao.allItems().map { it.toModel() }.toSet())
    }

    @Test
    fun countTracksPicturesIncludingAutoCoversAndCascadeDeletes() = runBlocking {
        val dao = db.imageFavoriteDao()
        withTimeout(10_000) {
            val counts = dao.observeCount().distinctUntilChanged().produceIn(this)
            assertEquals(0, counts.receive())
            dao.upsertComic(comic().toEntity())
            dao.upsertItems(listOf(item(1), item(2)).map { it.toEntity() })
            assertEquals(2, counts.receive())
            dao.upsertComic(comic("other").toEntity())
            dao.upsertItem(item(1).copy(sourceKey = "other").toEntity())
            assertEquals(3, counts.receive())
            dao.deleteComic("123", "picacg")
            assertEquals(1, counts.receive())
            dao.deleteItem("123", "other", "e1", 1)
            assertEquals(0, counts.receive())
            counts.cancel()
        }
    }

    @Test
    fun comicAndItemsRoundTrip() = runBlocking {
        val dao = db.imageFavoriteDao()
        dao.upsertComic(comic().toEntity())
        dao.upsertItems(listOf(item(1), item(2), item(3, eid = "e2", ep = 2)).map { it.toEntity() })

        val stored = dao.findComic("123", "picacg")!!.toModel()
        assertEquals("title", stored.title)
        assertEquals(listOf("a", "b"), stored.tags)
        assertEquals(88, stored.maxPage)
        assertEquals("value", stored.other["key"]!!.toString().trim('"'))

        val items = withTimeout(10_000) { dao.observeItems("123", "picacg").first() }
        assertEquals(3, items.size)
        assertEquals(listOf(1, 2), items.filter { it.eid == "e1" }.map { it.page })
        assertEquals(listOf(3), items.filter { it.eid == "e2" }.map { it.page })
        assertTrue(items.first { it.page == 2 }.toModel().isAutoFavorite)

        val count = withTimeout(10_000) { dao.observeItemCount("123", "picacg").first() }
        assertEquals(3, count)
    }

    @Test
    fun deletingComicCascadesToItems() = runBlocking {
        val dao = db.imageFavoriteDao()
        dao.upsertComic(comic().toEntity())
        dao.upsertItems(listOf(item(1), item(2)).map { it.toEntity() })
        assertEquals(2, dao.allItems().size)

        assertEquals(1, dao.deleteComic("123", "picacg"))
        assertNull(dao.findComic("123", "picacg"))
        assertTrue(dao.allItems().isEmpty())
    }

    @Test
    fun singleItemDeleteKeepsSiblings() = runBlocking {
        val dao = db.imageFavoriteDao()
        dao.upsertComic(comic().toEntity())
        dao.upsertItems(listOf(item(1), item(2)).map { it.toEntity() })
        assertEquals(1, dao.deleteItem("123", "picacg", "e1", 1))
        assertEquals(listOf(2), dao.allItems().map { it.page })
    }

    @Test
    fun itemWithoutComicIsRejected() = runBlocking {
        val failure = runCatching { db.imageFavoriteDao().upsertItem(item(1).toEntity()) }
        assertTrue(failure.isFailure)
        assertTrue(db.imageFavoriteDao().allItems().isEmpty())
    }
}
