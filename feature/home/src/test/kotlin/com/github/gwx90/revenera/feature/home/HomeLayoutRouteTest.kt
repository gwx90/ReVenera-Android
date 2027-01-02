package com.github.gwx90.revenera.feature.home

import android.content.Context
import android.view.View
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.unit.dp
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
internal class HomeLayoutRouteTest : HomeDashboardFixture() {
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
}
