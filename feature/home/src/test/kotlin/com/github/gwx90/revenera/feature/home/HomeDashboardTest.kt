package com.github.gwx90.revenera.feature.home

import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.inspector.WindowInspector
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import androidx.core.view.allViews
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.github.gwx90.revenera.core.database.entity.ImageFavoriteComicEntity
import com.github.gwx90.revenera.core.database.entity.ImageFavoriteItemEntity
import com.github.gwx90.revenera.core.database.entity.LocalComicEntity
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.designsystem.HapticCoalescer
import com.github.gwx90.revenera.core.designsystem.ReVeneraHapticKind
import com.github.gwx90.revenera.core.designsystem.sharedCoverKey
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import com.github.gwx90.revenera.core.model.ThemeMode
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
internal class HomeDashboardTest : HomeDashboardFixture() {
    private fun RootForTest.scrollToModule(index: Int) {
        val list = semanticsOwner.getAllSemanticsNodes(true).single {
            SemanticsProperties.VerticalScrollAxisRange in it.config
        }
        assertTrue(list.config[SemanticsActions.ScrollToIndex].action!!.invoke(index))
        frame(160)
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
}
