package com.github.gwx90.revenera.feature.home.ui

import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Project the actual registry without creating a home screen or subscribing to its content. */
class HomeModuleSettings @Inject internal constructor(
    private val catalog: HomeModuleCatalog,
    private val store: ImplicitDataStore,
) {
    data class Option(val id: String, val nameRes: Int?, val enabled: Boolean, val packageLabel: String? = null)

    private val writes = Mutex()

    val options = store.homeLayout.combine(catalog.registries) { saved, registry ->
        val layout = registry.resolveInstances(saved)
        val modules = registry.modulesFor(layout)
        layout.order.mapNotNull { id ->
            modules[id]?.descriptor?.let { Option(id, it.nameRes, id !in layout.hidden, it.packageLabel) }
        }
    }

    // Apply quick changes in order. A racing edit from another screen still has to pass the store's CAS.
    suspend fun setEnabled(id: String, enabled: Boolean) = writes.withLock {
        val saved = store.homeLayout.first()
        val layout = catalog.registries.first().resolveInstances(saved)
        check(!enabled || layout.hasRoom(id)) { "首页布局已满，请先移除其他实例" }
        val next = layout.setHidden(id, !enabled)
        if (next != layout) store.saveHomeLayout(saved, next.toConfig())
    }
}
