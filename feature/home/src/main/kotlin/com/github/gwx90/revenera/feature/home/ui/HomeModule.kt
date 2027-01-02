package com.github.gwx90.revenera.feature.home.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.github.gwx90.revenera.core.designsystem.LibraryEntry
import com.github.gwx90.revenera.core.model.DailySelection
import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import com.github.gwx90.revenera.core.rustbridge.LayoutCandidate
import com.github.gwx90.revenera.core.rustbridge.LayoutEntry
import com.github.gwx90.revenera.core.rustbridge.LayoutRejection
import com.github.gwx90.revenera.core.rustbridge.registerLayout

internal enum class HomeData { RECENT, HISTORY_COUNT, LOCAL_COUNT, IMAGE_COUNT, FOLLOW_UNREAD, DAILY }

internal data class HomeModuleDescriptor(
    val id: String,
    val nameRes: Int? = null,
    val apiVersion: Int = 1,
    val defaultOrder: Int? = null,
    val data: Set<HomeData> = emptySet(),
    val packageLabel: String? = null,
) {
    @Composable
    fun title(): String = packageLabel ?: stringResource(requireNotNull(nameRes))
}

internal interface HomeModule {
    val descriptor: HomeModuleDescriptor
    fun hasContent(state: HomeUiState): Boolean = true

    @Composable
    fun Content(host: HomeModuleHost, modifier: Modifier)
}

internal interface HomeModuleHost {
    val state: HomeUiState
    val editing: Boolean
    val packages: HomePackageRuntime
    fun dispatch(action: HomeAction)
}

/** Keys are (sourceKey, comicId). The host resolves the current book and owns navigation. */
internal sealed interface HomeAction {
    data class OpenDaily(val batch: Int, val key: Pair<String, String>, val module: PackageHomeModule? = null) : HomeAction
    data class OpenRecent(val key: Pair<String, String>, val module: PackageHomeModule? = null) : HomeAction
    data class Resume(val key: Pair<String, String>, val module: PackageHomeModule? = null) : HomeAction
    data class Shortcut(val entry: LibraryEntry, val module: PackageHomeModule? = null) : HomeAction
    data class SourceAccount(val feed: RankingFeed) : HomeAction
    data class OpenRanked(val module: PackageHomeModule, val feed: RankingFeed, val key: Pair<String, String>) : HomeAction
    data class Filter(val value: DailySelection) : HomeAction
    data class Settled(val batch: Int, val key: Pair<String, String>) : HomeAction
    data object Refresh : HomeAction
    data object ManageSources : HomeAction
    data object ChooseSources : HomeAction
}

internal data class HomeModuleRegistrationIssue(
    val className: String,
    val id: String,
    val apiVersion: Int,
    val reason: LayoutRejection,
)

internal class HomeModuleRegistry(modules: Set<HomeModule>) {
    val issues: List<HomeModuleRegistrationIssue>
    private val registered: List<HomeModule>

    init {
        val candidates = modules.toList()
        val registry = registerLayout(candidates.map { module ->
            with(module.descriptor) { LayoutCandidate(id, apiVersion, defaultOrder, module.isBuiltIn()) }
        })
        registered = registry.registered.map(candidates::get)
        issues = registry.rejected.toSortedMap().map { (index, reason) ->
            val module = candidates[index]
            val descriptor = module.descriptor
            HomeModuleRegistrationIssue(module.javaClass.name, descriptor.id, descriptor.apiVersion, reason)
        }
    }

    private val entries = registered.map { LayoutEntry(it.descriptor.id, hiddenByDefault = !it.isBuiltIn()) }
    private val packages = registered.filterIsInstance<PackageHomeModule>().associateBy { it.pluginId }

    fun available(): List<HomeModule> = registered

    fun modulesFor(draft: HomeLayoutDraft): Map<String, HomeModule> = buildMap {
        registered.forEach { put(it.descriptor.id, it) }
        for ((slot, id) in draft.copies) packages[id]?.let { put(slot, it.copy(slot = slot)) }
    }

    // Resolve for presentation only. CAS still uses the untouched persisted record.
    fun resolveLayout(config: HomeLayoutConfig = HomeLayoutConfig.DEFAULT_B): HomeLayoutDraft =
        HomeLayoutDraft.resolve(entries, config)

    /** Keep opaque legacy module names out of the v1 resolver's ID filter. Only registered modules render. */
    fun resolveInstances(saved: HomeLayoutConfig): HomeLayoutDraft {
        if (!saved.isCustomized || saved.schemaVersion != HomeLayoutConfig.SCHEMA_VERSION) {
            return HomeLayoutDraft.resolve(entries, saved, installed = packages.keys)
        }
        val active = entries + saved.copies.filterValues { it in packages }.keys.map { LayoutEntry(it, true) }
        val modules = saved.orderedIds + saved.hiddenIds + active.map { it.id }
        val keys = modules.distinct().associateWith(saved::instanceId)
        val bindings = keys.entries.associate { (module, instance) -> instance to module }
        check(bindings.size == keys.size)
        val instances = active.map { it.copy(id = keys.getValue(it.id)) }
        val layout = saved.copy(
            orderedIds = saved.orderedIds.map(keys::getValue),
            hiddenIds = saved.hiddenIds.mapTo(mutableSetOf(), keys::getValue),
            copies = emptyMap(),
        )
        return HomeLayoutDraft.resolve(instances, layout, saved, packages.keys, bindings::getValue)
    }

    private fun visibleModules(saved: HomeLayoutConfig): List<HomeModule> {
        val draft = resolveInstances(saved)
        val modules = modulesFor(draft)
        return draft.visibleIds.map(modules::getValue)
    }

    fun visiblePackages(saved: HomeLayoutConfig?): Map<String, PackageHomeModule> {
        if (packages.isEmpty() || saved == null || !saved.isCustomized) return emptyMap()
        return visibleModules(saved).filterIsInstance<PackageHomeModule>().associateBy { it.slot }
    }

    // Content can be empty before the first emission. Only the persisted layout owns subscriptions.
    fun requiredData(saved: HomeLayoutConfig): Set<HomeData> =
        visibleModules(saved).flatMapTo(mutableSetOf()) { it.descriptor.data }
}
