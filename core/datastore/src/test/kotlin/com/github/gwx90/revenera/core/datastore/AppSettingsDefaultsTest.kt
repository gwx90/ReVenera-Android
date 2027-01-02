package com.github.gwx90.revenera.core.datastore

import androidx.datastore.preferences.core.mutablePreferencesOf
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import com.github.gwx90.revenera.core.model.ComicDisplayMode
import com.github.gwx90.revenera.core.model.ComicListDisplayMode
import com.github.gwx90.revenera.core.model.FavoriteClickAction
import com.github.gwx90.revenera.core.model.LanguageFilter
import com.github.gwx90.revenera.core.model.LongPressZoomPosition
import com.github.gwx90.revenera.core.model.MoveFavoriteAfterRead
import com.github.gwx90.revenera.core.model.NewFavoritePosition
import com.github.gwx90.revenera.core.model.QuickCollectImageMode
import com.github.gwx90.revenera.core.model.ReaderMode
import com.github.gwx90.revenera.core.model.ThemeColorKey
import com.github.gwx90.revenera.core.model.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSettingsDefaultsTest {

    @Test
    fun everyDocumentedKeyIsCovered() {
        // The 70 Flutter preferences plus the local reading privacy switch.
        assertEquals(71, AppSettingsKeys.ALL.size)
        assertEquals(71, AppSettingsKeys.ALL.toSet().size)
        val expected = setOf(
            "theme_mode", "color", "manualColor", "floatingBar", "floatingBarSearch",
            "hapticFeedback", "comicDisplayMode", "comicTileScale", "comicListDisplayMode",
            "initialPage", "explore_pages", "categories", "favorites", "searchSources",
            "defaultSearchTarget", "autoAddLanguageFilter", "dailyRecommendations",
            "showFavoriteStatusOnTile", "showHistoryStatusOnTile", "reverseChapterOrder",
            "blockedWords", "blockedCommentWords", "readerMode",
            "readerScreenPicNumberForLandscape", "readerScreenPicNumberForPortrait",
            "showSingleImageOnFirstPage", "enableTapToTurnPages", "reverseTapToTurnPages",
            "enablePageAnimation", "autoPageTurningInterval", "enableDoubleTapToZoom",
            "enableLongPressToZoom", "longPressZoomPosition", "limitImageWidth",
            "enableTurnPageByVolumeKey", "enableClockAndBatteryInfoInReader",
            "showPageNumberInReader", "showSystemStatusBar", "quickCollectImage",
            "preloadImageCount", "readerScrollSpeed", "showChapterComments",
            "showChapterCommentsAtEnd", "enableCustomImageProcessing", "customImageProcessing",
            "comicSpecificSettings", "deviceSpecificSettings", "localFavoritesFirst",
            "autoCloseFavoritePanel", "newFavoriteAddTo", "moveFavoriteAfterRead",
            "quickFavorite", "onClickFavorite", "followUpdatesFolder", "comicSourceListUrl",
            "customComicSourceListUrl", "language", "cacheSize", "checkUpdateOnStart",
            "privateReading", "authorizationRequired", "deviceId", "webdav", "disableSyncFields", "dataVersion",
            "proxy", "enableDnsOverrides", "dnsOverrides", "sni", "ignoreBadCertificate",
            "downloadThreads",
        )
        assertEquals(expected, AppSettingsKeys.ALL.toSet())
    }

    @Test
    fun defaultsMatchNativeAppSettings() {
        val s = AppSettings()
        assertEquals(ThemeMode.SYSTEM, s.themeMode)
        assertEquals(ThemeColorKey.SYSTEM, s.color)
        assertEquals(ThemeColorKey.PURPLE, s.manualColor)
        assertEquals(true, s.floatingBar)
        assertEquals(true, s.floatingBarSearch)
        assertEquals(true, s.hapticFeedback)
        assertEquals(ComicDisplayMode.DETAILED, s.comicDisplayMode)
        assertEquals(1.00f, s.comicTileScale, 0.0001f)
        assertEquals(ComicListDisplayMode.PAGING, s.comicListDisplayMode)
        assertEquals(0, s.initialPage)
        assertTrue(s.explorePages.isEmpty())
        assertNull(s.searchSources)
        assertNull(s.defaultSearchTarget)
        assertEquals(LanguageFilter.NONE, s.autoAddLanguageFilter)
        assertEquals(true, s.dailyRecommendations.enabled)
        assertEquals(true, s.showFavoriteStatusOnTile)
        assertEquals(false, s.showHistoryStatusOnTile)
        assertEquals(false, s.reverseChapterOrder)
        assertEquals(ReaderMode.GALLERY_LEFT_TO_RIGHT, s.readerMode)
        assertEquals(1, s.readerScreenPicNumberForLandscape)
        assertEquals(1, s.readerScreenPicNumberForPortrait)
        assertEquals(false, s.showSingleImageOnFirstPage)
        assertEquals(true, s.enableTapToTurnPages)
        assertEquals(false, s.reverseTapToTurnPages)
        assertEquals(true, s.enablePageAnimation)
        assertEquals(5, s.autoPageTurningInterval)
        assertEquals(true, s.enableDoubleTapToZoom)
        assertEquals(true, s.enableLongPressToZoom)
        assertEquals(LongPressZoomPosition.PRESS, s.longPressZoomPosition)
        assertEquals(true, s.limitImageWidth)
        assertEquals(true, s.enableTurnPageByVolumeKey)
        assertEquals(true, s.enableClockAndBatteryInfoInReader)
        assertEquals(true, s.showPageNumberInReader)
        assertEquals(false, s.showSystemStatusBar)
        assertEquals(QuickCollectImageMode.NO, s.quickCollectImage)
        assertEquals(4, s.preloadImageCount)
        assertEquals(1.0f, s.readerScrollSpeed, 0.0001f)
        assertEquals(true, s.showChapterComments)
        assertEquals(false, s.showChapterCommentsAtEnd)
        assertEquals(false, s.enableCustomImageProcessing)
        assertTrue(s.customImageProcessing.contains("processImage"))
        assertTrue(s.comicSpecificSettings.isEmpty())
        assertTrue(s.deviceSpecificSettings.isEmpty())
        assertEquals(true, s.localFavoritesFirst)
        assertEquals(false, s.autoCloseFavoritePanel)
        assertEquals(NewFavoritePosition.END, s.newFavoriteAddTo)
        assertEquals(MoveFavoriteAfterRead.NONE, s.moveFavoriteAfterRead)
        assertNull(s.quickFavorite)
        assertEquals(FavoriteClickAction.VIEW_DETAIL, s.onClickFavorite)
        assertNull(s.followUpdatesFolder)
        assertEquals(OFFICIAL_CATALOG_URL, s.comicSourceListUrl)
        assertEquals("", s.customComicSourceListUrl)
        assertEquals("system", s.language)
        assertEquals(2048, s.cacheSize)
        assertEquals(false, s.checkUpdateOnStart)
        assertEquals(false, s.privateReading)
        assertEquals(false, s.authorizationRequired)
        assertEquals("", s.deviceId)
        assertTrue(s.webdav.isEmpty())
        assertEquals("", s.disableSyncFields)
        assertEquals(0, s.dataVersion)
        assertEquals("system", s.proxy)
        assertEquals(false, s.enableDnsOverrides)
        assertTrue(s.dnsOverrides.isEmpty())
        assertEquals(true, s.sni)
        assertEquals(false, s.ignoreBadCertificate)
        assertEquals(5, s.downloadThreads)
    }

    @Test
    fun freshAppearanceAndEmptyPreferencesUseFloatingBar() {
        assertTrue(AppearanceSettings().floatingBar)
        assertTrue(mutablePreferencesOf().toAppSettings().floatingBar)
    }

    @Test
    fun explicitFalseRoundTripsAndMissingBackupKeyKeepsLocalChoice() {
        val local = mutablePreferencesOf(Prefs.FLOATING_BAR to false)
        assertEquals(false, local.toAppSettings().floatingBar)
        val restored = mutablePreferencesOf(Prefs.FLOATING_BAR to true)
        restored.restore(local.snapshot(), version = null)
        assertEquals(false, restored.toAppSettings().floatingBar)
        val partial = JsonObject(mapOf("settings" to JsonObject(mapOf(
            AppSettingsKeys.FLOATING_BAR_SEARCH to JsonPrimitive(false),
        ))))
        for (choice in listOf(false, true)) {
            restored[Prefs.FLOATING_BAR] = choice
            restored.restore(partial, version = null)
            assertEquals(choice, restored.toAppSettings().floatingBar)
            assertEquals(false, restored.toAppSettings().floatingBarSearch)
        }
    }

    @Test
    fun officialCatalogUrlMatchesReference() {
        assertEquals(
            "https://cdn.jsdelivr.net/gh/venera-app/venera-configs@main/index.json",
            OFFICIAL_CATALOG_URL,
        )
    }

    @Test
    fun appearanceSliceDerivesFromFullSettings() {
        val settings = AppSettings(
            themeMode = ThemeMode.DARK,
            color = ThemeColorKey.CYAN,
            manualColor = ThemeColorKey.RED,
            floatingBar = true,
            floatingBarSearch = false,
            hapticFeedback = false,
            initialPage = 2,
        )
        val appearance = AppearanceSettings.from(settings)
        assertEquals(ThemeMode.DARK, appearance.themeMode)
        assertEquals(ThemeColorKey.CYAN, appearance.color)
        assertEquals(ThemeColorKey.RED, appearance.manualColor)
        assertEquals(true, appearance.floatingBar)
        assertEquals(false, appearance.floatingBarSearch)
        assertEquals(false, appearance.hapticFeedback)
        assertEquals(2, appearance.initialPage)
    }

    @Test
    fun readerOverridableKeysAreReaderOnly() {
        val readerOnly = AppSettingsKeys.READER_OVERRIDABLE.toSet()
        assertTrue(readerOnly.contains(AppSettingsKeys.READER_MODE))
        assertTrue(readerOnly.contains(AppSettingsKeys.PRELOAD_IMAGE_COUNT))
        assertTrue(!readerOnly.contains(AppSettingsKeys.CACHE_SIZE))
        assertTrue(!readerOnly.contains(AppSettingsKeys.DEVICE_ID))
    }
}
