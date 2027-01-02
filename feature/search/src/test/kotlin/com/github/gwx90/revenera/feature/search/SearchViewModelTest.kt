package com.github.gwx90.revenera.feature.search

import android.content.Context
import com.github.gwx90.revenera.core.common.text.EhTagAssetLoader
import com.github.gwx90.revenera.core.common.text.EhTagTranslator
import com.github.gwx90.revenera.core.common.text.TagVariant
import com.github.gwx90.revenera.core.network.CloudflareChallengeHandler
import com.github.gwx90.revenera.core.network.CloudflareChallengeResult
import com.github.gwx90.revenera.core.network.CloudflareException
import com.github.gwx90.revenera.feature.search.ui.AGGREGATED
import com.github.gwx90.revenera.feature.search.ui.SearchSource
import com.github.gwx90.revenera.feature.search.ui.failedSection
import com.github.gwx90.revenera.feature.search.ui.tagMatches
import androidx.test.core.app.ApplicationProvider
import androidx.lifecycle.viewModelScope
import com.github.gwx90.revenera.core.model.LanguageFilter
import com.github.gwx90.revenera.feature.search.ui.SearchViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class SearchViewModelTest {
    private lateinit var environment: SearchTestEnvironment
    private val created = mutableListOf<SearchViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        environment = SearchTestEnvironment(ApplicationProvider.getApplicationContext<Context>())
        runBlocking {
            environment.manager.install(NHENTAI_SCRIPT, "nhentai.js")
            environment.manager.install(PAGED_SCRIPT, "paged.js")
            environment.manager.install(SLOW_SCRIPT, "slow.js")
        }
    }

    @After
    fun tearDown() {
        created.forEach { it.viewModelScope.cancel() }
        environment.close()
        Dispatchers.resetMain()
    }

    private val tags by lazy { EhTagAssetLoader(ApplicationProvider.getApplicationContext<Context>()) }
    private var verified: String? = null

    private fun newViewModel(): SearchViewModel =
        SearchViewModel(environment.manager, environment.settings, tags, CloudflareChallengeHandler {
            verified = it
            CloudflareChallengeResult()
        }, environment.implicit).also { created += it }

    private suspend fun awaitKeyword(expected: String, timeoutMs: Long = 4_000) {
        withTimeout(timeoutMs) {
            while (environment.manager.evaluateDebugJs("lastKeyword") != expected) delay(20)
        }
    }

    private fun awaitUntil(timeoutMs: Long = 4_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !condition()) Thread.sleep(20)
        assertTrue("condition not met within " + timeoutMs + "ms", condition())
    }

    @Test
    fun sourcesAndDefaultSelectionAreResolved() {
        val viewModel = newViewModel()
        viewModel.start(null, "")
        awaitUntil { viewModel.state.value.sourceKey.isNotEmpty() }
        assertEquals(listOf("nhentai", "paged", "slow"), viewModel.state.value.sources.map { it.key })
        assertEquals("nhentai", viewModel.state.value.sourceKey)
        assertEquals(listOf("hot"), viewModel.state.value.selection)
    }

    @Test
    fun languageFilterAppendsToTheKeywordOnlyForTheTwoEnglishSources() = runBlocking {
        environment.settings.update { it.copy(autoAddLanguageFilter = LanguageFilter.ENGLISH) }
        val viewModel = newViewModel()
        viewModel.start("nhentai", "")
        awaitUntil { viewModel.state.value.sourceKey == "nhentai" }
        assertEquals(1, viewModel.state.value.groups.size)
        viewModel.setQuery("tag")
        viewModel.submit()
        awaitKeyword("tag language:english")

        // A keyword that already carries the filter is left untouched.
        viewModel.setQuery("tag language:chinese")
        viewModel.submit()
        awaitKeyword("tag language:chinese")

        // Sources outside the pair keep the raw keyword.
        viewModel.start("paged", "")
        awaitUntil { viewModel.state.value.sourceKey == "paged" }
        viewModel.setQuery("tag")
        viewModel.submit()
        awaitKeyword("tag")
    }

    @Test
    fun emptyCursorStopsRequestingMore() = runBlocking {
        environment.manager.install(EMPTY_CURSOR_SCRIPT, "cursor.js")
        val viewModel = newViewModel()
        viewModel.start("cursor", "")
        awaitUntil { viewModel.state.value.sourceKey == "cursor" }
        viewModel.setQuery("tag")
        viewModel.submit()
        awaitUntil { !viewModel.state.value.loading && viewModel.state.value.submitted }
        assertFalse(viewModel.state.value.hasMore)
        assertNull(viewModel.state.value.next)
    }

    @Test
    fun aSlowResponseNeverOverwritesTheNewerSearch() = runBlocking {
        val viewModel = newViewModel()
        viewModel.start("slow", "")
        awaitUntil { viewModel.state.value.sourceKey == "slow" }
        viewModel.setQuery("slow")
        viewModel.submit()
        viewModel.setQuery("fast")
        viewModel.submit()
        awaitUntil { viewModel.state.value.results.any { it.title.startsWith("fast") } }
        Thread.sleep(200)
        assertEquals(listOf("fast-1"), viewModel.state.value.results.map { it.title })
    }

    @Test
    fun pagingStaysOnTheCommittedSearchSnapshot() = runBlocking {
        val viewModel = newViewModel()
        viewModel.start("paged", "")
        awaitUntil { viewModel.state.value.sourceKey == "paged" }
        viewModel.setQuery("alpha")
        viewModel.submit()
        awaitUntil { viewModel.state.value.results.isNotEmpty() }
        // Typing a new query without submitting must not re-target the running pagination.
        viewModel.setQuery("beta")
        viewModel.loadMore()
        awaitUntil { viewModel.state.value.page == 2 && !viewModel.state.value.loadingMore }
        awaitKeyword("alpha")
        assertEquals(listOf("alpha-1", "alpha-2"), viewModel.state.value.results.map { it.title })
    }

    @Test
    fun failedPageKeepsTheCommittedResultsAndCanBeRetried() {
        val viewModel = newViewModel()
        viewModel.start("paged", "retry")
        awaitUntil { viewModel.state.value.page == 1 }
        viewModel.loadMore()
        awaitUntil { viewModel.state.value.error != null }
        val failed = viewModel.state.value
        assertEquals(listOf("retry-1"), failed.results.map { it.title })
        assertFalse(failed.loadingMore)
        assertTrue(failed.hasMore)

        viewModel.dismissError()
        viewModel.setQuery("draft")
        viewModel.loadMore()
        awaitUntil { viewModel.state.value.page == 2 }
        assertEquals(listOf("retry-1", "retry-2"), viewModel.state.value.results.map { it.title })
        assertFalse(viewModel.state.value.hasMore)
    }

    @Test
    fun returningToThePageKeepsTheResults() = runBlocking {
        val viewModel = newViewModel()
        viewModel.start("paged", "")
        awaitUntil { viewModel.state.value.sourceKey == "paged" }
        viewModel.setQuery("alpha")
        viewModel.submit()
        awaitUntil { viewModel.state.value.results.isNotEmpty() }
        val before = viewModel.state.value.results

        // Navigating to details and back re-runs start() with the same arguments.
        viewModel.start("paged", "")
        Thread.sleep(150)
        assertEquals(before, viewModel.state.value.results)
        assertEquals(1, viewModel.state.value.page)
    }

    @Test
    fun fiftyHistoryEntriesStayReachable() = runBlocking {
        val viewModel = newViewModel()
        viewModel.start("paged", "")
        awaitUntil { viewModel.state.value.sourceKey == "paged" }
        for (index in 0 until 60) {
            environment.settings.addSearchHistory("kw" + index)
        }
        awaitUntil { viewModel.state.value.history.size == 50 }
        assertEquals(50, viewModel.state.value.history.size)
        assertEquals("kw59", viewModel.state.value.history.first())
    }

    @Test
    fun searchingAddsHistoryAndPagingStopsAtMaxPage() {
        val viewModel = newViewModel()
        viewModel.start("paged", "")
        awaitUntil { viewModel.state.value.sourceKey == "paged" }
        viewModel.setQuery("  hello  ")
        viewModel.submit()
        awaitUntil { viewModel.state.value.results.isNotEmpty() }
        assertEquals(listOf("hello-1"), viewModel.state.value.results.map { it.title })
        assertTrue(viewModel.state.value.hasMore)
        awaitUntil { viewModel.state.value.history == listOf("hello") }

        viewModel.loadMore()
        awaitUntil { viewModel.state.value.results.size == 2 && !viewModel.state.value.loadingMore }
        assertEquals(listOf("hello-1", "hello-2"), viewModel.state.value.results.map { it.title })
        assertFalse(viewModel.state.value.hasMore)
    }

    @Test
    fun loadNextSourcesPageByCursor() = runBlocking {
        environment.settings.update { it.copy(language = "zh_CN") }
        val viewModel = newViewModel()
        viewModel.start("nhentai", "")
        awaitUntil { viewModel.state.value.sourceKey == "nhentai" }
        val state = viewModel.state.value
        val source = requireNotNull(state.optionSource)
        val group = state.groups.single()
        assertEquals("排序", source.translate(group.label, state.language))
        val raw = group.options.getValue(state.selection.single())
        assertEquals("Popular", raw)
        assertEquals("热门", source.translate(raw, state.language))

        viewModel.setQuery("tag")
        viewModel.submit()
        awaitUntil { viewModel.state.value.results.isNotEmpty() }
        assertEquals(listOf("n1"), viewModel.state.value.results.map { it.id })
        assertEquals("cursor-2", viewModel.state.value.next)

        viewModel.setQuery("draft")
        viewModel.selectOption(0, "new")
        assertEquals(listOf("new"), viewModel.state.value.selection)
        viewModel.loadMore()
        awaitUntil { viewModel.state.value.results.size == 2 }
        assertEquals(listOf("n1", "n2"), viewModel.state.value.results.map { it.id })
        assertEquals("tag|hot|cursor-2", viewModel.state.value.results.last().title)
        assertFalse(viewModel.state.value.hasMore)
    }

    @Test fun nonCallableCursorFlagCannotDisplaceThePageLoader() = runBlocking {
        environment.manager.install("""
            class Pages extends ComicSource {
                key='simple'; name='Simple'; version='1.0.0';
                search={loadNext:false, load(q, filters, page) {
                    return {comics:[{id:'first',title:q+page}],maxPage:1};
                }};
            }
        """.trimIndent(), "simple.js")
        val vm = newViewModel()
        vm.start("simple", "x")
        awaitUntil { vm.state.value.results.singleOrNull()?.title == "x1" }
        assertFalse(vm.state.value.hasMore)
    }

    @Test fun missingTagSourceCannotSendItsKeywordToTheDefaultSource() = runBlocking {
        val vm = newViewModel()
        vm.start("removed", "only-here")
        awaitUntil { vm.state.value.sources.isNotEmpty() && vm.state.value.error != null }
        assertEquals("", vm.state.value.sourceKey)
        assertEquals("only-here", vm.state.value.query)
        assertFalse(vm.state.value.submitted)
        assertEquals("undefined", environment.manager.evaluateDebugJs("typeof globalThis.lastKeyword"))
        vm.selectSource("paged")
        vm.submit()
        awaitUntil { vm.state.value.results.singleOrNull()?.title == "only-here-1" }
    }

    @Test fun automaticReloginRetriesTheSameReaderWithoutLosingTheirPage() = runBlocking {
        val source = environment.manager.install("""
            class Renew extends ComicSource {
                key = 'renew'; name = 'Renew'; version = '1.0.0'
                account = {login: () => true}
                search = { loadNext(query, options, next) {
                    if (next && !this.retried) {
                        this.retried = true
                        throw new Error('Login expired')
                    }
                    return {comics: [{id: next || '007'}], next: next ? null : '008'}
                }}
            }
        """.trimIndent(), "renew.js")
        source.login("first", "accept")
        val vm = newViewModel()
        vm.start("renew", "open")
        awaitUntil { vm.state.value.hasMore }
        vm.loadMore()
        awaitUntil { vm.state.value.page == 2 || vm.state.value.error != null }
        assertNull(vm.state.value.error)
        assertEquals(listOf("007", "008"), vm.state.value.results.map { it.id })
        assertFalse(vm.state.value.hasMore)
    }

    @Test fun changedAccountCannotReceiveThePreviousAccountsCursor() = runBlocking {
        val source = environment.manager.install("""
            class Sessions extends ComicSource {
                key = 'sessions'; name = 'Sessions'; version = '1.0.0'
                account = {login: () => true}
                search = { loadNext(query, options, next) {
                    if (next) globalThis.leakedCursor = next
                    return {comics: [{id: '007'}], next: 'first-account'}
                }}
            }
        """.trimIndent(), "sessions.js")
        source.login("first", "accept")
        val vm = newViewModel()
        vm.start("sessions", "open")
        awaitUntil { vm.state.value.hasMore }
        source.login("second", "accept")
        vm.loadMore()
        awaitUntil { vm.state.value.error != null }
        assertEquals("undefined", environment.manager.evaluateDebugJs("typeof globalThis.leakedCursor"))
        assertTrue(vm.state.value.results.isEmpty())
        assertFalse(vm.state.value.hasMore)
    }

    @Test fun aSameVersionReplacementCannotReceiveTheOldCursor() = runBlocking {
        val vm = newViewModel()
        vm.start("nhentai", "before")
        awaitUntil { vm.state.value.next == "cursor-2" }
        val previous = requireNotNull(environment.manager.find("nhentai"))
        val script = NHENTAI_SCRIPT.replace("globalThis.lastKeyword = keyword;",
            "globalThis.replacementQuery = keyword;")
        environment.manager.replace(previous, script)
        vm.loadMore()
        awaitUntil { vm.state.value.error != null }
        assertEquals(1, vm.state.value.page)
        assertEquals("undefined", environment.manager.evaluateDebugJs("typeof globalThis.replacementQuery"))
        vm.selectSource("nhentai")
        vm.setQuery("after")
        vm.submit()
        awaitUntil { vm.state.value.results.singleOrNull()?.title == "after" }
    }

    @Test fun retryUsesTheCommittedCursorAndStopsOnAThreePageCycle() = runBlocking {
        environment.manager.install("""
            class Cycle extends ComicSource {
                key='cycle'; name='Cycle'; version='1.0.0';
                search={loadNext(q, filters, cursor) {
                    if (cursor==='A' && !globalThis.failOnce) {
                        globalThis.failOnce=true;
                        throw new Error('temporary');
                    }
                    return {comics:[{id:q+cursor,title:q+cursor}],next:cursor==='A'?'B':'A'};
                }};
            }
        """.trimIndent(), "cycle.js")
        val vm = newViewModel()
        vm.start("cycle", "old")
        awaitUntil { vm.state.value.page == 1 }
        vm.setQuery("draft")
        vm.loadMore()
        awaitUntil { vm.state.value.error != null && !vm.state.value.loadingMore }
        assertEquals(1, vm.state.value.page)
        assertEquals("A", vm.state.value.next)
        vm.loadMore()
        awaitUntil { vm.state.value.page == 2 }
        assertEquals("B", vm.state.value.next)
        vm.loadMore()
        awaitUntil { vm.state.value.page == 3 }
        assertEquals(listOf("oldnull", "oldA", "oldB"), vm.state.value.results.map { it.id })
        assertFalse(vm.state.value.hasMore)
        vm.submit()
        awaitUntil { vm.state.value.page == 1 && vm.state.value.results.singleOrNull()?.id == "draftnull" }
        assertEquals("A", vm.state.value.next)
    }

    @Test
    fun historyCanBeUsedDeletedAndCleared() {
        val viewModel = newViewModel()
        viewModel.start("paged", "")
        awaitUntil { viewModel.state.value.sourceKey == "paged" }
        runBlocking {
            environment.settings.addSearchHistory("alpha")
            environment.settings.addSearchHistory("beta")
        }
        awaitUntil { viewModel.state.value.history == listOf("beta", "alpha") }

        viewModel.deleteHistory("beta")
        awaitUntil { viewModel.state.value.history == listOf("alpha") }

        viewModel.useHistory("alpha")
        awaitUntil { viewModel.state.value.loading || viewModel.state.value.submitted }
        assertEquals("alpha", viewModel.state.value.query)

        viewModel.clearHistory()
        runBlocking {
            withTimeout(4_000) {
                while (viewModel.state.value.history.isNotEmpty()) delay(20)
            }
        }
        assertTrue(viewModel.state.value.history.isEmpty())
    }

    @Test fun aggregateReadsDisabledKeysAtSubmitAndRetryButSingleSourceStillWorks() = runBlocking {
        environment.manager.install("""
            class Fail extends ComicSource {
                key='failed'; name='Failed'; version='1.0.0';
                search={load(q) {
                    globalThis.failedCalls = (globalThis.failedCalls || 0) + 1;
                    throw new Error('CloudflareException: https://example.org/verify');
                }};
            }
        """.trimIndent(), "failed.js")
        environment.settings.update { it.copy(searchSources = listOf("failed", "paged", "nhentai")) }
        val vm = newViewModel()
        vm.start(AGGREGATED, "")
        awaitUntil { vm.state.value.sourceKey == AGGREGATED }
        environment.implicit.setComicSourceEnabled("nhentai", false)
        vm.useHistory("first")
        awaitUntil { vm.state.value.sections.any { it.error != null } && vm.state.value.sections.none { it.loading } }
        assertEquals(listOf("failed", "paged"), vm.state.value.sections.map { it.source.key })
        val failed = vm.state.value.sections.first()
        environment.implicit.setComicSourceEnabled("failed", false)
        vm.retry(failed)
        awaitUntil { vm.state.value.sections.map { it.source.key } == listOf("paged") }
        assertNull(verified)
        assertEquals(1, (environment.manager.evaluateDebugJs("failedCalls") as Number).toInt())
        environment.implicit.setComicSourceEnabled("paged", false)
        vm.useHistory("none")
        awaitUntil { vm.state.value.submitted && vm.state.value.sections.isEmpty() }
        vm.selectSource("paged")
        vm.useHistory("explicit")
        awaitUntil { vm.state.value.results.singleOrNull()?.title == "explicit-1" }
        assertTrue(vm.state.value.sources.any { it.key == "nhentai" })
    }

    @Test fun disablingWhileRetryWaitsForVerificationPreventsTheSecondRequest() = runBlocking {
        environment.manager.install("""
            class Challenged extends ComicSource {
                key='check'; name='Check'; version='1.0.0';
                search={load() {
                    globalThis.checkCalls = (globalThis.checkCalls || 0) + 1;
                    throw new Error('CloudflareException: https://example.org/verify');
                }};
            }
        """.trimIndent(), "check.js")
        environment.settings.update { it.copy(searchSources = listOf("check")) }
        val verifying = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val vm = SearchViewModel(environment.manager, environment.settings, tags, CloudflareChallengeHandler {
            verifying.complete(Unit)
            release.await()
            CloudflareChallengeResult()
        }, environment.implicit).also { created += it }
        vm.start(AGGREGATED, "retry")
        awaitUntil { vm.state.value.sections.singleOrNull()?.challenge != null }
        vm.retry(vm.state.value.sections.single())
        withTimeout(4_000) { verifying.await() }
        environment.implicit.setComicSourceEnabled("check", false)
        release.complete(Unit)
        awaitUntil { vm.state.value.sections.isEmpty() }
        assertEquals(1, (environment.manager.evaluateDebugJs("checkCalls") as Number).toInt())
    }

    @Test fun disabledMatchersAreExcludedFromCrossSourceLinksAndTagSuggestions() = runBlocking {
        environment.manager.install(PAGED_SCRIPT.replace("paged", "tags")
            .replace("search = {", "comic = {idMatch:'^book[0-9]+$'}; search = {enableTagsSuggestions:true,"),
            "tags.js")
        val vm = newViewModel()
        vm.start(AGGREGATED, "")
        awaitUntil { vm.state.value.sourceKey == AGGREGATED }
        vm.setQuery("book1")
        awaitUntil { vm.state.value.direct.singleOrNull()?.id == "book1" }
        environment.implicit.setComicSourceEnabled("tags", false)
        vm.setQuery("book2")
        delay(350)
        assertTrue(vm.state.value.direct.isEmpty())
        vm.setQuery("female:big")
        delay(350)
        assertTrue(vm.state.value.suggestions.isEmpty())
        assertNull(tags.peek(TagVariant.SIMPLIFIED))
        vm.selectSource("tags")
        awaitUntil(10000) { vm.state.value.suggestions.isNotEmpty() }
        vm.selectSource("paged")
        vm.setQuery("book3")
        delay(350)
        assertTrue(vm.state.value.direct.isEmpty())
        environment.implicit.setComicSourceEnabled("tags", true)
        vm.setQuery("book4")
        awaitUntil { vm.state.value.direct.singleOrNull()?.id == "book4" }
    }

    @Test fun submittingALinkNeverSharesItWithKeywordSearchOrSearchHistory() = runBlocking {
        environment.manager.install("""
            class RootLink extends ComicSource {
                key = 'root'; name = 'Root'; version = '1.0.0'
                link = {domains: ['books.example'], linkToId(url) {
                    return this.domains[0] === 'books.example' ? '007' : null
                }}
            }
        """.trimIndent(), "root.js")
        val vm = newViewModel()
        vm.start(AGGREGATED, "https://books.example/007")
        awaitUntil { vm.state.value.direct.singleOrNull()?.id == "007" }
        assertTrue(vm.state.value.history.isEmpty())
        assertTrue(vm.state.value.sections.isEmpty())
        vm.setQuery("https://reader@books.example/007")
        vm.submit()
        awaitUntil { vm.state.value.error != null }
        assertTrue(vm.state.value.direct.isEmpty())
        assertTrue(vm.state.value.sections.isEmpty())
        assertEquals("undefined", environment.manager.evaluateDebugJs("typeof globalThis.lastKeyword"))
    }

    @Test fun filteredPageDoesNotDisableNextPageOrLeakItsResultsIntoAggregate() = runBlocking {
        environment.settings.update { it.copy(blockedWords = listOf("HIDE-1")) }
        val vm = newViewModel()
        vm.start("paged", "hide")
        awaitUntil { vm.state.value.page == 1 }
        assertTrue(vm.state.value.results.isEmpty())
        assertTrue(vm.state.value.hasMore)
        vm.loadMore()
        awaitUntil { vm.state.value.page == 2 }
        assertEquals(listOf("hide-2"), vm.state.value.results.map { it.title })
        vm.selectSource(AGGREGATED)
        vm.submit()
        awaitUntil { vm.state.value.sections.any { it.source.key == "paged" && !it.loading } }
        assertTrue(vm.state.value.sections.single { it.source.key == "paged" }.comics.isEmpty())
    }

    @Test fun translatedTagBlocksTheSameBookWithoutRewritingSourceKeywords() = runBlocking {
        environment.manager.install("""
            class Labels extends ComicSource {
                key = 'labels'; name = 'Labels'; version = '1.0.0';
                translation = {en: {'海洋': 'Ocean'}};
                search = {load: q => ({comics: [
                    {id:'1', title:'Sea', tags:['海洋']}, {id:'2', title:q, tags:['山']}
                ], maxPage:1})};
            }
        """.trimIndent(), "labels.js")
        environment.settings.update { it.copy(language = "en", blockedWords = listOf("OCEAN")) }
        val vm = newViewModel()
        vm.start("labels", "海洋")
        awaitUntil { vm.state.value.page == 1 }
        assertEquals(listOf("海洋"), vm.state.value.results.map { it.title })
    }

    @Test fun linksAndIdsAreResolvedOnlyByMatchingSources() = runBlocking {
        environment.manager.install("""
            class Links extends ComicSource {
                key = 'links'; name = 'Links'; version = '1.0.0';
                comic = { idMatch: '^book[0-9]+$', link: {
                    domains: ['example.org'], linkToId(url) { return url.split('/').pop(); }
                }};
            }
        """.trimIndent(), "links.js")
        val vm = newViewModel()
        vm.start("paged", "")
        awaitUntil { vm.state.value.sourceKey == "paged" }
        vm.setQuery("https://example.org/17")
        awaitUntil { vm.state.value.direct.singleOrNull()?.id == "17" }
        assertEquals("links", vm.state.value.direct.single().source.key)
        vm.setQuery("book42")
        awaitUntil { vm.state.value.direct.singleOrNull()?.id == "book42" }
        vm.setQuery("https://example.org.invalid/17")
        delay(300)
        assertTrue(vm.state.value.direct.isEmpty())
        assertNull(tags.peek(TagVariant.SIMPLIFIED))
    }

    @Test fun scriptSuggestionsAreScopedToAnIndividualSourceAndOrdinaryKeywords() = runBlocking {
        environment.manager.install("""
            class Hints extends ComicSource {
                key = 'hints'; name = 'Hints'; version = '1.0.0'
                idMatch = '^007$'
                search = {
                    load() { return { comics: [] } },
                    suggest(text) { globalThis.lastHint = text; return ['海洋', '', '海洋'] },
                    onTagSuggestionSelected() { return 'wrong' }
                }
            }
        """.trimIndent(), "hints.js")
        val vm = newViewModel()
        vm.start("hints", "")
        awaitUntil { vm.state.value.sourceKey == "hints" }
        vm.setQuery("海")
        awaitUntil { vm.state.value.suggestions.singleOrNull()?.raw == "海洋" }
        vm.useTag(vm.state.value.suggestions.single())
        awaitUntil { vm.state.value.query == "海洋 " }
        vm.setQuery("007")
        awaitUntil { vm.state.value.direct.singleOrNull()?.id == "007" }
        vm.setQuery("https://unrelated.example/private")
        vm.submit()
        awaitUntil { vm.state.value.error != null }
        vm.selectSource(AGGREGATED)
        vm.setQuery("aggregate")
        delay(350)
        environment.settings.update { it.copy(privateReading = true) }
        vm.selectSource("hints")
        vm.setQuery("private reading")
        delay(350)
        assertEquals("海", environment.manager.evaluateDebugJs("globalThis.lastHint"))
        assertTrue(vm.state.value.suggestions.isEmpty())
    }

    @Test fun suggestionsAreLazyBilingualAndSearchSpecific() = runBlocking {
        environment.manager.install(PAGED_SCRIPT.replace("paged", "tags")
            .replace("search = {", "search = {enableTagsSuggestions:true,"), "tags.js")
        val vm = newViewModel()
        vm.start("tags", "")
        awaitUntil { vm.state.value.sourceKey == "tags" }
        assertNull(tags.peek(TagVariant.SIMPLIFIED))
        vm.setQuery("female:big")
        awaitUntil(10000) { vm.state.value.suggestions.isNotEmpty() }
        assertTrue(vm.state.value.suggestions.all { it.namespace == "female" })
        val expected = listOf("male","female","mixed","other","language","group","artist","cosplayer","character","parody")
        val index = EhTagTranslator.fromJson((expected + "reclass").joinToString(",", "{", "}") {
            """ "$it":{"blue sky":"蓝天"} """
        })
        assertEquals(expected.toSet(), index.tagMatches("blu").map { it.namespace }.toSet())
        assertEquals("artist:blue sky", index.tagMatches("artist:天").single().raw)
    }

    @Test fun shortPrefixesAndSubstringResultsHaveSeparateLimits() {
        fun table(prefix: String) = EhTagTranslator.fromJson(
            (1..220).joinToString(",", """{"artist":{""", "}}") { """ "$prefix$it":"作者$it" """ },
        )
        assertEquals(100, table("blue").tagMatches("blue").size)
        assertEquals(200, table("sky blue").tagMatches("blue").size)
    }

    @Test
    fun aggregateSeparatesNativeChallengeFromOrdinaryErrors() {
        val source = SearchSource("test", "Test")
        val url = "https://example.org/verify?a=1&b=2"
        val challenge = source.failedSection(CloudflareException(url))
        assertEquals("需要 Cloudflare 验证", challenge.error)
        assertEquals(url, challenge.challenge)
        val failure = source.failedSection(IllegalStateException("offline"))
        assertEquals("offline", failure.error)
        assertNull(failure.challenge)
    }

    @Test fun aggregateStreamsLimitsIsolatesAndRetriesOneSource() = runBlocking {
        val keys = (1..6).map { "agg$it" }
        keys.forEach { key ->
            environment.manager.install("""
                class Aggregate extends ComicSource {
                    key = '$key'; name = '$key'; version = '1.0.0';
                    search = { async load(q) {
                        globalThis.calls = (globalThis.calls || 0) + 1;
                        globalThis.n = (globalThis.n || 0) + 1;
                        globalThis.peak = Math.max(globalThis.peak || 0, n);
                        await new Promise(r => setTimeout(r, 60));
                        globalThis.n--;
                        if ('$key' === 'agg1' && !globalThis.tried) {
                            globalThis.tried = true;
                            throw new Error('CloudflareException: https://example.org/verify');
                        }
                        return {comics:Array.from({length:24}, (_,i)=>({id:String(i),title:q}))};
                    }};
                }
            """.trimIndent(), "$key.js")
        }
        environment.settings.update { it.copy(searchSources = keys) }
        val vm = newViewModel()
        vm.start(AGGREGATED, "first")
        awaitUntil { vm.state.value.sections.size == 6 && vm.state.value.sections.none { it.loading } }
        val rows = vm.state.value.sections
        assertTrue((environment.manager.evaluateDebugJs("peak") as Number).toInt() in 1..4)
        assertEquals("需要 Cloudflare 验证", rows.first().error)
        assertEquals("https://example.org/verify", rows.first().challenge)
        assertTrue(rows.drop(1).all { it.comics.size == 20 })
        vm.retry(rows.first())
        awaitUntil { vm.state.value.sections.first().comics.size == 20 }
        assertEquals("https://example.org/verify", verified)
        assertNull(vm.state.value.sections.first().challenge)
        assertNull(vm.state.value.sections.first().error)
        assertEquals(7, (environment.manager.evaluateDebugJs("calls") as Number).toInt())
        vm.setQuery("obsolete")
        vm.submit()
        vm.selectSource("paged")
        vm.setQuery("new")
        vm.submit()
        awaitUntil { vm.state.value.results.firstOrNull()?.title == "new-1" }
        delay(250)
        assertTrue(vm.state.value.sections.isEmpty())
    }

    private companion object {
        val EMPTY_CURSOR_SCRIPT = """
            class Cursor extends ComicSource {
                key = 'cursor';
                name = 'Cursor';
                version = '1.0.0';
                search = {
                    loadNext(keyword, options, next) {
                        globalThis.lastKeyword = keyword;
                        return {comics: [{id: 'c1', title: 'c1'}], next: ''};
                    }
                };
            }
        """.trimIndent()

        val SLOW_SCRIPT = """
            class Slow extends ComicSource {
                key = 'slow';
                name = 'Slow';
                version = '1.0.0';
                search = {
                    async load(keyword, options, page) {
                        globalThis.lastKeyword = keyword;
                        if (keyword === 'slow') {
                            await new Promise((resolve) => setTimeout(resolve, 120));
                        }
                        return {comics: [{id: keyword, title: keyword + '-' + page}]};
                    }
                };
            }
        """.trimIndent()

        val NHENTAI_SCRIPT = """
            class Nhentai extends ComicSource {
                key = 'nhentai';
                name = 'Nhentai';
                version = '1.0.0';
                translation = {zh_CN: {Order: '排序', Popular: '热门', New: '最新'}};
                search = {
                    optionList: [{label: 'Order', options: ['new-New', 'hot-Popular'], default: 'hot'}],
                    loadNext(keyword, options, next) {
                        globalThis.lastKeyword = keyword;
                        if (next === null) {
                            return {comics: [{id: 'n1', title: keyword}], next: 'cursor-2'};
                        }
                        return {comics: [{id: 'n2', title: [keyword, options[0], next].join('|')}], next: null};
                    }
                };
            }
        """.trimIndent()

        val PAGED_SCRIPT = """
            class Paged extends ComicSource {
                key = 'paged';
                name = 'Paged';
                version = '1.0.0';
                search = {
                    load(keyword, options, page) {
                        globalThis.lastKeyword = keyword;
                        if (keyword === 'retry' && page === 2 && !globalThis.retried) {
                            globalThis.retried = true;
                            throw new Error('offline');
                        }
                        return {comics: [{id: 'p' + page, title: keyword + '-' + page}], maxPage: 2};
                    }
                };
            }
        """.trimIndent()
    }
}
