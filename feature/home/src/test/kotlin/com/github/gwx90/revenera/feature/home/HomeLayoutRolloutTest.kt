package com.github.gwx90.revenera.feature.home

import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import com.github.gwx90.revenera.feature.home.ui.*
import java.util.concurrent.CancellationException
import java.util.concurrent.Executor
import org.junit.Assert.*
import org.junit.Test

class HomeLayoutRolloutTest {
    private val entries = HomeLayoutConfig.DEFAULT_ORDER.map { HomeLayoutEntry(it, false) }
    private val config = HomeLayoutConfig(orderedIds = listOf("old.slot"), isCustomized = true)
    private val expected = KotlinHomeLayoutResolver.resolve(entries, config)

    @Test fun debugComparisonDoesNotBlockChangeOrReplayTheHostOperation() {
        val work = mutableListOf<Runnable>()
        val statuses = mutableListOf<LayoutStatus>()
        var nativeCalls = 0
        val native = HomeLayoutResolver { modules, saved ->
            nativeCalls++
            assertEquals(entries, modules)
            assertEquals(config, saved)
            expected
        }
        val rollout = HomeLayoutRollout(native, Executor { work.add(it) }, statuses::add)
        val ids = config.orderedIds.toMutableList()
        val hidden = mutableSetOf<String>()
        val modules = entries.toMutableList()
        val result = rollout.resolve(modules, config.copy(orderedIds = ids, hiddenIds = hidden))
        assertEquals(expected, result)
        assertEquals(0, nativeCalls)
        ids.clear()
        hidden.add("old.slot")
        modules.clear()
        work.single().run()
        assertEquals(1, nativeCalls)
        assertEquals(listOf(LayoutStatus.SHADOW_MATCH), statuses)
    }

    @Test fun discrepancyCannotGrantSaveOrChangeSubscriptionsAndStopsQueuedChecks() {
        val work = mutableListOf<Runnable>()
        val statuses = mutableListOf<LayoutStatus>()
        var calls = 0
        val bad = HomeLayoutResolver { _, _ -> calls++; expected.copy(canSave = true) }
        val resolver = HomeLayoutRollout(bad, Executor { work.add(it) }, statuses::add)
        val registry = HomeModuleRegistry(setOf(HomeModuleBindings.daily()), resolver)
        val future = config.copy(schemaVersion = 2)
        assertFalse(registry.resolveLayout(future).canSave)
        assertEquals(setOf(HomeData.DAILY), registry.requiredData(future))
        work.forEach { it.run() }
        assertFalse(registry.resolveLayout(future).canSave)
        assertEquals(1, calls)
        assertEquals(listOf(LayoutStatus.MISMATCH), statuses)
        assertTrue(resolver.disabled)
    }

    @Test fun missingLibraryAndComputationFailureFallBackForTheRestOfTheProcess() {
        for (failure in listOf(UnsatisfiedLinkError(), NoClassDefFoundError(), IllegalStateException())) {
            var calls = 0
            val statuses = mutableListOf<LayoutStatus>()
            val resolver = HomeLayoutRollout(HomeLayoutResolver { _, _ -> calls++; throw failure }, null, statuses::add)
            assertEquals(expected, resolver.resolve(entries, config))
            assertFalse(resolver.resolve(entries, config.copy(schemaVersion = 2)).canSave)
            assertEquals(1, calls)
            assertEquals(listOf(LayoutStatus.UNAVAILABLE), statuses)
        }
    }

    @Test fun nativeCohortReturnsNativeResultAndKotlinCanReopenItsSavedLayout() {
        val statuses = mutableListOf<LayoutStatus>()
        val resolver = HomeLayoutRollout(HomeLayoutResolver { _, _ -> expected }, null, statuses::add)
        val native = resolver.resolve(entries, config)
        assertSame(expected, native)
        assertEquals(listOf(LayoutStatus.RUST_ACTIVE), statuses)
        assertEquals(native, KotlinHomeLayoutResolver.resolve(entries, native.toConfig()))
    }

    @Test fun selectedClientAndRollbackReadEachOthersEditsIncludingMissingSlots() {
        val modules = with(HomeModuleBindings) { setOf(daily(), shortcuts(), continueReading()) }
        val client = HomeModuleRegistry(modules)
        val rollback = HomeModuleRegistry(modules, KotlinHomeLayoutResolver)
        val saved = config.copy(orderedIds = config.orderedIds + HomeLayoutConfig.DEFAULT_ORDER)
        val edited = client.resolveLayout(saved)
            .move(HomeLayoutConfig.MODULE_CONTINUE, HomeLayoutConfig.MODULE_DAILY)
            .setHidden(HomeLayoutConfig.MODULE_SHORTCUTS, true)
        val reopened = rollback.resolveLayout(edited.toConfig())
        assertEquals(edited, reopened)
        assertEquals("old.slot", reopened.order.first())
        val restored = reopened.setHidden(HomeLayoutConfig.MODULE_SHORTCUTS, false)
        assertEquals(restored, client.resolveLayout(restored.toConfig()))
        assertFalse(client.resolveLayout(saved.copy(schemaVersion = 2)).canSave)
        if (java.lang.Boolean.getBoolean("home.layout.native")) {
            assertEquals(LayoutStatus.RUST_ACTIVE, (platformHomeLayoutResolver as HomeLayoutRollout).status)
        }
    }

    @Test fun cancellationAndFatalErrorsAreNotFallbackSignals() {
        for (fatal in listOf(CancellationException(), OutOfMemoryError())) {
            val resolver = HomeLayoutRollout(HomeLayoutResolver { _, _ -> throw fatal }, null) { fail() }
            assertSame(fatal, assertThrows(fatal.javaClass) { resolver.resolve(entries, config) })
        }
    }
}
