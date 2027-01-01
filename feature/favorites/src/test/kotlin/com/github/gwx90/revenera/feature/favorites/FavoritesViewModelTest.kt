package com.github.gwx90.revenera.feature.favorites

import android.content.Context
import android.net.Uri
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.model.FavoriteComic
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.feature.favorites.ui.FavoriteFolderJson
import com.github.gwx90.revenera.feature.favorites.ui.FavoritesViewModel
import com.github.gwx90.revenera.feature.favorites.ui.FolderEditorMode
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FavoritesViewModelTest {

    private lateinit var environment: FavoritesTestEnvironment
    private lateinit var viewModel: FavoritesViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        environment = FavoritesTestEnvironment(ApplicationProvider.getApplicationContext())
        viewModel = FavoritesViewModel(environment.favorites, environment.history, environment.settings)
    }

    @After
    fun tearDown() {
        try {
            // Room can still be dispatching a result to Main when the assertion finishes.
            if (::viewModel.isInitialized) runBlocking {
                viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
            }
            if (::environment.isInitialized) environment.close()
        } finally {
            Dispatchers.resetMain()
        }
    }

    private fun comic(id: String, title: String = "comic-$id") = Comic(
        id = id,
        title = title,
        sourceKey = "picacg",
        cover = "https://example.com/$id.jpg",
    )

    private fun favorite(id: String) = FavoriteComic(
        folderName = "默认",
        comicId = id,
        name = "comic-$id",
        coverPath = "https://example.com/$id.jpg",
        addedTime = "2026-01-01 00:00:00",
        sourceKey = "picacg",
    )

    @Test
    fun ensuresTheDefaultFolderAndStartsOnAll() = runBlocking {
        val state = withTimeout(10_000) { viewModel.state.first { !it.loading } }
        assertEquals(listOf("默认"), state.folders.map { it.folderName })
        assertNull(state.selectedFolder)
        assertTrue(state.showingAll)
        assertTrue(state.items.isEmpty())
    }

    @Test
    fun createsRenamesAndDeletesFolders() = runBlocking {
        viewModel.openCreateDialog()
        assertEquals(FolderEditorMode.CREATE, viewModel.state.value.editor!!.mode)
        viewModel.updateEditorValue("追更")
        viewModel.submitEditor()

        withTimeout(10_000) { viewModel.state.first { s -> s.folders.any { it.folderName == "追更" } } }
        assertNull(viewModel.state.value.editor)

        val folder = viewModel.state.value.folders.first { it.folderName == "追更" }
        viewModel.selectFolder(folder.folderName)
        viewModel.openRenameDialog(folder)
        assertEquals("追更", viewModel.state.value.editor!!.value)
        viewModel.updateEditorValue("已读")
        viewModel.submitEditor()

        withTimeout(10_000) { viewModel.state.first { s -> s.folders.any { it.folderName == "已读" } } }
        assertEquals("已读", viewModel.state.value.selectedFolder)
        assertTrue(viewModel.state.value.folders.none { it.folderName == "追更" })

        viewModel.requestDeleteFolder("已读")
        assertEquals("已读", viewModel.state.value.pendingDeleteFolder)
        viewModel.confirmDeleteFolder()
        withTimeout(10_000) { viewModel.state.first { s -> s.folders.none { it.folderName == "已读" } } }
        assertNull(viewModel.state.value.selectedFolder)
        assertEquals("默认", viewModel.state.value.folders.single().folderName)
    }

    @Test
    fun selectingAFolderFiltersItems() = runBlocking {
        environment.favorites.addToFolder("默认", comic("a"))
        environment.favorites.createFolder("追更")
        environment.favorites.addToFolder("追更", comic("b"))
        withTimeout(10_000) { viewModel.state.first { s -> s.items.size == 2 } }

        viewModel.selectFolder("追更")
        val filtered = withTimeout(10_000) {
            viewModel.state.first { s -> s.selectedFolder == "追更" && s.items.size == 1 }
        }
        assertEquals("b", filtered.items.single().comicId)
        assertEquals("追更", filtered.items.single().folderName)

        viewModel.selectFolder(null)
        val all = withTimeout(10_000) {
            viewModel.state.first { s -> s.selectedFolder == null && s.items.size == 2 }
        }
        assertEquals(setOf("a", "b"), all.items.map { it.comicId }.toSet())
    }

    @Test
    fun removingAnItemDropsItFromTheFolder() = runBlocking {
        environment.favorites.addToFolder("默认", comic("a"))
        val loaded = withTimeout(10_000) { viewModel.state.first { it.items.isNotEmpty() } }

        viewModel.stageRemoval(loaded.items, timeout = 0)
        val emptied = withTimeout(10_000) {
            viewModel.state.first { it.message == "已移出收藏" && it.items.isEmpty() }
        }
        assertTrue(emptied.items.isEmpty())
        viewModel.clearMessage()
        assertNull(viewModel.state.value.message)
    }

    @Test
    fun deletingTheSelectedFolderFallsBackToAll() = runBlocking {
        environment.favorites.createFolder("临时")
        environment.favorites.addToFolder("临时", comic("a"))
        viewModel.selectFolder("临时")
        withTimeout(10_000) { viewModel.state.first { it.items.size == 1 } }

        viewModel.requestDeleteFolder("临时")
        viewModel.confirmDeleteFolder()
        val state = withTimeout(10_000) {
            // items, the selection and the folder list are emitted independently:
            // wait for all three so the assertions below never race the folder
            // refresh that still carries the deleted "临时" entry.
            viewModel.state.first { s ->
                s.selectedFolder == null &&
                    s.items.isEmpty() &&
                    s.folders.none { it.folderName == "临时" }
            }
        }
        assertNull(state.selectedFolder)
        assertEquals(listOf("默认"), state.folders.map { it.folderName })
    }

    private fun persistedProgress(ep: Int, page: Int, group: Int?) = HistoryRecord(
        comicId = "a",
        title = "comic-a",
        cover = "https://example.com/a.jpg",
        updatedAtEpochMs = 1_000L,
        sourceKey = "picacg",
        ep = ep,
        page = page,
        chapterGroup = group,
    )

    @Test
    fun coldStartTapResolvesPersistedProgressOnDemand() = runBlocking {
        // The record is already on disk before the page even starts collecting.
        environment.history.recordVisit(persistedProgress(ep = 2, page = 4, group = 2))
        environment.favorites.addToFolder("默认", comic("a"))

        // No history subscription exists any more: resolution is one row read.
        val record = withTimeout(10_000) { viewModel.resolveResume(favorite("a")) }
        assertNotNull(record)
        assertEquals(2, record!!.ep)
        assertEquals(4, record.page)
        assertEquals(2, record.chapterGroup)

        assertNull(withTimeout(10_000) { viewModel.resolveResume(favorite("missing")) })
    }

    @Test
    fun readerProgressWritesDoNotReloadTheFavoritesPage() = runBlocking {
        environment.favorites.addToFolder("默认", comic("a"))
        environment.history.recordVisit(persistedProgress(ep = 1, page = 1, group = null))
        withTimeout(10_000) { viewModel.state.first { it.items.isNotEmpty() } }

        val emissions = java.util.concurrent.CopyOnWriteArrayList<com.github.gwx90.revenera.feature.favorites.ui.FavoritesUiState>()
        val job = launch(Dispatchers.Default) { viewModel.state.collect { emissions.add(it) } }
        withTimeout(10_000) { while (emissions.isEmpty()) delay(10) }
        val baseline = emissions.size

        // A reader page flip writes history only; favorites state must stay put.
        environment.history.updateProgress(
            comicId = "a",
            sourceKey = "picacg",
            ep = 5,
            page = 3,
            chapterGroup = null,
            readEpisodes = emptySet(),
            updatedAt = 9_000L,
        )
        delay(400)
        assertEquals(baseline, emissions.size)

        // The on-demand read still sees the fresh position.
        val record = viewModel.resolveResume(favorite("a"))
        assertEquals(5, record!!.ep)
        assertEquals(3, record.page)
        job.cancelAndJoin()
    }

    @Test
    fun blankFolderNamesAreRejected() = runBlocking {
        viewModel.openCreateDialog()
        viewModel.updateEditorValue("   ")
        viewModel.submitEditor()
        val state = withTimeout(10_000) { viewModel.state.first { it.message != null } }
        assertEquals("收藏夹名为空或已存在", state.message)
    }

    @Test
    fun transferPreservesExistingDestinationAndSurvivesStaleRefresh() = runBlocking {
        val repo = environment.favorites
        val a = repo.addToFolder("A", comic("a"))
        val b = repo.addToFolder("A", comic("b"))
        repo.addToFolder("B", comic("a", "existing"))
        repo.transfer(listOf(a, b), "B", remove = false)
        assertEquals(listOf("existing", "comic-b"), repo.folderItems("B").map { it.name })
        assertEquals(2, repo.folderItems("A").size)
        repo.transfer(listOf(a, b), "B", remove = true)
        repo.refreshMetadata(a.copy(name = "late"))
        assertTrue(repo.folderItems("A").isEmpty())
        repo.orderItems("B", repo.folderItems("B").reversed())
        assertEquals(listOf("b", "a"), repo.folderItems("B").map { it.comicId })
        repo.transfer(listOf(a, b), "B", remove = true)
        assertEquals(2, repo.folderItems("B").size)
    }

    @Test
    fun duplicateImportRollsBackAndNameClashCreatesSeparateFolder() = runBlocking {
        val repo = environment.favorites
        val a = repo.addToFolder("A", comic("a"))
        assertTrue(runCatching { repo.importFolder("A", listOf(a, a)) }.isFailure)
        assertEquals("A(0)", repo.importFolder("A", listOf(a)))
        assertEquals(listOf(a), repo.folderItems("A"))
        assertEquals("a", repo.folderItems("A(0)").single().comicId)
    }

    @Test
    fun progressFilterSeparatesSameIdAcrossSourcesAndIncludesUnread() = runBlocking {
        val repo = environment.favorites
        repo.addToFolder("A", comic("a"))
        repo.addToFolder("A", comic("a").copy(sourceKey = "other"))
        environment.history.recordVisit(persistedProgress(1, 3, null).copy(maxPage = 3))
        assertEquals("picacg", repo.observeProgress("A", true).first().single().sourceKey)
        assertEquals("other", repo.observeProgress(null, false).first().single().sourceKey)
    }

    @Test
    fun exportedFolderCanBeImportedAgainWithoutReplacingTheOriginal() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.cacheDir, "books.json")
        val repo = environment.favorites
        val book = repo.addToFolder("周末阅读", comic("1", "漫游记: 第一卷").copy(tags = listOf("旅行", "日常")))
        viewModel.exportFolder(context.contentResolver, Uri.fromFile(file), "周末阅读")
        val status = withTimeout(10_000) { viewModel.state.first { it.message != null } }
        assertTrue(status.message.orEmpty().startsWith("已导出"))
        val (name, books) = file.inputStream().use { FavoriteFolderJson.decode(it, emptySet()) }
        val copy = repo.importFolder(name, books)
        assertEquals("周末阅读(0)", copy)
        assertEquals(listOf(book), repo.folderItems(name))
        assertEquals(listOf(book.copy(folderName = copy)), repo.folderItems(copy))
    }
}
