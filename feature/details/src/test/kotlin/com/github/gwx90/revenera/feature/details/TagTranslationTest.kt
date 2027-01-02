package com.github.gwx90.revenera.feature.details

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.lifecycle.viewModelScope
import com.github.gwx90.revenera.core.common.text.EhTagAssetLoader
import com.github.gwx90.revenera.core.common.text.TagVariant
import com.github.gwx90.revenera.feature.details.data.TagJump
import com.github.gwx90.revenera.feature.details.data.chapterItems
import com.github.gwx90.revenera.feature.details.data.buildTagGroups
import com.github.gwx90.revenera.feature.details.data.tagVariantFor
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.core.model.ReaderRules
import com.github.gwx90.revenera.feature.details.ui.ComicDetailsViewModel
import com.github.gwx90.revenera.feature.details.ui.ReadingPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Real EhTag assets through the shipping loader. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TagTranslationTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun simplifiedTableTranslatesCategoriesAndTags() {
        val translator = EhTagAssetLoader(context).get(TagVariant.SIMPLIFIED)
        assertEquals("女性", translator.translateCategory("female"))
        assertEquals("南非语", translator.translationTagWithNamespace("afrikaans", "language"))
        assertNotEquals("female:anal", translator.translateTag("female:anal"))
        val groups = buildTagGroups(
            linkedMapOf("female" to listOf("anal"), "language" to listOf("afrikaans")),
            translator,
        )
        assertEquals(listOf("女性", "语言"), groups.map { it.title })
        assertEquals("南非语", groups[1].tags.single().label)
        assertEquals("language:afrikaans", groups[1].tags.single().raw)
        assertNotEquals("afrikaans", groups[1].tags.single().label)
    }

    @Test
    fun traditionalTableIsSelectedForTraditionalLocales() {
        assertEquals(TagVariant.TRADITIONAL, tagVariantFor("zh-TW"))
        val traditional = EhTagAssetLoader(context).get(TagVariant.TRADITIONAL)
        assertTrue(traditional.translateCategory("female").isNotBlank())
        assertEquals("女性", traditional.translateCategory("female"))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DetailsViewModelTest {
    private lateinit var environment: DetailsTestEnvironment
    private val created = mutableListOf<ComicDetailsViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        environment = DetailsTestEnvironment(ApplicationProvider.getApplicationContext<Context>())
    }

    @After
    fun tearDown() {
        created.forEach { it.viewModelScope.cancel() }
        environment.close()
        Dispatchers.resetMain()
    }

    private fun newViewModel(): ComicDetailsViewModel = ComicDetailsViewModel(
        environment.manager,
        environment.history,
        environment.favorites,
        environment.settings,
        EhTagAssetLoader(ApplicationProvider.getApplicationContext()),
        environment.local,
        dagger.Lazy { error("No cover requested") },
    ).also { created += it }

    private fun awaitUntil(timeoutMs: Long = 4_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !condition()) Thread.sleep(20)
        assertTrue("condition not met within " + timeoutMs + "ms", condition())
    }

    @Test
    fun detailsCanResumeAnOlderVolumeAndPrivateBrowsingLeavesTheBookUntouched() = runBlocking {
        environment.manager.install(GROUPED_SCRIPT, "grouped.js")
        val first = HistoryRecord("g1", "Book", "", 10L, "grouped", eid = "2", ep = 2, page = 6,
            chapterGroup = 1, groupName = "A")
        environment.history.recordVisit(first)
        val last = first.copy(eid = "3", ep = 1, page = 4, groupName = "B", updatedAtEpochMs = 20L)
        environment.history.recordVisit(last)
        environment.settings.update { it.copy(privateReading = true) }
        val vm = newViewModel()
        vm.load("grouped", "g1")
        awaitUntil { vm.state.value.historyReady }
        val state = vm.state.value
        assertEquals(ReadingPoint(1, 4, 2), state.readingPoint)
        assertEquals(1, state.selectedGroup)
        val directory = checkNotNull(state.details?.chapters)
        val opened = kotlinx.coroutines.CompletableDeferred<ReadingPoint>()
        vm.openChapter(chapterItems(directory, 0).last()) { _, point, _ -> opened.complete(point) }
        assertEquals(ReadingPoint(2, 6, 1), kotlinx.coroutines.withTimeout(5_000) { opened.await() })
        assertEquals(last, environment.history.find("g1", "grouped"))
        vm.load("grouped", "fresh")
        awaitUntil { vm.state.value.details?.id == "fresh" && vm.state.value.historyReady }
        assertEquals(null, environment.history.find("fresh", "grouped"))
    }

    @Test
    fun privateManualSelectionUsesOlderDigestsWithoutResolvingThemToDisk() = runBlocking {
        environment.manager.install(GROUPED_SCRIPT, "grouped.js")
        val book = ReaderRules.identity("grouped", "g1")
        val first = ReaderRules.identity("A", "2")
        val last = ReaderRules.identity("B", "3")
        val pending = """[
            {"book":"$book","chapter":"$last","page":4,"total":6,"importedAt":2},
            {"book":"$book","chapter":"$first","page":6,"total":6,"importedAt":1}
        ]"""
        environment.settings.applyPortable(pending) { it.copy(privateReading = true) }
        val vm = newViewModel()
        vm.load("grouped", "g1")
        awaitUntil { vm.state.value.historyReady }
        val state = vm.state.value
        assertTrue(!state.missingProgress)
        assertEquals(ReadingPoint(1, 4, 2), state.readingPoint)
        val directory = checkNotNull(state.details?.chapters)
        val opened = kotlinx.coroutines.CompletableDeferred<ReadingPoint>()
        vm.openChapter(chapterItems(directory, 0).last()) { _, point, _ -> opened.complete(point) }
        assertEquals(ReadingPoint(2, 6, 1), kotlinx.coroutines.withTimeout(5_000) { opened.await() })
        assertEquals(null, environment.history.find("g1", "grouped"))
        assertEquals(pending, environment.settings.pendingBookmarks())
    }

    @Test
    fun chineseReadersOfATranslatingSourceSeeTranslatedTags() = runBlocking {
        environment.settings.update { it.copy(language = "zh-CN") }
        environment.manager.install(TRANSLATING_SCRIPT, "demo.js")
        val viewModel = newViewModel()
        viewModel.load("demo", "c1")
        awaitUntil { viewModel.state.value.details != null }

        val groups = viewModel.state.value.tagGroups
        assertEquals(listOf("女性", "语言"), groups.map { it.title })
        assertEquals("南非语", groups[1].tags.single().label)
        assertEquals("language:afrikaans", groups[1].tags.single().raw)
    }

    @Test
    fun translationStaysOffWithoutChineseOrTheSourceFlag() = runBlocking {
        environment.settings.update { it.copy(language = "en") }
        environment.manager.install(TRANSLATING_SCRIPT, "demo.js")
        val english = newViewModel()
        english.load("demo", "c1")
        awaitUntil { english.state.value.details != null }
        assertEquals(listOf("female", "language"), english.state.value.tagGroups.map { it.title })
        assertEquals("afrikaans", english.state.value.tagGroups[1].tags.single().label)

        // The source flag alone is enough to keep the raw text when the flag is absent.
        environment.manager.install(PLAIN_SCRIPT, "plain.js")
        val plain = newViewModel()
        plain.load("plain", "p1")
        awaitUntil { plain.state.value.details != null }
        assertEquals(listOf("female"), plain.state.value.tagGroups.map { it.title })
        assertEquals("anal", plain.state.value.tagGroups.single().tags.single().label)
    }

    @Test
    fun freshReadingPointStartsAtGroupOneOnlyForGrouped() = runBlocking {
        environment.settings.update { it.copy(language = "en") }
        environment.manager.install(GROUPED_SCRIPT, "grouped.js")
        val grouped = newViewModel()
        grouped.load("grouped", "g1")
        awaitUntil { grouped.state.value.details != null }
        assertEquals(ReadingPoint(1, 1, 1), grouped.state.value.readingPoint)

        environment.manager.install(FLAT_SCRIPT, "flat.js")
        val flat = newViewModel()
        flat.load("flat", "f1")
        awaitUntil { flat.state.value.details != null }
        assertEquals(ReadingPoint(1, 1, null), flat.state.value.readingPoint)
    }

    @Test
    fun readingPointFollowsTheStoredGroupedPosition() = runBlocking {
        environment.settings.update { it.copy(language = "en") }
        environment.history.recordVisit(
            HistoryRecord(
                comicId = "g1",
                title = "Grouped",
                cover = "",
                updatedAtEpochMs = 1L,
                sourceKey = "grouped",
                ep = 2,
                page = 5,
                chapterGroup = 2,
                readEpisodes = setOf("2-1", "2-2"),
            ),
        )
        environment.manager.install(GROUPED_SCRIPT, "grouped.js")
        val viewModel = newViewModel()
        viewModel.load("grouped", "g1")
        awaitUntil { viewModel.state.value.readingPoint == ReadingPoint(2, 5, 2) }
        assertEquals(ReadingPoint(2, 5, 2), viewModel.state.value.readingPoint)
        assertEquals(setOf("2-1", "2-2"), viewModel.state.value.history?.readEpisodes)
    }

    @Test
    fun continueWaitsForTheHistorySnapshot() = runBlocking {
        environment.settings.update { it.copy(language = "en") }
        environment.history.recordVisit(
            HistoryRecord(
                comicId = "c1",
                title = "Old",
                cover = "",
                updatedAtEpochMs = 1L,
                sourceKey = "demo",
                ep = 4,
                page = 6,
                chapterGroup = 2,
                readEpisodes = setOf("2-4"),
                maxPage = 30,
            ),
        )
        environment.manager.install(TRANSLATING_SCRIPT, "demo.js")

        val withProgress = newViewModel()
        withProgress.load("demo", "c1")
        awaitUntil { withProgress.state.value.historyReady }
        assertEquals(ReadingPoint(4, 6, 2), withProgress.state.value.readingPoint)

        // The metadata visit creates the row, and readiness still comes from the flow.
        val fresh = newViewModel()
        fresh.load("demo", "fresh")
        awaitUntil { fresh.state.value.historyReady }
        assertEquals(1, fresh.state.value.history?.ep)
        assertEquals(ReadingPoint(1, 1, null), fresh.state.value.readingPoint)
    }

    @Test
    fun openingDetailsKeepsProgressAndObservesItsOwnRow() = runBlocking {
        environment.settings.update { it.copy(language = "en") }
        environment.history.recordVisit(
            HistoryRecord(
                comicId = "c1",
                title = "Old title",
                cover = "old-cover",
                updatedAtEpochMs = 1L,
                sourceKey = "demo",
                subtitle = "old subtitle",
                ep = 3,
                page = 7,
                chapterGroup = 2,
                readEpisodes = setOf("2-1", "2-2"),
                maxPage = 20,
            ),
        )
        environment.manager.install(TRANSLATING_SCRIPT, "demo.js")
        val viewModel = newViewModel()
        viewModel.load("demo", "c1")
        awaitUntil { viewModel.state.value.details != null && viewModel.state.value.history != null }

        val record = environment.history.find("c1", "demo")!!
        assertEquals(3, record.ep)
        assertEquals(7, record.page)
        assertEquals(2, record.chapterGroup)
        assertEquals(setOf("2-1", "2-2"), record.readEpisodes)
        assertEquals(20, record.maxPage)
        // Metadata is refreshed, the reading position never is.
        assertEquals("Comic", record.title)
        assertEquals("", record.cover)

        // observeOne: another comic's progress must not rebuild this page's state.
        val before = viewModel.state.value.history
        environment.history.updateProgress("other", "demo", 9, 9, null, emptySet(), 999L)
        Thread.sleep(120)
        assertEquals(before, viewModel.state.value.history)
        assertEquals(3, viewModel.state.value.history?.ep)
    }

    @Test fun switchingSourcesWithTheSameBookIdCancelsOldActions() = runBlocking {
        environment.manager.install("""
            class OldBook extends ComicSource {
                key = 'oldbook'; name = 'Old book'; version = '1.0.0';
                comic = {
                    loadInfo(id) { return {title:'Old',cover:''}; },
                    async onClickTag() {
                        await new Promise(resolve => setTimeout(resolve, 200));
                        return {page:'search',attributes:{text:'stale'}};
                    },
                    async loadComments() {
                        await new Promise(resolve => setTimeout(resolve, 200));
                        return {comments:[{userName:'Old',content:'stale'}]};
                    }
                };
            }
        """.trimIndent(), "oldbook.js")
        environment.manager.install(PLAIN_SCRIPT, "plain.js")
        val vm = newViewModel()
        vm.load("oldbook", "same")
        awaitUntil { vm.state.value.interactions != null }
        val previous = vm.state.value.interactions!!
        previous.loadComments()
        vm.openTag("artist", "old")
        vm.load("plain", "same")
        awaitUntil { vm.state.value.details?.sourceKey == "plain" }
        Thread.sleep(320)
        assertEquals(null, vm.state.value.tagJump)
        assertTrue(previous.thread.value.rows.isEmpty())
        assertTrue(vm.state.value.interactions!!.thread.value.rows.isEmpty())
    }

    @Test
    fun onClickTagRoutesCategoryAndSearch() = runBlocking {
        environment.settings.update { it.copy(language = "en") }
        environment.manager.install(TRANSLATING_SCRIPT, "demo.js")
        val viewModel = newViewModel()
        viewModel.load("demo", "c1")
        awaitUntil { viewModel.state.value.details != null }

        viewModel.openTag("female", "anal")
        awaitUntil { viewModel.state.value.tagJump != null }
        assertEquals(TagJump(TagJump.Kind.CATEGORY, "Action", "p1"), viewModel.state.value.tagJump)
        viewModel.consumeTagJump()
        assertEquals(null, viewModel.state.value.tagJump)
    }

    @Test
    fun withoutTheHandlerTagsFallBackToSearch() = runBlocking {
        environment.settings.update { it.copy(language = "en") }
        environment.manager.install(PLAIN_SCRIPT, "plain.js")
        val viewModel = newViewModel()
        viewModel.load("plain", "p1")
        awaitUntil { viewModel.state.value.details != null }

        viewModel.openTag("female", "anal")
        awaitUntil { viewModel.state.value.tagJump != null }
        assertEquals(TagJump(TagJump.Kind.SEARCH, "female:anal"), viewModel.state.value.tagJump)
    }

    @Test fun localizedHeadingsKeepValuesAndSourceArgumentsWhenTagTranslationIsDisabled() = runBlocking {
        environment.settings.update { it.copy(language = "zh-Hant-TW") }
        environment.manager.install("""
            class Titles extends ComicSource {
                key = 'titles'; name = 'Titles'; version = '1.0.0';
                translation = {zh_TW:{Custom:'自訂'}};
                comic = {
                    loadInfo() { return {title:'Test',cover:'',tags:{Custom:['raw'],Languages:['afrikaans']}}; },
                    onClickTag(ns, tag) { return {action:'search',keyword:ns+':'+tag}; }
                };
            }
        """.trimIndent(), "titles.js")
        val vm = newViewModel()
        vm.load("titles", "sample")
        awaitUntil { vm.state.value.details != null }
        val groups = vm.state.value.tagGroups
        assertEquals(listOf("自訂", "語言"), groups.map { it.title })
        val tag = groups.last().tags.single()
        assertEquals("afrikaans", tag.label)
        vm.openTag(tag.namespace, tag.value)
        awaitUntil { vm.state.value.tagJump != null }
        assertEquals("Languages:afrikaans", vm.state.value.tagJump?.keyword)
    }

    @Test fun alreadyLikedResponsesReconcileWithoutCountingAgainOrFakingAnUnlike() = runBlocking {
        environment.manager.install(REACTIONS_SCRIPT, "react.js")
        val vm = newViewModel()
        val messages = listOf("已经评价", "已經評價", "已经点过赞", "已經按讚", "已点赞", "已點讚", "Already LIKED", "ALREADY rated")
        for (text in messages) {
            val id = "duplicate:$text"
            vm.load("react", id)
            awaitUntil { vm.state.value.details?.id == id }
            vm.toggleLike()
            vm.toggleLike()
            awaitUntil { !vm.state.value.busy }
            assertEquals(text, "已点赞过该作品", vm.state.value.message)
            assertEquals(1, vm.state.value.likeSyncVersion)
            assertTrue(vm.state.value.liked)
            assertEquals(7, vm.state.value.likesCount)
            vm.consumeMessage()
            vm.toggleLike()
            awaitUntil { !vm.state.value.busy }
            assertEquals(text, "当前漫画源不支持取消点赞", vm.state.value.message)
            assertEquals(1, vm.state.value.likeSyncVersion)
            assertTrue(vm.state.value.liked)
            assertEquals(7, vm.state.value.likesCount)
            assertEquals("true,false", environment.manager.evaluateDebugJs("events.join(',')"))
        }
    }

    @Test fun successfulLikeOnOneWaySourceStaysCountedOnceAndOldErrorsCannotFollowTheBook() = runBlocking {
        environment.manager.install(REACTIONS_SCRIPT, "react.js")
        val vm = newViewModel()
        vm.load("react", "oneWay")
        awaitUntil { vm.state.value.likeEnabled }
        vm.toggleLike()
        awaitUntil { !vm.state.value.busy }
        assertEquals(8, vm.state.value.likesCount)
        vm.toggleLike()
        awaitUntil { !vm.state.value.busy }
        assertTrue(vm.state.value.liked)
        assertEquals(8, vm.state.value.likesCount)
        assertEquals(0, vm.state.value.likeSyncVersion)
        assertEquals("当前漫画源不支持取消点赞", vm.state.value.message)
        vm.load("react", "duplicate:already liked")
        awaitUntil { vm.state.value.likeEnabled }
        vm.toggleLike()
        assertTrue(vm.state.value.busy)
        vm.load("react", "other")
        awaitUntil { vm.state.value.details?.id == "other" }
        vm.toggleLike()
        awaitUntil { !vm.state.value.busy }
        assertEquals(8, vm.state.value.likesCount)
        assertEquals(0, vm.state.value.likeSyncVersion)
        assertEquals(null, vm.state.value.message)
    }

    @Test fun favoriteReadinessIncludesTheFirstRoomSnapshotEvenWhenEmpty() = runBlocking {
        environment.manager.install(PLAIN_SCRIPT, "plain.js")
        environment.favorites.addToFolder("常用", Comic("saved", "Test", "plain"))
        val vm = newViewModel()
        assertEquals(false, vm.state.value.favoritesReady)
        vm.load("plain", "saved")
        awaitUntil { vm.state.value.favoritesReady }
        assertEquals(setOf("常用"), vm.state.value.favoriteFolders)
        vm.load("plain", "empty")
        awaitUntil { vm.state.value.details?.id == "empty" && vm.state.value.favoritesReady }
        assertTrue(vm.state.value.favoriteFolders.isEmpty())
        vm.toggleFolder("常用")
        awaitUntil { vm.state.value.isFavorite }
        assertTrue(vm.state.value.favoritesReady)
    }

    @Test fun otherLikeErrorsAndDuplicateRatingsDoNotReconcileLikes() = runBlocking {
        environment.manager.install(REACTIONS_SCRIPT, "react.js")
        val vm = newViewModel()
        vm.load("react", "failure")
        awaitUntil { vm.state.value.likeEnabled }
        vm.toggleLike()
        awaitUntil { !vm.state.value.busy }
        assertTrue(vm.state.value.message.orEmpty().contains("请先登录"))
        vm.rate(9)
        awaitUntil { !vm.state.value.busy }
        assertTrue(vm.state.value.message.orEmpty().contains("已经评价"))
        assertEquals(false, vm.state.value.liked)
        assertEquals(7, vm.state.value.likesCount)
        assertEquals(2.5, vm.state.value.stars, 0.0)
    }

    @Test fun rejectedReactionsDoNotUpdateCountsOrStars() = runBlocking {
        environment.manager.install(REACTIONS_SCRIPT, "react.js")
        val vm = newViewModel()
        vm.load("react", "reject")
        awaitUntil { vm.state.value.likeEnabled }
        vm.toggleLike()
        awaitUntil { !vm.state.value.busy }
        assertEquals(false, vm.state.value.liked)
        assertEquals(7, vm.state.value.likesCount)
        assertEquals("点赞失败", vm.state.value.message)
        vm.rate(9)
        awaitUntil { !vm.state.value.busy }
        assertEquals(2.5, vm.state.value.stars, 0.0)
        assertEquals("评分失败", vm.state.value.message)
    }

    @Test fun reactionsSendTargetAndIntegerOnceAndNeverPublishToAnotherBook() = runBlocking {
        environment.manager.install(REACTIONS_SCRIPT, "react.js")
        val vm = newViewModel()
        vm.load("react", "first")
        awaitUntil { vm.state.value.likeEnabled }
        vm.toggleLike()
        vm.toggleLike()
        awaitUntil { !vm.state.value.busy }
        assertEquals(true, vm.state.value.liked)
        assertEquals(8, vm.state.value.likesCount)
        vm.toggleLike()
        awaitUntil { !vm.state.value.busy }
        assertEquals(false, vm.state.value.liked)
        assertEquals(7, vm.state.value.likesCount)
        vm.rate(9)
        vm.rate(9)
        awaitUntil { !vm.state.value.busy }
        assertEquals(4.5, vm.state.value.stars, 0.0)
        assertEquals("true,false,9", environment.manager.evaluateDebugJs("events.join(',')"))
        vm.rate(10)
        assertTrue(vm.state.value.busy)
        vm.load("react", "second")
        awaitUntil { vm.state.value.details?.id == "second" }
        Thread.sleep(160)
        assertEquals(2.5, vm.state.value.stars, 0.0)
        assertEquals(null, vm.state.value.message)
        assertEquals(false, vm.state.value.busy)
    }

    private companion object {
        val REACTIONS_SCRIPT = """
            class React extends ComicSource {
                key = 'react'; name = 'React'; version = '1.0.0';
                comic = {
                    loadInfo() { globalThis.events=[]; return {title:'Test',cover:'',isLiked:false,likesCount:7,stars:2.5}; },
                    async likeComic(id, target) {
                        events.push(target);
                        await new Promise(resolve => setTimeout(resolve, 80));
                        if (id.startsWith('duplicate:')) throw new Error('接口提示 ' + id.slice(10));
                        if (id === 'oneWay' && !target) throw new Error('已经评价');
                        if (id === 'failure') throw new Error('请先登录');
                        return id !== 'reject';
                    },
                    async starRating(id, score) {
                        events.push(score);
                        await new Promise(resolve => setTimeout(resolve, 80));
                        if (id === 'failure') throw new Error('已经评价');
                        return id !== 'reject' && Number.isInteger(score);
                    }
                };
            }
        """.trimIndent()


        val TRANSLATING_SCRIPT = """
            class Demo extends ComicSource {
                key = 'demo';
                name = 'Demo';
                version = '1.0.0';
                comic = {
                    enableTagsTranslate: true,
                    loadInfo(id) {
                        return {title: 'Comic', cover: '', tags: {female: ['anal'], language: ['afrikaans']}};
                    },
                    onClickTag(namespace, tag) {
                        return {action: 'category', keyword: 'Action', param: 'p1'};
                    }
                };
            }
        """.trimIndent()

        val GROUPED_SCRIPT = """
            class Grouped extends ComicSource {
                key = 'grouped';
                name = 'Grouped';
                version = '1.0.0';
                comic = {
                    loadInfo(id) {
                        return {title: 'Grouped', cover: '', chapters: {A: {'1': 'One', '2': 'Two'}, B: {'3': 'Three'}}};
                    }
                };
            }
        """.trimIndent()

        val FLAT_SCRIPT = """
            class Flat extends ComicSource {
                key = 'flat';
                name = 'Flat';
                version = '1.0.0';
                comic = {
                    loadInfo(id) {
                        return {title: 'Flat', cover: '', chapters: {'1': 'One', '2': 'Two'}};
                    }
                };
            }
        """.trimIndent()

        val PLAIN_SCRIPT = """
            class Plain extends ComicSource {
                key = 'plain';
                name = 'Plain';
                version = '1.0.0';
                comic = {
                    loadInfo(id) {
                        return {title: 'Plain', cover: '', tags: {female: ['anal']}};
                    }
                };
            }
        """.trimIndent()
    }
}
