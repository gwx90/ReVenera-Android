package com.github.gwx90.revenera.feature.home.ui

import com.github.gwx90.revenera.core.model.HomeLayoutConfig

/** Persist order and hidden together, including the positions of temporarily unavailable modules. */
internal data class HomeLayoutDraft(
    val order: List<String>,
    val hidden: Set<String>,
    val canSave: Boolean,
    private val available: Set<String>,
    private val hiddenByDefault: Set<String>,
) {
    val visibleIds: List<String> get() = order.filter { it in available && it !in hidden }
    val addableIds: List<String> get() = order.filter { it in available && it in hidden }

    fun mapIds(transform: (String) -> String) = HomeLayoutDraft(
        order.map(transform), hidden.mapTo(mutableSetOf(), transform), canSave,
        available.mapTo(linkedSetOf(), transform), hiddenByDefault.mapTo(mutableSetOf(), transform),
    )

    fun toConfig(): HomeLayoutConfig {
        check(canSave)
        return HomeLayoutConfig(orderedIds = order, hiddenIds = hidden,
            isCustomized = order != HomeLayoutConfig.DEFAULT_ORDER || hidden.isNotEmpty())
    }

    fun setHidden(id: String, hide: Boolean): HomeLayoutDraft {
        if (!canSave || id !in available || (id in hidden) == hide) return this
        return copy(hidden = if (hide) hidden + id else hidden - id)
    }

    /** Drag and accessibility actions both target another visible ID, never a saved list index. */
    fun move(id: String, targetId: String): HomeLayoutDraft {
        if (!canSave || id == targetId) return this
        val visible = visibleIds.toMutableList()
        val target = visible.indexOf(targetId)
        if (target < 0 || !visible.remove(id)) return this
        visible.add(target, id)
        val reordered = visible.iterator()
        return copy(order = order.map { if (it in available && it !in hidden) reordered.next() else it })
    }

    fun restoreDefaults(): HomeLayoutDraft {
        if (!canSave) return this
        // The registry's insertion order is B, independent of the current draft.
        val reset = available.iterator()
        return copy(
            order = order.map { if (it in available) reset.next() else it },
            hidden = (hidden - available) + hiddenByDefault,
        )
    }
}
