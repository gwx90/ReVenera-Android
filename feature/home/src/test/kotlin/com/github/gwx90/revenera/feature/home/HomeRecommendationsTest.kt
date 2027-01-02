package com.github.gwx90.revenera.feature.home

import android.os.Looper
import com.github.gwx90.revenera.core.common.text.TagVariant
import com.github.gwx90.revenera.core.database.entity.LocalComicEntity
import com.github.gwx90.revenera.core.jsengine.SourceCatalogEntry
import com.github.gwx90.revenera.core.model.DailySelection
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.feature.home.ui.dailyFeed
import java.io.IOException
import java.time.LocalDate
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class HomeRecommendationsTest : HomeFixture() {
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
}
