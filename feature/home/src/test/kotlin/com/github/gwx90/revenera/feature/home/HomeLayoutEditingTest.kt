package com.github.gwx90.revenera.feature.home

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import com.github.gwx90.revenera.feature.home.ui.HomeModuleSettings
import com.github.gwx90.revenera.feature.home.ui.EditPhase
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
internal class HomeLayoutEditingTest : HomeFixture() {
    @Test fun layoutSavingFreezesDraftAndNavigationThenPersistsExplicitlyHiddenHome() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        openHome(interceptWrites { gate.await() })
        val editor = viewModel.layout
        awaitUntil { editor.state.value.saved != null }
        editor.begin()
        val ids = HomeLayoutConfig.DEFAULT_ORDER
        editor.edit { it.move(ids.last(), ids.first()) }
        editor.begin()
        assertEquals(ids.last(), editor.state.value.draft!!.visibleIds.first())
        editor.edit { draft -> ids.fold(draft) { d, id -> d.setHidden(id, true) } }
        val before = editor.state.value.draft
        val job = requireNotNull(editor.save())
        assertTrue(editor.state.value.navigationBlocked)
        assertNull(editor.save())
        editor.discard()
        editor.edit { it.restoreDefaults() }
        assertSame(before, editor.state.value.draft)
        assertEquals(HomeLayoutConfig.DEFAULT_B, environment.implicit.homeLayout.first())
        gate.complete(Unit)
        job.join()
        assertEquals(EditPhase.VIEWING, editor.state.value.phase)
        val saved = environment.implicit.homeLayout.first()
        assertTrue(saved.isCustomized)
        assertEquals(ids.toSet(), saved.hiddenIds)
        editor.begin()
        assertTrue(editor.state.value.draft!!.visibleIds.isEmpty())
        editor.edit { it.restoreDefaults() }
        editor.discard()
        assertEquals(saved, environment.implicit.homeLayout.first())
    }

    @Test fun moduleSettingsKeepMissingSlotsAndShowRegisteredModulesEvenWithoutContent() = runBlocking {
        val base = HomeLayoutConfig.DEFAULT_B
        val extra = TestStatusModule()
        val saved = base.copy(orderedIds = listOf("missing.slot") + base.orderedIds.reversed(),
            hiddenIds = setOf("missing.slot", HomeLayoutConfig.MODULE_CONTINUE), isCustomized = true)
        environment.implicit.saveHomeLayout(base, saved)
        openHome(extra = extra)
        val settings = HomeModuleSettings(viewModel.catalog, environment.implicit)
        val initial = settings.options.first()
        assertEquals(base.orderedIds.reversed() + extra.descriptor.id, initial.map { it.id })
        assertEquals(listOf(false, true, true, false), initial.map { it.enabled })
        settings.setEnabled(HomeLayoutConfig.MODULE_CONTINUE, true)
        settings.setEnabled(extra.descriptor.id, true)
        val next = environment.implicit.homeLayout.first()
        assertEquals(saved.orderedIds + extra.descriptor.id, next.orderedIds)
        assertEquals(setOf("missing.slot"), next.hiddenIds)
        awaitUntil { viewModel.layout.state.value.saved == next }
        viewModel.layout.begin()
        assertEquals(initial.map { it.id }, viewModel.layout.state.value.draft!!.visibleIds)
    }

    @Test fun fullLegacyLayoutSurvivesEditingAndNewModulesWaitForExplicitEnable() = runBlocking {
        val key = stringPreferencesKey("homeLayout")
        val old = List(64) { "漫".repeat(31) + it.toString().padStart(3, '0') }
        val ids = old.joinToString { "\"" + it + "\"" }
        val raw = """{"schemaVersion":1,"orderedIds":[$ids],"hiddenIds":[$ids],"isCustomized":true}"""
        environment.implicitData.edit { it[key] = raw }
        val extra = TestStatusModule()
        openHome(extra = extra)
        val settings = HomeModuleSettings(viewModel.catalog, environment.implicit)
        val editor = viewModel.layout
        awaitUntil { editor.state.value.saved != null }
        editor.begin()
        val draft = requireNotNull(editor.state.value.draft)
        assertEquals(old + HomeLayoutConfig.DEFAULT_ORDER + extra.descriptor.id, draft.order)
        assertTrue(draft.visibleIds.isEmpty())
        assertTrue(editor.state.value.registry.requiredData(editor.state.value.saved!!).isEmpty())
        editor.edit { it.restoreDefaults() }
        requireNotNull(editor.save()).join()
        val reset = environment.implicit.homeLayout.first()
        assertEquals(draft.order, reset.orderedIds)
        assertEquals(old.toSet() + extra.descriptor.id, reset.hiddenIds)
        assertFalse(settings.options.first().last().enabled)
        settings.setEnabled(extra.descriptor.id, true)
        val enabled = environment.implicit.homeLayout.first()
        assertEquals(draft.order, enabled.orderedIds)
        assertEquals(old.toSet(), enabled.hiddenIds)
        assertTrue(settings.options.first().last().enabled)
        assertEquals(raw, environment.implicitData.data.first()[key])
    }

    @Test fun moduleSettingsCannotOverwriteConcurrentEditsOrFutureLayouts() = runBlocking {
        openHome()
        val base = HomeLayoutConfig.DEFAULT_B
        val remote = base.copy(orderedIds = base.orderedIds.reversed(), isCustomized = true)
        val settings = HomeModuleSettings(viewModel.catalog, interceptWrites {
            environment.implicit.saveHomeLayout(base, remote)
        })
        val id = HomeLayoutConfig.MODULE_DAILY
        assertTrue(runCatching { settings.setEnabled(id, false) }.exceptionOrNull() is IllegalStateException)
        assertEquals(remote, environment.implicit.homeLayout.first())
        val key = stringPreferencesKey("homeLayoutV2")
        val future = """{"layoutVersion":3,"instances":[]}"""
        environment.implicitData.edit { it[key] = future }
        val fresh = HomeModuleSettings(viewModel.catalog, environment.implicit)
        assertTrue(runCatching { fresh.setEnabled(id, false) }.exceptionOrNull() is IllegalStateException)
        assertEquals(future, environment.implicitData.data.first()[key])
    }

    @Test fun conflictingLayoutRequiresExplicitRebaseOrReloadBeforeRetry() = runBlocking {
        openHome()
        val editor = viewModel.layout
        awaitUntil { editor.state.value.saved != null }
        val base = HomeLayoutConfig.DEFAULT_B
        val remote = base.copy(orderedIds = base.orderedIds.reversed(), isCustomized = true)
        editor.begin()
        editor.edit { it.setHidden(HomeLayoutConfig.MODULE_SHORTCUTS, true) }
        val mine = requireNotNull(editor.state.value.draft)
        environment.implicit.saveHomeLayout(base, remote)
        requireNotNull(editor.save()).join()
        assertEquals(EditPhase.CONFLICT, editor.state.value.phase)
        assertEquals(mine, editor.state.value.draft)
        assertNull(editor.save())
        assertEquals(remote, environment.implicit.homeLayout.first())
        editor.resolveConflict(keepDraft = true)
        assertEquals(remote, editor.state.value.expected)
        requireNotNull(editor.save()).join()
        assertEquals(mine.toConfig(), environment.implicit.homeLayout.first())
        editor.begin()
        editor.edit { it.restoreDefaults() }
        environment.implicit.saveHomeLayout(mine.toConfig(), remote)
        requireNotNull(editor.save()).join()
        editor.resolveConflict(keepDraft = false)
        assertEquals(remote.orderedIds, editor.state.value.draft!!.visibleIds)
        assertEquals(remote, editor.state.value.expected)
    }

    @Test fun opaqueFutureLayoutIsReadOnlyEvenWhenStoreDisplaysDefaultB() = runBlocking {
        val key = stringPreferencesKey("homeLayout")
        val raw = """{"schemaVersion":2,"modules":{"newFormat":[1,2,3]}}"""
        environment.implicitData.edit { it[key] = raw }
        openHome()
        val editor = viewModel.layout
        awaitUntil { editor.state.value.saved != null }
        editor.begin()
        editor.edit { it.setHidden(HomeLayoutConfig.MODULE_DAILY, true) }
        requireNotNull(editor.save()).join()
        assertEquals(EditPhase.READ_ONLY, editor.state.value.phase)
        assertTrue(editor.state.value.message.orEmpty().contains("更高版本"))
        assertEquals(setOf(HomeLayoutConfig.MODULE_DAILY), editor.state.value.draft!!.hidden)
        assertNull(editor.save())
        assertEquals(raw, environment.implicitData.data.first()[key])
    }

    @Test fun cancelledAndFailedSavesKeepTheDraftForRetry() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        var attempt = 0
        openHome(interceptWrites {
            when (++attempt) {
                1 -> gate.await()
                2 -> throw IOException("disk full")
            }
        })
        val editor = viewModel.layout
        awaitUntil { editor.state.value.saved != null }
        editor.begin()
        editor.edit { it.setHidden(HomeLayoutConfig.MODULE_DAILY, true) }
        val mine = requireNotNull(editor.state.value.draft)
        requireNotNull(editor.save()).cancelAndJoin()
        assertEquals(EditPhase.EDITING, editor.state.value.phase)
        assertNull(editor.state.value.message)
        requireNotNull(editor.save()).join()
        assertTrue(editor.state.value.message.orEmpty().contains("重试"))
        assertSame(mine, editor.state.value.draft)
        assertEquals(HomeLayoutConfig.DEFAULT_B, environment.implicit.homeLayout.first())
        requireNotNull(editor.save()).join()
        assertEquals(mine.toConfig(), environment.implicit.homeLayout.first())
    }
}
