package com.github.gwx90.revenera.feature.favorites

import android.content.Context
import androidx.room.Room
import com.github.gwx90.revenera.core.common.di.CommonAssetsModule
import com.github.gwx90.revenera.core.database.LibrarySearch
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.jsengine.*
import com.github.gwx90.revenera.core.network.*
import com.github.gwx90.revenera.feature.favorites.ui.FavoriteFolderJson
import com.github.gwx90.revenera.feature.favorites.ui.RemoteFavorites
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.feature.details.data.PageResult
import com.github.gwx90.revenera.feature.details.data.call
import com.github.gwx90.revenera.feature.favorites.ui.FolderSyncConflict
import com.github.gwx90.revenera.feature.favorites.ui.appendFavorites
import com.github.gwx90.revenera.feature.favorites.ui.favoriteMessage
import com.github.gwx90.revenera.feature.favorites.ui.syncFavoritePages
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

class RemoteFavoritesTest {
    private val book = Comic("1", "A", "source")

    @Test
    fun folderExchangeMatchesTheSharedReader() {
        val file = java.io.File(checkNotNull(System.getProperty("favorite.fixture"))).resolveSibling("favorites.json")
        val (name, entries) = file.inputStream().use { FavoriteFolderJson.decode(it, setOf("f5_a")) }
        assertEquals("航行", name)
        assertEquals(listOf("007", "local-example"), entries.map { it.comicId })
        assertTrue(entries.last().isLocal)
        val encoded = FavoriteFolderJson.encode(name, entries.map { it.copy(addedTime = "") })
        val json = kotlinx.serialization.json.Json
        assertEquals(json.parseToJsonElement(file.readText()), json.parseToJsonElement(encoded.decodeToString()))
    }

    @Test
    fun latestWindowProbesFirstPageOnlyOnceAndClampsToAvailablePages() = runBlocking {
        suspend fun pages(limit: Int?, oldest: Boolean): List<Int> {
            val calls = mutableListOf<Int>()
            syncFavoritePages(limit, false, oldest, { page, _ ->
                calls += page
                PageResult(listOf(book), maxPage = 5)
            }) { it.size }
            return calls
        }
        assertEquals(listOf(1, 4, 5), pages(2, true))
        assertEquals(listOf(1, 2), pages(2, false))
        assertEquals((1..5).toList(), pages(200, true))
        assertEquals((1..5).toList(), pages(null, false))
    }

