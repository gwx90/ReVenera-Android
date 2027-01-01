package com.github.gwx90.revenera.core.storage

import com.github.gwx90.revenera.core.datastore.AppSettings
import com.github.gwx90.revenera.core.datastore.AppSettingsKeys as Keys
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.model.*
import kotlinx.serialization.json.*

private val modes = mapOf(
    "ltr" to ReaderMode.GALLERY_LEFT_TO_RIGHT, "rtl" to ReaderMode.GALLERY_RIGHT_TO_LEFT,
    "paged-vertical" to ReaderMode.GALLERY_TOP_TO_BOTTOM, "vertical" to ReaderMode.CONTINUOUS_TOP_TO_BOTTOM,
    "scroll-ltr" to ReaderMode.CONTINUOUS_LEFT_TO_RIGHT, "scroll-rtl" to ReaderMode.CONTINUOUS_RIGHT_TO_LEFT,
)
private val tabs = listOf("home", "favorites", "explore", "categories")
internal val modeKeys = modes.keys + setOf("", "spread", "spread-rtl")
internal val startKeys = tabs + listOf("", "follow", "library", "history")
internal fun modeName(key: String) = modes.entries.firstOrNull { it.value.key == key }?.key

internal fun AppSettings.portableSettings(includeExcluded: Boolean = false) = buildJsonObject {
    val excluded = if (includeExcluded) emptySet() else customSyncExcludedKeys
    putJsonObject("preferences") {
        if (Keys.THEME_MODE !in excluded) put("theme", themeMode.key)
        if (Keys.INITIAL_PAGE !in excluded) tabs.getOrNull(initialPage)?.let { put("start", it) }
        if (Keys.READER_MODE !in excluded) modeName(readerMode.key)?.let { put("mode", it) }
    }
    if (Keys.NEW_FAVORITE_ADD_TO !in excluded) put("insert", if (newFavoriteAddTo == NewFavoritePosition.START) "first" else "last")
    if (Keys.MOVE_FAVORITE_AFTER_READ !in excluded) put("order", when (moveFavoriteAfterRead) {
        MoveFavoriteAfterRead.NONE -> "keep"
        MoveFavoriteAfterRead.START -> "first"
        MoveFavoriteAfterRead.END -> "last"
    })
}

internal fun AppSettings.mergePortable(
    root: JsonObject, overrides: Map<String, String>, rollback: Boolean = false,
): AppSettings {
    val excluded = if (rollback) emptySet() else customSyncExcludedKeys
    val prefs = root["preferences"]?.jsonObject ?: JsonObject(emptyMap())
    val local = comicSpecificSettings.toMutableMap()
    if (rollback) {
        for ((key, value) in root.getValue("layers").jsonObject) {
            if (value === JsonNull) local.remove(key) else local[key] = value.jsonObject
        }
    } else if (Keys.COMIC_SPECIFIC_SETTINGS !in excluded && Keys.READER_MODE !in excluded) {
        for ((key, mode) in overrides) {
            val choice = modes[mode] ?: continue
            local[key] = local[key].orEmpty() + mapOf(
                AppSettingsStore.ENABLED to JsonPrimitive(true), Keys.READER_MODE to JsonPrimitive(choice.key),
            )
        }
    }
    fun <T> choose(key: String, old: T, new: T?) = if (key in excluded || new == null) old else new
    return copy(
        themeMode = choose(Keys.THEME_MODE, themeMode, ThemeMode.entries.find { it.key == prefs.str("theme") }),
        readerMode = choose(Keys.READER_MODE, readerMode, modes[prefs.str("mode")]),
        initialPage = choose(Keys.INITIAL_PAGE, initialPage, tabs.indexOf(prefs.str("start")).takeIf { it >= 0 }),
        newFavoriteAddTo = choose(Keys.NEW_FAVORITE_ADD_TO, newFavoriteAddTo, when (root.str("insert")) {
            "first" -> NewFavoritePosition.START
            "last" -> NewFavoritePosition.END
            else -> null
        }),
        moveFavoriteAfterRead = choose(Keys.MOVE_FAVORITE_AFTER_READ, moveFavoriteAfterRead, when (root.str("order")) {
            "first" -> MoveFavoriteAfterRead.START
            "last" -> MoveFavoriteAfterRead.END
            "keep" -> MoveFavoriteAfterRead.NONE
            else -> null
        }),
        comicSpecificSettings = local,
    )
}

// A preference explicitly excluded by the owner or unsupported on this
// platform must not be silently removed from another device's backup.
internal fun AppSettings.skippedPreferences(data: JsonObject): Int {
    val host = data.getValue("host").jsonObject
    val prefs = host["preferences"]?.jsonObject ?: JsonObject(emptyMap())
    val proposed = JsonObject(data + ("preferences" to prefs))
    val exported = mergePortable(proposed, emptyMap()).portableSettings()
    val global = exported.getValue("preferences").jsonObject
    val perBook = Keys.COMIC_SPECIFIC_SETTINGS !in customSyncExcludedKeys && Keys.READER_MODE !in customSyncExcludedKeys
    return prefs.count { (key, value) -> value.jsonPrimitive.content.isNotEmpty() && global[key] != value } +
        listOf("order", "insert").count { data.str(it).isNotEmpty() && data[it] != exported[it] } +
        host.rows("local").count { it.str("mode").isNotEmpty() && (!perBook || it.str("mode") !in modes) }
}
