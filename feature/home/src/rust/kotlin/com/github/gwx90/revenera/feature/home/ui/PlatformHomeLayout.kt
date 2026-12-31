package com.github.gwx90.revenera.feature.home.ui

import com.github.gwx90.revenera.feature.home.BuildConfig
import com.github.gwx90.revenera.core.rustbridge.LayoutConfig
import com.github.gwx90.revenera.core.rustbridge.LayoutEntry
import com.github.gwx90.revenera.core.rustbridge.resolveLayout
import java.util.logging.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

/** Only the opt-in build links the bridge. Persistence and editing remain in the Android host. */
private val rustHomeLayoutResolver = HomeLayoutResolver { entries, config ->
    val result = resolveLayout(
        entries.map { LayoutEntry(it.id, it.hiddenByDefault) },
        LayoutConfig(config.schemaVersion, config.orderedIds, config.hiddenIds.toList(), config.isCustomized),
    )
    val draft = HomeLayoutDraft(
        result.order, result.hidden.toSet(), result.canSave,
        entries.mapTo(linkedSetOf()) { it.id },
        entries.filter { it.hiddenByDefault }.mapTo(mutableSetOf()) { it.id },
    )
    check(draft.visibleIds == result.visibleIds && draft.addableIds == result.addableIds)
    draft
}

internal val platformHomeLayoutResolver: HomeLayoutResolver = HomeLayoutRollout(
    native = rustHomeLayoutResolver,
    compareOn = if (BuildConfig.COMPARE_HOME_LAYOUT) Dispatchers.Default.limitedParallelism(1).asExecutor() else null,
) { status -> Logger.getLogger("ReVeneraLayout").info(status.name) }
