package com.github.gwx90.revenera.feature.favorites.ui

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.allViews
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import com.github.gwx90.revenera.core.common.di.CommonAssetsModule
import com.github.gwx90.revenera.core.database.LibrarySearch
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.database.repository.LocalFavoritesRepository
import com.github.gwx90.revenera.core.designsystem.LocalFloatingDockInset
import com.github.gwx90.revenera.core.designsystem.sharedCoverKey
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.jsengine.ComicSourceParser
import com.github.gwx90.revenera.core.jsengine.JsMessageDispatcher
import com.github.gwx90.revenera.core.jsengine.QuickJsRuntime
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.network.*
import com.github.gwx90.revenera.feature.details.ui.ComicImageLoaderEntryPoint
import com.github.gwx90.revenera.feature.favorites.FavoritesTestEnvironment
import dagger.hilt.internal.GeneratedComponent
import java.time.Duration
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = FavoritesCoverTest.CoverApp::class, qualifiers = "w800dp-h900dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FavoritesCoverTest {
    class CoverApp : Application(), GeneratedComponent, ComicImageLoaderEntryPoint {
        private val loader by lazy { ImageLoader.Builder(this).build() }
        override fun imageLoader() = loader
        override fun onTerminate() {
            loader.shutdown()
            super.onTerminate()
        }
    }

    private val app = ApplicationProvider.getApplicationContext<CoverApp>()
    private val main = shadowOf(Looper.getMainLooper())

    private suspend fun ComponentActivity.clickBook(title: String, folder: String? = null) {
        withTimeout(10_000) {
            while (true) {
                Snapshot.sendApplyNotifications()
                main.idleFor(Duration.ofMillis(48))
                val root = window.decorView.allViews.filterIsInstance<RootForTest>().single()
                root.measureAndLayoutForTest()
                val tile = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).singleOrNull { node ->
                    val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
                    title in texts && (folder == null || folder in texts)
                }
                if (tile != null) {
                    assertTrue(tile.config[SemanticsActions.OnClick].action!!.invoke())
                    break
                }
                delay(1)
            }
        }
    }

    @Test
    fun searchFiltersBeforeSubmissionAndYieldsToSelection() = runBlocking {
        ShadowChoreographer.setPaused(true)
        FavoritesTestEnvironment(app).use { env ->
            val db = DatabaseModule.provideDatabase(app)
            try {
                val favorites = LocalFavoritesRepository(db.favoriteDao())
                favorites.createFolder("A")
                for (title in listOf("Alpha", "Beta")) favorites.addToFolder("A", Comic(title, title, "源", "cover"))
                val vm = FavoritesViewModel(favorites, env.history, env.settings)
                vm.search = LibrarySearch(db) { CommonAssetsModule.provideOpenCcConverter(app) }
                try {
                    vm.selectFolder("A")
                    withTimeout(5000) {
                        while (vm.state.value.loading || vm.state.value.items.size != 2) {
                            main.idleFor(Duration.ofMillis(16))
                            delay(5)
                        }
                    }
                    Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                        val activity = host.get()
                        activity.setContent { FavoritesRoute({ _, _, _, _, _ -> }, { _, _, _, _, _ -> }, vm) }
                        activity.window.decorView.checkFavoriteSearch("Alpha", "取消 (1)")
                        checkFavoriteToggle("未读完", checked = false, click = true)
                        checkFavoriteToggle("未读完", checked = true)
                        checkFavoriteToggle("全部", checked = false, click = true)
                        checkFavoriteToggle("全部", checked = true)
                        checkFavoriteCommands()
                    }
                } finally {
                    vm.viewModelScope.cancel()
                    main.idleFor(Duration.ofMillis(64))
                }
            } finally {
                db.close()
            }
        }
    }

    @Test
    fun allFavoritesKeepsBothCopiesAndTheFolderViewDistinct() = runBlocking {
        ShadowChoreographer.setPaused(true)
        FavoritesTestEnvironment(app).use { env ->
            val folders = listOf("A", "A:源")
            val book = Comic("1/?", "同一本", "源", "cover")
            for (name in folders) {
                env.favorites.createFolder(name)
                env.favorites.addToFolder(name, book)
            }
            val vm = FavoritesViewModel(env.favorites, env.history, env.settings)
            val opened = mutableListOf<String>()
            try {
                Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                    val activity = host.get()
                    activity.setContent {
                        FavoritesRoute({ source, id, title, cover, key ->
                            assertEquals(listOf("源", "1/?", "同一本", "cover"), listOf(source, id, title, cover))
                            opened += key
                        }, { _, _, _, _, _ -> error("Unexpected resume") }, vm)
                    }
                    for (name in folders) activity.clickBook(book.title, name)
                    assertEquals(folders.map { sharedCoverKey("favorites.all:$it", "源", "1/?") }, opened)
                    vm.selectFolder("A")
                    activity.clickBook(book.title)
                    assertEquals(sharedCoverKey("favorites.folder:A", "源", "1/?"), opened.last())
                    assertEquals(3, opened.toSet().size)
                }
            } finally {
                vm.viewModelScope.cancel()
                main.idleFor(Duration.ofMillis(64))
            }
        }
    }

    private fun withLocalDock(large: Boolean = false, test: suspend View.(FavoritesViewModel, MutableState<Dp>) -> Unit) = runBlocking {
        ShadowChoreographer.setPaused(true)
        FavoritesTestEnvironment(app).use { env ->
            for (i in 1..16) {
                env.favorites.createFolder("Folder$i")
                env.favorites.addToFolder("Folder1", Comic("id$i", "Book$i"))
            }
            val vm = FavoritesViewModel(env.favorites, env.history, env.settings)
            val dock = mutableStateOf(0.dp)
            try {
                Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                    host.get().setContent {
                        val density = LocalDensity.current
                        CompositionLocalProvider(
                            LocalFloatingDockInset provides dock.value,
                            LocalDensity provides if (large) Density(density.density, 2f) else density,
                        ) {
                            FavoritesRoute({ _, _, _, _, _ -> }, { _, _, _, _, _ -> }, vm)
                        }
                    }
                    host.get().window.decorView.test(vm, dock)
                }
            } finally {
                vm.viewModelScope.cancel()
                main.idleFor(Duration.ofMillis(64))
            }
        }
    }

    @Test
    @Config(qualifiers = "w320dp-h800dp-mdpi")
    fun detailedRowsSwitchToThreeColumnsWithoutSwipe() = withLocalDock { vm, _ ->
        checkDisplayMode(vm)
    }

    @Test
    @Config(qualifiers = "w320dp-h800dp-mdpi")
    fun largeTypeKeepsThreeColumnsAndMenuTargets() = withLocalDock(large = true) { vm, _ ->
        checkDisplayMode(vm, large = true)
    }

    @Test
    @Config(qualifiers = "w400dp-h720dp-mdpi")
    fun dockClearsFavoritesAndFolderDrawer() = withLocalDock { vm, dock ->
        checkFavoriteGridEnd(dock, 15)
        checkFavoriteGridEnd(dock, vm.state.value.folders.size, drawer = true)
    }

    @Test
    @Config(qualifiers = "w400dp-h720dp-mdpi")
    fun dockLiftsUndoAndExternalMessageTogether() = withLocalDock { vm, dock ->
        checkUndoAndSnackbar(vm, dock)
    }

    @Test
    @Config(qualifiers = "w400dp-h720dp-mdpi")
    fun undoDoesNotStealAnExplicitScroll() = withLocalDock { vm, _ ->
        checkUndoAfterScroll(vm)
    }

    @Test
    @Config(qualifiers = "w400dp-h720dp-mdpi")
    fun dockClearsNetworkGridAndAlignsActions() = withRemoteSource(extra = 16) { _, manager ->
        val vm = NetworkFavoritesViewModel(manager)
        val dock = mutableStateOf(0.dp)
        try {
            Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                host.get().setContent {
                    CompositionLocalProvider(LocalFloatingDockInset provides dock.value) {
                        NetworkFavoritesRoute({}, { _, _, _, _, _ -> }, vm)
                    }
                }
                checkNetworkActions()
                vm.next()
                withTimeout(5000) {
                    while (vm.busy) {
                        main.idleFor(Duration.ofMillis(32))
                        delay(5)
                    }
                }
                assertEquals("Second", vm.comics.last().title)
                checkFavoriteGridEnd(dock, vm.comics.lastIndex)
            }
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    private fun withRemoteSource(extra: Int = 0, load: String? = null, test: suspend (ReVeneraDatabase, ComicSourceManager) -> Unit) = runBlocking {
        ShadowChoreographer.setPaused(true)
        val db = DatabaseModule.provideDatabase(app)
        val http = ReVeneraHttpClient(object : OkHttpClientProvider {
            override suspend fun currentClient() = error("No external requests")
        }, MemoryResponseCache(), CloudflareChallengeCoordinator())
        val dispatcher = JsMessageDispatcher(app, http, RoomCookieJar(db.cookieDao()))
        val runtime = QuickJsRuntime(app, dispatcher)
        try {
            val manager = ComicSourceManager(app, ComicSourceParser(app, runtime), runtime)
            manager.install("""
                class Remote extends ComicSource {
                    name = "Remote"
                    key = "testfavorite"
                    version = "1.0.0"
                    favorites = {
                        multiFolder: true,
                        addFolder(name) { },
                        loadFolders() { return {folders:{a:"A",b:"B"}} },
                        ${load ?: """
                        loadComics(n,id) {
                            const comics = [{id:"1",title:"First",cover:"cover"}]
                            for (let i = 0; i < $extra; i++) comics.push({id:"e"+i,title:"Extra"+i,cover:"cover"})
                            if (n === 2) comics.push({id:"2",title:"Second",cover:"cover"})
                            return {comics, maxPage:2}
                        }
                        """}
                    }
                }
            """.trimIndent(), "testfavorite.js")
            test(db, manager)
        } finally {
            main.idleFor(Duration.ofMillis(64))
            runtime.close()
            dispatcher.close()
            db.close()
        }
    }

    private suspend fun NetworkFavoritesViewModel.awaitIdle() = withTimeout(5000) {
        while (busy) {
            main.idleFor(Duration.ofMillis(16))
            delay(5)
        }
    }

    @Test fun failedInitialPageStillAllowsChangingFolderAndCancellingRefresh() = withRemoteSource(load = """
        loadComics(n, id) {
            if (id === "a") throw Error("offline")
            return {comics:[{id:"other", title:"Item", cover:"cover"}], maxPage:2}
        }
    """) { _, manager ->
        val vm = NetworkFavoritesViewModel(manager)
        try {
            vm.awaitIdle()
            assertNotNull(vm.failure)
            assertEquals(setOf("a", "b"), vm.folders.keys)
            vm.selectFolder("b")
            assertFalse(vm.isRefreshing)
            vm.awaitIdle()
            assertEquals("b", vm.folder)
            assertEquals("other", vm.comics.single().id)
            val before = vm.comics
            vm.refresh()
            assertTrue(vm.isRefreshing)
            vm.viewModelScope.cancel()
            vm.awaitIdle()
            assertFalse(vm.isRefreshing)
            assertNull(vm.failure)
            assertSame(before, vm.comics)
            assertTrue(vm.more)
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test fun failedRefreshKeepsRowsAndCursorUntilTheNewFirstPageSucceeds() = withRemoteSource(load = """
        loadNext(token, id) {
            if (!token) globalThis.calls = (globalThis.calls || 0) + 1
            if (!token && globalThis.calls === 2) throw Error("offline")
            return {comics:[{id:token || "first", title:"Item", cover:"cover"}], next:token ? null : "second"}
        }
    """) { _, manager ->
        val vm = NetworkFavoritesViewModel(manager)
        try {
            vm.awaitIdle()
            assertEquals("first", vm.comics.single().id)
            assertFalse(vm.isRefreshing)
            vm.refresh()
            assertTrue(vm.isRefreshing)
            vm.refresh()
            vm.awaitIdle()
            assertFalse(vm.isRefreshing)
            assertNotNull(vm.failure)
            assertEquals("first", vm.comics.single().id)
            assertTrue(vm.more)
            vm.next()
            assertFalse(vm.isRefreshing)
            vm.awaitIdle()
            assertEquals(listOf("first", "second"), vm.comics.map { it.id })
            vm.refresh()
            vm.awaitIdle()
            assertEquals("first", vm.comics.single().id)
            assertTrue(vm.more)
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test
    @Config(qualifiers = "w400dp-h820dp-mdpi")
    fun emptyNetworkGridAcceptsPullToRefresh() = withRemoteSource(load = """
        loadComics(n,id) {
            globalThis.calls = (globalThis.calls || 0) + 1
            return {comics:globalThis.calls === 1 ? [] : [{id:"one",title:"One",cover:"cover"}], maxPage:1}
        }
    """) { _, manager ->
        val vm = NetworkFavoritesViewModel(manager)
        try {
            vm.awaitIdle()
            assertTrue(vm.comics.isEmpty())
            Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                host.get().setContent { NetworkFavoritesRoute({}, { _, _, _, _, _ -> }, vm) }
                checkNetworkActions()
                val view = host.get().window.decorView
                val down = SystemClock.uptimeMillis()
                for (i in 0..15) {
                    val action = when (i) {
                        0 -> MotionEvent.ACTION_DOWN
                        15 -> MotionEvent.ACTION_UP
                        else -> MotionEvent.ACTION_MOVE
                    }
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                        view.width / 2f, view.height - 340f + 20f * i, 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    view.dispatchTouchEvent(event)
                    event.recycle()
                    main.idleFor(Duration.ofMillis(20))
                }
                vm.awaitIdle()
                assertEquals(listOf("one"), vm.comics.map { it.id })
            }
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun folderSyncValidatesPageLimitAndRetriesAfterNameConflict() = withRemoteSource { db, manager ->
        LocalFavoritesRepository(db.favoriteDao()).createFolder("Existing")
        val api = RemoteFavorites(checkNotNull(manager.find("testfavorite")))
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent {
                val vm = viewModel { FolderSyncViewModel(db, manager) }
                FolderSyncEditor("Existing", api, "a", onDismiss = {}, vm = vm)
            }
            // The dialog has its own Compose root, attached one frame after the activity.
            repeat(3) {
                Snapshot.sendApplyNotifications()
                main.idleFor(Duration.ofMillis(32))
            }
            checkFolderSync()
        }
    }

    @Test
    fun remotePageOverlapKeepsFirstKeyAndNextFolderGetsANewOne() = withRemoteSource { _, manager ->
        val vm = NetworkFavoritesViewModel(manager)
        val opened = mutableListOf<String>()
        try {
            Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                val activity = host.get()
                activity.setContent {
                    NetworkFavoritesRoute({}, { source, id, title, cover, key ->
                        assertEquals("testfavorite", source)
                        assertEquals(if (id == "1") "First" else "Second", title)
                        assertEquals("cover", cover)
                        opened += key
                    }, vm)
                }
                activity.clickBook("First")
                vm.next()
                activity.clickBook("Second")
                activity.clickBook("First")
                assertEquals(2, vm.comics.size)
                checkFavoriteToggle("Remote", checked = true)
                checkFavoriteToggle("A", checked = true)
                checkFavoriteToggle("B", checked = false, click = true)
                assertFalse(vm.isRefreshing)
                checkFavoriteToggle("B", checked = true)
                checkFavoriteToggle("A", checked = false)
                activity.clickBook("First")
                fun expected(folder: String, id: String) = sharedCoverKey("favorites.network:$folder", "testfavorite", id)
                assertEquals(listOf(expected("a", "1"), expected("a", "2"), expected("a", "1"), expected("b", "1")), opened)
            }
        } finally {
            vm.viewModelScope.cancel()
        }
    }
}
