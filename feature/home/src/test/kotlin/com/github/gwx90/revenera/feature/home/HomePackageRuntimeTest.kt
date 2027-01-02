package com.github.gwx90.revenera.feature.home

import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.datastore.HomeInstanceConfig
import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import com.github.gwx90.revenera.feature.home.ui.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HomePackageRuntimeTest {
    private val env = HomeTestEnvironment(ApplicationProvider.getApplicationContext())
    private val packages = env.packages
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val catalog = HomeModuleCatalog(with(HomeModuleBindings) {
        setOf(daily(), shortcuts(), continueReading())
    }, packages)
    private val editor = HomeLayoutEditor(catalog, env.implicit, scope)
    private val runtime = HomePackageRuntime(env.manager, env.implicit, packages, editor.state, scope)
    private val weekly = "community.weekly"
    private val copy = HomeLayoutConfig.newCopySlot(2)
    private val initial = HomeLayoutConfig.DEFAULT_B
    private val placed = initial.copy(orderedIds = initial.orderedIds + weekly + copy,
        hiddenIds = initial.orderedIds.toSet(), copies = mapOf(copy to weekly), isCustomized = true)

    @After fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        env.close()
    }

    private suspend fun install() {
        env.manager.initialize()
        val sample = File(checkNotNull(System.getProperty("home.package.samples")), "weekly-ranking-1.2.0.rvp")
        packages.install(sample.inputStream().use { packages.review(it) }, true)
        env.implicit.saveHomeLayout(initial, placed)
    }

    private suspend fun addSource(key: String, ranking: String) {
        env.manager.install("""
            class Ranking extends ComicSource {
                key = '$key'; name = '$key'; version = '1.0.0';
                categoryComics = {ranking: {$ranking}};
            }
        """.trimIndent(), "$key.js")
    }

    private suspend fun configure(slot: String, source: String, period: String?, grid: Boolean = false) {
        val pkg = packages.installed.first().single()
        val config = HomeInstanceConfig("$weekly.ranking", if (grid) "$weekly.grid" else "$weekly.list",
            source, period, true)
        packages.configureInstance(pkg, placed.instanceId(slot), config, setOf(source))
    }

    private suspend fun feed(slot: String, match: (RankingFeed) -> Boolean = { !it.loading }) = withTimeout(8000) {
        runtime.rankings.first { it[slot]?.let(match) == true }.getValue(slot)
    }

    private fun module(slot: String): PackageHomeModule {
        val state = editor.state.value
        val draft = state.registry.resolveInstances(requireNotNull(state.saved))
        return state.registry.modulesFor(draft).getValue(slot) as PackageHomeModule
    }

    @Test fun twoSourcesKeepTheirOwnPeriodPagingAndSelectionAcrossViewChanges() = runBlocking {
        addSource("pages", """
            options:['day-今日','week-本周'],load(period,page) {
                globalThis.pageCalls=(globalThis.pageCalls||0)+1;
                return {comics:[{id:'42',title:period},{id:'n'+page,title:'p'+page}],maxPage:page===1?2:null};
            }
        """)
        addSource("tokens", """
            options:['new:7-新作'],loadWithNext(period,next) {
                return {comics:[{id:'42',title:period},{id:'n'+next,title:'c'+next}],next:next?null:'abc+1/='};
            }
        """)
        install()
        configure(weekly, "pages", "week")
        val first = feed(weekly)
        assertTrue(copy !in runtime.rankings.value)
        configure(copy, "tokens", "new:7", true)
        val other = feed(copy)
        assertEquals("week", runtime.book(module(weekly), first, "pages" to "42")?.title)
        assertNull(runtime.book(module(weekly), other, "tokens" to "42"))
        assertEquals("new:7", runtime.book(module(copy), other, "tokens" to "42")?.title)
        assertTrue(first.hasMore && other.hasMore)
        runtime.loadMore(first)
        runtime.loadMore(other)
        val paged = feed(weekly) { it.page == 2 && !it.loading }
        val cursored = feed(copy) { it.page == 2 && !it.loading }
        assertEquals(listOf("week", "p1", "p2"), paged.items.map { it.title })
        assertEquals(listOf("new:7", "cnull", "cabc+1/="), cursored.items.map { it.title })
        assertFalse(paged.hasMore || cursored.hasMore)
        assertNull(runtime.book(module(weekly), first, "pages" to "42"))
        configure(weekly, "pages", "week", true)
        withTimeout(5000) { editor.state.first { module(weekly).config.componentId == "$weekly.grid" } }
        assertSame(paged, runtime.rankings.value[weekly])
        assertSame(cursored, runtime.rankings.value[copy])
        assertEquals(2, (env.manager.evaluateDebugJs("pageCalls") as Number).toInt())
        env.implicit.setComicSourceEnabled("pages", false)
        withTimeout(5000) { runtime.rankings.first { weekly !in it } }
        assertNull(runtime.book(module(weekly), paged, "pages" to "42"))
        assertSame(cursored, runtime.rankings.value[copy])
    }

    @Test fun retryKeepsSuccessfulRowsAndStopsAtARepeatedCursorWithoutReloadingItsSibling() = runBlocking {
        addSource("mixed", """
            options:['day-今日','week-本周'],loadWithNext(period,token) {
                if (period==='week' && token && !globalThis.tried) {
                    globalThis.tried=true;
                    throw Error("private message");
                }
                return {comics:[{id:token||'first',title:period}],next:token==='a'?'b':'a'};
            }
        """)
        install()
        configure(copy, "mixed", "day")
        val sibling = feed(copy)
        configure(weekly, "mixed", null) // Existing grants can use week only if that key actually exists.
        val first = feed(weekly)
        runtime.loadMore(first)
        val failure = feed(weekly) { it.failed }
        assertEquals(first.items, failure.items)
        assertEquals("a", failure.next)
        runtime.loadMore(failure)
        val second = feed(weekly) { it.page == 2 && !it.loading }
        runtime.loadMore(second)
        val third = feed(weekly) { it.page == 3 && !it.loading }
        assertFalse(third.hasMore)
        assertEquals(listOf("first", "a", "b"), third.items.map { it.id })
        assertSame(sibling, runtime.rankings.value[copy])
    }

    @Test fun accountReturnRetriesOnlyTheFailedPeriodAndClassifiesOtherFailures() = runBlocking {
        env.manager.install("""
            class Account extends ComicSource {
                key = 'account'; name = 'Account'; version = '1.0.0';
                account = {login: () => true};
                categoryComics = {ranking: {
                    options:['day-今日','week-本周','month-本月'],
                    load: (period,page) => {
                        if (period === 'month') throw Error('Unable to resolve host private.invalid');
                        if (period === 'day') throw Error('Login expired');
                        if (!this.isLogged) throw Error('Login required');
                        return {comics:[{id:'42',title:period}],maxPage:1};
                    }
                }};
            }
        """.trimIndent(), "account.js")
        install()
        configure(copy, "account", "month")
        val offline = feed(copy) { it.failed }
        assertEquals(RankingFailure.OFFLINE, offline.failure)
        assertNull(runtime.accountFor(offline))
        configure(weekly, "account", "week")
        val first = feed(weekly) { it.failed }
        assertEquals(RankingFailure.LOGIN, first.failure)
        assertEquals("account", runtime.accountFor(first))
        requireNotNull(env.manager.find("account")).login("fixture", "accept")
        runtime.resumeAccount()
        val result = feed(weekly) { it.page == 1 }
        assertEquals("week", result.items.single().title)
        assertSame(offline, runtime.rankings.value[copy])
        assertNull(runtime.accountFor(first))
        configure(weekly, "account", "day")
        assertEquals(RankingFailure.EXPIRED, feed(weekly) { it.failed }.failure)
    }

    @Test fun reloadingTheSameScriptKeepsNavigationAndPagingUsable() = runBlocking {
        addSource("reloaded", """
            options:['day-今日'],load(period,page) {
                return {comics:[{id:'p'+page,title:period}],maxPage:2};
            }
        """)
        install()
        configure(weekly, "reloaded", "day")
        val first = feed(weekly)
        env.manager.reload()
        assertEquals("day", runtime.book(module(weekly), first, "reloaded" to "p1")?.title)
        runtime.loadMore(first)
        val second = feed(weekly) { it.page == 2 && !it.loading }
        assertEquals(listOf("p1", "p2"), second.items.map { it.id })
    }

    @Test fun revokingOneInstanceRejectsItsOldCardButKeepsTheSiblingCardLive() = runBlocking {
        addSource("feed", """
            options:['week-本周'],load(period,page) {
                return {comics:[{id:'42',title:'one'},{id:'42',title:'duplicate'}],maxPage:1};
            }
        """)
        install()
        configure(weekly, "feed", "week")
        configure(copy, "feed", "week")
        val firstFeed = feed(weekly)
        val secondFeed = feed(copy)
        val first = module(weekly)
        val second = module(copy)
        assertEquals("one", secondFeed.items.single().title)
        assertNotNull(runtime.book(first, firstFeed, "feed" to "42"))
        runtime.configure(first, first.config.copy(granted = false))
        withTimeout(5000) { runtime.rankings.first { weekly !in it } }
        assertNull(runtime.book(first, firstFeed, "feed" to "42"))
        assertFalse(runtime.permits(first, "data.source-ranking", "query-ranking"))
        assertSame(secondFeed, runtime.rankings.value[copy])
        assertEquals("one", runtime.book(second, secondFeed, "feed" to "42")?.title)
        assertFalse(runtime.permits(second, "data.source-ranking", "resume"))
        runtime.updateBlockedWords(listOf("ONE"))
        assertTrue(runtime.visibleBooks(secondFeed).isEmpty())
        assertNull(runtime.book(second, secondFeed, "feed" to "42"))
        runtime.updateBlockedWords(emptyList())
        assertNotNull(runtime.book(second, secondFeed, "feed" to "42"))
    }

    @Test fun lateResultsAndRemovedInstancesCannotKeepTheirPower() = runBlocking {
        addSource("feed", """
            options:['old-旧','new-新'],async load(period,page) {
                if(period==='old')await new Promise(resolve=>setTimeout(resolve,140));
                return {comics:[{id:'42',title:period}],maxPage:1};
            }
        """)
        install()
        configure(copy, "feed", "missing")
        configure(weekly, "feed", "old")
        feed(weekly) { it.loading }
        assertFalse(runtime.rankings.value.containsKey(copy))
        configure(weekly, "feed", "new")
        val latest = feed(weekly) { it.items.firstOrNull()?.title == "new" }
        delay(190)
        assertSame(latest, runtime.rankings.value[weekly])
        val before = module(weekly)
        editor.begin()
        assertNull(runtime.book(before, latest, "feed" to "42"))
        editor.edit { it.remove(weekly).remove(copy) }
        requireNotNull(editor.save()).join()
        withTimeout(5000) { runtime.rankings.first { it.isEmpty() } }
        assertNull(runtime.book(before, latest, "feed" to "42"))
        val installed = packages.installed.first().single()
        assertFalse(installed.configuration(placed.instanceId(weekly)).granted)
        assertFalse(installed.configuration(placed.instanceId(copy)).granted)
    }
}
