package com.github.gwx90.revenera.feature.library

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.database.entity.FavoriteItemEntity
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.model.ComicDetails
import com.github.gwx90.revenera.core.model.ComicDisplayMode
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.feature.library.ui.HistoryViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistoryViewModelTest {

    private lateinit var environment: LibraryTestEnvironment
    private lateinit var viewModel: HistoryViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        environment = LibraryTestEnvironment(ApplicationProvider.getApplicationContext())
        viewModel = HistoryViewModel(environment.history, environment.settings) {
            if (it.sourceKey == "missing") null
            else ComicDetails(it.comicId, it.sourceKey, "new", "cover", "subtitle")
        }
    }

    @After
    fun tearDown() = runBlocking {
        // Wait for the upstream Room flow to finish dispatching before resetting Main.
        viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        environment.close()
        Dispatchers.resetMain()
    }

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
    fun emptyHistoryLoadsIntotheEmptyState() = runBlocking {
        val state = withTimeout(10_000) { viewModel.state.first { !it.loading } }
        assertTrue(state.records.isEmpty())
        assertFalse(state.confirmClear)
        assertEquals(ComicDisplayMode.DETAILED, state.displayMode)
    }

    @Test
    fun observesRecordsNewestFirst() = runBlocking {
        environment.history.recordVisit(record("a", updatedAt = 100L))
        environment.history.recordVisit(record("b", updatedAt = 200L))

        val state = withTimeout(10_000) { viewModel.state.first { it.records.size == 2 } }
        assertEquals(listOf("b", "a"), state.records.map { it.comicId })
        assertEquals("comic-b", state.records.first().title)
    }

    @Test
    fun progressUpdatesAreObservedInline() = runBlocking {
        environment.history.recordVisit(record("x", updatedAt = 10L))
        environment.history.updateProgress(
            comicId = "x",
            sourceKey = "picacg",
            ep = 12,
            page = 7,
            chapterGroup = 2,
            readEpisodes = setOf("1", "2"),
            updatedAt = 9_000L,
        )
        val state = withTimeout(10_000) {
            viewModel.state.first { it.records.singleOrNull()?.page == 7 }
        }
        val updated = state.records.single()
        assertEquals(12, updated.ep)
        assertEquals(2, updated.chapterGroup)
        assertEquals(setOf("1", "2"), updated.readEpisodes)
        assertEquals(9_000L, updated.updatedAtEpochMs)
    }

    @Test
    fun deleteRemovesSingleEntry() = runBlocking {
        environment.history.recordVisit(record("a"))
        environment.history.recordVisit(record("b"))
        val loaded = withTimeout(10_000) { viewModel.state.first { it.records.size == 2 } }

        viewModel.delete(loaded.records.filter { it.comicId == "a" }, 15_000)
        val state = withTimeout(10_000) { viewModel.state.first { it.records.size == 1 } }
        assertEquals("b", state.records.single().comicId)
        viewModel.removals.undo()
        withTimeout(10_000) { viewModel.state.first { it.records.size == 2 } }
        assertTrue(environment.history.find("a", "picacg") != null)
    }

    @Test
    fun clearAsksForConfirmationThenEmpties() = runBlocking {
        environment.history.recordVisit(record("a"))
        withTimeout(10_000) { viewModel.state.first { it.records.isNotEmpty() } }

        viewModel.requestClear()
        assertTrue(viewModel.state.first { it.confirmClear }.confirmClear)
        viewModel.dismissClear()
        assertFalse(viewModel.state.first { !it.confirmClear }.confirmClear)

        viewModel.requestClear()
        viewModel.clear(15_000, onlyUnfavorited = false)
        val cleared = withTimeout(10_000) { viewModel.state.first { it.records.isEmpty() } }
        assertFalse(cleared.confirmClear)
        viewModel.removals.undo()
    }

    @Test
    fun gridSettingsFollowTheSharedStore() = runBlocking {
        environment.settings.update { it.copy(comicDisplayMode = ComicDisplayMode.BRIEF, comicTileScale = 1.25f) }
        val state = withTimeout(10_000) {
            viewModel.state.first { it.displayMode == ComicDisplayMode.BRIEF }
        }
        assertEquals(1.25f, state.tileScale, 0.0001f)
    }

    @Test
    fun staleSnapshotCannotEraseNewProgressOrOtherSources() = runBlocking {
        val old = record("same")
        val other = record("same", "other")
        environment.history.recordVisit(old)
        environment.history.recordVisit(other)
        val newer = old.copy(page = 9, updatedAtEpochMs = 2_000)
        environment.history.recordVisit(newer)
        environment.history.deleteSnapshot(listOf(old), onlyUnfavorited = false)
        assertEquals(newer, environment.history.find("same", "picacg"))
        environment.history.deleteSnapshot(listOf(newer), onlyUnfavorited = true)
        assertEquals(null, environment.history.find("same", "picacg"))
        assertEquals(other, environment.history.find("same", "other"))
    }

    @Test
    fun refreshSkipsLocalAndContinuesAfterMissingSourceWithoutMovingProgress() = runBlocking {
        val original = record("a", page = 7).copy(chapterGroup = 2, maxPage = 45, readEpisodes = setOf("4"))
        val local = record("a", "local", updatedAt = 2_000)
        val missing = record("a", "missing", updatedAt = 3_000)
        listOf(original, local, missing).forEach { environment.history.recordVisit(it) }
        withTimeout(10_000) { viewModel.state.first { it.records.size == 3 } }
        viewModel.refresh()
        val state = withTimeout(10_000) { viewModel.state.first { it.message != null } }
        assertEquals("已刷新 1 本，失败 1 本，跳过 1 本", state.message)
        assertEquals(local, environment.history.find("a", "local"))
        assertEquals(missing, environment.history.find("a", "missing"))
        assertEquals(
            original.copy(title = "new", cover = "cover", subtitle = "subtitle"),
            environment.history.find("a", "picacg"),
        )
    }

    @Test
    fun clearUnfavoritedChecksSourceAndFavoritesAgainAtExpiry() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), ReVeneraDatabase::class.java,
        ).allowMainThreadQueries().build()
        try {
            val repo = HistoryRepository(db.historyDao())
            val favorites = db.favoriteDao()
            favorites.ensureFolderAtomic("books")
            val item = FavoriteItemEntity("books", "a", "one", "title", coverPath = "", addedTime = "")
            favorites.addItemAtomic(item)
            val saved = record("a", "one")
            val late = record("a", "two")
            val discard = record("b", "two")
            listOf(saved, late, discard).forEach { repo.recordVisit(it) }
            val snapshot = repo.unfavorited()
            assertEquals(setOf(late, discard), snapshot.toSet())
            favorites.addItemAtomic(item.copy(sourceKey = "two"))
            repo.deleteSnapshot(snapshot, onlyUnfavorited = true)
            assertEquals(setOf(saved, late), repo.observeAll().first().toSet())
        } finally {
            db.close()
        }
    }

    @Test
    fun immediateExpiryCommitsEvenAfterViewModelCancellation() = runBlocking {
        val row = record("a")
        environment.history.recordVisit(row)
        viewModel.delete(listOf(row), 0)
        viewModel.viewModelScope.cancel()
        withTimeout(10_000) { viewModel.removals.hidden.first { it.isEmpty() } }
        assertEquals(null, environment.history.find("a", "picacg"))
    }
}
