package com.github.gwx90.revenera.core.datastore

import androidx.datastore.preferences.core.*
import com.github.gwx90.revenera.core.rustbridge.searchHistory
import kotlinx.serialization.json.*

/** Same wire types for the editor, Flutter settings and native backups. */
private val arrays = setOf("explore_pages", "categories", "favorites", "searchSources", "blockedWords", "blockedCommentWords", "webdav")
private val objects = setOf("dnsOverrides", "comicSpecificSettings", "deviceSpecificSettings", "dailyRecommendations")
private val nullableKeys = setOf("defaultSearchTarget", "quickFavorite", "followUpdatesFolder", "searchSources")

fun AppSettings.values(): JsonObject {
    val prefs = mutablePreferencesOf().apply { writeAppSettings(this@values) }.asMap()
    return buildJsonObject {
        for ((key, value) in prefs) {
            put(key.name, when (value) {
                is Boolean -> JsonPrimitive(value)
                is Number -> JsonPrimitive(value)
                else -> if (key.name in arrays || key.name in objects) Json.parseToJsonElement(value.toString())
                    else JsonPrimitive(value.toString())
            })
        }
        for (key in nullableKeys) if (stringPreferencesKey(key) !in prefs) put(key, JsonNull)
    }
}

fun AppSettings.patch(changes: Map<String, JsonElement>): AppSettings {
    val prefs = mutablePreferencesOf().apply { writeAppSettings(this@patch) }
    val types = prefs.asMap().mapKeys { it.key.name }
    for ((key, v) in changes) {
        if (key !in AppSettingsKeys.ALL) continue
        if (v == JsonNull) {
            if (key in nullableKeys) prefs.remove(stringPreferencesKey(key))
            continue
        }
        when (types[key]) {
            is Boolean -> prefs[booleanPreferencesKey(key)] = v.jsonPrimitive.boolean
            is Int -> prefs[intPreferencesKey(key)] = v.jsonPrimitive.int
            is Float -> prefs[floatPreferencesKey(key)] = v.jsonPrimitive.float.also { require(it.isFinite()) }
            else -> prefs[stringPreferencesKey(key)] = when (key) {
                in arrays -> v.jsonArray.toString()
                in objects -> v.jsonObject.toString()
                else -> v.jsonPrimitive.content
            }
        }
    }
    return prefs.toAppSettings()
}

// With no local state this is the export projection. On import, excluded overrides must
// also survive replacing the surrounding per-book or per-device map.
private fun Map<String, JsonElement>.filtered(excluded: Set<String>, local: AppSettings? = null): JsonObject =
    JsonObject((this - excluded).mapValues { (key, value) ->
        val previous = when (key) {
            "deviceSpecificSettings" -> local?.deviceSpecificSettings
            "comicSpecificSettings" -> local?.comicSpecificSettings
            else -> return@mapValues value
        }
        val layers = value.jsonObject.mapValues { JsonObject(it.value.jsonObject - excluded) }.toMutableMap()
        for ((id, layer) in previous.orEmpty()) {
            val retained = layer.filterKeys { it in excluded }
            if (retained.isEmpty()) continue
            val incoming = layers[id] ?: layer.filterKeys { it == AppSettingsStore.ENABLED }
            layers[id] = JsonObject(incoming + retained)
        }
        JsonObject(layers)
    })

internal fun Preferences.searchEntries(
    add: String? = null, remove: String? = null, clear: Boolean = false,
    incoming: JsonArray? = null,
): List<String> {
    val entries = incoming ?: this[Prefs.SEARCH_HISTORY]?.let {
        runCatching { SettingsJson.json.parseToJsonElement(it) as? JsonArray }.getOrNull()
    }
    val keywords = entries.orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content }
    return searchHistory(keywords, add, remove, clear)
}

internal fun Preferences.snapshot(includeVersion: Boolean = true): JsonObject {
    val settings = toAppSettings()
    val excluded = AppSettingsStore.NON_SYNCABLE_KEYS + settings.customSyncExcludedKeys
    return buildJsonObject {
        put("settings", settings.values().filtered(if (includeVersion) excluded else excluded + AppSettingsKeys.DATA_VERSION))
        if ("searchHistory" !in excluded) {
            put("searchHistory", JsonArray(this@snapshot.searchEntries().map(::JsonPrimitive)))
        }
    }
}

internal fun MutablePreferences.restore(snapshot: JsonObject, version: Int?) {
    val current = toAppSettings()
    val excluded = AppSettingsStore.NON_SYNCABLE_KEYS + current.customSyncExcludedKeys
    val restored = current.patch(snapshot["settings"]?.jsonObject.orEmpty().filtered(excluded, current))
    writeAppSettings(restored.copy(dataVersion = version ?: maxOf(current.dataVersion, restored.dataVersion)))
    if ("searchHistory" !in excluded) (snapshot["searchHistory"] as? JsonArray)?.let { array ->
        this[Prefs.SEARCH_HISTORY] = SettingsJson.encodeStringList(
            searchEntries(incoming = array),
        )
    }
}
