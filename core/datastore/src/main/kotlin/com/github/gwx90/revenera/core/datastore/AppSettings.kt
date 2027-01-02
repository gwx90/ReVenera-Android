package com.github.gwx90.revenera.core.datastore

import com.github.gwx90.revenera.core.model.ComicDisplayMode
import com.github.gwx90.revenera.core.model.ComicListDisplayMode
import com.github.gwx90.revenera.core.model.DailySelection
import com.github.gwx90.revenera.core.model.FavoriteClickAction
import com.github.gwx90.revenera.core.model.LanguageFilter
import com.github.gwx90.revenera.core.model.LongPressZoomPosition
import com.github.gwx90.revenera.core.model.MoveFavoriteAfterRead
import com.github.gwx90.revenera.core.model.NewFavoritePosition
import com.github.gwx90.revenera.core.model.QuickCollectImageMode
import com.github.gwx90.revenera.core.model.ReaderMode
import com.github.gwx90.revenera.core.model.ThemeColorKey
import com.github.gwx90.revenera.core.model.ThemeMode
import kotlinx.serialization.json.JsonElement

/**
 * Includes the 70 Flutter settings and device-only reading privacy.
 * Fields follow the order of [AppSettingsKeys.ALL].
 */
data class AppSettings(
    // appearance and navigation
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val color: ThemeColorKey = ThemeColorKey.SYSTEM,
    val manualColor: ThemeColorKey = ThemeColorKey.PURPLE,
    val floatingBar: Boolean = true,
    val floatingBarSearch: Boolean = true,
    val hapticFeedback: Boolean = true,
    // discovery and lists
    val comicDisplayMode: ComicDisplayMode = ComicDisplayMode.DETAILED,
    val comicTileScale: Float = 1.00f,
    val comicListDisplayMode: ComicListDisplayMode = ComicListDisplayMode.PAGING,
    val initialPage: Int = 0,
    val explorePages: List<String> = emptyList(),
    val categories: List<String> = emptyList(),
    val favorites: List<String> = emptyList(),
    /** null means "all installed sources". */
    val searchSources: List<String>? = null,
    /** "_aggregated_" or a source key. */
    val defaultSearchTarget: String? = null,
    val autoAddLanguageFilter: LanguageFilter = LanguageFilter.NONE,
    val dailyRecommendations: DailySelection = DailySelection.DEFAULT,
    val showFavoriteStatusOnTile: Boolean = true,
    val showHistoryStatusOnTile: Boolean = false,
    val reverseChapterOrder: Boolean = false,
    val blockedWords: List<String> = emptyList(),
    val blockedCommentWords: List<String> = emptyList(),
    // reader
    val readerMode: ReaderMode = ReaderMode.GALLERY_LEFT_TO_RIGHT,
    val readerScreenPicNumberForLandscape: Int = 1,
    val readerScreenPicNumberForPortrait: Int = 1,
    val showSingleImageOnFirstPage: Boolean = false,
    val enableTapToTurnPages: Boolean = true,
    val reverseTapToTurnPages: Boolean = false,
    val enablePageAnimation: Boolean = true,
    val autoPageTurningInterval: Int = 5,
    val enableDoubleTapToZoom: Boolean = true,
    val enableLongPressToZoom: Boolean = true,
    val longPressZoomPosition: LongPressZoomPosition = LongPressZoomPosition.PRESS,
    val limitImageWidth: Boolean = true,
    val enableTurnPageByVolumeKey: Boolean = true,
    val enableClockAndBatteryInfoInReader: Boolean = true,
    val showPageNumberInReader: Boolean = true,
    val showSystemStatusBar: Boolean = false,
    val quickCollectImage: QuickCollectImageMode = QuickCollectImageMode.NO,
    val preloadImageCount: Int = 4,
    val readerScrollSpeed: Float = 1.0f,
    val showChapterComments: Boolean = true,
    val showChapterCommentsAtEnd: Boolean = false,
    val enableCustomImageProcessing: Boolean = false,
    val customImageProcessing: String = DEFAULT_CUSTOM_IMAGE_PROCESSING,
    /** key "$comicId@$sourceKey" -> reader override map (contains "enabled"). */
    val comicSpecificSettings: Map<String, Map<String, JsonElement>> = emptyMap(),
    /** deviceId -> reader override map (contains "enabled"). */
    val deviceSpecificSettings: Map<String, Map<String, JsonElement>> = emptyMap(),
    // favorites
    val localFavoritesFirst: Boolean = true,
    val autoCloseFavoritePanel: Boolean = false,
    val newFavoriteAddTo: NewFavoritePosition = NewFavoritePosition.END,
    val moveFavoriteAfterRead: MoveFavoriteAfterRead = MoveFavoriteAfterRead.NONE,
    val quickFavorite: String? = null,
    val onClickFavorite: FavoriteClickAction = FavoriteClickAction.VIEW_DETAIL,
    // follow and source catalog
    val followUpdatesFolder: String? = null,
    val comicSourceListUrl: String = OFFICIAL_CATALOG_URL,
    val customComicSourceListUrl: String = "",
    // app and security
    val language: String = "system",
    val cacheSize: Int = 2048,
    val checkUpdateOnStart: Boolean = false,
    val privateReading: Boolean = false,
    val authorizationRequired: Boolean = false,
    val deviceId: String = "",
    // sync
    val webdav: List<String> = emptyList(),
    val disableSyncFields: String = "",
    val dataVersion: Int = 0,
    // network
    val proxy: String = "system",
    val enableDnsOverrides: Boolean = false,
    val dnsOverrides: Map<String, String> = emptyMap(),
    val sni: Boolean = true,
    val ignoreBadCertificate: Boolean = false,
    val downloadThreads: Int = 5,
) {
    /** User supplied extra exclusions, comma separated (v1 format). */
    val customSyncExcludedKeys: Set<String>
        get() = disableSyncFields.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
}

