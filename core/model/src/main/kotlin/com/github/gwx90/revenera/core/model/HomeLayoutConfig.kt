package com.github.gwx90.revenera.core.model

import com.github.gwx90.revenera.core.rustbridge.LayoutConfig
import com.github.gwx90.revenera.core.rustbridge.forgetLayoutPackage
import com.github.gwx90.revenera.core.rustbridge.layoutCopyNumber
import com.github.gwx90.revenera.core.rustbridge.layoutLimit
import java.util.UUID

/** The version here describes the shared Rust resolver input, independent of the disk format. */
data class HomeLayoutConfig(
    val schemaVersion: Int = SCHEMA_VERSION,
    val orderedIds: List<String> = DEFAULT_ORDER,
    val hiddenIds: Set<String> = emptySet(),
    val isCustomized: Boolean = false,
    // Additional slots only. The '@' prefix separates editor keys from valid package names.
    val copies: Map<String, String> = emptyMap(),
) {
    fun instanceId(slot: String): String = if (slot in copies) slot.removePrefix("@") else defaultInstanceId(slot)

    fun forgettingPackage(id: String): HomeLayoutConfig {
        val result = forgetLayoutPackage(
            LayoutConfig(schemaVersion, orderedIds, hiddenIds.toList(), isCustomized), copies, id, DEFAULT_ORDER,
        )
        return copy(orderedIds = result.orderedIds, hiddenIds = result.hiddenIds.toSet(),
            isCustomized = result.isCustomized, copies = copies.filterKeys { it in result.orderedIds })
    }

    companion object {
        const val SCHEMA_VERSION = 1
        val MAX_INSTANCES by lazy { layoutLimit() }
        const val MODULE_DAILY = "revenera.daily_recommendations"
        const val MODULE_SHORTCUTS = "revenera.shortcuts"
        const val MODULE_CONTINUE = "revenera.continue_reading"
        val DEFAULT_ORDER = listOf(MODULE_DAILY, MODULE_SHORTCUTS, MODULE_CONTINUE)
        val DEFAULT_B = HomeLayoutConfig()

        fun copyNumber(slot: String): Int? = layoutCopyNumber(slot)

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
