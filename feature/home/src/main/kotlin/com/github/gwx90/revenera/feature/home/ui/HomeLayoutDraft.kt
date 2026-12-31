package com.github.gwx90.revenera.feature.home.ui

import com.github.gwx90.revenera.core.model.HomeLayoutConfig

/** Persist order and hidden together, including the positions of temporarily unavailable modules. */
internal data class HomeLayoutDraft(
    val order: List<String>,
    val hidden: Set<String>,
    val canSave: Boolean,
    private val available: Set<String>,
    private val hiddenByDefault: Set<String>,
    val copies: Map<String, String> = emptyMap(),
    private val packages: Set<String> = emptySet(),
    private val unplaced: Set<String> = emptySet(),
) {
    val visibleIds: List<String> get() = order.filter { it in available && it !in hidden }
    private val full get() = order.size - unplaced.size >= HomeLayoutConfig.MAX_INSTANCES
    fun hasRoom(id: String) = !full || id !in unplaced
    val addableIds: List<String> get() = order.filter { it in available && it in hidden && hasRoom(it) }
    val duplicableIds: List<String> get() = if (full) emptyList() else visibleIds.filter { it in packages }

    fun bind(saved: HomeLayoutConfig, installed: Set<String>) = copy(
        copies = saved.copies, packages = installed, unplaced = installed - saved.orderedIds.toSet(),
    )

    fun mapIds(transform: (String) -> String) = HomeLayoutDraft(
        order.map(transform), hidden.mapTo(mutableSetOf(), transform), canSave,
        available.mapTo(linkedSetOf(), transform), hiddenByDefault.mapTo(mutableSetOf(), transform),
    )

    fun toConfig(): HomeLayoutConfig {
        check(canSave)
        // The picker can list a package without allocating a persistent slot for it.
        val slots = order - unplaced
        val off = hidden - unplaced
        return HomeLayoutConfig(orderedIds = slots, hiddenIds = off, copies = copies,
            isCustomized = slots != HomeLayoutConfig.DEFAULT_ORDER || off.isNotEmpty())
    }

    fun setHidden(id: String, hide: Boolean): HomeLayoutDraft {
        if (!canSave || id !in available || (id in hidden) == hide || !hasRoom(id)) return this
        return copy(hidden = if (hide) hidden + id else hidden - id, unplaced = unplaced - id)
    }

    fun addCopy(id: String): HomeLayoutDraft {
        if (!canSave || id !in duplicableIds) return this
        val used = copies.filterValues { it == id }.keys.map(HomeLayoutConfig::copyNumber)
        val number = (2..HomeLayoutConfig.MAX_INSTANCES).firstOrNull { it !in used } ?: return this
        val slot = HomeLayoutConfig.newCopySlot(number)
        return copy(order = order + slot, available = available + slot, copies = copies + (slot to id))
    }

    fun remove(id: String): HomeLayoutDraft {
        if (!canSave || id !in available) return this
        if (id in copies) return copy(order = order - id, hidden = hidden - id, available = available - id,
            copies = copies - id, hiddenByDefault = hiddenByDefault - id)
        if (id !in packages) return this
        return copy(order = order - id + id, hidden = hidden + id, unplaced = unplaced + id)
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
        val remaining = available - copies.keys
        val reset = remaining.iterator()
        val kept = order - copies.keys
        return copy(
            order = kept.map { if (it in remaining) reset.next() else it },
            hidden = (kept.toSet() - remaining) + (hiddenByDefault - copies.keys),
            available = remaining, hiddenByDefault = hiddenByDefault - copies.keys,
            copies = emptyMap(), unplaced = packages,
        )
    }
}
