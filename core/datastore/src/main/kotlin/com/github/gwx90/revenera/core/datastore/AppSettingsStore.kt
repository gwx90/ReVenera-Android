package com.github.gwx90.revenera.core.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.github.gwx90.revenera.core.datastore.di.SettingsPreferences
import com.github.gwx90.revenera.core.model.ThemeColorKey
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * `settings.preferences_pb` access point for app settings and the
 * device-bound LRU search history.
 *
 * First collection generates the UUID v4 `deviceId` exactly once, matching the
 * v1 behaviour where an empty id is replaced on startup.
 */
@Singleton
class AppSettingsStore @Inject constructor(
    @SettingsPreferences private val dataStore: DataStore<Preferences>,
) {
    @Volatile
    private var cachedDeviceId: String? = null

    val settings: Flow<AppSettings> = flow {
        ensureDeviceId()
        emitAll(dataStore.data.map { it.toAppSettings() })
    }

    /** Lightweight slice for the theme/navigation shell. */
    val appearance: Flow<AppearanceSettings> = settings.map { AppearanceSettings.from(it) }

    /** Search history, most recent first, at most [MAX_SEARCH_HISTORY] entries. */
    val searchHistory: Flow<List<String>> = dataStore.data.map {
        SettingsJson.decodeStringList(it[Prefs.SEARCH_HISTORY])
    }

    suspend fun current(): AppSettings {
        ensureDeviceId()
        return dataStore.data.first().toAppSettings()
    }

    // Digests that have not yet been associated with an installed source.
    // Kept out of AppSettings, .venera and automatic WebDAV snapshots.
    private val bookmarks = stringPreferencesKey("unresolvedPortableBookmarks")
    private val plans = stringPreferencesKey("unresolvedPortablePlans")
    private val exclusions = stringSetPreferencesKey("portableExclusions")

    /** A local choice shared by the file picker and manual WebDAV. Never part of a backup. */
    val portableExclusions: Flow<Set<String>> = dataStore.data.map {
        it[exclusions].orEmpty().toSet()
    }.distinctUntilChanged()

    suspend fun setPortableExclusions(values: Set<String>) {
        dataStore.edit { it[exclusions] = values.toSet() }
    }

    suspend fun portablePlans(): String = dataStore.data.first()[plans].orEmpty()

    suspend fun pendingBookmarks(): String = dataStore.data.first()[bookmarks].orEmpty()

    suspend fun consumeBookmarks(expected: String, next: String) {
        dataStore.edit { prefs -> if (prefs[bookmarks] == expected) prefs[bookmarks] = next }
    }

    suspend fun applyPortable(pending: String, chapters: String? = null, transform: (AppSettings) -> AppSettings) {
        dataStore.edit { prefs ->
            prefs.writeAppSettings(transform(prefs.toAppSettings()))
            prefs[bookmarks] = pending
            if (chapters != null) prefs[plans] = chapters
        }
    }

    /** Reads the settings, applies [transform], and persists every key atomically. */
    suspend fun update(transform: (AppSettings) -> AppSettings) {
        ensureDeviceId()
        dataStore.edit { prefs ->
            prefs.writeAppSettings(transform(prefs.toAppSettings()))
        }
    }

    /**
     * Generates and persists the device id when missing; safe to call from
     * several coroutines because the write is idempotent.
     */
    suspend fun ensureDeviceId(): String {
        cachedDeviceId?.let { return it }
        val existing = dataStore.data.first()[Prefs.DEVICE_ID]
        if (!existing.isNullOrBlank()) {
            cachedDeviceId = existing
            return existing
        }
        val generated = UUID.randomUUID().toString()
        dataStore.edit { prefs ->
            if (prefs[Prefs.DEVICE_ID].isNullOrBlank()) {
                prefs[Prefs.DEVICE_ID] = generated
            }
        }
        val persisted = dataStore.data.first()[Prefs.DEVICE_ID] ?: generated
        cachedDeviceId = persisted
        return persisted
    }

    suspend fun setThemeMode(mode: com.github.gwx90.revenera.core.model.ThemeMode) {
        update { it.copy(themeMode = mode) }
    }

    /** Mirrors v1: selecting "system" keeps the last manual colour for later. */
    suspend fun selectThemeColor(color: ThemeColorKey) {
        update { settings ->
            when {
                color == settings.color -> settings
                color.isSystem -> settings.copy(color = color, manualColor = settings.color)
                else -> settings.copy(color = color, manualColor = color)
            }
        }
    }

    suspend fun addSearchHistory(keyword: String) {
        val normalized = keyword.trim()
        if (normalized.isEmpty()) return
        dataStore.edit { prefs ->
            val current = SettingsJson.decodeStringList(prefs[Prefs.SEARCH_HISTORY])
            val next = ArrayList<String>(minOf(current.size + 1, MAX_SEARCH_HISTORY))
            next.add(normalized)
            current.forEach { if (it != normalized && next.size < MAX_SEARCH_HISTORY) next.add(it) }
            prefs[Prefs.SEARCH_HISTORY] = SettingsJson.encodeStringList(next)
        }
    }

    suspend fun removeSearchHistory(keyword: String) {
        dataStore.edit { prefs ->
            val next = SettingsJson.decodeStringList(prefs[Prefs.SEARCH_HISTORY])
                .filterNot { it == keyword }
            prefs[Prefs.SEARCH_HISTORY] = SettingsJson.encodeStringList(next)
        }
    }

    suspend fun clearSearchHistory() {
        dataStore.edit { prefs -> prefs[Prefs.SEARCH_HISTORY] = SettingsJson.encodeStringList(emptyList()) }
    }

    // ---- per comic / per device reader overrides -------------------------

    fun comicSettingsKey(comicId: String, sourceKey: String): String = "$comicId@$sourceKey"

    suspend fun setComicReaderSetting(
        comicId: String,
        sourceKey: String,
        key: String,
        value: JsonElement,
    ) = update { settings ->
        val scopeKey = comicSettingsKey(comicId, sourceKey)
        val layer = settings.comicSpecificSettings[scopeKey].orEmpty().toMutableMap()
        layer[key] = value
        settings.copy(comicSpecificSettings = settings.comicSpecificSettings + (scopeKey to layer))
    }

    suspend fun setEnabledComicSpecificSettings(comicId: String, sourceKey: String, enabled: Boolean) =
        setComicReaderSetting(comicId, sourceKey, ENABLED, JsonPrimitive(enabled))

    suspend fun resetComicReaderSettings(comicId: String, sourceKey: String) = update { settings ->
        settings.copy(
            comicSpecificSettings = settings.comicSpecificSettings -
                comicSettingsKey(comicId, sourceKey),
        )
    }

    suspend fun setDeviceReaderSetting(key: String, value: JsonElement) = update { settings ->
        val deviceId = settings.deviceId.ifEmpty { cachedDeviceId.orEmpty() }
        val layer = settings.deviceSpecificSettings[deviceId].orEmpty().toMutableMap()
        layer[key] = value
        settings.copy(deviceSpecificSettings = settings.deviceSpecificSettings + (deviceId to layer))
    }

    suspend fun setEnabledDeviceSpecificSettings(enabled: Boolean) =
        setDeviceReaderSetting(ENABLED, JsonPrimitive(enabled))

    suspend fun resetDeviceReaderSettings() = update { settings ->
        settings.copy(deviceSpecificSettings = settings.deviceSpecificSettings - settings.deviceId)
    }

    // Observe exactly what a backup would send, excluding the acknowledgement of the last PUT.
    val syncContent: Flow<JsonObject> = dataStore.data.map { it.snapshot(includeVersion = false) }.distinctUntilChanged()

    suspend fun backupSnapshot(): JsonObject = dataStore.data.first().snapshot()

    suspend fun restoreSnapshot(snapshot: JsonObject, version: Int? = null, pendingBookmarks: String? = null) {
        dataStore.edit {
            it.restore(snapshot, version)
            if (pendingBookmarks != null) it[bookmarks] = pendingBookmarks
        }
    }

    // ---- sync helpers ---------------------------------------------------

    /**
     * Fields that never leave the device, hardcoded exactly as in v1
     * (`Appdata._disableSync`).
     */
    fun nonSyncableKeys(): Set<String> = NON_SYNCABLE_KEYS

    /** Keys a WebDAV / `.venera` export may carry, after both exclusions. */
    fun syncableKeys(settings: AppSettings): List<String> {
        val excluded = NON_SYNCABLE_KEYS + settings.customSyncExcludedKeys
        return AppSettingsKeys.ALL.filterNot { it in excluded }
    }

    /** Filters a raw key/value export by the hardcoded and user exclusions. */
    fun filterForSync(
        entries: Map<String, String>,
        settings: AppSettings,
    ): Map<String, String> {
        val excluded = NON_SYNCABLE_KEYS + settings.customSyncExcludedKeys
        return entries.filterKeys { it !in excluded }
    }

    companion object {
        const val MAX_SEARCH_HISTORY: Int = 50

        const val ENABLED: String = "enabled"

        /** Settings always excluded from sync, regardless of the user's exclusions. */
        val NON_SYNCABLE_KEYS: Set<String> = linkedSetOf(
            AppSettingsKeys.PROXY,
            AppSettingsKeys.PRIVATE_READING,
            AppSettingsKeys.AUTHORIZATION_REQUIRED,
            AppSettingsKeys.CUSTOM_IMAGE_PROCESSING,
            AppSettingsKeys.WEBDAV,
            AppSettingsKeys.DISABLE_SYNC_FIELDS,
            AppSettingsKeys.DEVICE_ID,
        )
    }
}