/**
 * The four main tabs keep the launch indices used by the Flutter app.
 * Changing an index would open the wrong tab when restoring `initialPage` (0–3).
 */
enum class DiscoveryTab(val index: Int) {
    HOME(0),
    FAVORITES(1),
    EXPLORE(2),
    CATEGORIES(3),
    ;

    companion object {
        fun fromIndex(index: Int): DiscoveryTab = entries.firstOrNull { it.index == index } ?: HOME
    }
}

/**
 * Lets the theme and navigation host observe appearance changes without
 * subscribing to the full settings object.
 */
data class AppearanceSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val color: ThemeColorKey = ThemeColorKey.SYSTEM,
    val manualColor: ThemeColorKey = ThemeColorKey.PURPLE,
    val floatingBar: Boolean = true,
    val floatingBarSearch: Boolean = true,
    val hapticFeedback: Boolean = true,
    val initialPage: Int = 0,
) {
    companion object {
        fun from(settings: AppSettings): AppearanceSettings = AppearanceSettings(
            themeMode = settings.themeMode,
            color = settings.color,
            manualColor = settings.manualColor,
            floatingBar = settings.floatingBar,
            floatingBarSearch = settings.floatingBarSearch,
            hapticFeedback = settings.hapticFeedback,
            initialPage = settings.initialPage,
        )
    }
}

const val OFFICIAL_CATALOG_URL: String =
    "https://cdn.jsdelivr.net/gh/venera-app/venera-configs@main/index.json"

/** Verbatim default of `defaultCustomImageProcessing` in v1 (unsynced). */
const val DEFAULT_CUSTOM_IMAGE_PROCESSING: String = """
/**
 * Process an image
 * @param image {ArrayBuffer} - The image to process
 * @param cid {string} - The comic ID
 * @param eid {string} - The episode ID
 * @param page {number} - The page number
 * @param sourceKey {string} - The source key
 * @returns {Promise<ArrayBuffer> | {image: Promise<ArrayBuffer>, onCancel: () => void}} - The processed image
 */
async function processImage(image, cid, eid, page, sourceKey) {
    let futureImage = new Promise((resolve, reject) => {
        resolve(image);
    });
    return futureImage;
}
"""