    @Test
    fun cursorsAreOpaqueAndCyclesFailBeforeReappending() {
        val tokens = mutableListOf<String?>()
        var saved = 0
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                syncFavoritePages(null, true, false, { _, token ->
                    tokens += token
                    PageResult(listOf(book), next = "page/+=2")
                }) { ++saved }
            }
        }
        assertEquals(listOf(null, "page/+=2"), tokens)
        assertEquals(1, saved)
    }

    @Test
    fun invalidLimitsNeverCallSource() {
        for (limit in listOf(0, 201)) {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { syncFavoritePages(limit, false, false, { _, _ -> error("called") }) { 0 } }
            }
        }
    }

    @Test
    fun pluginErrorsAreRedacted() {
        assertFalse(Exception("Login expired: secret").favoriteMessage().contains("secret"))
        assertFalse(Exception("secret").favoriteMessage().contains("secret"))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FolderSyncTransactionTest {
    // Use the same Robolectric sandbox as the image export test: both load the QuickJS JNI library.
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun sourceReloginFolderEditingAndOpenCcLookup() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = DatabaseModule.provideDatabase(context)
        val cookies = RoomCookieJar(db.cookieDao())
        val http = ReVeneraHttpClient(object : OkHttpClientProvider {
            override suspend fun currentClient() = error("No network needed")
        }, MemoryResponseCache(), CloudflareChallengeCoordinator())
        val dispatcher = JsMessageDispatcher(context, http, cookies)
        val runtime = QuickJsRuntime(context, dispatcher)
        try {
            val manager = ComicSourceManager(context, ComicSourceParser(context, runtime), runtime)
            val fixture = java.io.File(checkNotNull(System.getProperty("favorite.fixture")))
            manager.install(fixture.readText(), "browse.js")
            val shared = checkNotNull(manager.find("f5_a"))
            val online = RemoteFavorites(shared)
            assertTrue(online.supported && online.canRemove)
            assertEquals("稍后读", online.folders()["later"])
            shared.call("favorites.addOrDelFavorite", listOf("007", "later", true, null)) { Unit }
            val saved = online.page("later", 1, null).comics.single()
            assertEquals("风眼", saved.title)
            online.remove("later", saved)
            assertTrue(online.page("later", 1, null).comics.isEmpty())
            manager.install("""
                class Remote extends ComicSource {
                    name = "Remote"
                    key = "testfavorite"
                    version = "1.0.0"
                    account = { count: 0, login() { this.count++; return true } }
                    favorites = {
                        multiFolder: true, list: {},
                        loadFolders() { return {folders:this.list} },
                        addFolder(name) { this.list.f = name },
                        deleteFolder(id) { delete this.list[id] },
                        loadComics: (n,id) => {
                            if (this.account.count === 1) throw Error("Login expired")
                            if (this.account.count !== 2 || id !== 'f' || n !== 1) throw Error("Bad retry")
                            return {comics:this.removed ? [] : [{id:"1",title:"開戰",cover:"cover"}], maxPage:1}
                        },
                        addOrDelFavorite: (cid,id,add) => { this.removed = cid === "1" && id === "f" && !add }
                    }
                }
            """.trimIndent(), "testfavorite.js")
            val source = checkNotNull(manager.find("testfavorite"))
            val remote = RemoteFavorites(source)
            assertEquals(true, remote.supported && remote.multi)
            assertEquals(true, source.login("test", "test"))
            remote.create("漫画")
            assertEquals(mapOf("f" to "漫画"), remote.folders())
            val rows = remote.page("f", 1, null).comics
            assertEquals(1, db.appendFavorites("漫画", source.key, "f", true, rows))
            val search = LibrarySearch(db) { CommonAssetsModule.provideOpenCcConverter(context) }
            for (term in listOf("开战", "開戰")) {
                val match = search.search(term, "favorite_items").single()
                assertEquals("漫画", match.folder)
                assertEquals("1", match.comic)
            }
            remote.remove("f", rows.single())
            assertEquals(emptyList<Comic>(), remote.page("f", 1, null).comics)
            remote.delete("f")
            assertEquals(emptyMap<String, String>(), remote.folders())
        } finally {
            runtime.close()
            dispatcher.close()
            db.close()
        }
    }

    @Test
    fun retryPreservesExistingRowsAndDeletionDoesNotResurrectFolder() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ReVeneraDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val dao = db.favoriteDao()
            val book = Comic("1", "Original", "s", tags = listOf("tag"))
            assertEquals(1, db.appendFavorites("F", "s", "r", true, listOf(book, book)))
            assertEquals("r", dao.findFolder("F")?.syncSourceFolder)
            dao.updateFollowState("F", "1", "s", null, true, 10L, 20L)
            val before = dao.findItem("F", "1", "s")
            assertEquals(1, db.appendFavorites("F", "s", "r", false, listOf(book.copy(title = "New"), book.copy(id = "2"))))
            assertEquals(before, dao.findItem("F", "1", "s"))
            assertEquals(1, dao.findItem("F", "2", "s")?.displayOrder)
            suspend fun conflict() {
                try {
                    db.appendFavorites("F", "s", "other", false, listOf(book))
                    error("Expected link conflict")
                } catch (_: FolderSyncConflict) {
                    // Expected on both mismatched link and missing destination.
                }
            }
            conflict()
            dao.deleteFolder("F")
            conflict()
            assertNull(dao.findFolder("F"))
        } finally {
            db.close()
        }
    }

    @Test
    fun differentSourceInRemotePageRollsBackFolderAndItems() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), ReVeneraDatabase::class.java)
            .allowMainThreadQueries().build()
        try {
            val page = listOf(Comic("1", "第一本", "s"), Comic("2", "第二本", "other"))
            val failure = runCatching { db.appendFavorites("书单", "s", "r", true, page) }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
            assertNull(db.favoriteDao().findFolder("书单"))
        } finally {
            db.close()
        }
    }
}
