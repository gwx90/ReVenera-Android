package com.github.gwx90.revenera.core.model

import java.util.UUID

/** The version here describes the shared Kotlin/Rust resolver input, independent of the disk format. */
data class HomeLayoutConfig(
    val schemaVersion: Int = SCHEMA_VERSION,
    val orderedIds: List<String> = DEFAULT_ORDER,
    val hiddenIds: Set<String> = emptySet(),
    val isCustomized: Boolean = false,
    // Additional slots only. The '@' prefix separates editor keys from valid package names.
    val copies: Map<String, String> = emptyMap(),
) {
    fun instanceId(slot: String): String = if (slot in copies) slot.removePrefix("@") else defaultInstanceId(slot)

    companion object {
        const val SCHEMA_VERSION = 1
        const val MAX_INSTANCES = 128
        const val MODULE_DAILY = "revenera.daily_recommendations"
        const val MODULE_SHORTCUTS = "revenera.shortcuts"
        const val MODULE_CONTINUE = "revenera.continue_reading"
        val DEFAULT_ORDER = listOf(MODULE_DAILY, MODULE_SHORTCUTS, MODULE_CONTINUE)
        val DEFAULT_B = HomeLayoutConfig()

        private val copyPattern = Regex("""@local\.copy_([1-9][0-9]{0,2})_[a-f0-9]{32}""")
        fun copyNumber(slot: String): Int? = copyPattern.matchEntire(slot)?.groupValues?.get(1)?.toInt()
            ?.takeIf { it in 2..MAX_INSTANCES }

        fun newCopySlot(number: Int): String {
            require(number in 2..MAX_INSTANCES)
            // A recreated copy may reuse its display number, never its identity or authorization.
            return "@local.copy_${number}_" + UUID.randomUUID().toString().replace("-", "")
        }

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
