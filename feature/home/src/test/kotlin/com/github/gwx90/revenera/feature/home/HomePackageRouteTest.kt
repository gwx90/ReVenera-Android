package com.github.gwx90.revenera.feature.home

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import com.github.gwx90.revenera.core.designsystem.sharedCoverKey
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
internal class HomePackageRouteTest : HomeDashboardFixture() {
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
}
