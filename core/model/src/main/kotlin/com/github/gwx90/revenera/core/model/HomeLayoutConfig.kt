package com.github.gwx90.revenera.core.model

import java.util.UUID

/** The version here describes the shared Kotlin/Rust resolver input, independent of the disk format. */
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

        /** Each legacy module owns one default instance, independent of its position or availability. */
        fun defaultInstanceId(moduleId: String): String = when (moduleId) {
            MODULE_DAILY -> "revenera.default.daily"
            MODULE_SHORTCUTS -> "revenera.default.shortcuts"
            MODULE_CONTINUE -> "revenera.default.continue"
            // Even a 96-byte or non-ASCII legacy key needs a stable, bounded ID the resolver accepts.
            else -> "local.i_" + UUID.nameUUIDFromBytes(moduleId.encodeToByteArray())
        }
    }
}
