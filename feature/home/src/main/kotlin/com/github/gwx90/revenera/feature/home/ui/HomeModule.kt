package com.github.gwx90.revenera.feature.home.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.github.gwx90.revenera.core.designsystem.LibraryEntry
import com.github.gwx90.revenera.core.model.DailySelection
import com.github.gwx90.revenera.core.model.HomeLayoutConfig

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
    val reason: Reason,
) {
    enum class Reason { INCOMPATIBLE_VERSION, INVALID_ID, DUPLICATE_ID }
}

internal class HomeModuleRegistry(
    modules: Set<HomeModule>,
    private val resolver: HomeLayoutResolver = platformHomeLayoutResolver,
) {
    val issues: List<HomeModuleRegistrationIssue>
    private val registered: List<HomeModule>

    init {
        val rejected = mutableListOf<HomeModuleRegistrationIssue>()
        fun reject(module: HomeModule, reason: HomeModuleRegistrationIssue.Reason) {
            val descriptor = module.descriptor
            rejected += HomeModuleRegistrationIssue(module.javaClass.name, descriptor.id, descriptor.apiVersion, reason)
        }

        val compatible = modules.filter { module ->
            val descriptor = module.descriptor
            when {
                descriptor.apiVersion != 1 -> reject(module, HomeModuleRegistrationIssue.Reason.INCOMPATIBLE_VERSION)
                !homeModuleIdPattern.matches(descriptor.id) -> reject(module, HomeModuleRegistrationIssue.Reason.INVALID_ID)
                else -> return@filter true
            }
            false
        }
        // Hilt set iteration order is unspecified. Only a known implementation can win a collision.
        registered = compatible.groupBy { it.descriptor.id }.values.mapNotNull { group ->
            val winner = group.singleOrNull() ?: group.singleOrNull { it.isBuiltIn() }
            for (module in group) if (module !== winner) {
                reject(module, HomeModuleRegistrationIssue.Reason.DUPLICATE_ID)
            }
            winner
        }.sortedWith(compareBy({ it.descriptor.defaultOrder ?: Int.MAX_VALUE }, { it.descriptor.id }))
        issues = rejected.toList()
    }

    private val entries = registered.map { HomeLayoutEntry(it.descriptor.id, hiddenByDefault = !it.isBuiltIn()) }
    private val packages = registered.filterIsInstance<PackageHomeModule>().associateBy { it.pluginId }

    fun available(): List<HomeModule> = registered

    fun modulesFor(draft: HomeLayoutDraft): Map<String, HomeModule> = buildMap {
        registered.forEach { put(it.descriptor.id, it) }
        for ((slot, id) in draft.copies) packages[id]?.let { put(slot, it.copy(slot = slot)) }
    }

    // Resolve for presentation only. CAS still uses the untouched persisted record.
    fun resolveLayout(config: HomeLayoutConfig = HomeLayoutConfig.DEFAULT_B): HomeLayoutDraft =
        resolver.resolve(entries, config)

    /** Keep opaque legacy module names out of the v1 resolver's ID filter. Only registered modules render. */
    fun resolveInstances(saved: HomeLayoutConfig): HomeLayoutDraft {
        if (!saved.isCustomized || saved.schemaVersion != HomeLayoutConfig.SCHEMA_VERSION) {
            return resolveLayout(saved).bind(HomeLayoutConfig.DEFAULT_B, packages.keys)
        }
        val active = entries + saved.copies.filterValues { it in packages }.keys.map { HomeLayoutEntry(it, true) }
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
        return resolver.resolve(instances, layout).mapIds(bindings::getValue).bind(saved, packages.keys)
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
