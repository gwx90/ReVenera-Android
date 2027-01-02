package com.github.gwx90.revenera.core.datastore

import com.github.gwx90.revenera.core.model.DailySelection
import com.github.gwx90.revenera.core.model.ReaderMode
import com.github.gwx90.revenera.core.model.ThemeColorKey
import com.github.gwx90.revenera.core.model.ThemeMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AppSettingsStoreTest {

    private lateinit var env: TestStoreEnvironment

    @Before
    fun setUp() {
        env = TestStoreEnvironment()
    }

    @After
    fun tearDown() = env.close()

    @Test
    fun freshStoreExposesAllDefaults() = runBlocking {
        val settings = withTimeout(20_000) { env.settings.settings.first() }
        assertEquals(ThemeMode.SYSTEM, settings.themeMode)
        assertEquals(ThemeColorKey.SYSTEM, settings.color)
        assertEquals(2048, settings.cacheSize)
        assertEquals("system", settings.proxy)
        assertNull(settings.searchSources)
        assertTrue(env.settingsFile.exists())
    }

    @Test
    fun typedValuesRoundTrip() = runBlocking {
        env.settings.update { current ->
            current.copy(
                themeMode = ThemeMode.DARK,
                color = ThemeColorKey.CYAN,
                readerMode = ReaderMode.CONTINUOUS_LEFT_TO_RIGHT,
                comicTileScale = 1.25f,
                readerScrollSpeed = 2.5f,
                initialPage = 3,
                preloadImageCount = 12,
                blockedWords = listOf("spoiler", "nsfw"),
                explorePages = listOf("首页", "排行"),
                searchSources = listOf("picacg", "jm"),
                defaultSearchTarget = "_aggregated_",
                dailyRecommendations = DailySelection(true, listOf("picacg"), listOf("tag")),
                dnsOverrides = mapOf("example.com" to "1.2.3.4"),
                webdav = listOf("https://dav.example.com", "user", "pass"),
                dataVersion = 7,
                enableCustomImageProcessing = true,
                customImageProcessing = "custom-js",
                quickFavorite = "Favorites",
                followUpdatesFolder = "Following",
            )
        }

        val s = env.settings.current()
        assertEquals(ThemeMode.DARK, s.themeMode)
        assertEquals(ThemeColorKey.CYAN, s.color)
        assertEquals(ReaderMode.CONTINUOUS_LEFT_TO_RIGHT, s.readerMode)
        assertEquals(1.25f, s.comicTileScale, 0.0001f)
        assertEquals(2.5f, s.readerScrollSpeed, 0.0001f)
        assertEquals(3, s.initialPage)
        assertEquals(12, s.preloadImageCount)
        assertEquals(listOf("spoiler", "nsfw"), s.blockedWords)
        assertEquals(listOf("首页", "排行"), s.explorePages)
        assertEquals(listOf("picacg", "jm"), s.searchSources)
        assertEquals("_aggregated_", s.defaultSearchTarget)
        assertEquals(listOf("picacg"), s.dailyRecommendations.sources)
        assertEquals(listOf("tag"), s.dailyRecommendations.tags)
        assertEquals(mapOf("example.com" to "1.2.3.4"), s.dnsOverrides)
        assertEquals(listOf("https://dav.example.com", "user", "pass"), s.webdav)
        assertEquals(7, s.dataVersion)
        assertTrue(s.enableCustomImageProcessing)
        assertEquals("custom-js", s.customImageProcessing)
        assertEquals("Favorites", s.quickFavorite)
        assertEquals("Following", s.followUpdatesFolder)
    }

    @Test
    fun nullSettingsCanReturnToNull() = runBlocking {
        env.settings.update { it.copy(searchSources = listOf("picacg"), quickFavorite = "F") }
        assertEquals(listOf("picacg"), env.settings.current().searchSources)
        env.settings.update { it.copy(searchSources = null, quickFavorite = null) }
        assertNull(env.settings.current().searchSources)
        assertNull(env.settings.current().quickFavorite)
    }

    @Test
    fun deviceIdIsGeneratedAsUuidV4Once() = runBlocking {
        val first = env.settings.ensureDeviceId()
        assertTrue(
            "not a UUID v4: $first",
            Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$")
                .matches(first),
        )
        assertEquals(first, env.settings.ensureDeviceId())
        val fromFlow = withTimeout(20_000) { env.settings.settings.first().deviceId }
        assertEquals(first, fromFlow)
        // The generated id is persisted, not just cached in memory.
        assertEquals(first, env.settings.current().deviceId)
    }

    @Test
    fun searchHistoryIsLruCappedAtFifty() = runBlocking {
        repeat(55) { index -> env.settings.addSearchHistory("kw-$index") }
        var history = env.settings.searchHistory.first()
        assertEquals(50, history.size)
        assertEquals("kw-54", history.first())
        assertEquals("kw-5", history.last())
        assertFalse(history.contains("kw-0"))

        // Re-adding an existing term moves it to the front without duplicating.
        env.settings.addSearchHistory("kw-10")
        history = env.settings.searchHistory.first()
        assertEquals("kw-10", history.first())
        assertEquals(50, history.size)
        assertEquals(1, history.count { it == "kw-10" })

        env.settings.removeSearchHistory("kw-10")
        assertFalse(env.settings.searchHistory.first().contains("kw-10"))

        env.settings.clearSearchHistory()
        assertTrue(env.settings.searchHistory.first().isEmpty())

        // Blank input is ignored.
        env.settings.addSearchHistory("   ")
        assertTrue(env.settings.searchHistory.first().isEmpty())
    }

    @Test
    fun themeColorSelectionKeepsManualColor() = runBlocking {
        env.settings.selectThemeColor(ThemeColorKey.BLUE)
        var s = env.settings.current()
        assertEquals(ThemeColorKey.BLUE, s.color)
        assertEquals(ThemeColorKey.BLUE, s.manualColor)

        env.settings.selectThemeColor(ThemeColorKey.SYSTEM)
        s = env.settings.current()
        assertEquals(ThemeColorKey.SYSTEM, s.color)
        assertEquals(ThemeColorKey.BLUE, s.manualColor)

        env.settings.selectThemeColor(ThemeColorKey.RED)
        s = env.settings.current()
        assertEquals(ThemeColorKey.RED, s.color)
        assertEquals(ThemeColorKey.RED, s.manualColor)
    }

    @Test
    fun nonSyncableKeysMatchTheHardcodedList() {
        assertEquals(
            setOf(
                "proxy", "privateReading", "authorizationRequired", "customImageProcessing",
                "webdav", "disableSyncFields", "deviceId",
            ),
            env.settings.nonSyncableKeys(),
        )
    }

    @Test
    fun syncableKeysDropHardcodedAndCustomExclusions() = runBlocking {
        val base = AppSettings()
        val exported = env.settings.syncableKeys(base)
        assertEquals(AppSettingsKeys.ALL.size - 7, exported.size)
        exported.forEach { key -> assertFalse(key in env.settings.nonSyncableKeys()) }

        val withCustom = base.copy(disableSyncFields = " cacheSize , blockedWords ,, ")
        assertEquals(setOf("cacheSize", "blockedWords"), withCustom.customSyncExcludedKeys)
        val filteredKeys = env.settings.syncableKeys(withCustom)
        assertFalse("cacheSize" in filteredKeys)
        assertFalse("blockedWords" in filteredKeys)
        assertEquals(AppSettingsKeys.ALL.size - 9, filteredKeys.size)

        val raw = mapOf(
            "cacheSize" to "512",
            "theme_mode" to "dark",
            "proxy" to "direct",
            "deviceId" to "d",
            "readerMode" to "galleryLeftToRight",
        )
        val filtered = env.settings.filterForSync(raw, withCustom)
        assertEquals(setOf("theme_mode", "readerMode"), filtered.keys)
    }

    @Test
    fun readerScopeOverridesPersistAndReset() = runBlocking {
        val comicId = "123"
        env.settings.setEnabledComicSpecificSettings(comicId, "picacg", true)
        env.settings.setComicReaderSetting(
            comicId,
            "picacg",
            AppSettingsKeys.READER_MODE,
            JsonPrimitive("continuousTopToBottom"),
        )
        var s = env.settings.current()
        val comicLayer = s.comicSpecificSettings["123@picacg"]!!
        assertEquals(true, comicLayer["enabled"]!!.toString().toBoolean())
        assertEquals("\"continuousTopToBottom\"", comicLayer[AppSettingsKeys.READER_MODE].toString())

        env.settings.setEnabledDeviceSpecificSettings(true)
        env.settings.setDeviceReaderSetting(AppSettingsKeys.PRELOAD_IMAGE_COUNT, JsonPrimitive(9))
        s = env.settings.current()
        assertEquals("9", s.deviceSpecificSettings[s.deviceId]!![AppSettingsKeys.PRELOAD_IMAGE_COUNT].toString())

        env.settings.resetComicReaderSettings(comicId, "picacg")
        assertTrue(env.settings.current().comicSpecificSettings.isEmpty())
        env.settings.resetDeviceReaderSettings()
        assertTrue(env.settings.current().deviceSpecificSettings.isEmpty())
    }
}
