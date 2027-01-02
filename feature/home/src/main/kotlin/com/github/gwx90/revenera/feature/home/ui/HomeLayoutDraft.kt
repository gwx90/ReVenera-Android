package com.github.gwx90.revenera.feature.home.ui

import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import com.github.gwx90.revenera.core.rustbridge.LayoutChange
import com.github.gwx90.revenera.core.rustbridge.LayoutConfig
import com.github.gwx90.revenera.core.rustbridge.LayoutEntry
import com.github.gwx90.revenera.core.rustbridge.LayoutSlots
import com.github.gwx90.revenera.core.rustbridge.editSlots
import com.github.gwx90.revenera.core.rustbridge.layoutChoices
import com.github.gwx90.revenera.core.rustbridge.resetSlots
import com.github.gwx90.revenera.core.rustbridge.resolveLayout

/** One immutable projection per draft. Drawing a card never re-enters the native bridge. */
@ConsistentCopyVisibility
internal data class HomeLayoutDraft private constructor(private val slots: LayoutSlots) {
    private val choices = layoutChoices(slots, HomeLayoutConfig.DEFAULT_ORDER)
    val order get() = slots.order
    val hidden = slots.hidden.toSet()
    val canSave get() = slots.canSave
    val copies get() = slots.copies
    val visibleIds get() = choices.visibleIds
    val addableIds get() = choices.addableIds
    val duplicableIds get() = choices.duplicableIds
    fun hasRoom(id: String) = id !in choices.blockedIds

    fun toConfig(): HomeLayoutConfig {
        check(canSave)
        return with(choices.placement) {
            HomeLayoutConfig(schemaVersion, orderedIds, hiddenIds.toSet(), isCustomized, copies)
        }
    }

    private fun updated(next: LayoutSlots): HomeLayoutDraft {
        // Hidden IDs are a set on disk. Their edit sequence is irrelevant to draft equality.
        val snapshot = next.copy(hidden = next.hidden.sorted())
        return if (snapshot == slots) this else HomeLayoutDraft(snapshot)
    }

    fun setHidden(id: String, hide: Boolean) =
        updated(editSlots(slots, if (hide) LayoutChange.HIDE else LayoutChange.SHOW, id, ""))

    fun addCopy(id: String): HomeLayoutDraft {
        val number = choices.nextNumbers[id] ?: return this
        return updated(editSlots(slots, LayoutChange.COPY, id, HomeLayoutConfig.newCopySlot(number)))
    }

    fun remove(id: String) = updated(editSlots(slots, LayoutChange.REMOVE, id, ""))
    fun move(id: String, targetId: String) = updated(editSlots(slots, LayoutChange.MOVE, id, targetId))
    fun restoreDefaults() = updated(resetSlots(slots))

    companion object {
        /** V1 validates module IDs. V2 maps opaque legacy names to their stable instance IDs first. */
        fun resolve(
            entries: List<LayoutEntry>,
            config: HomeLayoutConfig,
            saved: HomeLayoutConfig = HomeLayoutConfig.DEFAULT_B,
            installed: Set<String> = emptySet(),
            slot: (String) -> String = { it },
        ): HomeLayoutDraft {
            val result = resolveLayout(entries, LayoutConfig(
                config.schemaVersion, config.orderedIds, config.hiddenIds.toList(), config.isCustomized,
            ))
            return HomeLayoutDraft(LayoutSlots(
                result.order.map(slot), result.hidden.map(slot).sorted(), result.canSave,
                entries.map { slot(it.id) }, entries.filter { it.hiddenByDefault }.map { slot(it.id) },
                saved.copies.toMap(), installed.toList(), (installed - saved.orderedIds.toSet()).toList(),
            ))
        }
    }
}
