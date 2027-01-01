package com.github.gwx90.revenera.feature.home

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.activity.compose.setContent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.allViews
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.lifecycleScope
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.common.text.EhTagAssetLoader
import com.github.gwx90.revenera.core.common.text.TagVariant
import com.github.gwx90.revenera.core.database.entity.ImageFavoriteComicEntity
import com.github.gwx90.revenera.core.database.entity.ImageFavoriteItemEntity
import com.github.gwx90.revenera.core.database.entity.LocalComicEntity
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.designsystem.HomeEditActions
import com.github.gwx90.revenera.core.designsystem.HomeEditBridge
import com.github.gwx90.revenera.core.designsystem.LocalHomeEditBridge
import com.github.gwx90.revenera.core.designsystem.LocalDockSearchShown
import com.github.gwx90.revenera.core.designsystem.LocalFloatingDockInset
import com.github.gwx90.revenera.core.designsystem.LocalHomeLogoBadge
import com.github.gwx90.revenera.core.designsystem.HapticCoalescer
import com.github.gwx90.revenera.core.designsystem.ReVeneraHapticKind
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.LocalThemeRevealOrigin
import com.github.gwx90.revenera.core.designsystem.ReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.sharedCoverKey
import com.github.gwx90.revenera.core.jsengine.SourceCatalogEntry
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.model.DailySelection
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import com.github.gwx90.revenera.core.model.ThemeMode
import com.github.gwx90.revenera.feature.home.ui.DailyRecommendations
import com.github.gwx90.revenera.feature.home.ui.HomeModuleSettings
import com.github.gwx90.revenera.feature.home.ui.EditPhase
import com.github.gwx90.revenera.feature.home.ui.HomeDataStreams
import com.github.gwx90.revenera.feature.home.ui.HomeSourceSelection
import com.github.gwx90.revenera.feature.home.ui.HomeRoute
import com.github.gwx90.revenera.feature.home.ui.HomeModule
import com.github.gwx90.revenera.feature.home.ui.HomeModuleBindings
import com.github.gwx90.revenera.feature.home.ui.HomeModuleCatalog
import com.github.gwx90.revenera.feature.home.ui.HomeViewModel
import com.github.gwx90.revenera.feature.home.ui.dailyFeed
import java.io.File
import java.io.IOException
import java.time.Duration
import java.time.LocalDate
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HomeViewModelTest {
    private lateinit var environment: HomeTestEnvironment
    private lateinit var viewModel: HomeViewModel

    private val daily by lazy {
        DailyRecommendations(ApplicationProvider.getApplicationContext(), environment.history, environment.local)
    }

    @Test fun dailyLabelsRespectEachSourceWithoutTranslatingRequestsOrCache() = runBlocking {
        val manager = environment.manager
        for (key in listOf("first", "second")) {
            manager.install("""
                class Feed extends ComicSource {
                    key = '$key'; name = 'Feed-$key'; version = '1.0.0';
                    translation = {zh_TW: {'Feed-$key':'來源-$key', Special:'特選'}};
                    comic = {enableTagsTranslate: ${key == "first"}};
                    category = {title:'Browse', parts:[
                        {name:'Languages', categories:['english','Special'], itemType:'search'}
                    ]};
                    search = {loadNext(q, opts, next) {
                        globalThis.calls = (globalThis.calls || 0) + 1;
                        return {comics:[{id:'raw', title:q, tags:['language:english','Special']}]};
                    }};
                }
            """.trimIndent(), "$key.js")
        }
        val selection = DailySelection(sources = listOf("first"), tags = listOf("english"))
        environment.settings.update { it.copy(language = "zh-TW", dailyRecommendations = selection) }
        openHome()
        val day = LocalDate.of(2026, 12, 3)
        viewModel.checkDaily(day = day).join()
        val state = withTimeout(10_000) { viewModel.state.first { it.translator?.variant == TagVariant.TRADITIONAL } }
        val labels = requireNotNull(state.dailyLabels)
        assertEquals("來源-first", state.dailySources["first"])
        assertEquals("來源-first", labels.sourceName("first", manager.sourceNames.value.getValue("first")))
        assertTrue("來源-first" in state.sourceNames)
        assertEquals(listOf("english", "Special"), labels.tags)
        assertEquals("特選", labels.filter("Special", selection.sources, null))
        assertEquals("英語", labels.filter("english", selection.sources, state.translator))
        assertEquals("english", labels.filter("english", listOf("second"), state.translator))
        val book = state.daily.single()
        assertEquals("english", book.title)
        assertEquals(listOf("language:english", "Special"), book.tags)
        assertEquals("語言:english", labels.poster(book.tags.first(), "first", null))
        assertEquals("語言:英語", labels.poster(book.tags.first(), "first", state.translator))
        assertEquals("語言:english", labels.poster(book.tags.first(), "second", state.translator))
        assertEquals("特選", labels.poster("Special", "second", state.translator))
        assertEquals(selection, environment.settings.current().dailyRecommendations)
        val feed = dailyFeed(manager.all(), environment.settings.current(), day)
        assertEquals(book, daily.load(feed) { error("Translated labels must not invalidate the cache") }.single())
        assertEquals(1, (manager.evaluateDebugJs("calls") as Number).toInt())
    }

    @Test fun dailyCacheHonorsAllSourcesDateFiltersAndPreviousBatch() = runBlocking {
        val source = environment.manager.install("""
            class Feed extends ComicSource {
                key = 'feed'; name = 'Feed'; version = '1.0.0';
                explore = [{title:'Today',type:'multiPageComicList',load(page) {
                    globalThis.loads = (globalThis.loads || 0) + 1;
                    return {comics:Array.from({length:24}, (_,i)=>({id:String(i),title:'Book-'+i+'!',cover:'a'}))};
                }}];
            }
        """.trimIndent(), "feed.js")
        val sources = listOf(source)
        val day = LocalDate.of(2026,12,1)
        val prefs = environment.settings.current()
        val first = daily.load(dailyFeed(sources, prefs, day))
        assertEquals(10, first.size)
        assertTrue(first.all { it.sourceKey == "feed" })
        environment.history.recordVisit(HistoryRecord(comicId = first[0].id, sourceKey = "feed",
            title = "read", cover = "", updatedAtEpochMs = 1000))
        environment.local.upsert(LocalComicEntity(first[1].id, "feed", "local", directory = "books", cover = "", createdAt = 1))
        val blocked = prefs.copy(blockedWords = listOf(first[2].title))
        assertEquals(first.drop(3), daily.load(dailyFeed(sources, blocked, day)))
        assertEquals(1, (environment.manager.evaluateDebugJs("loads") as Number).toInt())
        val changed = daily.load(dailyFeed(sources, blocked, day), first)
        assertEquals(10, changed.size)
        assertTrue(changed.none { item -> first.any { it.id == item.id } })
        daily.load(dailyFeed(sources, blocked, day.plusDays(1)))
        assertEquals(3, (environment.manager.evaluateDebugJs("loads") as Number).toInt())
        assertTrue(daily.load(dailyFeed(sources, prefs.copy(explorePages = listOf("#none")), day)).isEmpty())
        assertTrue(daily.load(dailyFeed(sources, prefs.copy(dailyRecommendations = DailySelection(false)), day)).isEmpty())
    }

    @Test fun returningAfterReadingKeepsTheEntireBatchWithoutRequeryingTheSource() = runBlocking {
        environment.manager.install("""
            class Feed extends ComicSource {
                key = 'feed'; name = 'Feed'; version = '1.0.0';
                explore = [{title:'Today',type:'multiPageComicList',load() {
                    globalThis.loads = (globalThis.loads || 0) + 1;
                    return {comics:Array.from({length:4}, (_,i)=>({id:String(i), title:'Book-'+i+'!'}))};
                }}];
            }
        """.trimIndent(), "feed.js")
        openHome()
        viewModel.checkDaily()
        awaitUntil { viewModel.state.value.daily.size == 4 }
        val original = viewModel.state.value.daily
        val second = original[1]
        environment.history.recordVisit(HistoryRecord(second.id, second.title, "", 1, second.sourceKey))
        val batch = viewModel.state.value.dailyBatch
        val selected = second.sourceKey to second.id
        viewModel.selectPoster(batch, selected)
        viewModel.checkDaily().join()
        assertTrue(original === viewModel.state.value.daily)
        assertEquals(selected, viewModel.state.value.selectedDailyKey)
        assertEquals(batch, viewModel.state.value.dailyBatch)
        assertEquals(1, (environment.manager.evaluateDebugJs("loads") as Number).toInt())

        environment.settings.update { it.copy(blockedWords = listOf(original.first().title)) }
        viewModel.checkDaily().join()
        assertEquals(original.drop(2), viewModel.state.value.daily)
        viewModel.selectPoster(batch, original.last().sourceKey to original.last().id)
        assertEquals(original[2].id, viewModel.state.value.selectedDailyKey?.second)
        val tomorrow = LocalDate.now().plusDays(1)
        repeat(2) { viewModel.checkDaily(day = tomorrow).join() }
        assertEquals(2, (environment.manager.evaluateDebugJs("loads") as Number).toInt())
        assertTrue(viewModel.state.value.daily.none { it.id == second.id || it.id == original.first().id })
    }

    @Test fun resumeSkipsCatalogScanButStillChecksLoginAndSourceReplacement() = runBlocking {
        val manager = environment.manager
        val script = """
            class Feed extends ComicSource {
                key = 'feed'; name = 'Feed'; version = '1.0.0';
                get isLogged() { return !!globalThis.signedIn }
                explore = [{title:'Today',type:'multiPageComicList',load() {
                    return {comics:[{id:'1',title:globalThis.signedIn ? '会员' : '访客'}]};
                }}];
            }
        """.trimIndent()
        val source = manager.install(script, "feed.js")
        // Count actual reads in availableUpdates without adding a test hook to the manager.
        val scans = ConcurrentLinkedQueue<Thread>()
        val catalog = object : AbstractList<SourceCatalogEntry>() {
            override val size = 1
            override fun get(index: Int): SourceCatalogEntry {
                scans += Thread.currentThread()
                return SourceCatalogEntry("Feed", "feed", "2.0.0", "feed.js")
            }
        }
        manager.javaClass.getDeclaredField("builtInCatalog").apply { isAccessible = true }.set(manager, catalog)
        openHome()
        awaitUntil { viewModel.state.value.sourceUpdates == 1 }
        viewModel.checkDaily().join()
        assertEquals("访客", viewModel.state.value.daily.single().title)
        manager.evaluateDebugJs("globalThis.signedIn = true")
        viewModel.checkDaily().join()
        assertEquals("会员", viewModel.state.value.daily.single().title)
        assertEquals("same sources must reuse the catalog result", 1, scans.size)
        assertFalse("catalog scanned on UI", Looper.getMainLooper().thread in scans)

        manager.replace(source, script.replace("name = 'Feed'", "name = 'Edited'"))
        viewModel.checkDaily().join()
        assertEquals(listOf("Edited"), viewModel.state.value.sourceNames)
        assertEquals(2, scans.size)
        manager.remove("feed")
        viewModel.checkDaily().join()
        assertTrue(viewModel.state.value.sourceNames.isEmpty())
        assertEquals(0, viewModel.state.value.sourceUpdates)
    }

    @Test fun sameVersionSourceEditsReloadOnceAndResumeDoesNotCancelShuffle() = runBlocking {
        val manager = environment.manager
        fun script(title: String) = """
            class Feed extends ComicSource {
                key = 'feed'; name = 'Feed'; version = '1.0.0';
                explore = [{title:'Today',type:'multiPageComicList',load() {
                    globalThis.calls = (globalThis.calls || 0) + 1;
                    return {comics:[{id:'1', title:'$title'}]};
                }}];
            }
        """.trimIndent()
        val source = manager.install(script("原始"), "feed.js")
        openHome()
        viewModel.checkDaily().join()
        assertEquals("原始", viewModel.state.value.daily.single().title)
        manager.replace(source, script("已修改"))
        viewModel.checkDaily().join()
        assertEquals("已修改", viewModel.state.value.daily.single().title)
        val initial = (manager.evaluateDebugJs("calls") as Number).toInt()
        val shuffle = viewModel.checkDaily(changeBatch = true)
        viewModel.checkDaily().join()
        shuffle.join()
        assertFalse(shuffle.isCancelled)
        assertEquals(initial + 1, (manager.evaluateDebugJs("calls") as Number).toInt())
        assertFalse(viewModel.state.value.dailyLoading)
    }

    @Test fun replacedSourceCannotPublishOrDetachAnInFlightRefresh() = runBlocking {
        val manager = environment.manager
        fun script(title: String, wait: String) = """
            class Feed extends ComicSource {
                key = 'feed'; name = 'Feed'; version = '1.0.0';
                explore = [{title:'Today',type:'multiPageComicList',async load() {
                    $wait
                    return {comics:[{id:'1', title:'$title'}]};
                }}];
            }
        """.trimIndent()
        val old = manager.install(script("旧", "await new Promise(r => globalThis.release = r);"), "feed.js")
        openHome()
        val check = viewModel.checkDaily()
        withTimeout(4_000) {
            while (manager.evaluateDebugJs("typeof globalThis.release") != "function") delay(10)
        }
        manager.replace(old, script("新", ""))
        manager.evaluateDebugJs("globalThis.release(); true")
        withTimeout(4_000) { check.join() }
        assertFalse(check.isCancelled)
        assertFalse(viewModel.state.value.dailyLoading)
        assertEquals("新", viewModel.state.value.daily.single().title)
    }

    @Test fun missingOnlySelectedFeedDoesNotBroadenTheRequestOrOverwritePreferences() = runBlocking {
        val manager = environment.manager
        manager.install("class Old extends ComicSource { key='old'; name='Old'; version='1.0.0'; }", "old.js")
        manager.install("""
            class Other extends ComicSource {
                key='other'; name='Other'; version='1.0.0';
                explore = [{title:'Today',type:'multiPageComicList',load(page) {
                    globalThis.calls = (globalThis.calls || 0) + 1;
                    return {comics:[{id:'remaining',title:'Remaining'}]};
                }}];
            }
        """.trimIndent(), "other.js")
        environment.settings.update { it.copy(dailyRecommendations = DailySelection(sources = listOf("old"))) }
        openHome()
        manager.remove("old")
        viewModel.checkDaily()
        awaitUntil { viewModel.state.value.run { dailySources.keys == setOf("other") && !dailyLoading } }
        val state = viewModel.state.value
        assertEquals(DailySelection(sources = listOf("old")), state.dailySelection)
        val prefs = environment.settings.current()
        assertEquals(state.dailySelection, prefs.dailyRecommendations)
        assertTrue(state.daily.isEmpty())
        assertEquals(state.daily, daily.load(dailyFeed(manager.all(), prefs, LocalDate.now())))
        assertEquals("undefined", manager.evaluateDebugJs("typeof globalThis.calls"))

        viewModel.selectDaily(state.dailySelection.copy(sources = emptyList()))
        awaitUntil { viewModel.state.value.daily.singleOrNull()?.id == "remaining" }
        assertEquals(DailySelection.DEFAULT, environment.settings.current().dailyRecommendations)
    }

    @Test fun partialSourceListsNeverPruneEitherPreferenceEvenWithRecommendationsOff() = runBlocking {
        val original = DailySelection(enabled = false, sources = listOf("gone", "kept"), tags = listOf("风景"))
        environment.settings.update { it.copy(dailyRecommendations = original) }
        environment.implicit.setComicSourceEnabled("gone", false)
        val manager = environment.manager
        val kept = manager.install("class Kept extends ComicSource { key='kept'; name='Kept'; version='1.0.0'; }", "kept.js")
        kept.filePath.resolveSibling("gone.js").writeText("class Broken extends ComicSource { key='gone';")
        assertEquals(listOf("kept"), manager.reload().map { it.key })
        openHome()
        viewModel.checkDaily().join()
        assertTrue("kept" in viewModel.state.value.dailySources)
        assertTrue(viewModel.state.value.dailyCacheChecked)
        assertFalse(viewModel.state.value.dailyLoading)
        assertEquals(original, viewModel.state.value.dailySelection)
        assertEquals(original, environment.settings.current().dailyRecommendations)
        manager.remove("kept")
        viewModel.checkDaily()
        awaitUntil { viewModel.state.value.dailySources.isEmpty() }
        assertEquals(original, environment.settings.current().dailyRecommendations)
        assertEquals(setOf("gone"), environment.implicit.disabledComicSources.first())
    }

    @Test fun recommendationsIntersectEnabledAndSelectedWithoutFallingBackToAll() = runBlocking {
        installDailyFeed()
        environment.manager.install("""
            class Other extends ComicSource {
                key='other'; name='Other'; version='1.0.0';
                explore = [{title:'Today',type:'multiPageComicList',load() {
                    globalThis.otherCalls = (globalThis.otherCalls || 0) + 1;
                    return {comics:[{id:'b',title:'Other'}]};
                }}];
            }
        """.trimIndent(), "other.js")
        val store = environment.implicit
        store.setComicSourceEnabled("other", false)
        openHome()
        viewModel.checkDaily().join()
        assertEquals(setOf("feed"), viewModel.state.value.daily.map { it.sourceKey }.toSet())
        assertEquals(2, viewModel.state.value.sourceCount)
        val chosen = DailySelection(sources = listOf("other", "unloaded"))
        environment.settings.update { it.copy(dailyRecommendations = chosen) }
        viewModel.checkDaily().join()
        assertTrue(viewModel.state.value.daily.isEmpty())
        assertEquals(chosen, environment.settings.current().dailyRecommendations)
        environment.settings.update { it.copy(dailyRecommendations = DailySelection.DEFAULT) }
        store.setComicSourceEnabled("feed", false)
        viewModel.checkDaily(changeBatch = true).join()
        assertTrue(viewModel.state.value.daily.isEmpty())
        assertFalse(viewModel.state.value.dailyLoading)
        assertEquals("undefined", environment.manager.evaluateDebugJs("typeof globalThis.otherCalls"))
        assertEquals(1, (environment.manager.evaluateDebugJs("calls") as Number).toInt())
        store.setComicSourceEnabled("other", true)
        viewModel.checkDaily().join()
        assertEquals("other", viewModel.state.value.daily.single().sourceKey)
    }

    @Test fun sourceMenuSettlesWritesBeforeOneRefreshAndSkipsANetZeroChange() = runBlocking {
        installDailyFeed()
        val gate = CompletableDeferred<Unit>()
        var writes = 0
        var refreshes = 0
        val store = interceptWrites { writes++; gate.await() }
        openHome(store)
        viewModel.checkDaily().join()
        val menu = HomeSourceSelection(environment.manager, store, viewModel.viewModelScope) {
            refreshes++
            viewModel.checkDaily(settledDisabled = it)
        }
        menu.open()
        menu.setEnabled("feed", false)
        assertEquals(setOf("feed"), menu.state.value.disabled)
        menu.setEnabled("feed", true)
        menu.setEnabled("feed", false)
        val close = requireNotNull(menu.close())
        assertNull(menu.close())
        assertEquals(1, writes)
        assertEquals(0, refreshes)
        assertTrue(menu.state.value.settling)
        assertTrue(viewModel.state.value.daily.isNotEmpty())
        gate.complete(Unit)
        withTimeout(4_000) { close.join() }
        assertEquals(3, writes)
        assertEquals(1, refreshes)
        assertEquals(setOf("feed"), store.disabledComicSources.first())
        assertTrue(viewModel.state.value.daily.isEmpty())
        menu.open()
        menu.setEnabled("feed", true)
        menu.setEnabled("feed", false)
        requireNotNull(menu.close()).join()
        assertEquals(1, refreshes)
        assertEquals(setOf("feed"), menu.state.value.disabled)
    }

    @Test fun immediatelyReopeningTheMenuCannotDropThePreviousCommittedRefresh() = runBlocking {
        installDailyFeed()
        openHome()
        viewModel.checkDaily().join()
        val menu = viewModel.sourceMenu
        menu.open()
        requireNotNull(menu.setEnabled("feed", false)).join()
        val reopen = async(Dispatchers.Unconfined) {
            menu.state.first { !it.open && !it.settling }
            menu.open()
        }
        requireNotNull(menu.close()).join()
        withTimeout(4_000) { reopen.await() }
        assertTrue(menu.state.value.open)
        assertTrue(viewModel.state.value.daily.isEmpty())
        requireNotNull(menu.close()).join()
        assertTrue(viewModel.state.value.daily.isEmpty())
    }

    @Test fun cancelledDismissalCanBeRetriedAndResumeCannotRefreshDuringTheMenu() = runBlocking {
        installDailyFeed()
        val gate = CompletableDeferred<Unit>()
        openHome(interceptWrites { gate.await() })
        viewModel.checkDaily().join()
        val menu = viewModel.sourceMenu
        menu.open()
        val write = requireNotNull(menu.setEnabled("feed", false))
        requireNotNull(menu.close()).cancelAndJoin()
        assertTrue(menu.state.value.open)
        assertFalse(menu.state.value.settling)
        gate.complete(Unit)
        write.join()
        viewModel.checkDaily().join()
        assertTrue(viewModel.state.value.daily.isNotEmpty())
        requireNotNull(menu.close()).join()
        assertTrue(viewModel.state.value.daily.isEmpty())
        assertFalse(menu.active)
    }

    @Test fun failedToggleRollsBackOnlyItsOwnGenerationAndSurfacesTheFailure() = runBlocking {
        installDailyFeed()
        val gate = CompletableDeferred<Unit>()
        var writes = 0
        openHome(interceptWrites {
            when (++writes) {
                1 -> { gate.await(); throw IOException("first") }
                4 -> throw IOException("latest")
            }
        })
        viewModel.checkDaily().join()
        val menu = viewModel.sourceMenu
        menu.open()
        menu.setEnabled("feed", false)
        menu.setEnabled("feed", true)
        val latest = requireNotNull(menu.setEnabled("feed", false))
        gate.complete(Unit)
        latest.join()
        assertEquals(setOf("feed"), menu.state.value.disabled)
        assertNull(menu.state.value.message)
        requireNotNull(menu.setEnabled("feed", true)).join()
        assertEquals(setOf("feed"), menu.state.value.disabled)
        assertTrue(menu.state.value.message.orEmpty().contains("Feed"))
        menu.dismissMessage()
        requireNotNull(menu.close()).join()
        assertNull(menu.state.value.message)
        assertTrue(viewModel.state.value.daily.isEmpty())
        assertEquals(setOf("feed"), environment.implicit.disabledComicSources.first())
    }

    @Test fun delayedToggleCannotResurrectADisabledKeyAfterUninstallAndReinstall() = runBlocking {
        installDailyFeed()
        val gate = CompletableDeferred<Unit>()
        openHome(interceptWrites { gate.await() })
        viewModel.checkDaily().join()
        val menu = viewModel.sourceMenu
        menu.open()
        menu.setEnabled("feed", false)
        assertTrue(environment.manager.remove("feed"))
        environment.implicit.setComicSourceEnabled("feed", true)
        installDailyFeed()
        assertNull(menu.setEnabled("feed", true))
        gate.complete(Unit)
        requireNotNull(menu.close()).join()
        assertTrue(environment.implicit.disabledComicSources.first().isEmpty())
        assertTrue(menu.state.value.disabled.isEmpty())
    }

    @Test fun layoutSavingFreezesDraftAndNavigationThenPersistsExplicitlyHiddenHome() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        openHome(interceptWrites { gate.await() })
        val editor = viewModel.layout
        awaitUntil { editor.state.value.saved != null }
        editor.begin()
        val ids = HomeLayoutConfig.DEFAULT_ORDER
        editor.edit { it.move(ids.last(), ids.first()) }
        editor.begin()
        assertEquals(ids.last(), editor.state.value.draft!!.visibleIds.first())
        editor.edit { draft -> ids.fold(draft) { d, id -> d.setHidden(id, true) } }
        val before = editor.state.value.draft
        val job = requireNotNull(editor.save())
        assertTrue(editor.state.value.navigationBlocked)
        assertNull(editor.save())
        editor.discard()
        editor.edit { it.restoreDefaults() }
        assertSame(before, editor.state.value.draft)
        assertEquals(HomeLayoutConfig.DEFAULT_B, environment.implicit.homeLayout.first())
        gate.complete(Unit)
        job.join()
        assertEquals(EditPhase.VIEWING, editor.state.value.phase)
        val saved = environment.implicit.homeLayout.first()
        assertTrue(saved.isCustomized)
        assertEquals(ids.toSet(), saved.hiddenIds)
        editor.begin()
        assertTrue(editor.state.value.draft!!.visibleIds.isEmpty())
        editor.edit { it.restoreDefaults() }
        editor.discard()
        assertEquals(saved, environment.implicit.homeLayout.first())
    }

    @Test fun moduleSettingsKeepMissingSlotsAndShowRegisteredModulesEvenWithoutContent() = runBlocking {
        val base = HomeLayoutConfig.DEFAULT_B
        val extra = TestStatusModule()
        val saved = base.copy(orderedIds = listOf("missing.slot") + base.orderedIds.reversed(),
            hiddenIds = setOf("missing.slot", HomeLayoutConfig.MODULE_CONTINUE), isCustomized = true)
        environment.implicit.saveHomeLayout(base, saved)
        openHome(extra = extra)
        val settings = HomeModuleSettings(viewModel.catalog, environment.implicit)
        val initial = settings.options.first()
        assertEquals(base.orderedIds.reversed() + extra.descriptor.id, initial.map { it.id })
        assertEquals(listOf(false, true, true, false), initial.map { it.enabled })
        settings.setEnabled(HomeLayoutConfig.MODULE_CONTINUE, true)
        settings.setEnabled(extra.descriptor.id, true)
        val next = environment.implicit.homeLayout.first()
        assertEquals(saved.orderedIds + extra.descriptor.id, next.orderedIds)
        assertEquals(setOf("missing.slot"), next.hiddenIds)
        awaitUntil { viewModel.layout.state.value.saved == next }
        viewModel.layout.begin()
        assertEquals(initial.map { it.id }, viewModel.layout.state.value.draft!!.visibleIds)
    }

    @Test fun fullLegacyLayoutSurvivesEditingAndNewModulesWaitForExplicitEnable() = runBlocking {
        val key = stringPreferencesKey("homeLayout")
        val old = List(64) { "漫".repeat(31) + it.toString().padStart(3, '0') }
        val ids = old.joinToString { "\"" + it + "\"" }
        val raw = """{"schemaVersion":1,"orderedIds":[$ids],"hiddenIds":[$ids],"isCustomized":true}"""
        environment.implicitData.edit { it[key] = raw }
        val extra = TestStatusModule()
        openHome(extra = extra)
        val settings = HomeModuleSettings(viewModel.catalog, environment.implicit)
        val editor = viewModel.layout
        awaitUntil { editor.state.value.saved != null }
        editor.begin()
        val draft = requireNotNull(editor.state.value.draft)
        assertEquals(old + HomeLayoutConfig.DEFAULT_ORDER + extra.descriptor.id, draft.order)
        assertTrue(draft.visibleIds.isEmpty())
        assertTrue(editor.state.value.registry.requiredData(editor.state.value.saved!!).isEmpty())
        editor.edit { it.restoreDefaults() }
        requireNotNull(editor.save()).join()
        val reset = environment.implicit.homeLayout.first()
        assertEquals(draft.order, reset.orderedIds)
        assertEquals(old.toSet() + extra.descriptor.id, reset.hiddenIds)
        assertFalse(settings.options.first().last().enabled)
        settings.setEnabled(extra.descriptor.id, true)
        val enabled = environment.implicit.homeLayout.first()
        assertEquals(draft.order, enabled.orderedIds)
        assertEquals(old.toSet(), enabled.hiddenIds)
        assertTrue(settings.options.first().last().enabled)
        assertEquals(raw, environment.implicitData.data.first()[key])
    }

    @Test fun moduleSettingsCannotOverwriteConcurrentEditsOrFutureLayouts() = runBlocking {
        openHome()
        val base = HomeLayoutConfig.DEFAULT_B
        val remote = base.copy(orderedIds = base.orderedIds.reversed(), isCustomized = true)
        val settings = HomeModuleSettings(viewModel.catalog, interceptWrites {
            environment.implicit.saveHomeLayout(base, remote)
        })
        val id = HomeLayoutConfig.MODULE_DAILY
        assertTrue(runCatching { settings.setEnabled(id, false) }.exceptionOrNull() is IllegalStateException)
        assertEquals(remote, environment.implicit.homeLayout.first())
        val key = stringPreferencesKey("homeLayoutV2")
        val future = """{"layoutVersion":3,"instances":[]}"""
        environment.implicitData.edit { it[key] = future }
        val fresh = HomeModuleSettings(viewModel.catalog, environment.implicit)
        assertTrue(runCatching { fresh.setEnabled(id, false) }.exceptionOrNull() is IllegalStateException)
        assertEquals(future, environment.implicitData.data.first()[key])
    }

    @Test fun conflictingLayoutRequiresExplicitRebaseOrReloadBeforeRetry() = runBlocking {
        openHome()
        val editor = viewModel.layout
        awaitUntil { editor.state.value.saved != null }
        val base = HomeLayoutConfig.DEFAULT_B
        val remote = base.copy(orderedIds = base.orderedIds.reversed(), isCustomized = true)
        editor.begin()
        editor.edit { it.setHidden(HomeLayoutConfig.MODULE_SHORTCUTS, true) }
        val mine = requireNotNull(editor.state.value.draft)
        environment.implicit.saveHomeLayout(base, remote)
        requireNotNull(editor.save()).join()
        assertEquals(EditPhase.CONFLICT, editor.state.value.phase)
        assertEquals(mine, editor.state.value.draft)
        assertNull(editor.save())
        assertEquals(remote, environment.implicit.homeLayout.first())
        editor.resolveConflict(keepDraft = true)
        assertEquals(remote, editor.state.value.expected)
        requireNotNull(editor.save()).join()
        assertEquals(mine.toConfig(), environment.implicit.homeLayout.first())
        editor.begin()
        editor.edit { it.restoreDefaults() }
        environment.implicit.saveHomeLayout(mine.toConfig(), remote)
        requireNotNull(editor.save()).join()
        editor.resolveConflict(keepDraft = false)
        assertEquals(remote.orderedIds, editor.state.value.draft!!.visibleIds)
        assertEquals(remote, editor.state.value.expected)
    }

    @Test fun opaqueFutureLayoutIsReadOnlyEvenWhenStoreDisplaysDefaultB() = runBlocking {
        val key = stringPreferencesKey("homeLayout")
        val raw = """{"schemaVersion":2,"modules":{"newFormat":[1,2,3]}}"""
        environment.implicitData.edit { it[key] = raw }
        openHome()
        val editor = viewModel.layout
        awaitUntil { editor.state.value.saved != null }
        editor.begin()
        editor.edit { it.setHidden(HomeLayoutConfig.MODULE_DAILY, true) }
        requireNotNull(editor.save()).join()
        assertEquals(EditPhase.READ_ONLY, editor.state.value.phase)
        assertTrue(editor.state.value.message.orEmpty().contains("更高版本"))
        assertEquals(setOf(HomeLayoutConfig.MODULE_DAILY), editor.state.value.draft!!.hidden)
        assertNull(editor.save())
        assertEquals(raw, environment.implicitData.data.first()[key])
    }

    @Test fun cancelledAndFailedSavesKeepTheDraftForRetry() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        var attempt = 0
        openHome(interceptWrites {
            when (++attempt) {
                1 -> gate.await()
                2 -> throw IOException("disk full")
            }
        })
        val editor = viewModel.layout
        awaitUntil { editor.state.value.saved != null }
        editor.begin()
        editor.edit { it.setHidden(HomeLayoutConfig.MODULE_DAILY, true) }
        val mine = requireNotNull(editor.state.value.draft)
        requireNotNull(editor.save()).cancelAndJoin()
        assertEquals(EditPhase.EDITING, editor.state.value.phase)
        assertNull(editor.state.value.message)
        requireNotNull(editor.save()).join()
        assertTrue(editor.state.value.message.orEmpty().contains("重试"))
        assertSame(mine, editor.state.value.draft)
        assertEquals(HomeLayoutConfig.DEFAULT_B, environment.implicit.homeLayout.first())
        requireNotNull(editor.save()).join()
        assertEquals(mine.toConfig(), environment.implicit.homeLayout.first())
    }

    @Test fun recommendationsBoundParallelWorkAndIsolateFailedFeeds() = runBlocking {
        val sources = (1..7).map { i ->
            environment.manager.install("""
                class Feed extends ComicSource {
                    key = 'feed$i'; name = 'Feed'; version = '1.0.0';
                    explore = [{title:'Today',type:'multiPageComicList',async load(page) {
                        globalThis.calls = (globalThis.calls || 0) + 1;
                        globalThis.active = (globalThis.active || 0) + 1;
                        globalThis.high = Math.max(globalThis.high || 0, active);
                        const first = calls === 1;
                        await new Promise(resolve => setTimeout(resolve, 45));
                        globalThis.active--;
                        if (first) throw new Error('offline');
                        return {comics:[{id:'same-id',title:'book$i'}]};
                    }}];
                }
            """.trimIndent(), "feed$i.js")
        }
        val rows = daily.load(dailyFeed(sources, environment.settings.current(), LocalDate.of(2026,12,3)))
        assertEquals(6, (environment.manager.evaluateDebugJs("calls") as Number).toInt())
        assertTrue((environment.manager.evaluateDebugJs("high") as Number).toInt() in 1..3)
        assertEquals(5, rows.map { it.sourceKey }.distinct().size)
    }

    @Test fun customTagSearchRespectsSelectedSourcesAndDoesNotPolluteHistory() = runBlocking {
        val source = environment.manager.install("""
            class TagSearch extends ComicSource {
                key = 'tagged'; name = 'Tagged'; version = '1.0.0';
                search = {loadNext(q, opts, next) { return {comics:[{id:'a',title:q}]}; }};
            }
        """.trimIndent(), "tagged.js")
        val prefs = environment.settings.current().copy(dailyRecommendations = DailySelection(tags = listOf("风景")))
        val day = LocalDate.of(2026,12,2)
        assertEquals("风景", daily.load(dailyFeed(listOf(source), prefs, day)).single().title)
        assertTrue(daily.load(dailyFeed(listOf(source), prefs.copy(searchSources = emptyList()), day)).isEmpty())
        assertTrue(environment.settings.searchHistory.first().isEmpty())
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        environment = HomeTestEnvironment(ApplicationProvider.getApplicationContext<Context>())
    }

    @After
    fun tearDown() {
        if (::viewModel.isInitialized) viewModel.viewModelScope.cancel()
        environment.close()
        Dispatchers.resetMain()
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
    }

    private fun interceptWrites(before: suspend () -> Unit): ImplicitDataStore {
        val data = environment.implicitData
        return ImplicitDataStore(object : DataStore<Preferences> by data {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                before()
                return data.updateData(transform)
            }
        })
    }

    private val streams by lazy {
        with(environment) { HomeDataStreams(history, local, images, favorites, settings) }
    }

    private fun openHome(
        store: ImplicitDataStore = environment.implicit,
        extra: HomeModule? = null,
        data: HomeDataStreams = streams,
    ) {
        viewModel = with(environment) {
            HomeViewModel(manager, data, settings, daily,
                EhTagAssetLoader(ApplicationProvider.getApplicationContext<Context>()), store,
                HomeModuleCatalog(with(HomeModuleBindings) { setOfNotNull(daily(), shortcuts(), continueReading(), extra) },
                    packages))
        }
    }

    private fun awaitUntil(timeoutMs: Long = 4_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !condition()) Thread.sleep(20)
        assertTrue("condition not met within " + timeoutMs + "ms", condition())
    }

    private val feedback = mutableListOf<String>()
    private val origins = mutableListOf<Offset>()
    private lateinit var recreate: () -> RootForTest

    class DashboardActivity : ComponentActivity() {
        override fun onCreate(savedInstanceState: android.os.Bundle?) {
            super.onCreate(savedInstanceState)
            setContentView(android.widget.FrameLayout(this))
        }
    }

    private fun withDashboard(
        onLogoEasterEgg: (() -> Unit)? = null,
        navigate: (String) -> Unit = {},
        visible: () -> Boolean = { true },
        dockSearch: () -> Boolean = { false },
        dockInset: () -> Dp = { 0.dp },
        bridge: () -> HomeEditBridge? = { null },
        extra: HomeModule? = null,
        store: ImplicitDataStore = environment.implicit,
        data: HomeDataStreams = streams,
        awaitContent: Boolean = true,
        check: (RootForTest) -> Unit,
    ) {
        // Compose and the lifecycle collector share Robolectric's main looper in the UI tests.
        Dispatchers.resetMain()
        ShadowChoreographer.setPaused(true)
        if (::viewModel.isInitialized) viewModel.viewModelScope.cancel()
        openHome(store, extra, data)
        val haptics = object : ReVeneraHaptics {
            override fun tap() { feedback += "tap" }
            override fun select() { feedback += "select" }
            override fun longPress() { feedback += "long" }
        }
        Robolectric.buildActivity(DashboardActivity::class.java).setup().use { controller ->
            val content: @Composable () -> Unit = {
                CompositionLocalProvider(
                    LocalHomeEditBridge provides bridge(),
                    LocalFloatingDockInset provides dockInset(),
                    LocalDockSearchShown provides dockSearch(),
                    LocalHomeLogoBadge provides { Text("测试徽标") },
                    LocalReVeneraHaptics provides haptics,
                    LocalThemeRevealOrigin provides { origins += it },
                ) {
                    if (visible()) HomeRoute(
                        onOpenComic = { source, id, _, _, key -> navigate("open/$source/$id/$key") },
                        onResumeComic = { source, id, ep, page, group -> navigate("resume/$source/$id/$ep/$page/$group") },
                        onOpenHistory = { navigate("history") }, onOpenSources = { navigate("sources") },
                        onOpenSearch = { navigate("search") }, onOpenSettings = { navigate("settings") },
                        viewModel = viewModel,
                        onOpenLibrary = { navigate("shelf") },
                        onOpenImageFavorites = { navigate("images") },
                        onLogoEasterEgg = onLogoEasterEgg,
                        onOpenFollow = { navigate("follow") },
                    )
                }
            }
            fun attach(): RootForTest {
                val activity = controller.get()
                // Keep long-press timeouts and injected MotionEvents on Robolectric's clock.
                val recomposer = Recomposer(activity.lifecycleScope.coroutineContext)
                activity.lifecycleScope.launch(AndroidUiDispatcher.Main) { recomposer.runRecomposeAndApplyChanges() }
                activity.setContent(recomposer, content)
                fun composeRoot() = activity.window.decorView.allViews.filterIsInstance<RootForTest>().singleOrNull()
                awaitUntil {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                    composeRoot() != null
                }
                return requireNotNull(composeRoot())
            }
            recreate = {
                val before = controller.get()
                controller.configurationChange(Configuration(before.resources.configuration).apply {
                    orientation = Configuration.ORIENTATION_LANDSCAPE
                    val width = screenWidthDp
                    screenWidthDp = screenHeightDp
                    screenHeightDp = width
                })
                assertTrue(controller.get() !== before)
                controller.visible()
                attach()
            }
            val root = attach()
            awaitUntil {
                root.frame()
                root.shows("ReVenera") && (!awaitContent || (viewModel.state.value.dailyCacheChecked && root.shows("历史")))
            }
            check(root)
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
    }

    private fun RootForTest.frame(ms: Long = 16) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        measureAndLayoutForTest()
    }

    private fun RootForTest.shows(label: String) = semanticsOwner.getAllSemanticsNodes(true).any {
        it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == label } ||
            label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
    }

    private fun RootForTest.node(label: String) =
        semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).single {
            it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text == label ||
                label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        }

    private fun RootForTest.click(label: String) {
        assertTrue(label, node(label).config[SemanticsActions.OnClick].action!!.invoke())
        frame(80)
    }

    private fun RootForTest.scrollToModule(index: Int) {
        val list = semanticsOwner.getAllSemanticsNodes(true).single {
            SemanticsProperties.VerticalScrollAxisRange in it.config
        }
        assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!.invoke(index))
        frame(160)
    }

    private fun RootForTest.popup(): RootForTest {
        fun find() = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
            .filterIsInstance<RootForTest>().singleOrNull { it !== this }
        awaitUntil { frame(64); find() != null }
        return requireNotNull(find()).apply { frame(500) }
    }

    private class EditBar {
        val request = mutableStateOf<Long?>(null)
        val consumed = mutableListOf<Long>()
        var actions: HomeEditActions? = null
        fun bridge() = HomeEditBridge(request.value, { consumed += it; request.value = null }, { actions = it })
    }

    private fun failFirstLayoutRead(firstRead: CompletableDeferred<Unit>): ImplicitDataStore {
        val backing = environment.implicitData
        var reads = 0
        return ImplicitDataStore(object : DataStore<Preferences> by backing {
            override val data = flow {
                if (++reads == 1) {
                    firstRead.await()
                    throw IOException("layout unavailable")
                }
                emitAll(backing.data)
            }
        })
    }

    @Test
    @Config(application = HomeCoverApp::class)
    fun routeFailedLayoutReadCanRetryWithoutEnteringEditMode() {
        val store = failFirstLayoutRead(CompletableDeferred(Unit))
        withDashboard(store = store, awaitContent = false) { root ->
            awaitUntil { root.frame(); root.shows("无法读取首页布局") }
            root.click("重试")
            awaitUntil { root.frame(); root.shows("历史") }
            assertNull(viewModel.layout.state.value.draft)
        }
    }

    @Test
    @Config(application = HomeCoverApp::class)
    fun routeFailedLayoutReadReleasesRequestAndNextRequestEditsOnce() {
        val bar = EditBar().apply { request.value = 1L }
        val firstRead = CompletableDeferred<Unit>()
        val store = failFirstLayoutRead(firstRead)
        withDashboard(bridge = bar::bridge, store = store, awaitContent = false) { root ->
            root.frame(100)
            assertTrue(bar.consumed.isEmpty())
            firstRead.complete(Unit)
            awaitUntil { root.frame(); root.shows("无法读取首页布局") }
            root.frame(100)
            assertEquals(listOf(1L), bar.consumed)
            assertNull(bar.request.value)
            assertNull(bar.actions)

            bar.request.value = 2L
            awaitUntil { root.frame(); bar.actions != null }
            checkNotNull(bar.actions).onCancel()
            root.frame(200)
            assertNull(bar.actions)
            assertNull(viewModel.layout.state.value.draft)
            assertEquals(listOf(1L, 2L), bar.consumed)
        }
    }

    private fun RootForTest.back() {
        requireNotNull((this as View).findViewTreeOnBackPressedDispatcherOwner()).onBackPressedDispatcher.onBackPressed()
        frame(80)
    }

    private fun RootForTest.moduleBounds(id: String) = semanticsOwner.getAllSemanticsNodes(false)
        .single { it.config.getOrNull(SemanticsProperties.TestTag) == "home.module.$id" }.boundsInRoot

    @Test
    @Config(application = HomeCoverApp::class, qualifiers = "w420dp-h924dp-mdpi")
    fun routeDistributesFourGapsAboveTheDockAndTopAlignsASingleModule() {
        installDailyFeed()
        runBlocking { environment.history.recordVisit(HistoryRecord("one", "续读", "", 1, "feed")) }
        withDashboard(dockInset = { 72.dp }) { root ->
            awaitUntil { root.frame(); root.shows("继续阅读") }
            val (daily, strip, recent) = HomeLayoutConfig.DEFAULT_ORDER.map { root.moduleBounds(it) }
            val capsule = root.node("漫画源").boundsInRoot
            val gaps = listOf(daily.top - capsule.bottom, strip.top - daily.bottom,
                recent.top - strip.bottom, (root as View).height - 72f - recent.bottom)
            assertTrue("gaps $gaps", gaps.min() >= 12f && gaps.max() - gaps.min() <= 1f)
            val base = HomeLayoutConfig.DEFAULT_B
            val single = base.copy(hiddenIds = setOf(HomeLayoutConfig.MODULE_CONTINUE,
                HomeLayoutConfig.MODULE_DAILY), isCustomized = true)
            runBlocking { environment.implicit.saveHomeLayout(base, single) }
            awaitUntil { root.frame(); !root.shows("每日推荐") && !root.shows("继续阅读") }
            val top = root.moduleBounds(HomeLayoutConfig.MODULE_SHORTCUTS).top
            assertEquals(12f, top - capsule.bottom, 1f)
            root.click("漫画源")
            val menu = root.popup()
            assertTrue(menu.shows("Feed"))
            assertEquals(top, root.moduleBounds(HomeLayoutConfig.MODULE_SHORTCUTS).top, .5f)
        }
    }

    @Test
    @Config(application = HomeCoverApp::class, qualifiers = "w400dp-h560dp-mdpi")
    fun routeEdgeDragScrollsWithoutMovingTheHeaderOrSaving() {
        installDailyFeed()
        val bar = EditBar()
        withDashboard(bridge = bar::bridge, dockInset = { 72.dp }) { root ->
            val capsule = root.node("漫画源").boundsInRoot
            bar.request.value = 91L
            awaitUntil { root.frame(); root.shows("拖动每日推荐") }
            root.frame(500)
            val start = root.node("拖动每日推荐").boundsInRoot.center
            val list = root.semanticsOwner.getAllSemanticsNodes(true).single {
                SemanticsProperties.VerticalScrollAxisRange in it.config
            }
            val range = list.config[SemanticsProperties.VerticalScrollAxisRange]
            assertEquals(0f, range.value(), .5f)
            val fullHeight = (root as View).height.toFloat()
            assertEquals(fullHeight, list.boundsInRoot.bottom, 1f)
            // This point is near the visible edge but outside a 64 dp band at the physical bottom.
            root.press(start, Offset(start.x, fullHeight - 72f - 6f))
            assertTrue("expected auto-scroll", range.value() > 0f)
            assertEquals(capsule, root.node("漫画源").boundsInRoot)
            assertTrue(viewModel.layout.state.value.draft!!.visibleIds.first() != HomeLayoutConfig.MODULE_DAILY)
            assertEquals(HomeLayoutConfig.DEFAULT_B, runBlocking { environment.implicit.homeLayout.first() })
        }
        assertNull(bar.actions)
    }

    private fun RootForTest.press(start: Offset, end: Offset = start) {
        val down = SystemClock.uptimeMillis()
        fun event(action: Int, point: Offset) {
            val pointer = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val coords = MotionEvent.PointerCoords().apply { x = point.x; y = point.y; pressure = 1f; size = 1f }
            val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, arrayOf(pointer),
                arrayOf(coords), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try {
                val handled = (this as View).dispatchTouchEvent(e)
                // Entering edit mode removes the blank-space detector before the up event.
                if (action == MotionEvent.ACTION_DOWN) assertTrue(handled)
            } finally {
                e.recycle()
            }
        }
        event(MotionEvent.ACTION_DOWN, start)
        frame(640)
        if (end != start) {
            repeat(8) {
                event(MotionEvent.ACTION_MOVE, start + (end - start) * ((it + 1) / 8f))
                frame(32)
            }
            frame(360)
        }
        event(MotionEvent.ACTION_UP, end)
        frame(96)
    }

    @Test
    @Config(application = HomeCoverApp::class, qualifiers = "w420dp-h924dp-mdpi")
    fun routeLongPressAndHandleDragOnlyChangeTheDraft() {
        installDailyFeed()
        val bar = EditBar()
        val clicks = mutableListOf<String>()
        withDashboard(bridge = bar::bridge, navigate = { clicks += it }) { root ->
            awaitUntil { root.frame(); viewModel.state.value.daily.size == 3 }
            val batch = viewModel.state.value.daily
            val poster = viewModel.state.value.selectedDailyKey
            val capsule = root.node("漫画源").boundsInRoot
            root.press(Offset(capsule.center.x, capsule.bottom + 6f))
            assertTrue("No long press at $capsule, feedback=$feedback", "long" in feedback)
            awaitUntil { root.frame(); root.shows("拖动快捷入口") }
            assertFalse(root.shows("筛选"))
            assertFalse(root.shows("历史"))
            val start = root.node("拖动快捷入口").boundsInRoot.center
            val end = root.node("拖动每日推荐").boundsInRoot.center
            root.press(start, end)
            assertEquals(HomeLayoutConfig.MODULE_SHORTCUTS, viewModel.layout.state.value.draft!!.visibleIds.first())
            assertSame(batch, viewModel.state.value.daily)
            assertEquals(poster, viewModel.state.value.selectedDailyKey)
            assertEquals(1, (runBlocking { environment.manager.evaluateDebugJs("calls") } as Number).toInt())
            assertEquals(HomeLayoutConfig.DEFAULT_B, runBlocking { environment.implicit.homeLayout.first() })
            assertTrue(clicks.isEmpty())
            root.back()
            assertTrue(root.shows("历史"))
        }
    }

    @Test
    @Config(application = HomeCoverApp::class, qualifiers = "w420dp-h924dp-mdpi")
    fun routeMenuTogglesLeaveUnderlyingLayoutStillAndZeroSourcesKeepsHistoryAndLocal() {
        installDailyFeed()
        val clicks = mutableListOf<String>()
        withDashboard(navigate = { clicks += it }) { root ->
            awaitUntil { root.frame(); root.shows("每日推荐") && viewModel.state.value.daily.isNotEmpty() }
            val top = root.node("历史").positionInRoot.y
            root.click("漫画源")
            val menu = root.popup()
            menu.click("Feed")
            root.frame()
            assertEquals(top, root.node("历史").positionInRoot.y, .5f)
            assertTrue(root.shows("每日推荐"))
            menu.click("漫画源")
            awaitUntil { root.frame(80); root.shows("尚未启用漫画源") && root.shows("0/1") }
            root.click("历史")
            root.click("本地")
            assertEquals(listOf("history", "shelf"), clicks)
            root.click("选择漫画源")
            assertTrue(viewModel.sourceMenu.state.value.open)
        }
    }

    @Test
    @Config(application = HomeCoverApp::class, qualifiers = "w420dp-h924dp-mdpi")
    fun routeFailedSourceToggleRollsBackAndNotifiesAfterClosing() {
        installDailyFeed()
        withDashboard(dockInset = { 96.dp }, store = interceptWrites { throw IOException("disk full") }) { root ->
            root.click("漫画源")
            val menu = root.popup()
            menu.click("Feed")
            menu.click("漫画源")
            val message = "无法保存漫画源「Feed」的开关，请重试"
            awaitUntil { root.frame(80); root.shows(message) && root.shows("1/1") }
            root.frame(320)
            val notice = root.node(message).boundsInRoot
            assertFalse(notice.isEmpty)
            assertTrue(notice.bottom <= (root as View).height - 96f)
            assertTrue(runBlocking { environment.implicit.disabledComicSources.first() }.isEmpty())
        }
    }

    @Test
    @Config(qualifiers = "w420dp-h924dp-mdpi")
    fun routeConflictOffersBothRecoveryPathsWithoutOverwritingTheOtherLayout() {
        val bar = EditBar()
        withDashboard(bridge = bar::bridge) { root ->
            val base = HomeLayoutConfig.DEFAULT_B
            val remote = base.copy(orderedIds = base.orderedIds.reversed(), isCustomized = true)
            bar.request.value = 28L
            awaitUntil { root.frame(); root.shows("隐藏每日推荐") }
            root.click("隐藏每日推荐")
            val mine = viewModel.layout.state.value.draft
            runBlocking { environment.implicit.saveHomeLayout(base, remote) }
            requireNotNull(bar.actions).onDone()
            val dialog = root.popup()
            assertTrue(dialog.shows("重载"))
            dialog.click("刷新基线")
            root.frame(80)
            assertSame(mine, viewModel.layout.state.value.draft)
            assertEquals(remote, viewModel.layout.state.value.expected)
            assertEquals(remote, runBlocking { environment.implicit.homeLayout.first() })
            runBlocking { environment.implicit.saveHomeLayout(remote, base) }
            requireNotNull(bar.actions).onDone()
            root.popup().click("重载")
            root.frame(80)
            assertEquals(base.orderedIds, viewModel.layout.state.value.draft!!.visibleIds)
            assertTrue(root.shows("拖动每日推荐"))
        }
    }

    private suspend fun showOnlyPackage(file: String) {
        val sample = javaClass.getResourceAsStream("/$file.rvp")
            ?: File(checkNotNull(System.getProperty("home.package.samples")), "$file.rvp").inputStream()
        val review = sample.use { environment.packages.review(it) }
        environment.packages.install(review, true)
        val initial = HomeLayoutConfig.DEFAULT_B
        environment.implicit.saveHomeLayout(initial, initial.copy(
            orderedIds = initial.orderedIds + review.manifest.pluginId,
            hiddenIds = initial.orderedIds.toSet(), isCustomized = true))
    }

    @Test
    @Config(application = HomeCoverApp::class, qualifiers = "w420dp-h960dp-mdpi")
    fun routeSignedRankingUsesTheChosenSourceAndGridAndRevokesAccess() {
        runBlocking {
            environment.manager.install("""
                class Rank extends ComicSource {
                    key = 'feed'; name = 'Rank'; version = '1.0.0';
                    categoryComics = {ranking: {options:['hot:3-近三天'], load(period, page) {
                        return {comics:[{id:'42', title:period + '榜首'}], maxPage:1};
                    }}};
                }
            """.trimIndent(), "feed.js")
            showOnlyPackage("weekly-ranking-1.2.0")
        }
        val clicks = mutableListOf<String>()
        val allow = "允许这一份查询所选源的排行"
        withDashboard(navigate = { clicks += it }, awaitContent = false) { root ->
            awaitUntil { root.frame(); root.shows("v1.2.0 · 未授权") && viewModel.packages.sources.value.isNotEmpty() }
            root.click("配置community.weekly")
            with(root.popup()) {
                click("漫画网格")
                click("Rank · feed")
                click("近三天")
                click(allow)
                click("保存")
            }
            awaitUntil { root.frame(); root.shows("hot:3榜首") }
            assertTrue(root.shows("Rank · 近三天"))
            root.click("hot:3榜首")
            val id = HomeLayoutConfig.defaultInstanceId("community.weekly")
            assertEquals(listOf("open/feed/42/" + sharedCoverKey("home.$id", "feed", "42")), clicks)
            root.click("配置community.weekly")
            with(root.popup()) { click(allow); click("保存") }
            awaitUntil { root.frame(); root.shows("v1.2.0 · 未授权") && viewModel.packages.rankings.value.isEmpty() }
            assertFalse(root.shows("hot:3榜首"))
        }
    }

    @Test
    @Config(application = HomeCoverApp::class, qualifiers = "w420dp-h1080dp-mdpi")
    fun routeSignedCopiesKeepTheirSourcesAndViewsAcrossFailureDragHideAndReopen() {
        runBlocking {
            for (key in listOf("alpha", "beta")) environment.manager.install("""
                class Rank extends ComicSource {
                    key = '$key'; name = '$key'; version = '1.0.0';
                    categoryComics = {ranking: {options:['day-今日','week-本周'], load(period, page) {
                        if (page > 1) throw Error('offline');
                        return {comics:[{id:'42', title:'$key-' + period}], maxPage:'$key' === 'alpha' ? 2 : 1};
                    }}};
                }
            """.trimIndent(), "$key.js")
            showOnlyPackage("weekly-ranking-1.2.0")
        }
        val bar = EditBar()
        val first = "community.weekly"
        val second = "$first · 第 2 份"
        val clicks = mutableListOf<String>()
        fun RootForTest.beginEdit(request: Long, label: String) {
            bar.request.value = request
            awaitUntil { frame(); shows("拖动$label") }
            frame(500)
        }
        fun RootForTest.add(label: String) {
            requireNotNull(bar.actions).onAdd()
            popup().click(label)
            frame(500)
            requireNotNull(bar.actions).onDone()
            awaitUntil { frame(); bar.actions == null && shows("配置$first") && shows("配置$second") }
        }
        fun RootForTest.configure(label: String, source: String, period: String, view: String) {
            click("配置$label")
            with(popup()) {
                click(view)
                click("$source · $source")
                click(period)
                click("允许这一份查询所选源的排行")
                click("保存")
            }
        }
        fun RootForTest.checkBothViews() {
            awaitUntil { frame(); shows("alpha-day") && shows("beta-week") }
            assertFalse(shows("beta-day"))
            // The numbered row spans the list, while a grid tile takes only one column.
            assertTrue(node("1").boundsInRoot.width > node("beta-week").boundsInRoot.width)
        }
        withDashboard(bridge = bar::bridge, navigate = { clicks += it }, awaitContent = false) { root ->
            awaitUntil { root.frame(); root.shows("配置$first") && viewModel.packages.sources.value.size == 2 }
            root.beginEdit(1L, first)
            root.add("再添加一份 $first")
            val layout = requireNotNull(viewModel.layout.state.value.saved)
            val copy = layout.copies.keys.single()
            val details = "open/beta/42/" + sharedCoverKey("home.${layout.instanceId(copy)}", "beta", "42")
            root.configure(first, "beta", "今日", "漫画网格")
            awaitUntil { root.frame(); root.shows("beta-day") }
            root.configure(second, "beta", "本周", "漫画网格")
            awaitUntil { root.frame(); root.shows("beta-week") }
            root.configure(first, "alpha", "今日", "排行列表")
            root.checkBothViews()
            root.click("加载更多")
            awaitUntil { root.frame(); root.shows("网络不可用，请检查连接") }
            assertTrue(root.shows("重试"))
            assertFalse(root.shows("去登录"))
            root.checkBothViews()
            root.click("beta-week")
            assertEquals(listOf(details), clicks)
            root.beginEdit(2L, second)
            root.press(root.node("拖动$second").boundsInRoot.center, root.node("拖动$first").boundsInRoot.center)
            assertEquals(listOf(copy, first), viewModel.layout.state.value.draft!!.visibleIds)
            root.click("隐藏$first")
            requireNotNull(bar.actions).onDone()
            awaitUntil { root.frame(); bar.actions == null && root.shows("beta-week") }
            assertFalse(root.shows("配置$first"))
            root.click("beta-week")
            assertEquals(listOf(details, details), clicks)
        }
        withDashboard(bridge = bar::bridge, awaitContent = false) { root ->
            awaitUntil { root.frame(); root.shows("beta-week") }
            assertFalse(root.shows("配置$first"))
            root.beginEdit(3L, second)
            root.add(first)
            root.checkBothViews()
            assertTrue(root.node("配置$second").boundsInRoot.top < root.node("配置$first").boundsInRoot.top)
        }
    }

    @Test
    @Config(application = HomeCoverApp::class, qualifiers = "w420dp-h960dp-mdpi")
    fun routeSignedProviderChangeNeedsFreshConsentAndShowsOnlyItsData() {
        // test-dashboard.rvp is signed by sign.py with an ephemeral test key. It declares two providers.
        installDailyFeed()
        runBlocking {
            showOnlyPackage("test-dashboard")
            environment.history.recordVisit(HistoryRecord("one", "历史样书", "", 1, "demo"))
        }
        val clicks = mutableListOf<String>()
        withDashboard(navigate = { clicks += it }, awaitContent = false) { root ->
            val config = "配置test.dashboard"
            awaitUntil { root.frame(); root.shows(config) }
            root.click(config)
            with(root.popup()) { click("允许这一份读取快捷入口计数"); click("保存") }
            awaitUntil { root.frame(); root.shows("历史") && viewModel.state.value.historyCount == 1 }
            root.click("历史")
            assertTrue(viewModel.state.value.daily.isEmpty())
            root.click(config)
            with(root.popup()) {
                click("每日推荐 · test.dashboard.daily")
                assertTrue(shows("轮播"))
                assertFalse(shows("快捷入口"))
                click("保存")
            }
            awaitUntil { root.frame(); root.shows("v1.0.0 · 未授权") && viewModel.state.value.historyCount == 0 }
            assertFalse(root.shows("历史"))
            root.click(config)
            with(root.popup()) { click("允许这一份读取每日推荐"); click("保存") }
            awaitUntil { root.frame(); viewModel.state.value.daily.firstOrNull()?.let { root.shows(it.title) } == true }
            val book = viewModel.state.value.daily.first()
            root.click(book.title)
            val id = HomeLayoutConfig.defaultInstanceId("test.dashboard")
            val key = sharedCoverKey("home.$id", book.sourceKey, book.id)
            assertEquals(listOf("history", "open/feed/${book.id}/$key"), clicks)
        }
    }

    @Test
    @Config(application = HomeCoverApp::class, qualifiers = "w420dp-h1560dp-mdpi")
    fun routeSignedSharedHomeCompact() = checkSharedHome("compact", columns = 2)

    @Test
    @Config(application = HomeCoverApp::class, qualifiers = "w840dp-h1280dp-mdpi")
    fun routeSignedSharedHomeTablet() = checkSharedHome("tablet", columns = 4)

    private fun checkSharedHome(window: String, columns: Int) {
        val targets = runBlocking { environment.prepareSharedHome() }
        val clicks = mutableListOf<String>()
        withDashboard(navigate = { clicks += it }, awaitContent = false) { root ->
            awaitUntil { root.frame(); targets.all { root.shows(it.first) } && root.shows("第12话 · 38/56") }
            root.frame(500)
            assertEquals("ep12", viewModel.state.value.recent.single().eid)
            // The same title appears twice. Resolve by visual position, never by title or comic ID alone.
            val books = root.semanticsOwner.getAllSemanticsNodes(true).mapNotNull { node ->
                val title = node.config.getOrNull(SemanticsProperties.Text)
                    ?.firstOrNull { text -> targets.any { it.first == text.text } } ?: return@mapNotNull null
                node to title.text
            }.sortedWith(compareBy({ it.first.boundsInRoot.top }, { it.first.boundsInRoot.left }))
            assertEquals(targets.map { it.first }, books.map { it.second })
            val positions = books.map { it.first.boundsInRoot }
            assertTrue(positions.none { it.isEmpty })
            assertEquals(4, positions.drop(1).take(4).map { it.top }.distinct().size)
            assertEquals(columns, positions.takeLast(4).map { it.left }.distinct().size)
            System.getProperty("home.acceptance.screens")?.let { (root as View).captureHome(File(it, "$window.png")) }
            for ((node, title) in books) assertTrue(title, node.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(targets.map { it.second }, clicks)
        }
    }

    private fun View.captureHome(file: File) {
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            draw(Canvas(image))
            file.parentFile!!.mkdirs()
            file.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            image.recycle()
        }
    }

    @Test
    @Config(application = HomeCoverApp::class, qualifiers = "w420dp-h960dp-mdpi")
    fun routeSignedReadingRequestsOnlyResumeAtTheActualPosition() {
        runBlocking {
            showOnlyPackage("continue-reading-1.0.0")
            environment.history.recordVisit(HistoryRecord("one", "模块续读", "", 1, "demo",
                ep = 3, page = 7, chapterGroup = 2, maxPage = 20))
        }
        val clicks = mutableListOf<String>()
        withDashboard(navigate = { clicks += it }, awaitContent = false) { root ->
            awaitUntil { root.frame(); root.shows("配置demo.home") }
            assertTrue(viewModel.state.value.recent.isEmpty())
            root.click("配置demo.home")
            with(root.popup()) { click("允许这一份读取最近阅读"); click("保存") }
            awaitUntil { root.frame(); root.shows("模块续读") }
            root.click("模块续读")
            assertEquals(listOf("resume/demo/one/3/7/2"), clicks)
        }
    }

    @Test
    @Config(qualifiers = "w420dp-h960dp-mdpi")
    fun routeSignedCopiesCanBeHiddenRemovedAndRestoredWithNoSources() {
        val bar = EditBar()
        val packages = environment.packages
        val id = "community.weekly"
        val second = "$id · 第 2 份"
        withDashboard(bridge = bar::bridge) { root ->
            bar.request.value = 1L
            awaitUntil { root.frame(); root.shows("拖动继续阅读") }
            for (name in listOf("每日推荐", "快捷入口", "继续阅读")) root.click("隐藏$name")
            runBlocking {
                val file = File(checkNotNull(System.getProperty("home.package.samples")), "weekly-ranking-1.2.0.rvp")
                packages.install(file.inputStream().use { packages.review(it) }, true)
            }
            awaitUntil { root.frame(); id in viewModel.layout.state.value.draft!!.addableIds }
            fun add(label: String) {
                requireNotNull(bar.actions).onAdd()
                root.popup().click(label)
                root.frame(500)
            }
            add(id)
            add("再添加一份 $id")
            assertTrue(root.shows("移除$second"))
            root.click("隐藏$second")
            add(second)
            root.click("移除$id")
            requireNotNull(bar.actions).onDone()
            awaitUntil { root.frame(); bar.actions == null && root.shows(second) }
            assertFalse(root.shows(id))
            val installed = runBlocking { packages.installed.first().single() }
            runBlocking { packages.configure(installed, false, emptyMap()) }
            awaitUntil { root.frame(); root.shows("自定义首页") }
            assertFalse(root.shows(second))
            root.click("自定义首页")
            requireNotNull(bar.actions).onReset()
            awaitUntil { root.frame(); root.shows("拖动快捷入口") }
            requireNotNull(bar.actions).onDone()
            awaitUntil { root.frame(); bar.actions == null && root.shows("历史") }
            assertTrue(root.shows("还没有漫画源"))
        }
        assertEquals(HomeLayoutConfig.DEFAULT_B, runBlocking { environment.implicit.homeLayout.first() })
    }

    @Test
    @Config(qualifiers = "w420dp-h960dp-mdpi")
    fun routeExtensionAddsReordersHidesPersistsAndDisappearsWhenUnregistered() {
        val extra = TestStatusModule()
        val bar = EditBar()
        val name = ApplicationProvider.getApplicationContext<Context>().getString(requireNotNull(extra.descriptor.nameRes))
        withDashboard(extra = extra, bridge = bar::bridge) { root ->
            fun add() {
                requireNotNull(bar.actions).onAdd()
                root.popup().click(name)
                root.frame(400)
                assertFalse(requireNotNull(bar.actions).canAdd)
                assertTrue(root.shows("隐藏$name"))
            }
            assertFalse(root.shows("已读 0 本"))
            assertFalse(root.shows("继续阅读"))
            bar.request.value = 1L
            awaitUntil { root.frame(); root.shows("拖动继续阅读") }
            assertFalse(root.shows("历史"))
            assertEquals(listOf(1L), bar.consumed)
            add()
            root.click("隐藏$name")
            assertFalse(root.shows("拖动$name"))
            add()
            val marker = requireNotNull(extra.instance)
            fun shift(label: String) {
                val actions = root.node("拖动$name").config[SemanticsActions.CustomActions]
                assertTrue(actions.single { it.label == label }.action())
                root.frame()
                root.frame(650)
                assertSame(marker, extra.instance)
            }
            repeat(3) { shift("上移") }
            shift("下移")
            shift("上移")
            assertEquals(extra.descriptor.id, viewModel.layout.state.value.draft!!.visibleIds.first())
            awaitUntil { root.frame(64); root.node("拖动$name").positionInRoot.y < root.node("拖动每日推荐").positionInRoot.y }
            requireNotNull(bar.actions).onDone()
            awaitUntil { root.frame(); bar.actions == null && root.shows("已读 0 本") }
        }
        val saved = runBlocking { environment.implicit.homeLayout.first() }
        assertEquals(listOf(extra.descriptor.id) + HomeLayoutConfig.DEFAULT_ORDER, saved.orderedIds)
        withDashboard(extra = TestStatusModule()) { root ->
            assertTrue(root.node("已读 0 本").positionInRoot.y < root.node("还没有漫画源").positionInRoot.y)
        }
        withDashboard { root ->
            assertFalse(root.shows("已读 0 本"))
            assertTrue(root.shows("还没有漫画源"))
            assertTrue(root.shows("历史"))
            assertEquals(saved, runBlocking { environment.implicit.homeLayout.first() })
        }
    }

    @Test
    @Config(qualifiers = "w420dp-h924dp-mdpi")
    fun routeRotationKeepsDraftAndBackDiscardsWithoutReplayingSettingsRequest() {
        val bar = EditBar()
        withDashboard(bridge = bar::bridge) { first ->
            first.click("漫画源")
            assertTrue(viewModel.sourceMenu.state.value.open)
            bar.request.value = 55L
            awaitUntil { first.frame(80); first.shows("隐藏每日推荐") }
            assertFalse(viewModel.sourceMenu.state.value.open)
            first.click("隐藏每日推荐")
            val draft = requireNotNull(viewModel.layout.state.value.draft)
            val second = recreate()
            awaitUntil { second.frame(); second.shows("隐藏快捷入口") }
            assertSame(draft, viewModel.layout.state.value.draft)
            assertFalse(second.shows("隐藏每日推荐"))
            assertEquals(listOf(55L), bar.consumed)
            assertEquals(HomeLayoutConfig.DEFAULT_B, runBlocking { environment.implicit.homeLayout.first() })
            second.back()
            assertNull(bar.actions)
            assertNull(viewModel.layout.state.value.draft)
            assertTrue(second.shows("还没有漫画源"))
        }
    }

    @Test
    @Config(qualifiers = "w420dp-h924dp-mdpi")
    fun routeFailedSaveKeepsAllHiddenDraftAndEmptyHomeAllowsResetPreview() {
        val bar = EditBar()
        var attempts = 0
        val gate = CompletableDeferred<Unit>()
        val store = interceptWrites {
            if (++attempts == 1) throw IOException("disk full")
            gate.await()
        }
        withDashboard(bridge = bar::bridge, store = store) { root ->
            bar.request.value = 8L
            awaitUntil { root.frame(); root.shows("隐藏继续阅读") }
            for (title in listOf("每日推荐", "快捷入口", "继续阅读")) root.click("隐藏$title")
            val draft = requireNotNull(viewModel.layout.state.value.draft)
            requireNotNull(bar.actions).onDone()
            awaitUntil { root.frame(); root.shows("保存首页布局失败，请重试") }
            assertSame(draft, viewModel.layout.state.value.draft)
            requireNotNull(bar.actions).onDone()
            awaitUntil { root.frame(); bar.actions?.saving == true }
            root.back()
            requireNotNull(bar.actions).onDone()
            assertEquals(2, attempts)
            assertSame(draft, viewModel.layout.state.value.draft)
            gate.complete(Unit)
            awaitUntil { root.frame(); root.shows("自定义首页") }
            assertTrue(root.shows("漫画源"))
            assertNull(bar.actions)
            root.click("自定义首页")
            requireNotNull(bar.actions).onReset()
            root.frame(160)
            assertTrue(root.shows("拖动继续阅读"))
            root.back()
            assertTrue(root.shows("自定义首页"))
            assertEquals(draft.toConfig(), runBlocking { environment.implicit.homeLayout.first() })
        }
    }

    @Test
    @Config(application = HomeCoverApp::class)
    fun emptySourcesAndShortcutsDoNotWaitForTheFirstHistoryEmission() {
        val recent = CompletableDeferred<List<HistoryRecord>>()
        withDashboard(data = streams.copy(recent = flow { emit(recent.await()) }), awaitContent = false) { root ->
            awaitUntil { root.frame(); root.shows("还没有漫画源") && root.shows("历史") }
            assertFalse(recent.isCompleted)
            assertFalse(root.shows("正在加载首页"))
            recent.complete(listOf(HistoryRecord("old", "上次阅读", "", 1, "demo")))
            awaitUntil { root.frame(); viewModel.state.value.lastRead != null }
            root.frame()
            root.scrollToModule(2)
            assertTrue(root.shows("上次阅读"))
        }
    }

    @Test
    @Config(application = HomeCoverApp::class, qualifiers = "w420dp-h924dp-mdpi")
    fun editingIsAvailableWhileBothHistoryAndRecommendationsArePending() {
        pendingFeed()
        val recent = CompletableDeferred<List<HistoryRecord>>()
        val allowSourceRead = CompletableDeferred<Unit>()
        val backing = environment.implicitData
        var layoutRead = false
        val store = ImplicitDataStore(object : DataStore<Preferences> by backing {
            override val data = flow {
                if (layoutRead) allowSourceRead.await()
                layoutRead = true
                emitAll(backing.data)
            }
        })
        val bar = EditBar()
        val clicks = mutableListOf<String>()
        withDashboard(
            bridge = bar::bridge, navigate = { clicks += it }, store = store,
            data = streams.copy(recent = flow { emit(recent.await()) }), awaitContent = false,
        ) { root ->
            awaitUntil { root.frame(); root.shows("历史") && root.shows("正在加载每日推荐") }
            assertFalse(viewModel.state.value.dailyCacheChecked)
            root.click("历史")
            assertEquals(listOf("history"), clicks)
            bar.request.value = 1L
            awaitUntil { root.frame(); root.shows("拖动快捷入口") && bar.actions != null }
            allowSourceRead.complete(Unit)
            awaitUntil {
                root.frame()
                viewModel.state.value.dailyLoading &&
                    runBlocking { environment.manager.evaluateDebugJs("typeof globalThis.resumeFeed") == "function" }
            }
            assertTrue(root.shows("拖动快捷入口"))
            assertFalse(root.shows("正在加载首页"))
            assertFalse(recent.isCompleted)
            assertTrue(viewModel.state.value.dailyLoading)
            requireNotNull(bar.actions).onCancel()
            awaitUntil { root.frame(); root.shows("历史") && root.shows("正在加载每日推荐") }
            runBlocking { environment.manager.evaluateDebugJs("resumeFeed(); true") }
        }
    }

    private suspend fun hideAllModules() {
        val base = HomeLayoutConfig.DEFAULT_B
        environment.implicit.saveHomeLayout(base, base.copy(hiddenIds = base.orderedIds.toSet(), isCustomized = true))
    }

    @Test fun hiddenHomeDoesNotLoadHistoryCountsOrRecommendationsOnResume() = runBlocking {
        environment.history.recordVisit(HistoryRecord("old", "上次阅读", "", 1, "feed", ep = 12, page = 38))
        installDailyFeed()
        hideAllModules()
        openHome()
        viewModel.checkDaily().join()
        val state = viewModel.state.value
        assertEquals(0, (environment.manager.evaluateDebugJs("globalThis.calls || 0") as Number).toInt())
        assertTrue(state.daily.isEmpty())
        assertTrue(state.recent.isEmpty())
        assertEquals(0, state.historyCount)
        assertEquals(listOf("Feed"), state.sourceNames)
    }

    @Test fun restoringDailyDuringAnOpenMenuRunsOneDeferredCheckEvenWithoutToggles() = runBlocking {
        installDailyFeed()
        hideAllModules()
        openHome()
        viewModel.checkDaily().join()
        val menu = viewModel.sourceMenu
        menu.open()
        val editor = viewModel.layout
        editor.begin()
        editor.edit { it.restoreDefaults() }
        requireNotNull(editor.save()).join()
        repeat(2) { viewModel.checkDaily().join() }
        assertFalse(viewModel.state.value.dailyCacheChecked)
        requireNotNull(menu.close()).join()
        assertEquals(3, viewModel.state.value.daily.size)
        assertEquals(1, (environment.manager.evaluateDebugJs("calls") as Number).toInt())
    }

    @Test fun savedVisibilitySharesAndStopsSubscriptionsWithoutPreviewLoads() = runBlocking {
        hideAllModules()
        val extra = TestStatusModule()
        val recent = MutableStateFlow(emptyList<HistoryRecord>())
        val history = MutableStateFlow(7)
        val local = MutableStateFlow(3)
        val images = MutableStateFlow(2)
        val follow = MutableStateFlow(1)
        val starts = AtomicInteger()
        fun <T> track(flow: Flow<T>) = flow.onStart { starts.incrementAndGet() }
        val subscriptions = listOf(recent, history, local, images, follow).map { it.subscriptionCount }
        fun expectSubscribers(vararg counts: Int) = awaitUntil { subscriptions.map { it.value } == counts.toList() }
        openHome(
            extra = extra,
            data = HomeDataStreams(track(recent), track(history), track(local), track(images), track(follow)),
        )
        val editor = viewModel.layout
        withTimeout(4_000) { editor.state.first { it.saved != null } }
        editor.begin()
        editor.edit { it.restoreDefaults() }
        editor.discard()
        viewModel.checkDaily().join()
        expectSubscribers(0, 0, 0, 0, 0)
        assertEquals(0, starts.get())

        editor.begin()
        editor.edit { it.restoreDefaults().setHidden(extra.descriptor.id, false) }
        requireNotNull(editor.save()).join()
        expectSubscribers(1, 1, 1, 1, 1)
        assertNull(viewModel.state.value.lastRead)
        recent.value = listOf(HistoryRecord("new", "第一次阅读", "", 1, "feed"))
        awaitUntil { viewModel.state.value.lastRead?.comicId == "new" && viewModel.state.value.historyCount == 7 }
        editor.begin()
        editor.edit { it.setHidden(HomeLayoutConfig.MODULE_SHORTCUTS, true) }
        requireNotNull(editor.save()).join()
        expectSubscribers(1, 1, 0, 0, 0)
        history.value = 8
        awaitUntil {
            viewModel.state.value.run {
                historyCount == 8 && localCount == 0 && imageFavoriteCount == 0 && followUnreadCount == 0
            }
        }
        editor.begin()
        editor.edit { it.setHidden(extra.descriptor.id, true).setHidden(HomeLayoutConfig.MODULE_CONTINUE, true) }
        requireNotNull(editor.save()).join()
        expectSubscribers(0, 0, 0, 0, 0)
        awaitUntil { viewModel.state.value.historyCount == 0 && viewModel.state.value.recent.isEmpty() }
        assertEquals(5, starts.get())
    }

    @Test fun hidingDailyCancelsTheRequestAndIgnoresLateResultsAndDayChanges() = runBlocking {
        pendingFeed()
        openHome()
        val manager = environment.manager
        val request = viewModel.checkDaily()
        withTimeout(4_000) {
            while (manager.evaluateDebugJs("typeof globalThis.resumeFeed") != "function") delay(10)
        }
        val editor = viewModel.layout
        editor.begin()
        editor.edit { it.setHidden(HomeLayoutConfig.MODULE_DAILY, true) }
        assertTrue(request.isActive)
        requireNotNull(editor.save()).join()
        withTimeout(4_000) { request.join() }
        assertTrue(request.isCancelled)
        manager.evaluateDebugJs("resumeFeed(); true")
        val tomorrow = LocalDate.now().plusDays(1)
        viewModel.checkDaily(day = tomorrow, changeBatch = true).join()
        val menu = viewModel.sourceMenu
        menu.open()
        requireNotNull(menu.setEnabled("feed", false)).join()
        requireNotNull(menu.close()).join()
        assertTrue(viewModel.state.value.allSourcesDisabled)
        menu.open()
        requireNotNull(menu.setEnabled("feed", true)).join()
        requireNotNull(menu.close()).join()
        assertFalse(viewModel.state.value.allSourcesDisabled)
        assertEquals(1, (manager.evaluateDebugJs("calls") as Number).toInt())
        assertTrue(viewModel.state.value.daily.isEmpty())
        assertFalse(viewModel.state.value.dailyLoading)
        assertNull(viewModel.state.value.dailyLabels)
        assertNull(viewModel.state.value.selectedDailyKey)

        editor.begin()
        editor.edit { it.restoreDefaults() }
        requireNotNull(editor.save()).join()
        repeat(2) { viewModel.checkDaily(day = tomorrow).join() }
        assertEquals(2, (manager.evaluateDebugJs("calls") as Number).toInt())
        assertEquals("今日样书", viewModel.state.value.daily.single().title)
    }

    @Test
    @Config(application = HomeCoverApp::class, qualifiers = "w420dp-h924dp-mdpi")
    fun hiddenHomeKeepsSettingsAndSourceMenuAndOnlyLoadsOnSavedReset() {
        installDailyFeed()
        runBlocking { hideAllModules() }
        val bar = EditBar()
        val clicks = mutableListOf<String>()
        fun calls() = (runBlocking { environment.manager.evaluateDebugJs("globalThis.calls || 0") } as Number).toInt()
        withDashboard(bridge = bar::bridge, navigate = { clicks += it }, awaitContent = false) { root ->
            awaitUntil {
                root.frame()
                root.shows("自定义首页") && root.shows("1/1") && viewModel.sourceMenu.state.value.initialized
            }
            root.click("设置")
            root.click("漫画源")
            root.popup().click("管理漫画源")
            awaitUntil { root.frame(64); clicks == listOf("settings", "sources") }
            root.click("自定义首页")
            requireNotNull(bar.actions).onAdd()
            root.popup().click("每日推荐")
            awaitUntil { root.frame(80); root.shows("拖动每日推荐") }
            requireNotNull(bar.actions).onCancel()
            awaitUntil { root.frame(); root.shows("自定义首页") }
            assertEquals(0, calls())
            root.click("自定义首页")
            requireNotNull(bar.actions).onReset()
            awaitUntil { root.frame(); root.shows("拖动快捷入口") }
            assertEquals(0, calls())
            requireNotNull(bar.actions).onDone()
            awaitUntil { root.frame(); root.shows("历史") && viewModel.state.value.daily.size == 3 }
            val second = recreate()
            awaitUntil { second.frame(); second.shows("历史") }
            val resumed = viewModel.checkDaily()
            awaitUntil { second.frame(); resumed.isCompleted }
            assertEquals(1, calls())
        }
    }

    private fun pendingFeed() = runBlocking {
        environment.manager.install("""
            class Pending extends ComicSource {
                key='feed'; name='Feed'; version='1.0.0';
                explore=[{title:'Slow',type:'multiPageComicList',async load(){
                    globalThis.calls = (globalThis.calls || 0) + 1;
                    if (calls === 1) await new Promise(r => globalThis.resumeFeed = r);
                    return {comics:[{id:'1', title:'今日样书'}]};
                }}];
            }
        """.trimIndent(), "pending.js")
    }

    @Test
    @Config(application = HomeCoverApp::class, qualifiers = "w400dp-h560dp-mdpi")
    fun slowFeedReservesThePosterAndKeepsReadingAboveTheDock() {
        pendingFeed()
        runBlocking { environment.history.recordVisit(HistoryRecord("old", "上次阅读", "", 1, "feed")) }
        val dock = mutableStateOf(0.dp)
        withDashboard(dockInset = { dock.value }, awaitContent = false) { root ->
            awaitUntil {
                root.frame()
                assertFalse(root.shows("还没有漫画源"))
                assertFalse(root.shows("暂无推荐，试试调整筛选条件"))
                root.shows("上次阅读") && root.shows("正在加载每日推荐")
            }
            assertFalse(root.shows("正在加载首页"))
            assertTrue(viewModel.state.value.dailyLoading)
            val duplicate = viewModel.checkDaily()
            awaitUntil { root.frame(); duplicate.isCompleted }
            val top = root.node("上次阅读").positionInRoot.y
            assertTrue(top > 0f)
            awaitUntil { runBlocking { environment.manager.evaluateDebugJs("typeof globalThis.resumeFeed") == "function" } }
            runBlocking { environment.manager.evaluateDebugJs("resumeFeed(); true") }
            awaitUntil { root.frame(); root.shows("今日样书") }
            assertEquals(1, (runBlocking { environment.manager.evaluateDebugJs("calls") } as Number).toInt())
            assertFalse(root.shows("正在加载每日推荐"))
            assertEquals(top, root.node("上次阅读").positionInRoot.y, 1f)
            fun endGap(): Float {
                val scroll = root.semanticsOwner.getAllSemanticsNodes(true).single {
                    SemanticsProperties.VerticalScrollAxisRange in it.config
                }
                val range = scroll.config[SemanticsProperties.VerticalScrollAxisRange]
                assertTrue(range.maxValue() > 0f)
                assertTrue(scroll.config[SemanticsActions.ScrollBy].action!!.invoke(0f, range.maxValue()))
                awaitUntil { root.frame(64); range.value() == range.maxValue() }
                val history = root.node("历史").boundsInRoot
                assertFalse(history.isEmpty)
                return (root as View).height - history.bottom
            }
            val original = endGap()
            dock.value = 96.dp
            repeat(4) { root.frame() }
            val height = (root as View).height.toFloat()
            assertTrue("content should extend behind the dock",
                root.moduleBounds(HomeLayoutConfig.MODULE_CONTINUE).bottom > height - 96f)
            assertEquals(96f, endGap() - original, 1f)
            assertEquals(96f + 12f, height - root.moduleBounds(HomeLayoutConfig.MODULE_CONTINUE).bottom, 1f)
        }
    }

    @Test fun failedLocalScanKeepsInstalledSourcesVisibleAndCanRetry() = runBlocking {
        installDailyFeed()
        val manager = environment.manager
        val catalog = manager.javaClass.getDeclaredField("builtInCatalog").apply { isAccessible = true }
        val original = catalog.get(manager)
        catalog.set(manager, object : AbstractList<SourceCatalogEntry>() {
            override val size = 1
            override fun get(index: Int): SourceCatalogEntry = throw IOException("Catalog unavailable")
        })
        openHome()
        viewModel.checkDaily().join()
        awaitUntil { viewModel.state.value.dailyCacheChecked }
        assertEquals(listOf("Feed"), viewModel.state.value.sourceNames)
        assertFalse(viewModel.state.value.dailyLoading)
        catalog.set(manager, original)
        viewModel.checkDaily().join()
        assertEquals(3, viewModel.state.value.daily.size)
    }

    @Test fun cacheHitReleasesTheDashboardWithBooksInTheSameState() = runBlocking {
        installDailyFeed()
        val manager = environment.manager
        val feed = dailyFeed(manager.all(), environment.settings.current(), LocalDate.now())
        val books = daily.load(feed)
        assertEquals(3, books.size)
        assertEquals(books, daily.load(feed) { error("A cache hit must not trigger onCacheMiss") })
        openHome()
        val first = async(Dispatchers.Unconfined) { viewModel.state.first { it.dailyCacheChecked } }
        viewModel.checkDaily().join()
        val released = withTimeout(4_000) { first.await() }
        assertEquals(books, released.daily)
        assertFalse(released.dailyLoading)
        assertTrue(released.sourcesReady)
        assertEquals(1, (manager.evaluateDebugJs("calls") as Number).toInt())
    }

    @Test fun cancellingTheCurrentRequestAllowsASameDayRetry() = runBlocking {
        pendingFeed()
        openHome()
        val check = viewModel.checkDaily()
        val manager = environment.manager
        withTimeout(4_000) {
            while (manager.evaluateDebugJs("typeof globalThis.resumeFeed") != "function") delay(10)
        }
        check.cancelAndJoin()
        manager.evaluateDebugJs("resumeFeed(); true")
        viewModel.checkDaily().join()
        assertEquals(2, (manager.evaluateDebugJs("calls") as Number).toInt())
        assertEquals("今日样书", viewModel.state.value.daily.single().title)
        assertFalse(viewModel.state.value.dailyLoading)
    }

    @Test fun homeShortcutsDispatchToTheirOwnDestinations() {
        val clicks = mutableListOf<String>()
        withDashboard(navigate = { clicks += it }) { root ->
            assertFalse(root.semanticsOwner.getAllSemanticsNodes(true).any { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "下载队列" } ||
                    "下载队列" in node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            })
            for (label in listOf("历史", "本地", "追更", "图收", "漫画源")) root.click(label)
            assertFalse("sources" in clicks)
            val menu = root.popup()
            assertEquals("已展开", menu.node("漫画源").config[SemanticsProperties.StateDescription])
            menu.click("管理漫画源")
            awaitUntil { root.frame(64); "sources" in clicks }
            root.click("搜索")
            root.click("设置")
            assertEquals(listOf("history", "shelf", "follow", "images", "sources", "search", "settings"), clicks)
            assertEquals(List(8) { "tap" }, feedback)
        }
    }

    @Test
    @Config(application = HomeCoverApp::class, qualifiers = "w400dp-h800dp-port")
    fun stripShowsLiveCountsAndReadingHasTwoIndependentActions() {
        val clicks = mutableListOf<String>()
        val labels = listOf("历史", "本地", "追更", "图收")
        withDashboard(navigate = { clicks += it }) { root ->
            fun expectCounts(vararg expected: Int) {
                awaitUntil {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))
                    labels.map { root.node(it).config[SemanticsProperties.StateDescription] } == expected.map { it.toString() }
                }
            }
            expectCounts(0, 0, 0, 0)
            runBlocking {
                environment.history.recordVisit(HistoryRecord("one", "续读测试", "", 1, "demo", ep = 3, page = 7,
                    chapterGroup = 2, maxPage = 20))
                environment.local.upsert(LocalComicEntity("a", "demo", "本地测试", directory = "a", cover = "", createdAt = 1))
                environment.images.upsertComic(ImageFavoriteComicEntity("a", "demo", "一本两图", updatedAt = 1))
                for (page in 1..2) {
                    environment.images.upsertItem(ImageFavoriteItemEntity("a", "demo", "a", 1, "第一话",
                        page = page, imageKey = "page-$page"))
                }
                for (folder in listOf("A", "B")) {
                    val favorites = environment.favorites
                    repeat(if (folder == "A") 1 else 2) { favorites.addToFolder(folder, Comic("$it", "书", "demo")) }
                    favorites.followPage(folder, null).forEach { favorites.recordCheck(it, null, 1L) }
                }
            }
            expectCounts(1, 1, 0, 2)
            for ((folder, unread) in listOf("A" to 1, "B" to 2, null to 0)) {
                runBlocking { environment.settings.update { it.copy(followUpdatesFolder = folder) } }
                expectCounts(1, 1, unread, 2)
            }
            runBlocking {
                environment.images.deleteItem("a", "demo", "a", 2)
                environment.local.delete("a", "demo")
            }
            expectCounts(1, 0, 0, 1)
            root.scrollToModule(2)
            for (label in listOf("续读测试", "继续阅读")) {
                assertTrue(root.node(label).config[SemanticsActions.OnClick].action?.invoke() == true)
            }
            val key = sharedCoverKey("home.resume", "demo", "one")
            assertEquals(listOf("open/demo/one/$key", "resume/demo/one/3/7/2"), clicks)
            assertEquals(listOf("tap", "tap"), feedback)
        }
    }

    @Test
    @Config(application = HomeCoverApp::class)
    fun recentBooksRetainTheirOwnSourceAndKeyWhenTheLatestChanges() {
        val clicks = mutableListOf<String>()
        withDashboard(navigate = { clicks += it }) { root ->
            assertFalse(root.shows("继续阅读"))
            val records = listOf(
                HistoryRecord("id", "甲", "", 1, "first"),
                HistoryRecord("id", "乙", "", 2, "second"),
                HistoryRecord("other", "丙", "", 3, "first"),
            )
            fun open(book: HistoryRecord) {
                val node = root.node(book.title)
                assertTrue(node.config[SemanticsActions.OnClick].action!!.invoke())
                val key = sharedCoverKey("home.resume", book.sourceKey, book.comicId)
                assertEquals("open/" + book.sourceKey + "/" + book.comicId + "/" + key, clicks.last())
            }
            records.forEachIndexed { index, record ->
                runBlocking { environment.history.recordVisit(record) }
                // Count and visible covers come from independent Room collectors.
                awaitUntil {
                    root.frame()
                    val state = viewModel.state.value
                    state.historyCount == index + 1 && state.recent.firstOrNull() == record
                }
                root.frame(80)
                root.scrollToModule(2)
                awaitUntil { root.frame(); root.shows(record.title) }
                records.take(index + 1).forEach(::open)
            }
            runBlocking { environment.history.recordVisit(records.first().copy(updatedAtEpochMs = 4)) }
            awaitUntil { root.frame(); root.node("甲").positionInRoot.y < root.node("丙").positionInRoot.y }
            records.forEach(::open)
            assertEquals(List(9) { "tap" }, feedback)
            runBlocking { environment.history.recordVisit(HistoryRecord("four", "丁", "", 5, "first")) }
            awaitUntil { root.frame(); root.shows("丁") }
            assertFalse(root.shows("乙"))
            assertEquals(4, viewModel.state.value.historyCount)
        }
    }

    private fun installDailyFeed() {
        runBlocking {
            environment.manager.install("""
                class Feed extends ComicSource {
                    key='feed'; name='Feed'; version='1.0.0';
                    explore = [{title:'Today',type:'multiPageComicList',load() {
                        globalThis.calls = (globalThis.calls || 0) + 1;
                        return {comics:[1,2,3].map(id=>({id:String(id),title:'推荐'+id}))};
                    }}];
                }
            """.trimIndent(), "feed.js")
        }
    }

    @Test
    @Config(application = HomeCoverApp::class, qualifiers = "w400dp-h800dp-port")
    fun returningHomeRestoresTheReadHeroOnItsFirstFrameWithoutRefetching() {
        installDailyFeed()
        val visible = mutableStateOf(true)
        val clicks = mutableListOf<String>()
        withDashboard(navigate = { clicks += it; visible.value = false }, visible = { visible.value }) { root ->
            fun advance(ms: Long = 16) {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
                root.measureAndLayoutForTest()
            }
            awaitUntil {
                advance()
                viewModel.state.value.daily.size == 3
            }
            advance(80)
            val batch = viewModel.state.value.daily
            val second = batch[1]
            val pager = root.semanticsOwner.getAllSemanticsNodes(true).single {
                SemanticsProperties.HorizontalScrollAxisRange in it.config
            }
            assertTrue(pager.config[SemanticsActions.ScrollBy].action!!.invoke(pager.size.width.toFloat(), 0f))
            awaitUntil {
                advance()
                viewModel.state.value.selectedDailyKey == (second.sourceKey to second.id)
            }
            val poster = root.node(second.title)
            assertEquals("打开详情", poster.config[SemanticsActions.OnClick].label)
            assertTrue(poster.config[SemanticsActions.OnClick].action!!.invoke())
            advance(64)
            assertTrue(root.semanticsOwner.getAllSemanticsNodes(true).none {
                second.title in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            })
            val key = sharedCoverKey("home.daily", second.sourceKey, second.id)
            assertEquals(listOf("open/feed/${second.id}/$key"), clicks)
            runBlocking { environment.history.recordVisit(HistoryRecord(second.id, "续读", "", 1, "feed")) }
            awaitUntil { advance(); viewModel.state.value.lastRead?.comicId == second.id }
            visible.value = true
            advance()
            assertEquals("打开详情", root.node(second.title).config[SemanticsActions.OnClick].label)
            assertFalse(root.shows("正在加载首页"))
            val checked = viewModel.checkDaily()
            awaitUntil { advance(); checked.isCompleted && !viewModel.state.value.dailyLoading }
            assertSame(batch, viewModel.state.value.daily)
            assertEquals(second.sourceKey to second.id, viewModel.state.value.selectedDailyKey)
            assertEquals(1, runBlocking { environment.manager.evaluateDebugJs("calls") as Number }.toInt())
        }
    }

    @Test
    @Config(application = HomeCoverApp::class, qualifiers = "w400dp-h800dp-port")
    fun dashboardShowsSourceUpdateAndDailyBookBetweenControlsAndLibrary() {
        runBlocking {
            environment.manager.install("""
                class Source extends ComicSource {
                    key = 'copy_manga'; name = 'Sample'; version = '0.0.1';
                    explore = [{title:'Today',type:'multiPageComicList',load(page) {
                        return {comics:[{id:'1',title:'推荐样书'}]};
                    }}];
                }
            """.trimIndent(), "copy_manga.js")
        }
        val clicks = mutableListOf<String>()
        withDashboard(navigate = { clicks += it }) { root ->
            awaitUntil {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
                viewModel.state.value.daily.size == 1
            }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(80))
            root.measureAndLayoutForTest()
            val sources = root.node("漫画源")
            assertTrue(sources.config[SemanticsProperties.Text].any { it.text == "1/1" })
            assertEquals("已收起", sources.config[SemanticsProperties.StateDescription])
            assertTrue(sources.config[SemanticsProperties.Text].any { it.text == "1 个更新" })
            val book = root.node("推荐样书")
            assertTrue(sources.boundsInRoot.bottom <= root.node("每日推荐").boundsInRoot.top)
            assertTrue(book.boundsInRoot.bottom <= root.node("历史").boundsInRoot.top)
            assertTrue(book.config[SemanticsActions.OnClick].action!!.invoke())
            val key = sharedCoverKey("home.daily", "copy_manga", "1")
            assertEquals(listOf("open/copy_manga/1/$key"), clicks)
            assertEquals(listOf("tap"), feedback)

            // A visit updates the last-read tile while the current recommendation is still visible.
            runBlocking { environment.history.recordVisit(HistoryRecord("1", "续读样书", "", 1, "copy_manga")) }
            awaitUntil {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
                viewModel.state.value.lastRead?.comicId == "1"
            }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
            root.frame()
            assertTrue(root.node("续读样书").config[SemanticsActions.OnClick].action!!.invoke())
            assertTrue(root.node("推荐样书").config[SemanticsActions.OnClick].action!!.invoke())
            val resume = sharedCoverKey("home.resume", "copy_manga", "1")
            assertTrue(resume != key)
            assertEquals(listOf("open/copy_manga/1/$resume", "open/copy_manga/1/$key"), clicks.takeLast(2))
            assertEquals(List(3) { "tap" }, feedback)
        }
    }

    @Test fun dockSearchReplacesOnlyTheToolbarSearch() {
        val dock = mutableStateOf(true)
        val clicks = mutableListOf<String>()
        withDashboard(dockSearch = { dock.value }, navigate = { clicks += it }) { root ->
            assertFalse(root.semanticsOwner.getAllSemanticsNodes(true).any {
                "搜索" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            })
            assertTrue(SemanticsActions.OnClick in root.node("设置").config)
            dock.value = false
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
            root.measureAndLayoutForTest()
            assertTrue(root.node("搜索").config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(listOf("search"), clicks)
        }
    }

    @Test
    @Config(application = HomeCoverApp::class, qualifiers = "w900dp-h600dp-land-mdpi")
    fun wideHomeKeepsASingleColumnInModuleOrder() {
        installDailyFeed()
        withDashboard { root ->
            val main = shadowOf(Looper.getMainLooper())
            awaitUntil {
                Snapshot.sendApplyNotifications()
                main.idleFor(Duration.ofMillis(32))
                viewModel.state.value.daily.size == 3
            }
            Snapshot.sendApplyNotifications()
            main.idleFor(Duration.ofMillis(80))
            root.measureAndLayoutForTest()
            val hero = root.node(viewModel.state.value.daily.first().title)
            val history = root.node("历史").boundsInRoot
            assertTrue("shortcuts must follow the hero",
                history.left < hero.boundsInRoot.right && history.top > hero.boundsInRoot.bottom)
            val cover = root.semanticsOwner.getAllSemanticsNodes(false).single {
                it.config.getOrNull(SemanticsProperties.TestTag) == "daily.cover"
            }
            assertEquals(92, cover.size.width)
            assertEquals(.75f, cover.size.width.toFloat() / cover.size.height, .006f)
            assertTrue(hero.size.width > hero.size.height)
        }
    }

    @Test fun logoWithoutCallbackHasNoClickAction() {
        withDashboard { root ->
            assertFalse(root.node("测试徽标").boundsInRoot.isEmpty)
            assertFalse(SemanticsActions.OnClick in root.node("ReVenera").config)
        }
    }

    @Test fun logoOnlyUnlocksOnTheEighthConsecutiveTap() {
        var unlocks = 0
        withDashboard(onLogoEasterEgg = { unlocks++ }) { root ->
            val logo = root.node("ReVenera") // The visible wordmark must not duplicate this announcement.
            val density = (root as View).resources.displayMetrics.density
            assertEquals(64f, logo.size.width / density, .5f)
            assertEquals(64f, logo.size.height / density, .5f)
            val tap = checkNotNull(logo.config[SemanticsActions.OnClick].action)
            tap()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1601))
            repeat(7) { assertTrue(tap()) }
            assertEquals(0, unlocks)
            assertTrue(tap())
            assertEquals(1, unlocks)
            assertEquals(List(8) { "select" } + "tap", feedback)
        }
    }

    @Test
    @Config(qualifiers = "night")
    fun themeButtonReportsTouchOriginAndLongPressRestoresSystemMode() {
        withDashboard { root ->
            val main = shadowOf(Looper.getMainLooper())
            fun awaitTheme(mode: ThemeMode) {
                awaitUntil {
                    main.idleFor(Duration.ofMillis(32))
                    viewModel.state.value.themeMode == mode
                }
                assertEquals(mode, runBlocking { environment.settings.current().themeMode })
                main.idleFor(Duration.ofMillis(400))
                root.measureAndLayoutForTest()
            }

            val button = root.node("切换至日间")
            assertTrue(SemanticsActions.OnLongClick in button.config)
            val point = button.boundsInRoot.center
            assertFalse("Button bounds ${button.boundsInRoot}", button.boundsInRoot.isEmpty)
            val time = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(time, time, action, point.x, point.y, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                val handled = (root as View).dispatchTouchEvent(event)
                event.recycle()
                assertTrue("Unhandled ${MotionEvent.actionToString(action)} at $point in ${root.width}x${root.height}", handled)
            }
            awaitTheme(ThemeMode.LIGHT)
            assertEquals(point, origins.single())
            assertEquals(listOf("tap"), feedback)

            assertTrue(root.node("切换至夜间").config[SemanticsActions.OnLongClick].action?.invoke() == true)
            main.idleFor(Duration.ofMillis(200))
            val menu = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
                .filterIsInstance<RootForTest>().single { it !== root }
            assertEquals(listOf("tap", "long"), feedback)
            assertTrue(menu.node("跟随系统").config[SemanticsActions.OnClick].action?.invoke() == true)
            // Menu action and theme selection run in one frame, so only SELECT reaches the device.
            val menuFeedback = feedback.drop(2)
            assertTrue(menuFeedback == listOf("select") || menuFeedback == listOf("tap", "select"))
            val frame = HapticCoalescer()
            menuFeedback.forEach { frame.offer(ReVeneraHapticKind.valueOf(it.uppercase())) }
            assertEquals(ReVeneraHapticKind.SELECT, frame.drain())
            assertNull(frame.drain())
            awaitTheme(ThemeMode.SYSTEM)
            assertTrue(SemanticsActions.OnClick in root.node("切换至日间").config)
        }
    }

    @Test
    fun dashboardShowsTheMostRecentReadAndCounts() = runBlocking {
        environment.history.recordVisit(
            HistoryRecord(
                comicId = "old",
                title = "Old",
                cover = "",
                updatedAtEpochMs = 1_000L,
            ),
        )
        environment.history.recordVisit(
            HistoryRecord(
                comicId = "new",
                title = "New",
                cover = "",
                updatedAtEpochMs = 5_000L,
                sourceKey = "demo",
                ep = 3,
                page = 7,
                maxPage = 20,
            ),
        )
        openHome()
        awaitUntil { viewModel.state.value.lastRead != null && viewModel.state.value.historyCount == 2 }
        val state = viewModel.state.value
        assertEquals("new", state.lastRead?.comicId)
        assertEquals(3, state.lastRead?.ep)
        assertEquals(7, state.lastRead?.page)
        assertEquals(2, state.historyCount)
        assertEquals(0, state.sourceCount)
    }

    @Test
    fun themeTogglePersistsDayAndNight() = runBlocking {
        openHome()
        awaitUntil { viewModel.layout.state.value.saved != null }
        assertEquals(ThemeMode.SYSTEM, viewModel.state.value.themeMode)

        viewModel.toggleTheme()
        awaitUntil { viewModel.state.value.themeMode == ThemeMode.DARK }
        viewModel.toggleTheme()
        awaitUntil { viewModel.state.value.themeMode == ThemeMode.LIGHT }
        withTimeout(4_000) {
            while (environment.settings.current().themeMode != ThemeMode.LIGHT) delay(20)
        }
        assertEquals(ThemeMode.LIGHT, environment.settings.current().themeMode)
    }

    @Test
    fun sourceCountRefreshesWithoutRestart() = runBlocking {
        environment.manager.install(
            """
            class One extends ComicSource {
                key = 'one';
                name = 'One';
                version = '1.0.0';
            }
            """.trimIndent(),
            "one.js",
        )
        openHome()
        awaitUntil { viewModel.state.value.sourceCount == 1 }

        // Installing elsewhere then coming back must not need a restart.
        environment.manager.install(
            """
            class Two extends ComicSource {
                key = 'two';
                name = 'Two';
                version = '1.0.0';
            }
            """.trimIndent(),
            "two.js",
        )
        viewModel.checkDaily().join()
        awaitUntil { viewModel.state.value.sourceCount == 2 }
        assertEquals(listOf("One", "Two"), viewModel.state.value.sourceNames)
        assertEquals(environment.manager.availableUpdates().size, viewModel.state.value.sourceUpdates)

        environment.manager.remove("one")
        viewModel.checkDaily().join()
        awaitUntil { viewModel.state.value.sourceCount == 1 }
    }
}
