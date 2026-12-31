package com.github.gwx90.revenera.feature.home.ui

import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Project the actual registry without creating a home screen or subscribing to its content. */
class HomeModuleSettings @Inject internal constructor(
    private val registry: HomeModuleRegistry,
    private val store: ImplicitDataStore,
) {
    data class Option(val id: String, val nameRes: Int, val enabled: Boolean)

    private val names = registry.available().associate { it.descriptor.id to it.descriptor.nameRes }
    private val writes = Mutex()

    val options = store.homeLayout.map { saved ->
        val layout = registry.resolveInstances(saved)
        layout.order.mapNotNull { id ->
            names[id]?.let { Option(id, it, id !in layout.hidden) }
        }
    }

    // Apply quick changes in order. A racing edit from another screen still has to pass the store's CAS.
    suspend fun setEnabled(id: String, enabled: Boolean) = writes.withLock {
        val saved = store.homeLayout.first()
        val layout = registry.resolveInstances(saved)
        val next = layout.setHidden(id, !enabled)
        if (next != layout) store.saveHomeLayout(saved, next.toConfig())
    }
}
