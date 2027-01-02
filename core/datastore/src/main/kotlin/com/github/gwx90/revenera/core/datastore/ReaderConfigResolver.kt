package com.github.gwx90.revenera.core.datastore

import com.github.gwx90.revenera.core.model.ReaderRules
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Three level reader setting resolution, identical to
 * `Settings.getReaderSetting` in v1:
 *
 * 1. the comic layer `comicSpecificSettings["$comicId@$sourceKey"]` when its
 *    `enabled` flag is true;
 * 2. the device layer `deviceSpecificSettings[deviceId]` when its `enabled`
 *    flag is true;
 * 3. the global reader setting.
 *
 * A missing key in an enabled layer falls through to the next level, so a comic
 * only overrides what the user explicitly changed for it.
 */
@Singleton
class ReaderConfigResolver @Inject constructor() {

    fun comicKey(comicId: String?, sourceKey: String?): String? =
        if (comicId.isNullOrBlank() || sourceKey.isNullOrBlank()) null else "$comicId@$sourceKey"

    fun resolve(
        settings: AppSettings,
        comicId: String?,
        sourceKey: String?,
        key: String,
        global: JsonElement,
    ): JsonElement {
        val comic = comicKey(comicId, sourceKey)?.let { settings.comicSpecificSettings[it] }
        val device = settings.deviceSpecificSettings[settings.deviceId]
        return ReaderRules.preference(
            global,
            device?.takeIf { it.isEnabledLayer() }?.get(key),
            comic?.takeIf { it.isEnabledLayer() }?.get(key),
        )
    }

    fun resolveBoolean(
        settings: AppSettings,
        comicId: String?,
        sourceKey: String?,
        key: String,
        global: Boolean,
    ): Boolean = resolve(settings, comicId, sourceKey, key, JsonPrimitive(global))
        .jsonPrimitive.booleanOrNull ?: global

    fun resolveInt(
        settings: AppSettings,
        comicId: String?,
        sourceKey: String?,
        key: String,
        global: Int,
    ): Int = resolve(settings, comicId, sourceKey, key, JsonPrimitive(global))
        .jsonPrimitive.intOrNull ?: global

    fun resolveFloat(
        settings: AppSettings,
        comicId: String?,
        sourceKey: String?,
        key: String,
        global: Float,
    ): Float = resolve(settings, comicId, sourceKey, key, JsonPrimitive(global))
        .jsonPrimitive.floatOrNull ?: global

    fun resolveString(
        settings: AppSettings,
        comicId: String?,
        sourceKey: String?,
        key: String,
        global: String,
    ): String = resolve(settings, comicId, sourceKey, key, JsonPrimitive(global))
        .jsonPrimitive.contentOrNull ?: global

    /** True when the comic layer is active for this comic. */
    fun hasComicOverrides(settings: AppSettings, comicId: String?, sourceKey: String?): Boolean =
        comicKey(comicId, sourceKey)
            ?.let { settings.comicSpecificSettings[it] }
            ?.isEnabledLayer() == true

    /** True when the device layer is active on this device. */
    fun hasDeviceOverrides(settings: AppSettings): Boolean =
        settings.deviceSpecificSettings[settings.deviceId]?.isEnabledLayer() == true

    private fun Map<String, JsonElement>.isEnabledLayer(): Boolean =
        this["enabled"]?.jsonPrimitive?.booleanOrNull == true
}
