package com.github.gwx90.revenera.feature.home.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.github.gwx90.revenera.core.datastore.HomePackageStore
import com.github.gwx90.revenera.core.datastore.InstalledHomePackage
import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Each emission is a complete snapshot. Package storage must never block access to the built-ins. */
@Singleton
internal class HomeModuleCatalog @Inject constructor(
    modules: Set<@JvmSuppressWildcards HomeModule>,
    val packages: HomePackageStore,
) {
    val initial = HomeModuleRegistry(modules)
    private val reserved = modules.mapTo(mutableSetOf()) { it.descriptor.id }

    val registries = packages.installed.map { installed ->
        installed.filter { it.enabled && it.manifest.pluginId !in reserved }.map { PackageHomeModule(it) }
    }.distinctUntilChanged().map { published ->
        if (published.isEmpty()) initial else HomeModuleRegistry(modules + published)
    }.catch { emit(initial) }

    suspend fun removeInstances(before: HomeLayoutConfig, after: HomeLayoutConfig) {
        val removed = before.orderedIds - after.orderedIds.toSet()
        for ((id, slots) in removed.groupBy { before.copies[it] ?: it }) {
            if (id !in reserved) packages.removeInstances(id, slots.mapTo(mutableSetOf(), before::instanceId))
        }
    }
}

/** Only the host constructs renderers. An external declaration never receives the host or its data streams. */
internal data class PackageHomeModule(
    val installed: InstalledHomePackage,
    val slot: String = installed.manifest.pluginId,
) : HomeModule {
    val pluginId = installed.manifest.pluginId
    val version = installed.manifest.pluginVersion
    val instanceId = if (slot == pluginId) HomeLayoutConfig.defaultInstanceId(slot) else slot.removePrefix("@")
    val config = installed.configuration(instanceId)
    val provider = installed.manifest.providers.first { it.providerId == config.providerId }
    val component = installed.manifest.components.first { it.componentId == config.componentId }
    val granted = installed.permits(version, instanceId, provider.providerId, provider.permission, config.sourceKey)
    val origin = "home.$instanceId"
    val title = if (slot == pluginId) pluginId else "$pluginId · 第 ${HomeLayoutConfig.copyNumber(slot)} 份"

    private val data = if (!granted) emptySet() else when (provider.capability) {
        "data.recent-reading" -> ContinueReadingModule.descriptor.data
        "data.shortcut-counts" -> ShortcutsModule.descriptor.data
        "data.daily-recommendations" -> DailyModule.descriptor.data
        else -> emptySet()
    }
    override val descriptor = HomeModuleDescriptor(slot, packageLabel = title, data = data)

    @Composable
    override fun Content(host: HomeModuleHost, modifier: Modifier) = HomePackageContent(this, host, modifier)
}
