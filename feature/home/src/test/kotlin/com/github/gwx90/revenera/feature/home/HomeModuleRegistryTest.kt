package com.github.gwx90.revenera.feature.home

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import com.github.gwx90.revenera.core.rustbridge.LayoutRejection
import com.github.gwx90.revenera.feature.home.ui.*
import dagger.multibindings.IntoSet
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private const val EXTRA = "test.reading_status"
private val defaults = listOf("revenera.daily_recommendations", "revenera.shortcuts", "revenera.continue_reading")

// Only this source set contributes a fourth implementation to the registry constructor.
internal class TestStatusModule(id: String = EXTRA, api: Int = 1, order: Int? = null) : HomeModule {
    var instance: Any? = null
    override val descriptor = HomeModuleDescriptor(id, android.R.string.ok, api, order, setOf(HomeData.HISTORY_COUNT))

    @Composable
    override fun Content(host: HomeModuleHost, modifier: Modifier) {
        val token = remember { Any() }
        SideEffect { instance = token }
        Text("已读 ${host.state.historyCount} 本", modifier)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HomeModuleRegistryTest {
    // Use all production contributions, including any accidentally added example provider.
    private val builtIns = HomeModuleBindings::class.java.declaredMethods
        .filter { it.isAnnotationPresent(IntoSet::class.java) }
        .map { it.invoke(HomeModuleBindings) as HomeModule }
    private val registry = HomeModuleRegistry(builtIns.toSet())
    private val extended = HomeModuleRegistry((builtIns + TestStatusModule()).toSet())

    @Test fun productionContributesExactlyThreeModulesInBOrder() {
        assertEquals(3, builtIns.size)
        assertTrue(registry.issues.isEmpty())
        assertEquals(defaults, registry.available().map { it.descriptor.id })
        assertEquals(defaults, registry.resolveLayout().visibleIds)
        assertTrue(registry.resolveLayout().addableIds.isEmpty())
        assertEquals(defaults, extended.resolveLayout().visibleIds)
        assertEquals(listOf(EXTRA), extended.resolveLayout().addableIds)
        val empty = HomeUiState()
        assertEquals(listOf(true, true, false), registry.available().map { it.hasContent(empty) })
        assertTrue(registry.available().last().hasContent(empty.copy(recent = listOf(HistoryRecord("1", "书", "", 1)))))
    }

    @Test fun duplicateAndIncompatibleEntriesCannotReplaceBuiltInsInEitherOrder() {
        val fake = TestStatusModule(defaults.first())
        val incompatible = TestStatusModule(defaults.last(), api = 2)
        val all = builtIns + listOf(fake, incompatible, TestStatusModule(api = 0), TestStatusModule())
        for (entries in listOf(all, all.reversed())) {
            val result = HomeModuleRegistry(entries.toSet())
            assertEquals(defaults + EXTRA, result.available().map { it.descriptor.id })
            assertSame(registry.available().first(), result.available().first())
            assertEquals(3, result.issues.size)
            assertTrue(result.issues.all { it.className == TestStatusModule::class.java.name })
            assertEquals(setOf(defaults.first() to 1, defaults.last() to 2, EXTRA to 0),
                result.issues.map { it.id to it.apiVersion }.toSet())
            assertEquals(LayoutRejection.DUPLICATE_ID,
                result.issues.single { it.apiVersion == 1 }.reason)
            assertTrue(result.issues.filter { it.apiVersion != 1 }.all {
                it.reason == LayoutRejection.INCOMPATIBLE_VERSION
            })
        }
    }

    @Test fun ambiguousExtensionsAreAllQuarantinedAndInvalidIdsCannotEnterTheLayout() {
        val result = HomeModuleRegistry((builtIns + listOf(
            TestStatusModule(), TestStatusModule(), TestStatusModule(" "),
        )).toSet())
        assertEquals(defaults, result.available().map { it.descriptor.id })
        assertEquals(2, result.issues.count { it.reason == LayoutRejection.DUPLICATE_ID })
        assertEquals(1, result.issues.count { it.reason == LayoutRejection.INVALID_ID })
    }

    @Test fun savedOrderIsStableAndAllHiddenIsNotAReset() {
        val (a, b, c) = defaults
        val saved = extended.resolveLayout(HomeLayoutConfig(1, listOf(b, a, "", b, c), defaults.toSet(), true))
        assertEquals(listOf(b, a, c, EXTRA), saved.order)
        assertEquals(saved.order, saved.addableIds)
        assertTrue(saved.visibleIds.isEmpty())
        val shown = saved.setHidden(b, false).setHidden(b, false)
        assertEquals(listOf(b), shown.visibleIds)
        assertEquals(saved, shown.setHidden(b, true))
        assertEquals(defaults, shown.restoreDefaults().visibleIds)
        assertEquals(listOf(EXTRA), shown.restoreDefaults().addableIds)
    }

    @Test fun malformedDataFallsBackButANewerVersionCannotBeOverwritten() {
        for (broken in listOf(
            registry.resolveLayout(HomeLayoutConfig(1, emptyList(), isCustomized = true)),
            registry.resolveLayout(HomeLayoutConfig(1, listOf("", " ", "bad id"), isCustomized = true)),
            registry.resolveLayout(HomeLayoutConfig(0, defaults.reversed(), isCustomized = true)),
        )) {
            assertTrue(broken.canSave)
            assertEquals(defaults, broken.visibleIds)
        }
        val future = registry.resolveLayout(HomeLayoutConfig(2, defaults.reversed(), defaults.toSet(), true))
        assertFalse(future.canSave)
        assertEquals(defaults, future.visibleIds)
        assertSame(future, future.restoreDefaults().setHidden(defaults.first(), true).move(defaults.first(), defaults.last()))
    }

    @Test fun reorderingOnlyMovesVisibleSlotsAndPreservesUnavailablePreferences() {
        val (a, b, c) = defaults
        val layout = registry.resolveLayout(HomeLayoutConfig(1, listOf(a, EXTRA, b, c), setOf(b, EXTRA), true))
        assertEquals(listOf(a, c), layout.visibleIds)
        assertEquals(listOf(b), layout.addableIds)
        assertEquals(layout, layout.move(a, b))
        assertEquals(layout, layout.setHidden(EXTRA, false))
        val moved = layout.move(c, a)
        assertEquals(listOf(c, EXTRA, b, a), moved.order)
        assertEquals(layout, moved.move(c, a))
        val restored = extended.resolveLayout(moved.toConfig())
        assertEquals(listOf(c, a), restored.visibleIds)
        assertEquals(listOf(EXTRA, b), restored.addableIds)
    }

    @Test fun fourthModuleOrderSurvivesRemovalAndReinstallation() {
        val initial = extended.resolveLayout(HomeLayoutConfig(isCustomized = true))
        assertEquals(defaults, initial.visibleIds)
        assertEquals(listOf(EXTRA), initial.addableIds)
        val edited = initial.setHidden(EXTRA, false).move(EXTRA, defaults.first())
        val saved = extended.resolveLayout(edited.toConfig())
        assertEquals(listOf(EXTRA) + defaults, saved.visibleIds)
        val removed = registry.resolveLayout(saved.toConfig())
        assertEquals(defaults, removed.visibleIds)
        assertTrue(removed.addableIds.isEmpty())
        assertEquals(saved, extended.resolveLayout(removed.toConfig()))
    }

    @Test fun resolverSeesStableInstanceIdsAndNeverTreatsAnOldNameAsABuiltInKey() {
        val extra = TestStatusModule()
        val missing = "revenera.default.daily"
        val saved = HomeLayoutConfig(orderedIds = listOf(missing) + defaults, hiddenIds = setOf(missing),
            isCustomized = true)
        val client = HomeModuleRegistry(builtIns.toSet() + extra)
        val initial = client.resolveInstances(saved)
        assertEquals(defaults, initial.visibleIds)
        assertEquals(listOf(EXTRA), initial.addableIds)
        val moved = initial.setHidden(EXTRA, false).move(EXTRA, defaults.first())
        val unavailable = registry.resolveInstances(moved.toConfig())
        assertEquals(defaults, unavailable.visibleIds)
        assertEquals(moved, client.resolveInstances(unavailable.toConfig()))
        val oldKey = HomeLayoutConfig.defaultInstanceId(missing)
        assertNotEquals(missing, oldKey)
        val roundTrip = unavailable.toConfig()
        assertEquals(listOf(missing, EXTRA) + defaults, roundTrip.orderedIds)
        assertEquals(setOf(missing), roundTrip.hiddenIds)
        assertEquals(oldKey, roundTrip.instanceId(missing))
    }

    @Test fun draftsKeepSnapshotsAndReopenOpaqueSlotsWithoutEnablingFutureEdits() {
        val copy = HomeLayoutConfig.newCopySlot(2)
        val bindings = mutableMapOf(copy to "community.weekly")
        val source = (listOf("曾经安装的模块") + defaults + copy).toMutableList()
        val hidden = mutableSetOf(defaults[1])
        val saved = HomeLayoutConfig(orderedIds = source, hiddenIds = hidden, isCustomized = true, copies = bindings)
        val draft = registry.resolveInstances(saved)
        bindings.clear()
        source.clear()
        hidden.clear()
        assertEquals(listOf(defaults[0], defaults[2]), draft.visibleIds)
        val edited = draft.move(defaults[2], defaults[0])
        val reopened = registry.resolveInstances(edited.toConfig())
        assertEquals(listOf("曾经安装的模块", defaults[2], defaults[1], defaults[0], copy), reopened.order)
        assertEquals(mapOf(copy to "community.weekly"), reopened.copies)
        assertEquals(edited, reopened)
        val future = registry.resolveInstances(saved.copy(schemaVersion = 2))
        assertFalse(future.canSave)
        assertSame(future, future.remove(defaults[0]).restoreDefaults())
        assertThrows(IllegalStateException::class.java) { future.toConfig() }
    }
}
