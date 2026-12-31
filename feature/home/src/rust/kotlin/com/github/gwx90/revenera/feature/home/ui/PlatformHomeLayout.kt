package com.github.gwx90.revenera.feature.home.ui

import com.github.gwx90.revenera.core.rustbridge.LayoutConfig
import com.github.gwx90.revenera.core.rustbridge.LayoutEntry
import com.github.gwx90.revenera.core.rustbridge.resolveLayout

/** Only the opt-in build links the bridge. Persistence and editing remain in the Android host. */
internal val platformHomeLayoutResolver = HomeLayoutResolver { entries, config ->
    val result = resolveLayout(
        entries.map { LayoutEntry(it.id, it.hiddenByDefault) },
        LayoutConfig(config.schemaVersion, config.orderedIds, config.hiddenIds.toList(), config.isCustomized),
    )
    HomeLayoutDraft(
        result.order, result.hidden.toSet(), result.canSave,
        entries.mapTo(linkedSetOf()) { it.id },
        entries.filter { it.hiddenByDefault }.mapTo(mutableSetOf()) { it.id },
    )
}
