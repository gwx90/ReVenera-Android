package com.github.gwx90.revenera.core.datastore

import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class SettingsSnapshotTest {
    private val env = TestStoreEnvironment()
    private val store = env.settings
    @After fun close() = env.close()

    @Test fun legacyHistoryAndRestoredHistoryUseTheSameRulesAfterReopening() = runBlocking {
        val legacy = """[" 风 ","","风",null,{},false,"https://books.example/007","Wind","wind","  "]"""
        env.settingsDataStore.edit { it[Prefs.SEARCH_HISTORY] = legacy }
        val expected = listOf("风", "Wind", "wind")
        assertEquals(expected, store.searchHistory.first())
        val sanitized = JsonArray(expected.map(::JsonPrimitive))
        assertEquals(sanitized, store.backupSnapshot()["searchHistory"])
        store.clearSearchHistory()
        store.restoreSnapshot(Json.parseToJsonElement("""{"searchHistory":$legacy}""").jsonObject)
        assertEquals(expected, store.searchHistory.first())
        store.addSearchHistory(" wind ")
        store.addSearchHistory("https://books.example/007")
        store.removeSearchHistory("风")
        store.update { it.copy(privateReading = true) }
        store.addSearchHistory("secret")
        val reopened = env.reopen()
        try {
            assertEquals(listOf("wind", "Wind"), reopened.settings.searchHistory.first())
            reopened.settings.clearSearchHistory()
            assertEquals(JsonArray(emptyList()), reopened.settings.backupSnapshot()["searchHistory"])
        } finally {
            reopened.close()
        }
    }

    @Test fun restoreCannotReplaceLocalSecretsOrExcludedReaderValues() = runBlocking {
        store.update {
            it.copy(deviceId = "here", webdav = listOf("https://nas.lan", "me", "local"),
                disableSyncFields = "language,searchHistory,preloadImageCount",
                deviceSpecificSettings = mapOf("here" to mapOf("preloadImageCount" to JsonPrimitive(6))),
                comicSpecificSettings = mapOf("book@jm" to mapOf("enabled" to JsonPrimitive(true),
                    "preloadImageCount" to JsonPrimitive(7))))
        }
        store.addSearchHistory("here")
        val data = store.backupSnapshot()
        assertFalse(data.containsKey("searchHistory"))
        assertFalse(data.toString().contains("preloadImageCount"))
        val incoming = Json.parseToJsonElement("""{
            "settings":{"deviceId":"there","webdav":["x","y","z"],"proxy":"wrong","authorizationRequired":true,
              "customImageProcessing":"script","disableSyncFields":"","language":"en-US","preloadImageCount":15,
              "deviceSpecificSettings":{"elsewhere":{"enabled":true}},
              "comicSpecificSettings":{"book@jm":{"enabled":true,"preloadImageCount":14,"showSystemStatusBar":true}}},
            "searchHistory":["there"]
        }""").jsonObject
        store.restoreSnapshot(incoming)
        val after = store.current()
        assertEquals("here", after.deviceId)
        assertEquals("local", after.webdav.last())
        assertEquals("system", after.proxy)
        assertFalse(after.authorizationRequired)
        assertEquals(DEFAULT_CUSTOM_IMAGE_PROCESSING, after.customImageProcessing)
        assertEquals("system", after.language)
        assertEquals(listOf("here"), store.searchHistory.first())
        assertEquals(JsonPrimitive(6), after.deviceSpecificSettings["here"]?.get("preloadImageCount"))
        assertEquals(JsonPrimitive(7), after.comicSpecificSettings["book@jm"]?.get("preloadImageCount"))
        assertEquals(JsonPrimitive(true), after.comicSpecificSettings["book@jm"]?.get("showSystemStatusBar"))
    }

    @Test fun manualRestoreNeverReducesVersionAndNullClearsExplicitSearchChoice() = runBlocking {
        store.update { it.copy(dataVersion = 8, searchSources = listOf("jm")) }
        store.restoreSnapshot(Json.parseToJsonElement("""{"settings":{"dataVersion":7,"searchSources":null}}""").jsonObject)
        assertEquals(8, store.current().dataVersion)
        assertNull(store.current().searchSources)
    }
}
