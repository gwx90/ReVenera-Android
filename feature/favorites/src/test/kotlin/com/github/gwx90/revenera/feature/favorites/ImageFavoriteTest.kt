package com.github.gwx90.revenera.feature.favorites.ui

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.common.text.EhTagTranslator
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.database.mapper.toEntity
import com.github.gwx90.revenera.core.model.ImageFavoriteComic
import com.github.gwx90.revenera.core.model.ImageFavoriteItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ImageFavoriteTest {
    private val comic = ImageFavoriteComic(
        "42", "A", "one", author = "甲", tags = listOf("genre:猫"), updatedAtEpochMs = 100,
    )
    private val page = ImageFavoriteItem("42", "one", "", 1, "上", 2, "second", 10)
    private val a = ImageGroup(comic, listOf(page.copy(page = 1), page))
    private val b = ImageGroup(
        comic.copy(sourceKey = "two", updatedAtEpochMs = 90),
        listOf(page.copy(sourceKey = "two", epMaxPage = 3)),
    )

    @Test fun reorderedPagesShareOneManualCoverAndOneChapterTotal() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ReVeneraDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val store = ImageFavoriteStore(db.imageFavoriteDao())
            val original = page.copy(eid = "b", ep = 2)
            val manual = original.copy(page = 1, imageKey = "manual")
            store.add(comic, manual)
            store.add(comic, original)
            store.add(comic, original.copy(ep = 3, page = 3), "auto")
            val group = store.groups.first().single()
            assertEquals(3, group.pages.size)
            assertEquals(manual, group.pages.single { it.page == 1 })
            assertEquals(10, group.total)
            val dao = db.imageFavoriteDao()
            assertEquals(3, dao.allItems().size)

            // A restored backup can already contain both positions.
            dao.upsertItem(original.copy(ep = 3, imageKey = "duplicate").toEntity())
            val restored = store.groups.first().single()
            assertEquals(3, restored.pages.size)
            assertEquals(3, imageBars(listOf(restored), ImageMetric.Comic).single().count)
            val snapshot = restored.pages.single { it.page == 2 }
            val renewed = original.copy(ep = 4, imageKey = "renewed")
            store.add(comic, renewed)
            store.remove(listOf(snapshot))
            assertEquals(3, dao.allItems().size)
            assertEquals(renewed, store.groups.first().single().pages.single { it.page == 2 })
        } finally {
            db.close()
        }
    }

    @Test
    fun compoundFiltersAndRatiosRespectEpisodeTotalsAndPendingRemoval() {
        fun filtered(filter: ImageFilter, hidden: Set<String> = emptySet()) =
            filter.apply(listOf(a, b), hidden, 100) { it }

        assertEquals(10, a.total)
        assertEquals(listOf(b, a), filtered(ImageFilter(ImageOrder.Ratio)))
        assertEquals(listOf(a, b), filtered(ImageFilter(ImageOrder.Count)))
        assertEquals(listOf(b, a), filtered(ImageFilter(ImageOrder.Oldest)))
        assertEquals(listOf(a), filtered(ImageFilter(query = "猫", range = "null:10")))
        assertTrue(filtered(ImageFilter(minimum = 1, range = "99:10")).isEmpty())
        assertTrue(filtered(ImageFilter(minimum = 1), setOf(page.key)).isEmpty())
        assertEquals(listOf(b), filtered(ImageFilter(), a.pages.map { it.key }.toSet()))
    }

    @Test fun translatedBarsKeepDistinctKeysAndOriginalDrillTargets() {
        val translator = EhTagTranslator.fromJson("""{"artist":{"one":"画师","two":"画师"}}""")
        val first = a.copy(comic = a.comic.copy(tags = listOf("Artist:one")))
        val second = b.copy(comic = b.comic.copy(tags = listOf("artist:two")))
        val groups = listOf(first, second)
        val tags = imageBars(groups, ImageMetric.Tag, translator)
        assertEquals(listOf("画师", "画师"), tags.map { it.label })
        assertEquals(listOf("one", "two"), tags.map { it.id })
        assertEquals(listOf(first), groups.filter(tags.first()::matches))
        val books = imageBars(groups, ImageMetric.Comic, names = mapOf("one" to "来源甲"))
        assertEquals("A · 来源甲", books.first().label)
        assertEquals(listOf(first), groups.filter(books.first()::matches))
        assertEquals("第 1 话 · 第 2 页", page.positionLabel)
    }

    @Test
    fun barsCountBooksForTagsAndPicturesForAuthorsAndDisambiguateTitles() {
        val groups = listOf(a, b)
        assertEquals(2, imageBars(groups, ImageMetric.Tag).single().count)
        assertEquals(3, imageBars(groups, ImageMetric.Author).single().count)
        val bars = imageBars(groups, ImageMetric.Comic)
        assertEquals(2, bars.size)
        assertEquals(listOf(a), groups.filter(bars.first()::matches))
        assertNotEquals(page.key, page.copy(ep = 2).key)
        assertEquals("a_b_c_EP1_P2.avif", imageFileName("a:b/c", page, "avif"))
    }

    @Test
    fun addingPagesWithPartialMetadataPreservesStatsAndSourceFields() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ReVeneraDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val store = ImageFavoriteStore(db.imageFavoriteDao())
            val original = comic.copy(
                author = "Nami", tags = listOf("Adventure"), translatedTags = listOf("冒险"),
                subtitle = "秋", maxPage = 10, other = mapOf("series" to JsonPrimitive("Autumn")),
            )
            val winter = page.copy(eid = "b", ep = 2, page = 1)
            val autumn = page.copy(eid = "a", page = 1)
            fun barCounts(groups: List<ImageGroup>) = ImageMetric.entries.map { imageBars(groups, it).size }

            store.add(original, winter)
            assertEquals(listOf(1, 1, 1), barCounts(store.groups.first()))
            val partial = ImageFavoriteComic(comic.comicId, comic.title, comic.sourceKey)
            store.add(partial, autumn)
            val groups = store.groups.first()
            assertEquals(listOf(1, 1, 1), barCounts(groups))
            assertEquals(listOf(autumn, winter), groups.single().pages)
            val saved = groups.single().comic
            assertEquals(original, saved.copy(updatedAtEpochMs = original.updatedAtEpochMs))

            store.add(partial.copy(author = "Maki", tags = listOf(" ")), page.copy(eid = "a"))
            assertEquals(original.tags, store.groups.first().single().comic.tags)
            store.add(partial.copy(author = " ", tags = listOf("Drama")), page.copy(eid = "b", ep = 2))
            val updated = store.groups.first().single().comic
            assertEquals("Maki", updated.author)
            assertEquals(listOf("Drama"), updated.tags)

            store.add(partial.copy(sourceKey = "two"), autumn.copy(sourceKey = "two"))
            val other = store.groups.first().single { it.comic.sourceKey == "two" }
            assertEquals(listOf(0, 0, 1), barCounts(listOf(other)))
        } finally {
            db.close()
        }
    }

    @Test
    fun transactionalCoverPromotionDeletionAndCrossSourceIsolation() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ReVeneraDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val dao = db.imageFavoriteDao()
            val store = ImageFavoriteStore(dao)
            store.add(comic, page, "cover")
            val first = store.groups.first().single().pages.first()
            assertTrue(first.isAutoFavorite)
            assertEquals("cover", first.imageKey)
            store.add(comic, first.copy(imageKey = "manual"))
            store.add(comic, page, "ignored")
            store.add(comic, page.copy(ep = 2), "chapter2")
            store.add(b.comic, b.pages.single(), "other")
            store.remove(listOf(page))
            val remaining = dao.observeItems("42", "one").first()
            assertEquals(3, remaining.size)
            assertFalse(remaining.first().isAutoFavorite)
            assertEquals("manual", remaining.first().imageKey)
            assertEquals(2, remaining.last().ep)
            store.remove(store.groups.first().single { it.comic.sourceKey == "one" }.pages)
            assertNull(dao.findComic("42", "one"))
            assertEquals(2, dao.observeItems("42", "two").first().size)
        } finally {
            db.close()
        }
    }

    @Test fun delayedRemovalPreservesPromotedCoverAndUpdatedImage() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ReVeneraDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val store = ImageFavoriteStore(db.imageFavoriteDao())
            store.add(comic, page, "cover")
            store.add(comic, page.copy(page = 3))
            val snapshot = store.groups.first().single().pages
            val manual = snapshot.first().copy(isAutoFavorite = false)
            val changed = page.copy(imageKey = "replacement")
            store.add(comic, manual)
            store.add(comic, changed)
            store.remove(snapshot)
            assertEquals(listOf(manual, changed), store.groups.first().singleOrNull()?.pages)
        } finally {
            db.close()
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test fun readdingCancelsOnlyThatPageEvenWithIdenticalContent() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ReVeneraDatabase::class.java)
            .allowMainThreadQueries().build()
        val timer = UnconfinedTestDispatcher()
        Dispatchers.setMain(timer)
        try {
            val store = ImageFavoriteStore(db.imageFavoriteDao())
            store.add(comic, page, "cover")
            store.add(comic, page.copy(page = 3))
            val snapshot = store.groups.first().single().pages
            store.stageRemoval(snapshot, 15_000)
            val writer = ImageFavoriteStore(db.imageFavoriteDao())
            writer.add(comic, page)
            writer.add(comic, snapshot.first())
            assertEquals(setOf(snapshot.last().key), store.removal.hidden.value)
            timer.scheduler.advanceTimeBy(15_001)
            withTimeout(5000) { store.removal.hidden.first { it.isEmpty() } }
            assertEquals(listOf(snapshot.first().copy(isAutoFavorite = false), page), store.groups.first().single().pages)
        } finally {
            Dispatchers.resetMain()
            db.close()
        }
    }
}
