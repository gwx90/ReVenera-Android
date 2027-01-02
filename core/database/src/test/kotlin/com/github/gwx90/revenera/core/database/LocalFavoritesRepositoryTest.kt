package com.github.gwx90.revenera.core.database

import com.github.gwx90.revenera.core.database.entity.FavoriteFolderEntity
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.database.repository.LocalFavoritesRepository
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.core.model.MoveFavoriteAfterRead
import com.github.gwx90.revenera.core.model.NewFavoritePosition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LocalFavoritesRepositoryTest {

    private lateinit var db: ReVeneraDatabase
    private lateinit var repository: LocalFavoritesRepository

    @Before
    fun setUp() {
        db = TestDatabases.createInMemory()
        repository = LocalFavoritesRepository(db.favoriteDao())
    }

    @After
    fun tearDown() = db.close()

    private fun comic(id: String, title: String = "comic-$id", sourceKey: String = "picacg") =
        Comic(id = id, title = title, sourceKey = sourceKey, cover = "https://example.com/$id.jpg")

    @Test
    fun newFavoritePlacementAndReadingAreAppliedOnlyOnce() = runBlocking {
        var placement = NewFavoritePosition.START
        val favorites = LocalFavoritesRepository(db.favoriteDao()) { placement }
        suspend fun order() = favorites.folderItems("F").map { it.comicId }
        favorites.addToFolder("F", comic("1"))
        favorites.toggleInFolder("F", comic("2"))
        favorites.quickFavorite(comic("3"), "F")
        favorites.addToFolder("F", comic("1"))
        assertEquals(listOf("3", "2", "1"), order())
        placement = NewFavoritePosition.END
        favorites.addToFolder("F", comic("4"))
        val history = HistoryRepository(db.historyDao())
        val book = HistoryRecord("2", "two", "", 200L, sourceKey = "picacg")
        history.recordVisit(book, MoveFavoriteAfterRead.START)
        assertEquals(listOf("2", "3", "1", "4"), order())
        favorites.orderItems("F", favorites.folderItems("F").reversed())
        history.recordVisit(book.copy(ep = 2), MoveFavoriteAfterRead.START, firstVisit = false)
        assertEquals(listOf("4", "1", "3", "2"), order())
        assertEquals(2, history.find("2", "picacg")?.ep)
    }

    @Test
    fun transferRetainsDestinationAndMovesDistinctSourcesInSelectionOrder() = runBlocking {
        val dest = repository.addToFolder("F", comic("1", "original"))
        val first = repository.addToFolder("A", comic("1"))
        val other = repository.addToFolder("A", comic("1", sourceKey = "other"))
        val second = repository.addToFolder("A", comic("2"))
        repository.transfer(listOf(first, second, other, second), "F", remove = true)
        assertEquals(emptyList<String>(), repository.folderItems("A").map { it.name })
        val result = repository.folderItems("F")
        assertEquals(dest, result.first())
        assertEquals(listOf("1", "2", "1"), result.map { it.comicId })
        assertEquals("other", result.last().sourceKey)
    }

    @Test
    fun unreadCountFollowsOnlyTheSelectedFolderAndResetsWhenCleared() = runBlocking {
        val folder = MutableStateFlow<String?>(null)
        repository.addToFolder("A", comic("1"))
        repository.addToFolder("A", comic("2"))
        repository.addToFolder("B", comic("1"))
        repository.addToFolder("B", comic("1", sourceKey = "other"))
        val a = repository.followPage("A", null).first()
        val b = repository.followPage("B", null)
        repository.recordCheck(a, null, 1L)
        b.forEach { repository.recordCheck(it, null, 1L) }
        withTimeout(10_000) {
            assertEquals(0, repository.observeUnreadCount("missing").first())
            val counts = repository.observeUnreadCount(folder).produceIn(this)
            assertEquals(0, counts.receive())
            folder.value = "A"
            assertEquals(1, counts.receive())
            folder.value = "B"
            assertEquals(2, counts.receive())
            repository.markAllFollowRead("A")
            val current = repository.followPage("B", null)
            repository.markFollowRead(current.first())
            assertEquals(1, counts.receive())
            repository.removeFollow(current.last())
            assertEquals(0, counts.receive())
            repository.recordCheck(current.first(), null, 2L)
            assertEquals(1, counts.receive())
            folder.value = null
            assertEquals(0, counts.receive())
            folder.value = "B"
            assertEquals(1, counts.receive())
            repository.deleteFolder("B")
            assertEquals(0, counts.receive())
            counts.cancel()
        }
    }

    @Test
    fun followChecksKeepUnreadAndRemoteRevisionsAcrossReads() = runBlocking {
        repository.addToFolder("F", comic("1"))
        repository.addToFolder("other", comic("1"))
        suspend fun current() = repository.followPage("F", null).single()
        suspend fun check(date: String, remote: Long? = null) =
            repository.recordCheck(current(), java.time.LocalDate.parse(date), remote)
        assertFalse(check("2026-02-03"))
        assertFalse(current().hasNewUpdate)
        assertTrue(check("2026-10-01"))
        assertFalse(check("2026-09-01"))
        assertTrue(current().hasNewUpdate)
        assertEquals("2026-10-01", current().lastUpdateTime)
        assertFalse(repository.followPage("other", null).single().hasNewUpdate)
        val opened = current()
        assertTrue(check("2026-10-01", 1_800_000_000L))
        repository.markFollowRead(opened)
        assertTrue(current().hasNewUpdate)
        repository.markAllFollowRead("F")
        assertFalse(check("2026-10-01", 1_800_000_000L))
        assertFalse(current().hasNewUpdate)
        assertEquals(1_800_000_000L, current().lastRemoteUpdate)
        assertTrue(check("2026-10-01", 1_800_000_001L))
        repository.markFollowRead(current())
        assertFalse(current().hasNewUpdate)
        assertTrue(repository.folderItems("F").single().lastCheckTimeEpochMs!! > 0L)
    }

    @Test
    fun sameSecondRefavoriteRejectsLateChecksAndOldRemoval() = runBlocking {
        repository.addToFolder("F", comic("1"))
        val stale = repository.followPage("F", null).single()
        val dao = db.favoriteDao()
        val row = dao.folderItems("F").single()
        repository.removeFollow(stale)
        dao.addItemAtomic(row)
        assertFalse(repository.recordCheck(stale, null, 1_800_000_000L))
        repository.removeFollow(stale)
        val current = repository.followPage("F", null).single()
        assertTrue(stale.membershipRevision < -1)
        assertTrue(current.membershipRevision < -1)
        assertTrue(current.membershipRevision != stale.membershipRevision)
        assertFalse(current.hasNewUpdate)
        assertTrue(repository.recordCheck(current, null, 1_800_000_000L))
    }

    @Test
    fun copyingMovingImportingAndSyncingUseNewMembershipsOnlyOnInsert() = runBlocking {
        val dao = db.favoriteDao()
        val source = repository.addToFolder("source", comic("1"))
        val entry = dao.folderItems("source").single()
        val revisions = mutableSetOf<Long>()
        suspend fun capture(folder: String) {
            val revision = repository.followPage(folder, null).single().membershipRevision
            assertTrue(revision < -1)
            assertTrue(revisions.add(revision))
        }
        capture("source")
        repository.createFolder("copy")
        repository.transfer(listOf(source), "copy", remove = false)
        capture("copy")
        repository.createFolder("move")
        repository.transfer(listOf(source), "move", remove = true)
        capture("move")
        capture(repository.importFolder("imported", listOf(source)))
        val link = FavoriteFolderEntity("sync", syncSourceKey = entry.sourceKey, syncSourceFolder = "remote")
        val items = listOf(entry.copy(folderName = link.folderName))
        assertEquals(1, dao.appendSyncedPage(link, true, items))
        capture("sync")
        val before = repository.followPage("sync", null).single()
        assertEquals(0, dao.appendSyncedPage(link, false, items))
        assertEquals(before, repository.followPage("sync", null).single())
    }

    @Test
    fun followScanUsesStableCursorAndRejectsOldMembership() = runBlocking {
        val dao = db.favoriteDao()
        val template = repository.addToFolder("F", comic("000"))
        dao.importFolder("batch", (0..100).map {
            com.github.gwx90.revenera.core.database.entity.FavoriteItemEntity(
                "batch", it.toString().padStart(3, '0'), "test", "Book", coverPath = "", addedTime = "old",
            )
        })
        val first = repository.followPage("batch", null)
        assertEquals(100, first.size)
        repository.removeFollow(first.first())
        assertEquals("100", repository.followPage("batch", first.last()).single().comicId)
        val old = repository.followPage("F", null).single()
        val fresh = dao.findItem("F", template.comicId, template.sourceKey)!!.copy(addedTime = "later")
        dao.upsertItem(fresh)
        assertFalse(repository.recordCheck(old, java.time.LocalDate.now(), 1_800_000_002L))
        repository.removeFollow(old)
        assertEquals(fresh, dao.findItem("F", template.comicId, template.sourceKey))
    }

    @Test
    fun defaultFolderIsCreatedOnce() = runBlocking {
        val first = repository.ensureDefaultFolder()
        val second = repository.ensureDefaultFolder()
        assertEquals(LocalFavoritesRepository.DEFAULT_FOLDER, first.folderName)
        assertEquals(first, second)
        assertEquals(1, repository.observeFolders().first().size)
    }

    @Test
    fun createFolderRejectsBlankAndDuplicatesAndOrdersByCreation() = runBlocking {
        repository.ensureDefaultFolder()
        assertTrue(repository.createFolder("  追更 "))
        assertFalse(repository.createFolder("追更"))
        assertFalse(repository.createFolder("   "))

        val folders = withTimeout(10_000) { repository.observeFolders().first() }
        assertEquals(listOf(LocalFavoritesRepository.DEFAULT_FOLDER, "追更"), folders.map { it.folderName })
        assertTrue(folders[1].orderValue > folders[0].orderValue)
    }

    @Test
    fun renamingFolderMovesItsItemsAndDeletedFolderCascades() = runBlocking {
        repository.ensureDefaultFolder()
        repository.createFolder("旧名")
        repository.addToFolder("旧名", comic("1"))
        repository.addToFolder("旧名", comic("2"))

        assertTrue(repository.renameFolder("旧名", "新名"))
        assertFalse(repository.renameFolder("旧名", "新名"))
        assertFalse(repository.renameFolder("新名", LocalFavoritesRepository.DEFAULT_FOLDER))
        assertEquals(
            listOf("1", "2"),
            withTimeout(10_000) { repository.observeItems("新名").first() }.map { it.comicId },
        )
        assertTrue(withTimeout(10_000) { repository.observeItems("旧名").first() }.isEmpty())

        assertTrue(repository.deleteFolder("新名"))
        assertTrue(withTimeout(10_000) { repository.observeAllItems().first() }.isEmpty())
        assertFalse(repository.deleteFolder("新名"))
    }

    @Test
    fun addToFolderCreatesFolderKeepsOrderAndIsIdempotent() = runBlocking {
        repository.addToFolder("新建", comic("a"))
        repository.addToFolder("新建", comic("b"))
        repository.addToFolder("新建", comic("c"))
        // Re-adding must not reorder the entry.
        repository.addToFolder("新建", comic("a"))

        val items = withTimeout(10_000) { repository.observeItems("新建").first() }
        assertEquals(listOf("a", "b", "c"), items.map { it.comicId })
        // display_order is zero based, appending in insertion order.
        assertEquals(listOf(0, 1, 2), items.map { it.displayOrder })
        assertEquals("comic-a", items.first().name)
        assertEquals("https://example.com/a.jpg", items.first().coverPath)
        assertEquals("picacg", items.first().sourceKey)
        assertTrue(Regex("^\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}$").matches(items.first().addedTime))
    }

    @Test
    fun toggleAndRemove() = runBlocking {
        val comic = comic("1")
        assertTrue(repository.toggleInFolder("默认", comic))
        assertEquals(1, withTimeout(10_000) { repository.observeAllItems().first() }.size)
        assertFalse(repository.toggleInFolder("默认", comic))
        assertTrue(withTimeout(10_000) { repository.observeAllItems().first() }.isEmpty())

        repository.addToFolder("默认", comic)
        assertTrue(repository.removeFromFolder("默认", "1", "picacg"))
        assertFalse(repository.removeFromFolder("默认", "1", "picacg"))
    }

    @Test
    fun quickFavoritePrefersAnExistingFolderAndFallsBackToDefault() = runBlocking {
        repository.createFolder("追更")
        assertEquals("追更", repository.quickFavorite(comic("1"), "追更"))
        assertEquals(
            listOf("1"),
            withTimeout(10_000) { repository.observeItems("追更").first() }.map { it.comicId },
        )

        assertEquals(LocalFavoritesRepository.DEFAULT_FOLDER, repository.quickFavorite(comic("2"), "不存在"))
        assertEquals(LocalFavoritesRepository.DEFAULT_FOLDER, repository.quickFavorite(comic("3"), null))
        assertEquals(
            listOf("2", "3"),
            withTimeout(10_000) { repository.observeItems(LocalFavoritesRepository.DEFAULT_FOLDER).first() }
                .map { it.comicId },
        )
    }

    @Test
    fun observeFoldersContainingTracksMembership() = runBlocking {
        repository.addToFolder("默认", comic("1"))
        repository.addToFolder("追更", comic("1"))
        repository.addToFolder("追更", comic("2"))

        assertEquals(
            setOf("默认", "追更"),
            withTimeout(10_000) { repository.observeFoldersContaining("1", "picacg").first() },
        )
        assertEquals(
            setOf("追更"),
            withTimeout(10_000) { repository.observeFoldersContaining("2", "picacg").first() },
        )
        assertTrue(withTimeout(10_000) { repository.observeFoldersContaining("1", "jm").first() }.isEmpty())
    }

    @Test
    fun concurrentSameNameCreatesHaveASingleWinner() = runBlocking {
        val results = (1..8)
            .map { async(Dispatchers.IO) { repository.createFolder("并发") } }
            .awaitAll()

        assertEquals(1, results.count { it })
        assertEquals(
            1,
            withTimeout(10_000) { repository.observeFolders().first() }
                .count { it.folderName == "并发" },
        )
    }

    @Test
    fun concurrentDistinctCreatesNeverCollideOnOrderValue() = runBlocking {
        repository.ensureDefaultFolder()
        val results = (1..8)
            .map { index -> async(Dispatchers.IO) { repository.createFolder("夹$index") } }
            .awaitAll()
        assertTrue(results.all { it })

        val folders = withTimeout(10_000) { repository.observeFolders().first() }
        assertEquals(9, folders.size)
        assertEquals(folders.size, folders.map { it.orderValue }.toSet().size)
    }

    @Test
    fun concurrentAddsNeverCollideOnDisplayOrder() = runBlocking {
        repository.ensureDefaultFolder()
        (1..10)
            .map { index -> async(Dispatchers.IO) { repository.addToFolder("默认", comic("c$index")) } }
            .awaitAll()

        val items = withTimeout(10_000) { repository.observeItems("默认").first() }
        assertEquals(10, items.size)
        assertEquals(10, items.map { it.displayOrder }.toSet().size)
        assertEquals(items.size, items.map { it.comicId }.toSet().size)
    }

    @Test
    fun concurrentTogglesStayAtomic() = runBlocking {
        repository.ensureDefaultFolder()
        val results = (1..8)
            .map { async(Dispatchers.IO) { repository.toggleInFolder("默认", comic("t")) } }
            .awaitAll()

        // Strict alternation: exactly half report "now favorited", one row max.
        assertEquals(4, results.count { it })
        assertEquals(
            0,
            withTimeout(10_000) { repository.observeItems("默认").first() }.size,
        )
    }

    @Test
    fun removingAComicAcrossFoldersKeepsOtherSourcesAndUpdatesCount() = runBlocking {
        repository.addToFolder("最近", comic("1"))
        repository.addToFolder("稍后", comic("1"))
        val other = repository.addToFolder("最近", comic("1", sourceKey = "other"))
        assertEquals(3, repository.observeCount().first())
        val dao = db.favoriteDao()
        for (entry in dao.memberships("1", "picacg")) {
            dao.deleteMembership("1", "picacg", entry.folder, entry.addedTime)
        }
        assertEquals(1, repository.observeCount().first())
        assertEquals(listOf(other), repository.observeAllItems().first())
    }

    @Test
    fun concurrentImportsResolveNumberingInsideTheTransaction() = runBlocking {
        val book = repository.addToFolder("待读", comic("a"))
        val folders = List(2) {
            async(Dispatchers.IO) { repository.importFolder("待读", listOf(book)) }
        }.awaitAll()
        assertEquals(setOf("待读(0)", "待读(1)"), folders.toSet())
        folders.forEach { assertEquals(book.copy(folderName = it), repository.folderItems(it).single()) }
    }
}
