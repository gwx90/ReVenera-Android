package com.github.gwx90.revenera.feature.home

import androidx.lifecycle.viewModelScope
import com.github.gwx90.revenera.feature.home.ui.HomeSourceSelection
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class HomeSourceMenuTest : HomeFixture() {
    @Test fun sourceMenuSettlesWritesBeforeOneRefreshAndSkipsANetZeroChange() = runBlocking {
        installDailyFeed()
        val gate = CompletableDeferred<Unit>()
        var writes = 0
        var refreshes = 0
        val store = interceptWrites { writes++; gate.await() }
        openHome(store)
        viewModel.checkDaily().join()
        val menu = HomeSourceSelection(environment.manager, store, viewModel.viewModelScope) {
            refreshes++
            viewModel.checkDaily(settledDisabled = it)
        }
        menu.open()
        menu.setEnabled("feed", false)
        assertEquals(setOf("feed"), menu.state.value.disabled)
        menu.setEnabled("feed", true)
        menu.setEnabled("feed", false)
        val close = requireNotNull(menu.close())
        assertNull(menu.close())
        assertEquals(1, writes)
        assertEquals(0, refreshes)
        assertTrue(menu.state.value.settling)
        assertTrue(viewModel.state.value.daily.isNotEmpty())
        gate.complete(Unit)
        withTimeout(4_000) { close.join() }
        assertEquals(3, writes)
        assertEquals(1, refreshes)
        assertEquals(setOf("feed"), store.disabledComicSources.first())
        assertTrue(viewModel.state.value.daily.isEmpty())
        menu.open()
        menu.setEnabled("feed", true)
        menu.setEnabled("feed", false)
        requireNotNull(menu.close()).join()
        assertEquals(1, refreshes)
        assertEquals(setOf("feed"), menu.state.value.disabled)
    }

    @Test fun immediatelyReopeningTheMenuCannotDropThePreviousCommittedRefresh() = runBlocking {
        installDailyFeed()
        openHome()
        viewModel.checkDaily().join()
        val menu = viewModel.sourceMenu
        menu.open()
        requireNotNull(menu.setEnabled("feed", false)).join()
        val reopen = async(Dispatchers.Unconfined) {
            menu.state.first { !it.open && !it.settling }
            menu.open()
        }
        requireNotNull(menu.close()).join()
        withTimeout(4_000) { reopen.await() }
        assertTrue(menu.state.value.open)
        assertTrue(viewModel.state.value.daily.isEmpty())
        requireNotNull(menu.close()).join()
        assertTrue(viewModel.state.value.daily.isEmpty())
    }

    @Test fun cancelledDismissalCanBeRetriedAndResumeCannotRefreshDuringTheMenu() = runBlocking {
        installDailyFeed()
        val gate = CompletableDeferred<Unit>()
        openHome(interceptWrites { gate.await() })
        viewModel.checkDaily().join()
        val menu = viewModel.sourceMenu
        menu.open()
        val write = requireNotNull(menu.setEnabled("feed", false))
        requireNotNull(menu.close()).cancelAndJoin()
        assertTrue(menu.state.value.open)
        assertFalse(menu.state.value.settling)
        gate.complete(Unit)
        write.join()
        viewModel.checkDaily().join()
        assertTrue(viewModel.state.value.daily.isNotEmpty())
        requireNotNull(menu.close()).join()
        assertTrue(viewModel.state.value.daily.isEmpty())
        assertFalse(menu.active)
    }

    @Test fun failedToggleRollsBackOnlyItsOwnGenerationAndSurfacesTheFailure() = runBlocking {
        installDailyFeed()
        val gate = CompletableDeferred<Unit>()
        var writes = 0
        openHome(interceptWrites {
            when (++writes) {
                1 -> { gate.await(); throw IOException("first") }
                4 -> throw IOException("latest")
            }
        })
        viewModel.checkDaily().join()
        val menu = viewModel.sourceMenu
        menu.open()
        menu.setEnabled("feed", false)
        menu.setEnabled("feed", true)
        val latest = requireNotNull(menu.setEnabled("feed", false))
        gate.complete(Unit)
        latest.join()
        assertEquals(setOf("feed"), menu.state.value.disabled)
        assertNull(menu.state.value.message)
        requireNotNull(menu.setEnabled("feed", true)).join()
        assertEquals(setOf("feed"), menu.state.value.disabled)
        assertTrue(menu.state.value.message.orEmpty().contains("Feed"))
        menu.dismissMessage()
        requireNotNull(menu.close()).join()
        assertNull(menu.state.value.message)
        assertTrue(viewModel.state.value.daily.isEmpty())
        assertEquals(setOf("feed"), environment.implicit.disabledComicSources.first())
    }

    @Test fun delayedToggleCannotResurrectADisabledKeyAfterUninstallAndReinstall() = runBlocking {
        installDailyFeed()
        val gate = CompletableDeferred<Unit>()
        openHome(interceptWrites { gate.await() })
        viewModel.checkDaily().join()
        val menu = viewModel.sourceMenu
        menu.open()
        menu.setEnabled("feed", false)
        assertTrue(environment.manager.remove("feed"))
        environment.implicit.setComicSourceEnabled("feed", true)
        installDailyFeed()
        assertNull(menu.setEnabled("feed", true))
        gate.complete(Unit)
        requireNotNull(menu.close()).join()
        assertTrue(environment.implicit.disabledComicSources.first().isEmpty())
        assertTrue(menu.state.value.disabled.isEmpty())
    }
}
