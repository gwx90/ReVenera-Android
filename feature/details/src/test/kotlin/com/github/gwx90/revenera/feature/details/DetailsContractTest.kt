package com.github.gwx90.revenera.feature.details

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.jsengine.JsCallbackRef
import com.github.gwx90.revenera.core.jsengine.SourceError
import com.github.gwx90.revenera.core.jsengine.SourceRequestException
import com.github.gwx90.revenera.core.jsengine.SourceHost
import com.github.gwx90.revenera.core.model.ComicChapters
import com.github.gwx90.revenera.feature.details.data.CategoryPartType
import com.github.gwx90.revenera.feature.details.data.ComicMapping
import com.github.gwx90.revenera.feature.details.data.buildTagGroups
import com.github.gwx90.revenera.feature.details.data.call
import com.github.gwx90.revenera.feature.details.data.clickTagTarget
import com.github.gwx90.revenera.feature.details.data.categoryComics
import com.github.gwx90.revenera.feature.details.data.categoryComicsOptionGroups
import com.github.gwx90.revenera.feature.details.data.categoryData
import com.github.gwx90.revenera.feature.details.data.categoryItems
import com.github.gwx90.revenera.feature.details.data.directComicId
import com.github.gwx90.revenera.feature.details.data.exploreBlocks
import com.github.gwx90.revenera.feature.details.data.exploreEntries
import com.github.gwx90.revenera.feature.details.data.exploreNext
import com.github.gwx90.revenera.feature.details.data.explorePage
import com.github.gwx90.revenera.feature.details.data.TagJump
import com.github.gwx90.revenera.feature.details.data.loadDetails
import com.github.gwx90.revenera.feature.details.data.parsePageJump
import com.github.gwx90.revenera.feature.details.data.likeComic
import com.github.gwx90.revenera.feature.details.data.rateComic
import com.github.gwx90.revenera.feature.details.data.searchOptionGroups
import com.github.gwx90.revenera.feature.details.data.rankingPage
import com.github.gwx90.revenera.feature.details.data.searchNextPage
import com.github.gwx90.revenera.feature.details.data.searchPage
import com.github.gwx90.revenera.feature.details.data.supportsLike
import com.github.gwx90.revenera.feature.details.data.supportsRating
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DetailsContractTest {
    private lateinit var environment: DetailsTestEnvironment

    @Before
    fun setUp() {
        environment = DetailsTestEnvironment(ApplicationProvider.getApplicationContext<Context>())
    }

    @After
    fun tearDown() {
        environment.close()
    }

    @Test
    fun portableQueriesMapTheSameSourceBookAndChapterIdentifiers() = runBlocking {
        val folder = java.io.File(checkNotNull(System.getProperty("source.fixture")))
        val source = environment.manager.install(folder.resolve("source.js").readText(), "shelf.js")
        val other = environment.manager.install(folder.resolve("second.js").readText(), "other.js")
        val host: SourceHost = source
        val old = source.call("search.load", listOf("风", emptyList<String>(), 1)) { ComicMapping.page(it, source.key) }
        val book = source.searchPage("风", emptyList(), 1).comics.single()
        val rawPage = host.sourceRequest("search.load", listOf("风", emptyList<String>(), 1))
        assertEquals(book, ComicMapping.page(rawPage, host.key).comics.single())
        assertEquals(old.comics.single(), book)
        assertEquals("b2_local" to "007", book.sourceKey to book.id)
        val unrelated = other.searchPage("风", emptyList(), 1).comics.single()
        assertEquals("b2_other" to "007", unrelated.sourceKey to unrelated.id)
        val cursor = source.searchNextPage("风", emptyList(), null)
        assertEquals("卷/二", source.searchNextPage("风", emptyList(), cursor.next).comics.single().id)
        val details = source.loadDetails(book.id)
        val rawDetails = host.sourceRequest("comic.loadInfo", listOf(book.id))
        assertEquals(details, ComicMapping.details(rawDetails, host.key, book.id))
        val chapters = details.chapters as ComicChapters.Grouped
        assertEquals(listOf("上卷", "下卷"), chapters.groupNames)
        assertEquals(listOf("01", "e/2"), chapters.chapterIds)
        assertEquals(true, host.sourceRequest("account.login", listOf("fixture", "accept")))
        val ranked = source.rankingPage("day", 2, null).comics.single()
        assertEquals(details.sourceKey to details.id, ranked.sourceKey to ranked.id)
    }

    @Test fun sharedSourceKeepsLanguageSettingsAndSessionSeparate() = runBlocking {
        val folder = java.io.File(checkNotNull(System.getProperty("source.fixture")))
        environment.settings.update { it.copy(language = "en-US") }
        val source = environment.manager.install(folder.resolve("browse.js").readText(), "browse.js")
        suspend fun identity() = source.searchPage("whoami", emptyList(), 1).comics.single().title
        assertEquals("en_US/guest/false", identity())
        assertEquals("007", source.directComicId("007"))
        assertEquals("007", source.directComicId("https://books.example/007"))
        assertNull(source.directComicId("https://books.example.unrelated/007"))
        assertEquals(true, source.sourceRequest("account.login", listOf("first", "accept")))
        assertEquals("en_US/first/false", identity())
        source.saveData("settings", mapOf("wide" to true))
        assertEquals(false, source.sourceRequest("account.login", listOf("second", "reject")))
        assertEquals("en_US/first/true", identity())
        assertEquals(true, source.sourceRequest("account.login", listOf("second", "accept")))
        assertEquals("en_US/second/true", identity())
        val tags = source.loadDetails("007").tags
        val groups = buildTagGroups(tags, null) { source.translate(it, "en-US") }
        assertEquals(listOf("Genre", "Style"), groups.map { it.title })
        val ocean = groups.map { it.tags.single { row -> row.label == "Ocean" } }
        assertEquals(listOf("题材:海洋", "风格:海洋"), ocean.map { it.raw })
        val targets = ocean.map { source.clickTagTarget(it.namespace, it.value)?.kind }
        assertEquals(listOf(TagJump.Kind.SEARCH, TagJump.Kind.CATEGORY), targets)
        environment.settings.update { it.copy(language = "zh_HK") }
        assertEquals("zh_TW/second/true", identity())
        val error = runCatching {
            source.sourceRequest("search.load", listOf("expired", emptyList<String>(), 1))
        }.exceptionOrNull()
        assertEquals(SourceError.LOGIN_REQUIRED, (error as SourceRequestException).error)
        assertEquals("zh_TW/guest/true", identity())
    }

    @Test
    fun browseFixtureUsesTheSameDiscoverySearchAndReadingRoutesAsNativeClients() = runBlocking {
        val folder = java.io.File(checkNotNull(System.getProperty("source.fixture")))
        val source = environment.manager.install(folder.resolve("browse.js").readText(), "browse.js")
        val other = environment.manager.install(folder.resolve("second.js").readText(), "other.js")
        val explore = source.exploreNext(source.exploreEntries().single().index, null)
        assertEquals("2:+/风", explore.next)
        assertEquals("卷/二", source.exploreNext(0, explore.next).comics.single().id)
        val first = explore.comics.single()
        assertEquals("f5_a" to "007", first.sourceKey to first.id)
        assertEquals("风眼", first.title)
        assertEquals("另一部", other.searchPage("风", emptyList(), 1).comics.single().title)
        assertEquals("forward", source.searchOptionGroups().single().defaultValue)
        assertEquals(first, source.searchPage("风", listOf("forward"), 1).comics.single())
        assertEquals("风向", source.searchPage("风", listOf("reverse"), 1).comics.single().title)
        assertEquals(first, source.rankingPage("day", 1, null).comics.single())
        val category = source.categoryData()!!.parts.single().items.first()
        assertEquals(TagJump(TagJump.Kind.CATEGORY, "冒险", "genre"), parsePageJump(category.target, category.label))
        assertEquals(first, source.categoryComics("冒险", "genre", listOf("reverse"), 2).comics.single())
        val details = source.loadDetails(first.id)
        assertEquals(listOf("冒险", "海洋"), details.tags["题材"])
        assertEquals(TagJump(TagJump.Kind.CATEGORY, "冒险", "genre", listOf("reverse")),
            source.clickTagTarget("题材", "冒险"))
        assertEquals(TagJump(TagJump.Kind.SEARCH, "海洋"), source.clickTagTarget("题材", "海洋"))
        assertEquals("风向", details.recommend.single().title)
        val chapters = details.chapters as ComicChapters.Grouped
        assertEquals(listOf("上卷", "下卷"), chapters.groupNames)
        val chapter = chapters.chapterIds.last()
        assertEquals("e/2", chapter)
        val result = source.sourceRequest("comic.loadEp", listOf(first.id, chapter)) as Map<*, *>
        val pages = result["images"] as List<*>
        assertEquals(2, pages.size)
        val png = java.util.Base64.getDecoder().decode((pages[0] as String).substringAfter(','))
        java.util.zip.ZipFile(folder.resolve("../../reading/chapters.cbz")).use { book ->
            val original = book.getInputStream(book.getEntry("卷二/第10话/2.png")).use { it.readBytes() }
            org.junit.Assert.assertArrayEquals(original, png)
        }
    }

    @Test
    fun exploreShapesAreInvokedWithTheRightArguments() = runBlocking {
        val source = environment.manager.install(DEMO_SCRIPT, "demo.js")
        val entries = source.exploreEntries()
        assertEquals(3, entries.size)
        assertEquals("Parts", entries[0].title)

        val blocks = source.exploreBlocks(0)
        assertEquals(listOf("Popular", "New"), blocks.map { it.title })
        assertEquals("1", blocks.first().comics.single().id)

        val page = source.explorePage(1, 2)
        assertEquals(3, page.maxPage)
        assertEquals("p2x", page.comics.single().title)

        val next = source.exploreNext(2, "cursor-1")
        assertEquals("next-cursor", next.next)
        assertEquals("n1", next.comics.single().id)
    }

    @Test
    fun categoryAndCategoryComicsFollowTheDeclarations() = runBlocking {
        val source = environment.manager.install(DEMO_SCRIPT, "demo.js")
        val category = source.categoryData()!!
        assertEquals("Browse", category.title)
        assertEquals(listOf(CategoryPartType.FIXED, CategoryPartType.DYNAMIC), category.parts.map { it.type })
        assertEquals(listOf("Action", "Drama"), category.parts[0].items.map { it.label })
        val dynamic = source.categoryItems(1)
        assertEquals(listOf("tag1", "tag2"), dynamic.map { it.label })
        val dynamicJump = parsePageJump(dynamic.first().target, dynamic.first().label)
        assertEquals(TagJump(TagJump.Kind.SEARCH, "tag1", null, listOf("new")), dynamicJump)
        assertEquals(null, dynamic.last().target)

        val groups = source.categoryComicsOptionGroups()!!
        assertEquals(2, groups.size)
        assertTrue(ComicMapping.visible(groups[1], "Action"))
        assertFalse(ComicMapping.visible(groups[1], "Drama"))

        val result = source.categoryComics("Action", "p1", listOf("new", "x"), 1)
        assertEquals(2, result.maxPage)
        assertEquals("cat-Action-p1-new-x-1", result.comics.single().title)
    }

    @Test
    fun legacyCategoryProtocolKeepsParamsNamespaceAndSearchRouting() = runBlocking {
        val source = environment.manager.install(LEGACY_SCRIPT, "legacy.js")
        val parts = source.categoryData()!!.parts
        val category = parts.first { it.name == "Tags" }
        assertEquals(listOf("Action", "Comedy"), category.items.map { it.label })
        val first = parsePageJump(category.items[0].target, category.items[0].label)
        assertEquals(TagJump(TagJump.Kind.CATEGORY, "Action", "p1"), first)
        // Positional nulls are preserved instead of compacting to the previous value.
        assertEquals(TagJump(TagJump.Kind.CATEGORY, "Comedy", null), parsePageJump(category.items[1].target, ""))

        val namespace = parts.first { it.name == "Namespace" }
        assertEquals(
            TagJump(TagJump.Kind.SEARCH, "Namespace:fox"),
            parsePageJump(namespace.items.single().target, namespace.items.single().label),
        )
        val plainSearch = parts.first { it.name == "Search" }
        assertEquals(TagJump(TagJump.Kind.SEARCH, "wolf"), parsePageJump(plainSearch.items.single().target, ""))

        val grouped = parts.first { it.name == "Grouped" }
        assertEquals(TagJump(TagJump.Kind.CATEGORY, "Action", "shared"), parsePageJump(grouped.items[0].target, ""))
        assertEquals(TagJump(TagJump.Kind.CATEGORY, "Comedy", "shared"), parsePageJump(grouped.items[1].target, ""))
    }

    @Test
    fun searchLoadsPagesWithOptions() = runBlocking {
        val source = environment.manager.install(DEMO_SCRIPT, "demo.js")
        val groups = source.searchOptionGroups()
        assertEquals(1, groups.size)
        val page = source.searchPage("hello", listOf("hot"), 1)
        assertEquals(5, page.maxPage)
        assertEquals("hello-hot-1", page.comics.single().title)
    }

    @Test
    fun detailsMapFlatAndGroupedChapters() = runBlocking {
        val flat = environment.manager.install(DEMO_SCRIPT, "demo.js")
        val details = flat.loadDetails("c1")
        assertEquals("Comic c1", details.title)
        assertEquals("uploader", details.uploader)
        val chapters = details.chapters!!
        assertTrue(chapters is ComicChapters.Flat)
        assertEquals(listOf("1", "2"), chapters.chapterIds)
        assertEquals(1, details.recommend.size)

        val groupedSource = environment.manager.install(GROUPED_SCRIPT, "grouped.js")
        val grouped = groupedSource.loadDetails("g1").chapters!!
        assertTrue(grouped is ComicChapters.Grouped)
        assertEquals(listOf("A", "B"), (grouped as ComicChapters.Grouped).groupNames)
    }

    @Test
    fun likesAndRatingsUseTheSourceFunctions() = runBlocking {
        val source = environment.manager.install(DEMO_SCRIPT, "demo.js")
        assertTrue(source.supportsLike())
        assertTrue(source.supportsRating())
        assertTrue(source.likeComic("c1", true))
        assertEquals(true, environment.manager.evaluateDebugJs("lastLike"))
        for (score in listOf(1, 9, 10)) {
            assertTrue(source.rateComic("c1", score))
            assertEquals(score.toDouble(), (environment.manager.evaluateDebugJs("lastRating") as Number).toDouble(), 0.0)
        }
        for (invalid in listOf(0, 11)) {
            try {
                source.rateComic("c1", invalid)
                throw AssertionError("out-of-range rating reached source")
            } catch (_: IllegalArgumentException) {
                assertEquals(10, (environment.manager.evaluateDebugJs("lastRating") as Number).toInt())
            }
        }
    }

    @Test
    fun callReleasesNestedHandlesOfTheResult() = runBlocking {
        val source = environment.manager.install(DEMO_SCRIPT, "demo.js")
        val held = mutableListOf<JsCallbackRef>()
        source.call("comic.loadInfo", listOf("c1")) { raw ->
            held += (raw as Map<*, *>)["onProbe"] as JsCallbackRef
            Unit
        }
        assertTrue(runCatching { held.single().invoke() }.isFailure)
    }

    private companion object {
        val DEMO_SCRIPT = """
            class Demo extends ComicSource {
                key = 'demo';
                name = 'Demo';
                version = '1.0.0';
                init() { globalThis.lastLike = null; globalThis.lastRating = 0; }
                explore = [
                    {title: 'Parts', type: 'multiPartPage', load() {
                        return [{title: 'Popular', comics: [{id: '1', title: 'P1'}]},
                                {title: 'New', comics: [{id: '2', title: 'P2'}]}];
                    }},
                    {title: 'Paged', type: 'multiPageComicList', load(page) {
                        return {comics: [{id: 'p' + page, title: 'p' + page + 'x'}], maxPage: 3};
                    }},
                    {title: 'More', type: 'multiPageComicList', loadNext(next) {
                        return {comics: [{id: 'n1', title: 'n1'}], next: 'next-cursor'};
                    }}
                ];
                category = {
                    title: 'Browse',
                    parts: [
                        {name: 'Tags', type: 'fixed', categories: [{label: 'Action', target: {page: 'category', attributes: {category: 'Action'}}},
                                                                  {label: 'Drama', target: {page: 'category', attributes: {category: 'Drama'}}}]},
                        {name: 'Dynamic', type: 'dynamic', loader() {
                            return [{label: 'tag1', target: {page: 'search', attributes: {text: 'tag1', options: ['new']}}}, 'tag2'];
                        }}
                    ]
                };
                categoryComics = {
                    optionList: [
                        {label: 'Order', options: ['new-最新', 'hot-热门']},
                        {label: 'Only Action', options: ['x-X'], showWhen: ['Action']}
                    ],
                    load(category, param, options, page) {
                        return {comics: [{id: 'cat', title: 'cat-' + category + '-' + param + '-' + options.join('-') + '-' + page}], maxPage: 2};
                    }
                };
                search = {
                    optionList: [{label: 'Order', options: ['new-最新', 'hot-热门'], default: 'hot'}],
                    load(keyword, options, page) {
                        return {comics: [{id: 'k' + page, title: keyword + '-' + options.join('-') + '-' + page}], maxPage: 5};
                    }
                };
                comic = {
                    loadInfo(id) {
                        return {title: 'Comic ' + id, cover: 'https://example.org/c.jpg', uploader: 'uploader',
                                chapters: {'1': 'One', '2': 'Two'},
                                recommend: [{id: 'r1', title: 'Related'}],
                                onProbe() { return 'probe'; }};
                    },
                    likeComic(id, liked) { globalThis.lastLike = liked; },
                    starRating(id, rating) { globalThis.lastRating = rating; }
                };
            }
        """.trimIndent()

        val LEGACY_SCRIPT = """
            class Legacy extends ComicSource {
                key = 'legacy';
                name = 'Legacy';
                version = '1.0.0';
                category = {
                    title: 'Browse',
                    parts: [
                        {name: 'Tags', type: 'fixed', itemType: 'category',
                         categories: ['Action', 'Comedy'], categoryParams: ['p1', null]},
                        {name: 'Namespace', type: 'fixed', itemType: 'search_with_namespace',
                         categories: ['fox']},
                        {name: 'Search', type: 'fixed', itemType: 'search', categories: ['wolf']},
                        {name: 'Grouped', type: 'fixed', itemType: 'category',
                         categories: ['Action', 'Comedy'], groupParam: 'shared'}
                    ]
                };
            }
        """.trimIndent()

        val GROUPED_SCRIPT = """
            class Grouped extends ComicSource {
                key = 'grouped';
                name = 'Grouped';
                version = '1.0.0';
                explore = [{title: 'Single', type: 'singlePageWithMultiPart', load() {
                    return {Recent: [{id: '1', title: 'A'}]};
                }}];
                comic = { loadInfo(id) {
                    return {title: 'Grouped', cover: '', chapters: {A: {'1': 'One'}, B: {'2': 'Two'}}};
                }};
            }
        """.trimIndent()
    }
}