package com.github.gwx90.revenera.feature.home.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.github.gwx90.revenera.core.designsystem.LibraryEntry
import com.github.gwx90.revenera.core.model.DailySelection
import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import javax.inject.Inject
import javax.inject.Singleton

internal enum class HomeData { RECENT, HISTORY_COUNT, LOCAL_COUNT, IMAGE_COUNT, FOLLOW_UNREAD, DAILY }

internal data class HomeModuleDescriptor(
    val id: String,
    val nameRes: Int,
    val apiVersion: Int = 1,
    val defaultOrder: Int? = null,
    val data: Set<HomeData> = emptySet(),
)

internal interface HomeModule {
    val descriptor: HomeModuleDescriptor
    fun hasContent(state: HomeUiState): Boolean = true

    @Composable
    fun Content(host: HomeModuleHost, modifier: Modifier)
}

internal interface HomeModuleHost {
    val state: HomeUiState
    val editing: Boolean
    fun dispatch(action: HomeAction)
}

/** Keys are (sourceKey, comicId). The host resolves the current book and owns navigation. */
internal sealed interface HomeAction {
    data class OpenDaily(val batch: Int, val key: Pair<String, String>) : HomeAction
    data class OpenRecent(val key: Pair<String, String>) : HomeAction
    data class Resume(val key: Pair<String, String>) : HomeAction
    data class Shortcut(val entry: LibraryEntry) : HomeAction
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

@Singleton
internal class HomeModuleRegistry(
    modules: Set<HomeModule>,
    private val resolver: HomeLayoutResolver,
) {
    @Inject constructor(modules: Set<@JvmSuppressWildcards HomeModule>) : this(modules, platformHomeLayoutResolver)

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

    fun available(): List<HomeModule> = registered

    // Resolve for presentation only. CAS still uses the untouched persisted record.
    fun resolveLayout(config: HomeLayoutConfig = HomeLayoutConfig.DEFAULT_B): HomeLayoutDraft =
        resolver.resolve(entries, config)

    /** Keep opaque legacy module names out of the v1 resolver's ID filter. Only registered modules render. */
    fun resolveInstances(saved: HomeLayoutConfig): HomeLayoutDraft {
        if (!saved.isCustomized || saved.schemaVersion != HomeLayoutConfig.SCHEMA_VERSION) {
            return resolveLayout(saved)
        }
        val modules = saved.orderedIds + saved.hiddenIds + entries.map { it.id }
        val keys = modules.distinct().associateWith(HomeLayoutConfig::defaultInstanceId)
        val bindings = keys.entries.associate { (module, instance) -> instance to module }
        check(bindings.size == keys.size)
        val instances = entries.map { it.copy(id = keys.getValue(it.id)) }
        val layout = saved.copy(
            orderedIds = saved.orderedIds.map(keys::getValue),
            hiddenIds = saved.hiddenIds.mapTo(mutableSetOf(), keys::getValue),
        )
        // The editor and CAS still address the single default instance by its original module ID.
        return resolver.resolve(instances, layout).mapIds(bindings::getValue)
    }

    // Content can be empty before the first emission. Only the persisted layout owns subscriptions.
    fun requiredData(saved: HomeLayoutConfig): Set<HomeData> {
        val visible = resolveInstances(saved).visibleIds.toSet()
        return registered.filter { it.descriptor.id in visible }.flatMapTo(mutableSetOf()) { it.descriptor.data }
    }
}
