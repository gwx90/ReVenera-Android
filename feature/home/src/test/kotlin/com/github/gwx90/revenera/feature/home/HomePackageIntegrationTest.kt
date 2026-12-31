package com.github.gwx90.revenera.feature.home

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.github.gwx90.revenera.core.datastore.HomeInstanceConfig
import com.github.gwx90.revenera.core.datastore.HomePackageStore
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import com.github.gwx90.revenera.feature.home.ui.*
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class HomePackageIntegrationTest {
    private val dir = Files.createTempDirectory("home-registration").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private fun prefs(name: String) = PreferenceDataStoreFactory.create(scope = scope) {
        File(dir, "$name.preferences_pb")
    }
    private val store = ImplicitDataStore(prefs("layout"))
    private val packages = HomePackageStore(prefs("packages"))
    private val builtIns = with(HomeModuleBindings) { setOf(daily(), shortcuts(), continueReading()) }
    private val catalog = HomeModuleCatalog(builtIns, packages)
    private val editor = HomeLayoutEditor(catalog, store, scope)
    private val settings = HomeModuleSettings(catalog, store)
    private val weekly = "community.weekly"
    private val defaults = HomeLayoutConfig.DEFAULT_ORDER

    @After fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        dir.deleteRecursively()
    }

    private suspend fun install(version: String = "1.2.0") {
        val sample = File(checkNotNull(System.getProperty("home.package.samples")), "weekly-ranking-$version.rvp")
        val review = sample.inputStream().use { packages.review(it) }
        packages.install(review, true)
    }

    private suspend fun current() = packages.installed.first().single()

    private suspend fun draft(matches: (HomeLayoutDraft) -> Boolean = { true }) = withTimeout(5000) {
        requireNotNull(editor.state.first { state -> state.draft?.let(matches) == true }.draft)
    }

    private suspend fun begin() {
        withTimeout(5000) { editor.state.first { it.saved != null } }
        editor.begin()
    }

    @Test fun onlyVisibleGrantedInstancesSubscribeAndDiscardingRemovalKeepsTheirChoices() = runBlocking {
        val sample = File(checkNotNull(System.getProperty("home.package.samples")), "continue-reading-1.0.0.rvp")
        val id = "demo.home"
        val copy = HomeLayoutConfig.newCopySlot(2)
        packages.install(sample.inputStream().use { packages.review(it) }, true)
        val initial = HomeLayoutConfig.DEFAULT_B
        val placement = initial.copy(orderedIds = defaults + id + copy, hiddenIds = defaults.toSet(),
            copies = mapOf(copy to id), isCustomized = true)
        store.saveHomeLayout(initial, placement)
        suspend fun data() = catalog.registries.first().requiredData(store.homeLayout.first())
        assertTrue(data().isEmpty())
        val config = HomeInstanceConfig("$id.recent", "$id.card", granted = true)
        packages.configureInstance(current(), placement.instanceId(copy), config)
        assertEquals(setOf(HomeData.RECENT), data())
        settings.setEnabled(copy, false)
        assertTrue(data().isEmpty())
        settings.setEnabled(copy, true)
        assertEquals(setOf(HomeData.RECENT), data())
        withTimeout(5000) { editor.state.first { state ->
            state.saved == placement && state.registry.requiredData(placement) == setOf(HomeData.RECENT)
        } }
        editor.begin()
        editor.edit { it.remove(copy) }
        editor.discard()
        assertEquals(config, current().configuration(placement.instanceId(copy)))
        assertFalse(current().configuration(placement.instanceId(id)).granted)
    }

    @Test fun aFullLayoutCanStillHideReorderOrRemoveCopiesWithoutOverflow() = runBlocking {
        install()
        val registry = catalog.registries.first()
        var layout = registry.resolveInstances(HomeLayoutConfig.DEFAULT_B).setHidden(weekly, false)
        repeat(HomeLayoutConfig.MAX_INSTANCES - defaults.size - 1) { layout = layout.addCopy(weekly) }
        assertEquals(HomeLayoutConfig.MAX_INSTANCES, layout.order.size)
        assertSame(layout, layout.addCopy(weekly))
        store.saveHomeLayout(HomeLayoutConfig.DEFAULT_B, layout.toConfig())
        val saved = store.homeLayout.first()
        assertEquals(layout.toConfig(), saved)
        val extra = layout.copies.keys.last()
        val hidden = registry.resolveInstances(saved).setHidden(extra, true)
        assertEquals(listOf(extra), hidden.addableIds)
        val edited = hidden.setHidden(extra, false).move(extra, weekly)
        assertTrue(edited.visibleIds.indexOf(extra) < edited.visibleIds.indexOf(weekly))
        assertEquals(listOf(weekly), edited.remove(extra).duplicableIds)
    }

    @Test fun unreadablePackageCatalogStillAllowsOfflineRecoveryOfBuiltIns() = runBlocking {
        val damaged = prefs("broken")
        damaged.updateData { preferencesOf(stringPreferencesKey("homePackages") to "{") }
        val fallback = HomeModuleCatalog(builtIns, HomePackageStore(damaged))
        val offline = HomeLayoutEditor(fallback, store, scope)
        store.saveHomeLayout(HomeLayoutConfig.DEFAULT_B, HomeLayoutConfig(hiddenIds = defaults.toSet(), isCustomized = true))
        withTimeout(5000) { offline.state.first { it.saved?.isCustomized == true } }
        offline.begin()
        assertTrue(offline.state.value.draft!!.visibleIds.isEmpty())
        offline.edit { it.restoreDefaults() }
        requireNotNull(offline.save()).join()
        assertEquals(defaults, HomeModuleSettings(fallback, store).options.first().filter { it.enabled }.map { it.id })
    }

    @Test fun openDraftFollowsInstallPauseUpgradeAndReinstallWithoutLosingEitherPosition() = runBlocking {
        begin()
        editor.edit { it.move(defaults.last(), defaults.first()) }
        val before = draft().visibleIds
        install()
        assertEquals(before, draft { weekly in it.addableIds }.visibleIds)
        assertFalse(settings.options.first().single { it.id == weekly }.enabled)
        editor.edit { it.setHidden(weekly, false).addCopy(weekly) }
        val copy = draft().copies.keys.single()
        editor.edit { it.move(copy, before.first()) }
        val placed = draft()
        assertEquals(listOf(copy) + before + weekly, placed.visibleIds)
        requireNotNull(editor.save()).join()
        val saved = store.homeLayout.first()
        assertEquals(placed.toConfig(), saved)
        assertEquals(placed.visibleIds, settings.options.first().map { it.id })
        packages.configure(current(), true, mapOf("$weekly.ranking" to "a"), setOf("a"))
        assertFalse(current().permits("1.2.0", saved.instanceId(copy), "$weekly.ranking", "ranking.query", "a"))
        begin()
        packages.configure(current(), false, emptyMap())
        assertEquals(before, draft { weekly !in it.visibleIds }.visibleIds)
        assertEquals(before, settings.options.first().map { it.id })
        editor.edit { it.setHidden(before.first(), true) }
        install("1.3.0")
        assertFalse(current().enabled)
        packages.configure(current(), true, emptyMap())
        val edited = placed.setHidden(before.first(), true)
        assertEquals(edited.visibleIds, draft { weekly in it.visibleIds }.visibleIds)
        packages.uninstall(current())
        draft { copy !in it.visibleIds }
        requireNotNull(editor.save()).join()
        assertEquals(edited.toConfig(), store.homeLayout.first())
        install("1.3.0")
        assertTrue(current().grants.isEmpty())
        assertEquals(edited.visibleIds, settings.options.first().filter { it.enabled }.map { it.id })
        assertEquals(edited.visibleIds, catalog.registries.first().resolveInstances(store.homeLayout.first()).visibleIds)
    }

    @Test fun removingOneCopyLeavesItsSiblingAndPackageAndResetWorksOffline() = runBlocking {
        install()
        settings.setEnabled(weekly, true)
        val saved = store.homeLayout.first()
        withTimeout(5000) { editor.state.first { it.saved == saved } }
        begin()
        draft { weekly in it.visibleIds }
        editor.edit { it.addCopy(weekly) }
        val oldId = draft().copies.keys.single()
        editor.edit { it.remove(oldId).addCopy(weekly) }
        val second = draft().copies.keys.single()
        assertNotEquals(oldId, second)
        editor.edit { layout -> defaults.fold(layout.remove(weekly)) { d, id -> d.setHidden(id, true) } }
        assertEquals(listOf(second), draft().visibleIds)
        requireNotNull(editor.save()).join()
        val result = store.homeLayout.first()
        assertFalse(weekly in result.orderedIds)
        assertTrue(current().enabled)
        val registry = catalog.registries.first()
        assertEquals(listOf(second), registry.resolveInstances(result).visibleIds)
        assertTrue(registry.requiredData(result).isEmpty())
        packages.configure(current(), false, emptyMap())
        begin()
        draft { it.visibleIds.isEmpty() }
        editor.edit { it.restoreDefaults() }
        requireNotNull(editor.save()).join()
        packages.configure(current(), true, emptyMap())
        assertEquals(defaults, settings.options.first().filter { it.enabled }.map { it.id })
        assertTrue(store.homeLayout.first().copies.isEmpty())
    }
}
