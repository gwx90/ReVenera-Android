package com.github.gwx90.revenera.feature.home.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.github.gwx90.revenera.core.datastore.HomePackageStore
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
    packages: HomePackageStore,
) {
    val initial = HomeModuleRegistry(modules)
    private val reserved = modules.mapTo(mutableSetOf()) { it.descriptor.id }

    val registries = packages.installed.map { installed ->
        installed.filter { it.enabled && it.manifest.pluginId !in reserved }.map {
            PackageHomeModule(it.manifest.pluginId, it.manifest.pluginVersion, it.grants.size)
        }
    }.distinctUntilChanged().map { published ->
        if (published.isEmpty()) initial else HomeModuleRegistry(modules + published)
    }.catch { emit(initial) }
}

/** A3 only exposes host-owned status. No database streams, source access or package-supplied UI. */
internal data class PackageHomeModule(
    val pluginId: String,
    val version: String,
    val grants: Int,
    val slot: String = pluginId,
) : HomeModule {
    private val title = if (slot == pluginId) pluginId else "$pluginId · 第 ${HomeLayoutConfig.copyNumber(slot)} 份"
    override val descriptor = HomeModuleDescriptor(slot, packageLabel = title)

    @Composable
    override fun Content(host: HomeModuleHost, modifier: Modifier) {
        Surface(modifier, shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(20.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                val status = if (slot == pluginId && grants > 0) "已授权 $grants 项" else "未授权"
                Text("v$version · $status", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 6.dp))
                Text("已添加到首页，当前版本暂不加载模块内容。", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
