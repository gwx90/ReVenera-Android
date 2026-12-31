package com.github.gwx90.revenera.feature.home.ui

import com.github.gwx90.revenera.core.model.HomeLayoutConfig

internal val homeModuleIdPattern = Regex("""[a-zA-Z0-9_-]+(?:\.[a-zA-Z0-9_-]+)+""")

/** Unique registered IDs in default order. Trust and registration stay with the host. */
internal data class HomeLayoutEntry(val id: String, val hiddenByDefault: Boolean)

internal fun interface HomeLayoutResolver {
    fun resolve(entries: List<HomeLayoutEntry>, config: HomeLayoutConfig): HomeLayoutDraft
}

internal object KotlinHomeLayoutResolver : HomeLayoutResolver {
    override fun resolve(entries: List<HomeLayoutEntry>, config: HomeLayoutConfig): HomeLayoutDraft {
        val ids = entries.mapTo(linkedSetOf()) { it.id }
        val hiddenByDefault = entries.filter { it.hiddenByDefault }.mapTo(mutableSetOf()) { it.id }
        val saved = if (config.schemaVersion == HomeLayoutConfig.SCHEMA_VERSION && config.isCustomized) {
            (config.orderedIds + config.hiddenIds).filterTo(linkedSetOf(), homeModuleIdPattern::matches)
        } else emptySet()
        val canSave = config.schemaVersion <= HomeLayoutConfig.SCHEMA_VERSION
        if (saved.isEmpty()) {
            return HomeLayoutDraft(ids.toList(), hiddenByDefault, canSave, ids, hiddenByDefault)
        }
        val added = ids - saved
        return HomeLayoutDraft(
            saved.toList() + added, config.hiddenIds.intersect(saved) + added, canSave, ids, hiddenByDefault,
        )
    }
}
