package com.github.gwx90.revenera.feature.library

import com.github.gwx90.revenera.feature.library.ui.RemovalController
import com.github.gwx90.revenera.feature.library.ui.UndoAnchor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RemovalControllerTest {
    @Before fun setup() = Dispatchers.setMain(StandardTestDispatcher())
    @After fun teardown() = Dispatchers.resetMain()

    @Test fun undoSignalsOnlyTheOriginatingListAndOriginalFirstKey() = runTest {
        val favorites = RemovalController(RemovalController.Target.FAVORITES)
        val follow = RemovalController(RemovalController.Target.FAVORITES)
        val receipts = MutableSharedFlow<String>(replay = 1)
        val first = UndoAnchor("a", receipts)
        favorites.stage(setOf("b"), 15_000, anchor = first) {}
        follow.undo()
        runCurrent()
        assertTrue(receipts.replayCache.isEmpty())
        follow.stage(setOf("a"), 15_000) {}
        favorites.undo()
        runCurrent()
        assertTrue(receipts.replayCache.isEmpty())
        favorites.stage(setOf("a"), 15_000, anchor = first) {}
        follow.undo()
        runCurrent()
        assertEquals(listOf("a"), receipts.replayCache)
    }

    @Test fun imageReceiptLinksPageToBookAndExcludesReplacementFailureAndExpiry() = runTest {
        val images = RemovalController(RemovalController.Target.IMAGES)
        val receipts = MutableSharedFlow<String>(replay = 1)
        val anchor = UndoAnchor("comic", receipts).forPage("page")
        images.stage(setOf("page", "other"), 15_000, anchor = anchor) {}
        images.replace { setOf("page") }
        images.undo()
        runCurrent()
        images.stage(setOf("page"), 15_000, undo = { error("failed") }, anchor = anchor) {}
        images.undo()
        runCurrent()
        images.stage(setOf("page"), 15_000, anchor = anchor) {}
        advanceTimeBy(15_001)
        images.undo()
        runCurrent()
        assertTrue(receipts.replayCache.isEmpty())
        images.stage(setOf("page"), 15_000, anchor = anchor) {}
        images.undo()
        runCurrent()
        assertEquals(listOf("comic"), receipts.replayCache)
    }

    @Test
    fun undoRestoresLastBatchWithoutExtendingEarlierDeadline() = runTest {
        val controller = RemovalController()
        val actions = mutableListOf<String>()
        controller.stage(setOf("a"), 15_000) { actions.add("a") }
        advanceTimeBy(10_000)
        controller.stage(setOf("b", "c"), 30_000, { actions.add("undo") }) { actions.add("bc") }
        assertEquals(2, controller.countdown.value?.count)
        controller.undo()
        runCurrent()
        assertEquals(setOf("a"), controller.hidden.value)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(listOf("undo", "a"), actions)
        assertTrue(controller.hidden.value.isEmpty())
        assertEquals(null, controller.countdown.value)
    }

    @Test
    fun failureUnmasksRowsAndOtherTimersStillCommit() = runTest {
        val controller = RemovalController()
        var commits = 0
        controller.stage(setOf("x"), 15_000) { error("write") }
        controller.stage(setOf("y"), 30_000) { commits++ }
        advanceTimeBy(15_001)
        assertEquals("删除失败", controller.error.value)
        assertEquals(setOf("y"), controller.hidden.value)
        advanceTimeBy(15_000)
        assertEquals(1, commits)
        assertTrue(controller.hidden.value.isEmpty())
    }

    @Test fun anotherPageCanUndoTheOriginalTimerAndDuplicateKeyOnlyStagesOnce() = runTest {
        val first = RemovalController()
        val second = RemovalController()
        val events = mutableListOf<String>()
        first.stage(setOf("one"), 15_000, { events.add("undo-first") }) { events.add("deleted") }
        advanceTimeBy(4_000)
        second.stage(setOf("one"), 30_000, { events.add("undo-second") }) { events.add("deleted-twice") }
        second.undo()
        advanceTimeBy(40_000)
        assertEquals(listOf("undo-first"), events)
        assertTrue(first.hidden.value.isEmpty())
        assertEquals(null, second.countdown.value)
    }

    @Test fun sameKeyInDifferentCollectionsSharesOnlyUndoOrder() = runTest {
        val history = RemovalController()
        val favorites = RemovalController(RemovalController.Target.FAVORITES)
        val actions = mutableListOf<String>()
        val keys = setOf("same")
        history.stage(keys, 15_000) { actions.add("history") }
        favorites.stage(keys, 30_000, { actions.add("restore") }) { actions.add("favorites") }
        assertEquals(2, history.countdown.value?.count)
        history.undo()
        runCurrent()
        assertTrue(favorites.hidden.value.isEmpty())
        assertEquals(keys, history.hidden.value)
        advanceTimeBy(30_001)
        assertEquals(listOf("restore", "history"), actions)
    }
}
