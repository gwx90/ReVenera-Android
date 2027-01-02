package com.github.gwx90.revenera.feature.home

import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import com.github.gwx90.revenera.core.model.ThemeMode
import com.github.gwx90.revenera.feature.home.ui.HomeDataStreams
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class HomeViewModelTest : HomeFixture() {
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
