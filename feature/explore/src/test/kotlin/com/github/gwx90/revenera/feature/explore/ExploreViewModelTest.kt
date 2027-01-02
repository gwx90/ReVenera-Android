package com.github.gwx90.revenera.feature.explore

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.feature.details.data.CategoryItem
import com.github.gwx90.revenera.feature.explore.ui.CategoriesViewModel
import com.github.gwx90.revenera.feature.explore.ui.CategoryComicsViewModel
import com.github.gwx90.revenera.feature.explore.ui.ExploreViewModel
import com.github.gwx90.revenera.feature.explore.ui.exploreTabDraft
import com.github.gwx90.revenera.feature.explore.ui.pickRandom
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExploreViewModelTest {
    private lateinit var environment: ExploreTestEnvironment
    private val created = mutableListOf<ExploreViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        environment = ExploreTestEnvironment(ApplicationProvider.getApplicationContext<Context>())
        runBlocking { environment.manager.install(SCRIPT, "demo.js") }
    }

    @After
    fun tearDown() {
        created.forEach { it.viewModelScope.cancel() }
        environment.close()
        Dispatchers.resetMain()
    }

    private fun newViewModel(): ExploreViewModel =
        ExploreViewModel(environment.manager, environment.settings).also { created += it }

    @Test fun replacingOnlyTheScriptReloadsItsDiscoveryPage() = runBlocking {
        environment.settings.update { it.copy(explorePages = listOf("demo#2")) }
        val vm = newViewModel()
        fun title() = vm.state.value.tabs.singleOrNull()?.comics?.singleOrNull()?.title
        awaitUntil { title() == "p1" }
        val source = requireNotNull(environment.manager.find("demo"))
        environment.manager.replace(source, SCRIPT.replace("title: 'p' + page", "title: 'updated' + page"))
        awaitUntil { title() == "updated1" }
        assertEquals(1, vm.state.value.tabs.single().page)
    }

    @Test fun pagingDuringRefresh() = overlap(true, false)
    @Test fun pagingDuringFailedRefresh() = overlap(true, true)
    @Test fun refreshDuringPaging() = overlap(false, false)
    @Test fun refreshDuringFailedPaging() = overlap(false, true)

    private fun overlap(refreshFirst: Boolean, fail: Boolean) = runBlocking {
        environment.settings.update { it.copy(explorePages = listOf("demo#2")) }
        val vm = newViewModel()
        awaitUntil { vm.state.value.tabs.firstOrNull()?.loaded == true }
        fun tab() = vm.state.value.tabs.single()
        environment.manager.evaluateDebugJs("globalThis.hold=true; globalThis.fail=$fail; true")
        if (refreshFirst) vm.refresh(0) else vm.loadMore(0)
        withTimeout(4000) {
            while (environment.manager.evaluateDebugJs("typeof globalThis.release") != "function") delay(10)
        }
        if (refreshFirst) vm.loadMore(0) else vm.refresh(0)
        val busy = tab()
        environment.manager.evaluateDebugJs("globalThis.release(); true")
        assertEquals(refreshFirst, busy.refreshing)
        assertEquals(!refreshFirst, busy.loadingMore)
        awaitUntil { !tab().refreshing && !tab().loadingMore }
        assertEquals(if (refreshFirst || fail) 1 else 2, tab().page)
        if (fail) awaitUntil { vm.state.value.message != null } else assertEquals(null, vm.state.value.message)
        vm.refresh(0)
        awaitUntil { !tab().refreshing && tab().page == 1 }
        vm.loadMore(0)
        awaitUntil { !tab().loadingMore && tab().page == 2 }
    }

    @Test
    fun delayedPageCannotAppendAfterSavingTheSameTab() = runBlocking {
        environment.settings.update { it.copy(explorePages = listOf("demo#2")) }
        val vm = newViewModel()
        fun tab() = vm.state.value.tabs.single()
        awaitUntil { vm.state.value.tabs.firstOrNull()?.loaded == true }
        environment.manager.evaluateDebugJs("globalThis.hold=true; true")
        val existing = vm.viewModelScope.coroutineContext.job.children.toSet()
        vm.loadMore(0)
        withTimeout(4000) {
            while (environment.manager.evaluateDebugJs("typeof globalThis.release") != "function") delay(10)
        }
        val old = vm.viewModelScope.coroutineContext.job.children.single { it !in existing }
        vm.saveTabs(listOf(tab().tab))
        awaitUntil { tab().loaded && !tab().loadingMore }
        environment.manager.evaluateDebugJs("globalThis.release(); true")
        withTimeout(4000) { old.join() }
        assertEquals(listOf("p1"), tab().comics.map { it.id })
        assertFalse(tab().refreshing || tab().loadingMore)
        vm.loadMore(0)
        awaitUntil { tab().page == 2 && !tab().loadingMore }
    }

    @Test
    fun draftMovesByIdAndTogglingDoesNotChangeTheSavedOrderUntilConfirmed() {
        val vm = newViewModel()
        awaitUntil { !vm.state.value.loading }
        val pages = vm.availableTabs()
        val current = listOf(pages[2], pages[0])
        val draft = exploreTabDraft(current, pages)
        assertEquals(current, draft.visible())
        assertEquals(listOf(2, 0, 1, 3, 4), draft.order.map { it.entry.index })
        val edited = draft.toggle("demo#1").move("demo#1", -1).toggle("demo#2")
        assertEquals(listOf("demo#1", "demo#0"), edited.visible().map { it.id })
        assertEquals(current, draft.visible())
        assertEquals(draft, draft.move("demo#2", -1))
        vm.saveTabs(edited.visible())
        awaitUntil { vm.state.value.tabs.map { it.tab.id } == listOf("demo#1", "demo#0") }
        assertEquals(listOf("demo#1", "demo#0"), runBlocking { environment.settings.current().explorePages })
    }

    @Test
    fun settingsAndManagerShareOrderAndLoadTheSelectedPageOnlyOnce() = runBlocking {
        val vm = newViewModel()
        awaitUntil { vm.state.value.tabs.singleOrNull()?.loaded == true }
        val pages = vm.availableTabs()
        vm.saveTabs(listOf(pages[3], pages[2]))
        awaitUntil { vm.state.value.tabs.firstOrNull()?.tab?.id == "demo#3" && vm.state.value.tabs.first().loaded }
        assertEquals("1", environment.manager.evaluateDebugJs("String(globalThis.flakyCalls)"))
        environment.settings.update { it.copy(explorePages = listOf("demo#2", "demo#3")) }
        awaitUntil { vm.state.value.selected == 1 }
        assertEquals("demo#3", vm.state.value.tabs[1].tab.id)
        assertTrue(vm.state.value.tabs[1].loaded)
        assertEquals("1", environment.manager.evaluateDebugJs("String(globalThis.flakyCalls)"))
        environment.settings.update { it.copy(explorePages = listOf("#none")) }
        awaitUntil { vm.state.value.tabs.isEmpty() }
        environment.settings.update { it.copy(explorePages = emptyList()) }
        awaitUntil { vm.state.value.tabs.singleOrNull()?.loaded == true }
        assertEquals("demo#0", vm.state.value.tabs.single().tab.id)
    }

    @Test
    fun clearedTabsSurviveRecreationAndCanBeAddedAgain() {
        val vm = newViewModel()
        awaitUntil { vm.state.value.tabs.firstOrNull()?.loaded == true }
        val draft = exploreTabDraft(vm.state.value.tabs.map { it.tab }, vm.availableTabs())
        vm.saveTabs(draft.checked.fold(draft) { state, id -> state.toggle(id) }.visible())
        awaitUntil { vm.state.value.tabs.isEmpty() }
        assertEquals(listOf("#none"), runBlocking { environment.settings.current().explorePages })
        val restored = newViewModel()
        awaitUntil { !restored.state.value.loading }
        assertTrue(restored.state.value.tabs.isEmpty())
        restored.saveTabs(listOf(restored.availableTabs()[2]))
        awaitUntil { restored.state.value.tabs.singleOrNull()?.loaded == true }
        val again = newViewModel()
        awaitUntil { !again.state.value.loading }
        assertEquals("demo#2", again.state.value.tabs.single().tab.id)
    }

    @Test fun retryFailedOptions() = retryOptions(false)
    @Test fun interruptOptions() = retryOptions(true)

    private fun retryOptions(interrupt: Boolean) = runBlocking {
        environment.manager.install("""
            class Dynamic extends ComicSource {
                key='dynamic'
                name='Dynamic'
                version='1.0.0'
                categoryComics={
                    async optionLoader(c,p) {
                        if (!globalThis.started) {
                            globalThis.started=true;
                            if (!$interrupt) throw Error('options failed');
                            await new Promise(r=>{globalThis.finishOptions=r});
                            return [{label:'Old',options:['x-X']}];
                        }
                        globalThis.ready=true;
                        return [{label:'Order',options:['a-A','b-B']}];
                    },
                    load(c,p,opts) {
                        if (!globalThis.ready) globalThis.early=true;
                        return {comics:[{id:c+p+opts[0],title:'x'}]};
                    }
                }
            }
        """.trimIndent(), "dynamic.js")
        val vm = CategoryComicsViewModel(environment.manager, environment.settings)
        try {
            vm.load("dynamic", "cat", "param", listOf("b"))
            if (interrupt) {
                withTimeout(4000) {
                    while (environment.manager.evaluateDebugJs("typeof globalThis.finishOptions") != "function") delay(10)
                }
            } else awaitUntil { vm.state.value.error != null }
            val old = vm.viewModelScope.coroutineContext.job.children.toList()
            vm.reload()
            if (interrupt) {
                awaitUntil { !vm.state.value.loading }
                environment.manager.evaluateDebugJs("globalThis.finishOptions(); true")
            }
            withTimeout(4000) { old.forEach { it.join() } }
            awaitUntil { !vm.state.value.loading }
            assertEquals("undefined", environment.manager.evaluateDebugJs("typeof globalThis.early"))
            val state = vm.state.value
            assertEquals(1, state.groups.size)
            assertEquals(listOf("b"), state.selection)
            assertEquals("catparamb", state.comics.single().id)
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun pageEventsBelongToTheirTabOrder() {
        val vm = newViewModel()
        awaitUntil { vm.availableTabs().size == 5 }
        val pair = vm.availableTabs().filter { it.entry.title in listOf("Fast", "Paged") }
        val ids = pair.map { it.id }
        vm.saveTabs(pair)
        awaitUntil { vm.state.value.tabs.size == 2 }
        vm.select(1, ids)
        vm.saveTabs(pair.reversed())
        awaitUntil { vm.state.value.tabs.first().tab.id == ids.last() }
        vm.select(1, ids) // old pager callback
        assertEquals(0, vm.state.value.selected)
        vm.select(1, ids.reversed())
        assertEquals(1, vm.state.value.selected)
        vm.saveTabs(listOf(pair.last()))
        awaitUntil { vm.state.value.tabs.size == 1 && vm.state.value.tabs.single().loaded }
        assertEquals(0, vm.state.value.selected)
    }

    @Test
    fun failedFilterCancelsPagingAndCanRetry() = runBlocking {
        environment.manager.install("""
            class Pending extends ComicSource {
                key='pending'
                name='Pending'
                version='1.0.0'
                categoryComics={
                    optionList:[{label:'Order',options:['a-A','b-B']}],
                    async load(c,p,opts,page) {
                        if (page===2) await new Promise(r=>{globalThis.resumePage=r});
                        if (opts[0]==='b' && !globalThis.failed) {
                            globalThis.failed=true;
                            throw Error('filter error');
                        }
                        return {comics:[{id:opts[0]+page,title:'x'}],maxPage:2};
                    }
                }
            }
        """.trimIndent(), "pending.js")
        val vm = CategoryComicsViewModel(environment.manager, environment.settings)
        try {
            vm.load("pending", "category", null)
            awaitUntil { vm.state.value.comics.size == 1 }
            vm.loadMore()
            withTimeout(4000) {
                while (environment.manager.evaluateDebugJs("typeof globalThis.resumePage") != "function") delay(10)
            }
            val pending = vm.viewModelScope.coroutineContext.job.children.single { it.isActive }
            vm.selectOption(0, "b")
            awaitUntil { vm.state.value.error != null }
            environment.manager.evaluateDebugJs("globalThis.resumePage(); true")
            withTimeout(4000) { pending.join() }
            assertTrue(pending.isCancelled)
            assertFalse(vm.state.value.loadingMore)
            assertTrue(vm.state.value.comics.isEmpty())
            vm.reload()
            awaitUntil { !vm.state.value.loading && vm.state.value.error == null }
            assertEquals(listOf("b1"), vm.state.value.comics.map { it.id })
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun defaultTabsAreTheFirstPageOfEverySource() {
        val viewModel = newViewModel()
        awaitUntil { viewModel.state.value.tabs.firstOrNull()?.loaded == true }
        val tabs = viewModel.state.value.tabs
        assertEquals(1, tabs.size)
        assertEquals("Fast", tabs.single().tab.entry.title)
        assertEquals(listOf("Fast"), tabs.single().blocks.map { it.title })
        assertFalse(viewModel.state.value.loading)
    }

    @Test
    fun refreshFailureKeepsTheLoadedBlock() {
        runBlocking { environment.settings.update { it.copy(explorePages = listOf("demo#3")) } }
        val viewModel = newViewModel()
        awaitUntil { viewModel.state.value.tabs.firstOrNull()?.loaded == true }
        viewModel.refresh(0)
        awaitUntil { viewModel.state.value.tabs[0].error != null }
        val tab = viewModel.state.value.tabs[0]
        assertEquals(1, tab.blocks.size)
        assertEquals("Flaky", tab.blocks.single().title)
        assertFalse(tab.loading)
        assertFalse(tab.refreshing)
        assertNotNull(viewModel.state.value.message)
    }

    @Test
    fun pagedTabAppendsUntilMaxPage() {
        runBlocking { environment.settings.update { it.copy(explorePages = listOf("demo#2")) } }
        val viewModel = newViewModel()
        awaitUntil { viewModel.state.value.tabs.firstOrNull()?.loaded == true }
        val first = viewModel.state.value.tabs[0]
        assertEquals("Paged", first.tab.entry.title)
        assertEquals(1, first.comics.size)
        assertTrue(first.hasMore)

        viewModel.loadMore(0)
        awaitUntil { viewModel.state.value.tabs[0].page == 2 && !viewModel.state.value.tabs[0].loadingMore }
        val second = viewModel.state.value.tabs[0]
        assertEquals(listOf("p1", "p2"), second.comics.map { it.id })
        assertFalse(second.hasMore)
    }

    @Test
    fun emptyCursorStopsPaging() {
        runBlocking { environment.settings.update { it.copy(explorePages = listOf("demo#4")) } }
        val viewModel = newViewModel()
        awaitUntil { viewModel.state.value.tabs.firstOrNull()?.loaded == true }
        val tab = viewModel.state.value.tabs[0]
        assertEquals("Cursor", tab.tab.entry.title)
        assertEquals(1, tab.blocks.size)
        assertFalse(tab.hasMore)
        assertEquals(null, tab.next)
        // A blank cursor must not trigger another request.
        viewModel.loadMore(0)
        Thread.sleep(120)
        assertEquals(1, viewModel.state.value.tabs[0].page)
        assertEquals(1, viewModel.state.value.tabs[0].blocks.size)
    }

    @Test
    fun savingTabsRemembersTheSelection() {
        val viewModel = newViewModel()
        awaitUntil { viewModel.availableTabs().size == 5 }
        val available = viewModel.availableTabs()
        assertEquals(listOf("Fast", "Slow", "Paged", "Flaky", "Cursor"), available.map { it.entry.title })
        viewModel.saveTabs(listOf(available[2]))
        // Fast can already be a loaded single tab while saveTabs is persisting the new selection.
        awaitUntil {
            val tab = viewModel.state.value.tabs.singleOrNull()
            tab?.tab?.id == available[2].id && tab.loaded
        }
        assertEquals("Paged", viewModel.state.value.tabs.single().tab.entry.title)
        runBlocking {
            withTimeout(4_000) {
                while (environment.settings.current().explorePages != listOf(available[2].id)) delay(20)
            }
        }
    }

    @Test
    fun aReorderedTabNeverReceivesThePreviousTabResponse() {
        runBlocking { environment.settings.update { it.copy(explorePages = listOf("demo#1")) } }
        val viewModel = newViewModel()
        awaitUntil { viewModel.state.value.tabs.firstOrNull()?.tab?.entry?.title == "Slow" }
        val available = viewModel.availableTabs()
        // Reorder while the slow tab is still loading: Fast now sits at that index.
        viewModel.saveTabs(
            listOf(
                available.first { it.entry.title == "Fast" },
                available.first { it.entry.title == "Slow" },
            ),
        )
        awaitUntil { viewModel.state.value.tabs.size == 2 }
        viewModel.select(0, viewModel.state.value.tabs.map { it.tab.id })
        awaitUntil { viewModel.state.value.tabs.getOrNull(0)?.loaded == true }
        Thread.sleep(240)
        val fast = viewModel.state.value.tabs[0]
        assertEquals("Fast", fast.tab.entry.title)
        assertEquals(listOf("Fast"), fast.blocks.map { it.title })
        assertEquals("Slow", viewModel.state.value.tabs[1].tab.entry.title)
        assertEquals(listOf("Slow"), viewModel.state.value.tabs[1].blocks.map { it.title })
    }

    @Test
    fun randomPickingKeepsTheRequestedCount() {
        val items = (0 until 5).map { CategoryItem("tag-$it") }
        val picked = pickRandom(items, 3)
        assertEquals(3, picked.size)
        assertEquals(3, picked.distinct().size)
        assertEquals(items, pickRandom(items, 9))
        assertNotNull(picked.first())
    }

    @Test fun rankingUsesPeriodAndSourceWithBothPagingProtocols() = runBlocking {
        val vm = CategoryComicsViewModel(environment.manager, environment.settings)
        try {
            for (method in listOf("load", "loadWithNext")) {
                val key = "rank$method"
                environment.manager.install("""
                    class Rank extends ComicSource {
                        key = '$key'; name = 'Rank'; version = '1.0.0';
                        categoryComics = {ranking:{options:['day-日榜','week-周榜'],
                            $method(period, page) {
                                return {comics:[{id:period+page, title:period+page}], maxPage:2,
                                    next:page===null?'cursor':''};
                            }
                        }};
                    }
                """.trimIndent(), "$key.js")
                vm.loadRanking(key)
                awaitUntil { vm.state.value.comics.firstOrNull()?.sourceKey == key }
                vm.selectOption(0, "week")
                awaitUntil { vm.state.value.comics.firstOrNull()?.id?.startsWith("week") == true }
                vm.loadMore()
                awaitUntil { vm.state.value.comics.size == 2 }
                assertEquals(if (method == "load") listOf("week1","week2") else listOf("weeknull","weekcursor"),
                    vm.state.value.comics.map { it.id })
                assertFalse(vm.state.value.hasMore)
            }
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    private companion object {
        val SCRIPT = """
            class Demo extends ComicSource {
                key = 'demo';
                name = 'Demo';
                version = '1.0.0';
                explore = [
                    {title: 'Fast', type: 'multiPartPage', load() {
                        return [{title: 'Fast', comics: [{id: 'f1', title: 'F1'}]}];
                    }},
                    {title: 'Slow', type: 'multiPartPage', async load() {
                        await new Promise((resolve) => setTimeout(resolve, 150));
                        return [{title: 'Slow', comics: [{id: 's1', title: 'S1'}]}];
                    }},
                    {title: 'Paged', type: 'multiPageComicList', async load(page) {
                        if (globalThis.hold) {
                            globalThis.hold = false;
                            await new Promise(r => { globalThis.release = r; });
                            if (globalThis.fail) throw Error('delayed');
                        }
                        return {comics: [{id: 'p' + page, title: 'p' + page}], maxPage: 2};
                    }},
                    {title: 'Flaky', type: 'multiPartPage', calls: 0, load() {
                        globalThis.flakyCalls = ++this.calls;
                        if (this.calls > 1) throw new Error('boom');
                        return [{title: 'Flaky', comics: [{id: 'x1', title: 'X1'}]}];
                    }},
                    {title: 'Cursor', type: 'multiPageComicList', loadNext(next) {
                        return {comics: [{id: 'c1', title: 'c1'}], next: ''};
                    }}
                ];
            }
        """.trimIndent()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CategoriesViewModelTest {
    private lateinit var environment: ExploreTestEnvironment
    private lateinit var viewModel: CategoriesViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        environment = ExploreTestEnvironment(ApplicationProvider.getApplicationContext<Context>())
        runBlocking { environment.manager.install(SCRIPT, "demo.js") }
        viewModel = CategoriesViewModel(environment.manager)
    }

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        environment.close()
        Dispatchers.resetMain()
    }

    @Test
    fun fixedAndDynamicFastAreResolved() {
        awaitUntil { viewModel.state.value.sources.firstOrNull()?.parts?.getOrNull(1)?.items?.isNotEmpty() == true }
        val source = viewModel.state.value.sources.single()
        assertEquals("Browse", source.title)
        assertEquals(listOf("Tags", "Dynamic", "Random"), source.parts.map { it.name })
        assertEquals(listOf("Action", "Drama"), source.parts[0].items.map { it.label })
        assertEquals(listOf("tag1", "tag2"), source.parts[1].items.map { it.label })
    }

    @Test
    fun randomPartIsPickedFromItsFullPool() {
        awaitUntil { viewModel.state.value.sources.isNotEmpty() }
        val randomPart = viewModel.state.value.sources.single().parts.single { it.name == "Random" }
        assertEquals(2, randomPart.randomNumber)
        assertEquals(2, randomPart.items.size)
        assertEquals(5, randomPart.allItems.size)
        assertTrue(randomPart.allItems.map { it.label }.containsAll(randomPart.items.map { it.label }))
        // Re-sampling draws from the full pool, never from the truncated view.
        repeat(12) {
            viewModel.refreshRandom("demo", sourceIndexOf("Random"))
            val next = viewModel.state.value.sources.single().parts.single { it.name == "Random" }
            assertEquals(2, next.items.size)
            assertTrue(next.items.all { it.label in next.allItems.map { item -> item.label } })
        }
    }

    private fun sourceIndexOf(partName: String): Int =
        viewModel.state.value.sources.single().parts.indexOfFirst { it.name == partName }

    private companion object {
        val SCRIPT = """
            class Demo extends ComicSource {
                key = 'demo';
                name = 'Demo';
                version = '1.0.0';
                category = {
                    title: 'Browse',
                    parts: [
                        {name: 'Tags', type: 'fixed', categories: [{label: 'Action', target: {page: 'search'}},
                                                                  {label: 'Drama', target: {page: 'search'}}]},
                        {name: 'Dynamic', type: 'dynamic', loader() { return ['tag1', 'tag2']; }},
                        {name: 'Random', type: 'random', randomNumber: 2, categories: ['a', 'b', 'c', 'd', 'e']}
                    ]
                };
            }
        """.trimIndent()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CategoryComicsViewModelTest {
    private lateinit var environment: ExploreTestEnvironment
    private lateinit var viewModel: CategoryComicsViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        environment = ExploreTestEnvironment(ApplicationProvider.getApplicationContext<Context>())
        runBlocking { environment.manager.install(SCRIPT, "demo.js") }
        viewModel = CategoryComicsViewModel(environment.manager, environment.settings)
    }

    @After
    fun tearDown() {
        viewModel.viewModelScope.cancel()
        environment.close()
        Dispatchers.resetMain()
    }

    @Test fun blockedFirstPageStillOffersTheNextPage() = runBlocking {
        environment.settings.update { it.copy(blockedWords = listOf("new-x-1")) }
        viewModel.load("demo", "Action", "p1")
        awaitUntil { !viewModel.state.value.loading }
        assertTrue(viewModel.state.value.comics.isEmpty())
        assertTrue(viewModel.state.value.hasMore)
        viewModel.loadMore()
        awaitUntil { viewModel.state.value.page == 2 }
        assertEquals(listOf("new-x-2"), viewModel.state.value.comics.map { it.title })
    }

    @Test
    fun optionsFollowShowWhenAndPagingStopsAtMaxPage() {
        viewModel.load("demo", "Action", "p1")
        awaitUntil { !viewModel.state.value.loading && viewModel.state.value.comics.isNotEmpty() }
        val state = viewModel.state.value
        assertEquals(listOf("Order", "Only Action"), state.groups.map { it.label })
        assertEquals(listOf("new", "x"), state.selection)
        assertEquals(1, state.comics.size)
        assertTrue(state.hasMore)

        viewModel.loadMore()
        awaitUntil { viewModel.state.value.comics.size == 2 && !viewModel.state.value.loadingMore }
        val paged = viewModel.state.value
        assertEquals(2, paged.comics.size)
        assertFalse(paged.hasMore)
        assertEquals(listOf("new-x-1", "new-x-2"), paged.comics.map { it.title })
    }

    @Test
    fun hiddenOptionsAreDroppedForOtherCategories() {
        val other = CategoryComicsViewModel(environment.manager, environment.settings)
        try {
            other.load("demo", "Drama", null)
            awaitUntil { !other.state.value.loading }
            assertEquals(listOf("Order"), other.state.value.groups.map { it.label })
        } finally {
            other.viewModelScope.cancel()
        }
    }

    @Test
    fun switchingFiltersCancelsAndIgnoresTheStaleAnswer() {
        runBlocking { environment.manager.install(SLOW_CATEGORY_SCRIPT, "slowcat.js") }
        val viewModel = CategoryComicsViewModel(environment.manager, environment.settings)
        try {
            viewModel.load("slowcat", "Action", null)
            awaitUntil { viewModel.state.value.loading }
            viewModel.selectOption(0, "b")
            awaitUntil { viewModel.state.value.comics.isNotEmpty() && !viewModel.state.value.loading }
            Thread.sleep(260)
            assertEquals(listOf("b"), viewModel.state.value.comics.map { it.id })
            assertFalse(viewModel.state.value.loading)
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    private companion object {
        val SLOW_CATEGORY_SCRIPT = """
            class SlowCat extends ComicSource {
                key = 'slowcat';
                name = 'SlowCat';
                version = '1.0.0';
                categoryComics = {
                    optionList: [{label: 'Order', options: ['a-A', 'b-B']}],
                    async load(category, param, options, page) {
                        if (options[0] === 'a') {
                            await new Promise((resolve) => setTimeout(resolve, 150));
                        }
                        return {comics: [{id: options[0], title: options[0]}], maxPage: 1};
                    }
                };
            }
        """.trimIndent()

        val SCRIPT = """
            class Demo extends ComicSource {
                key = 'demo';
                name = 'Demo';
                version = '1.0.0';
                categoryComics = {
                    optionList: [
                        {label: 'Order', options: ['new-最新', 'hot-热门']},
                        {label: 'Only Action', options: ['x-X'], showWhen: ['Action']}
                    ],
                    load(category, param, options, page) {
                        return {comics: [{id: category + page, title: options.join('-') + '-' + page}], maxPage: 2};
                    }
                };
            }
        """.trimIndent()
    }
}
