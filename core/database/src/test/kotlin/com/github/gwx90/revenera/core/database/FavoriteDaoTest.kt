package com.github.gwx90.revenera.core.database

import com.github.gwx90.revenera.core.database.mapper.toEntity
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.model.FavoriteComic
import com.github.gwx90.revenera.core.model.FavoriteFolder
import kotlinx.coroutines.flow.first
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
class FavoriteDaoTest {

    private lateinit var db: ReVeneraDatabase

    @Before
    fun setUp() {
        db = TestDatabases.createInMemory()
    }

    @After
    fun tearDown() = db.close()

    private fun item(
        folder: String,
        id: String,
        order: Int,
        sourceKey: String = "local",
    ) = FavoriteComic(
        folderName = folder,
        comicId = id,
        name = "name-$id",
        coverPath = "/cover/$id",
        addedTime = "2026-01-01 00:00:00",
        sourceKey = sourceKey,
        displayOrder = order,
    )

    @Test
    fun foldersAndItemsRoundTripInOrder() = runBlocking {
        val dao = db.favoriteDao()
        dao.upsertFolder(FavoriteFolder("B", orderValue = 2).toEntity())
        dao.upsertFolder(FavoriteFolder("A", orderValue = 1).toEntity())
        dao.upsertItem(item("A", "c2", 1).toEntity())
        dao.upsertItem(item("A", "c1", 0).toEntity())

        val folders = withTimeout(10_000) { dao.observeFolders().first() }
        assertEquals(listOf("A", "B"), folders.map { it.folderName })
        val items = withTimeout(10_000) { dao.observeItems("A").first() }
        assertEquals(listOf("c1", "c2"), items.map { it.comicId })
        assertEquals(1, dao.maxDisplayOrder("A"))
        assertEquals(2, dao.maxFolderOrder())
    }

    @Test
    fun renamingFolderCascadesToItems() = runBlocking {
        val dao = db.favoriteDao()
        dao.upsertFolder(FavoriteFolder("old").toEntity())
        dao.upsertItem(item("old", "c1", 0).toEntity())

        assertEquals(1, dao.renameFolder("old", "new"))
        assertNull(dao.findFolder("old"))
        val moved = dao.findItem("new", "c1", "local")!!
        assertEquals("new", moved.folderName)
        assertEquals(1, dao.countItems("new"))
        assertEquals(0, dao.countItems("old"))
    }

    @Test
    fun deletingFolderCascadesToItems() = runBlocking {
        val dao = db.favoriteDao()
        dao.upsertFolder(FavoriteFolder("temp").toEntity())
        dao.upsertItem(item("temp", "c1", 0).toEntity())
        dao.upsertItem(item("temp", "c2", 1).toEntity())
        assertEquals(2, dao.countItems("temp"))
        assertEquals(1, dao.deleteFolder("temp"))
        assertEquals(0, dao.countItems("temp"))
        assertTrue(withTimeout(10_000) { dao.observeAllItems().first() }.isEmpty())
    }

    @Test
    fun followStateColumnsUpdateIndependently() = runBlocking {
        val dao = db.favoriteDao()
        dao.upsertFolder(FavoriteFolder("follow").toEntity())
        dao.upsertItem(item("follow", "c9", 0).toEntity())

        dao.updateFollowState(
            folderName = "follow",
            comicId = "c9",
            sourceKey = "local",
            lastUpdateTime = "2026-03-04",
            hasNewUpdate = true,
            lastCheckTime = 1_700_000_000_000L,
            lastRemoteUpdate = 1_700_000_000L,
        )
        val model = dao.findItem("follow", "c9", "local")!!.toModel()
        assertEquals("2026-03-04", model.lastUpdateTime)
        assertTrue(model.hasNewUpdate)
        assertEquals(1_700_000_000_000L, model.lastCheckTimeEpochMs)
        assertEquals(1_700_000_000L, model.lastRemoteUpdateEpochSec)
    }

    @Test
    fun movingBetweenFoldersAndMissingFolderIsRejected() = runBlocking {
        val dao = db.favoriteDao()
        dao.upsertFolder(FavoriteFolder("src").toEntity())
        dao.upsertFolder(FavoriteFolder("dst").toEntity())
        dao.upsertItem(item("src", "c1", 0).toEntity())

        // FK violation must surface rather than silently inserting an orphan row.
        val failure = runCatching { dao.upsertItem(item("missing", "c2", 0).toEntity()) }
        assertTrue(failure.isFailure)
        assertEquals(0, dao.countItems("missing"))
    }
}
