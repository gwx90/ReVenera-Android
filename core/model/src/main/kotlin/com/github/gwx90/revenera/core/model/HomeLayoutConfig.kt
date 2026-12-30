package com.github.gwx90.revenera.core.model

/** Stable module IDs retain their positions even while hidden or temporarily unavailable. */
data class HomeLayoutConfig(
    val schemaVersion: Int = SCHEMA_VERSION,
    val orderedIds: List<String> = DEFAULT_ORDER,
    val hiddenIds: Set<String> = emptySet(),
    val isCustomized: Boolean = false,
) {
    companion object {
        const val SCHEMA_VERSION = 1
        const val MODULE_DAILY = "revenera.daily_recommendations"
        const val MODULE_SHORTCUTS = "revenera.shortcuts"
        const val MODULE_CONTINUE = "revenera.continue_reading"
        val DEFAULT_ORDER = listOf(MODULE_DAILY, MODULE_SHORTCUTS, MODULE_CONTINUE)
        val DEFAULT_B = HomeLayoutConfig()
    }
}
