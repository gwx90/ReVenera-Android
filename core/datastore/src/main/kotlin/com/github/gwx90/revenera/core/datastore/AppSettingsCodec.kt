package com.github.gwx90.revenera.core.datastore

import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Typed preference handles plus the [AppSettings] (de)serialisation. */
internal object Prefs {
    val THEME_MODE = stringPreferencesKey(AppSettingsKeys.THEME_MODE)
    val COLOR = stringPreferencesKey(AppSettingsKeys.COLOR)
    val MANUAL_COLOR = stringPreferencesKey(AppSettingsKeys.MANUAL_COLOR)
    val FLOATING_BAR = booleanPreferencesKey(AppSettingsKeys.FLOATING_BAR)
    val FLOATING_BAR_SEARCH = booleanPreferencesKey(AppSettingsKeys.FLOATING_BAR_SEARCH)
    val HAPTIC_FEEDBACK = booleanPreferencesKey(AppSettingsKeys.HAPTIC_FEEDBACK)
    val COMIC_DISPLAY_MODE = stringPreferencesKey(AppSettingsKeys.COMIC_DISPLAY_MODE)
    val COMIC_TILE_SCALE = floatPreferencesKey(AppSettingsKeys.COMIC_TILE_SCALE)
    val COMIC_LIST_DISPLAY_MODE = stringPreferencesKey(AppSettingsKeys.COMIC_LIST_DISPLAY_MODE)
    val INITIAL_PAGE = stringPreferencesKey(AppSettingsKeys.INITIAL_PAGE)
    val EXPLORE_PAGES = stringPreferencesKey(AppSettingsKeys.EXPLORE_PAGES)
    val CATEGORIES = stringPreferencesKey(AppSettingsKeys.CATEGORIES)
    val FAVORITES = stringPreferencesKey(AppSettingsKeys.FAVORITES)
    val SEARCH_SOURCES = stringPreferencesKey(AppSettingsKeys.SEARCH_SOURCES)
    val DEFAULT_SEARCH_TARGET = stringPreferencesKey(AppSettingsKeys.DEFAULT_SEARCH_TARGET)
    val AUTO_ADD_LANGUAGE_FILTER = stringPreferencesKey(AppSettingsKeys.AUTO_ADD_LANGUAGE_FILTER)
    val DAILY_RECOMMENDATIONS = stringPreferencesKey(AppSettingsKeys.DAILY_RECOMMENDATIONS)
    val SHOW_FAVORITE_STATUS_ON_TILE = booleanPreferencesKey(AppSettingsKeys.SHOW_FAVORITE_STATUS_ON_TILE)
    val SHOW_HISTORY_STATUS_ON_TILE = booleanPreferencesKey(AppSettingsKeys.SHOW_HISTORY_STATUS_ON_TILE)
    val REVERSE_CHAPTER_ORDER = booleanPreferencesKey(AppSettingsKeys.REVERSE_CHAPTER_ORDER)
    val BLOCKED_WORDS = stringPreferencesKey(AppSettingsKeys.BLOCKED_WORDS)
    val BLOCKED_COMMENT_WORDS = stringPreferencesKey(AppSettingsKeys.BLOCKED_COMMENT_WORDS)
    val READER_MODE = stringPreferencesKey(AppSettingsKeys.READER_MODE)
    val READER_SCREEN_PIC_NUMBER_FOR_LANDSCAPE =
        intPreferencesKey(AppSettingsKeys.READER_SCREEN_PIC_NUMBER_FOR_LANDSCAPE)
    val READER_SCREEN_PIC_NUMBER_FOR_PORTRAIT =
        intPreferencesKey(AppSettingsKeys.READER_SCREEN_PIC_NUMBER_FOR_PORTRAIT)
    val SHOW_SINGLE_IMAGE_ON_FIRST_PAGE = booleanPreferencesKey(AppSettingsKeys.SHOW_SINGLE_IMAGE_ON_FIRST_PAGE)
    val ENABLE_TAP_TO_TURN_PAGES = booleanPreferencesKey(AppSettingsKeys.ENABLE_TAP_TO_TURN_PAGES)
    val REVERSE_TAP_TO_TURN_PAGES = booleanPreferencesKey(AppSettingsKeys.REVERSE_TAP_TO_TURN_PAGES)
    val ENABLE_PAGE_ANIMATION = booleanPreferencesKey(AppSettingsKeys.ENABLE_PAGE_ANIMATION)
    val AUTO_PAGE_TURNING_INTERVAL = intPreferencesKey(AppSettingsKeys.AUTO_PAGE_TURNING_INTERVAL)
    val ENABLE_DOUBLE_TAP_TO_ZOOM = booleanPreferencesKey(AppSettingsKeys.ENABLE_DOUBLE_TAP_TO_ZOOM)
    val ENABLE_LONG_PRESS_TO_ZOOM = booleanPreferencesKey(AppSettingsKeys.ENABLE_LONG_PRESS_TO_ZOOM)
    val LONG_PRESS_ZOOM_POSITION = stringPreferencesKey(AppSettingsKeys.LONG_PRESS_ZOOM_POSITION)
    val LIMIT_IMAGE_WIDTH = booleanPreferencesKey(AppSettingsKeys.LIMIT_IMAGE_WIDTH)
    val ENABLE_TURN_PAGE_BY_VOLUME_KEY = booleanPreferencesKey(AppSettingsKeys.ENABLE_TURN_PAGE_BY_VOLUME_KEY)
    val ENABLE_CLOCK_AND_BATTERY_INFO_IN_READER =
        booleanPreferencesKey(AppSettingsKeys.ENABLE_CLOCK_AND_BATTERY_INFO_IN_READER)
    val SHOW_PAGE_NUMBER_IN_READER = booleanPreferencesKey(AppSettingsKeys.SHOW_PAGE_NUMBER_IN_READER)
    val SHOW_SYSTEM_STATUS_BAR = booleanPreferencesKey(AppSettingsKeys.SHOW_SYSTEM_STATUS_BAR)
    val QUICK_COLLECT_IMAGE = stringPreferencesKey(AppSettingsKeys.QUICK_COLLECT_IMAGE)
    val PRELOAD_IMAGE_COUNT = intPreferencesKey(AppSettingsKeys.PRELOAD_IMAGE_COUNT)
    val READER_SCROLL_SPEED = floatPreferencesKey(AppSettingsKeys.READER_SCROLL_SPEED)
    val SHOW_CHAPTER_COMMENTS = booleanPreferencesKey(AppSettingsKeys.SHOW_CHAPTER_COMMENTS)
    val SHOW_CHAPTER_COMMENTS_AT_END = booleanPreferencesKey(AppSettingsKeys.SHOW_CHAPTER_COMMENTS_AT_END)
    val ENABLE_CUSTOM_IMAGE_PROCESSING = booleanPreferencesKey(AppSettingsKeys.ENABLE_CUSTOM_IMAGE_PROCESSING)
    val CUSTOM_IMAGE_PROCESSING = stringPreferencesKey(AppSettingsKeys.CUSTOM_IMAGE_PROCESSING)
    val COMIC_SPECIFIC_SETTINGS = stringPreferencesKey(AppSettingsKeys.COMIC_SPECIFIC_SETTINGS)
    val DEVICE_SPECIFIC_SETTINGS = stringPreferencesKey(AppSettingsKeys.DEVICE_SPECIFIC_SETTINGS)
    val LOCAL_FAVORITES_FIRST = booleanPreferencesKey(AppSettingsKeys.LOCAL_FAVORITES_FIRST)
    val AUTO_CLOSE_FAVORITE_PANEL = booleanPreferencesKey(AppSettingsKeys.AUTO_CLOSE_FAVORITE_PANEL)
    val NEW_FAVORITE_ADD_TO = stringPreferencesKey(AppSettingsKeys.NEW_FAVORITE_ADD_TO)
    val MOVE_FAVORITE_AFTER_READ = stringPreferencesKey(AppSettingsKeys.MOVE_FAVORITE_AFTER_READ)
    val QUICK_FAVORITE = stringPreferencesKey(AppSettingsKeys.QUICK_FAVORITE)
    val ON_CLICK_FAVORITE = stringPreferencesKey(AppSettingsKeys.ON_CLICK_FAVORITE)
    val FOLLOW_UPDATES_FOLDER = stringPreferencesKey(AppSettingsKeys.FOLLOW_UPDATES_FOLDER)
    val COMIC_SOURCE_LIST_URL = stringPreferencesKey(AppSettingsKeys.COMIC_SOURCE_LIST_URL)
    val CUSTOM_COMIC_SOURCE_LIST_URL = stringPreferencesKey(AppSettingsKeys.CUSTOM_COMIC_SOURCE_LIST_URL)
    val LANGUAGE = stringPreferencesKey(AppSettingsKeys.LANGUAGE)
    val CACHE_SIZE = intPreferencesKey(AppSettingsKeys.CACHE_SIZE)
    val CHECK_UPDATE_ON_START = booleanPreferencesKey(AppSettingsKeys.CHECK_UPDATE_ON_START)
    val PRIVATE_READING = booleanPreferencesKey(AppSettingsKeys.PRIVATE_READING)
    val AUTHORIZATION_REQUIRED = booleanPreferencesKey(AppSettingsKeys.AUTHORIZATION_REQUIRED)
    val DEVICE_ID = stringPreferencesKey(AppSettingsKeys.DEVICE_ID)
    val WEBDAV = stringPreferencesKey(AppSettingsKeys.WEBDAV)
    val DISABLE_SYNC_FIELDS = stringPreferencesKey(AppSettingsKeys.DISABLE_SYNC_FIELDS)
    val DATA_VERSION = intPreferencesKey(AppSettingsKeys.DATA_VERSION)
    val PROXY = stringPreferencesKey(AppSettingsKeys.PROXY)
    val ENABLE_DNS_OVERRIDES = booleanPreferencesKey(AppSettingsKeys.ENABLE_DNS_OVERRIDES)
    val DNS_OVERRIDES = stringPreferencesKey(AppSettingsKeys.DNS_OVERRIDES)
    val SNI = booleanPreferencesKey(AppSettingsKeys.SNI)
    val IGNORE_BAD_CERTIFICATE = booleanPreferencesKey(AppSettingsKeys.IGNORE_BAD_CERTIFICATE)
    val DOWNLOAD_THREADS = intPreferencesKey(AppSettingsKeys.DOWNLOAD_THREADS)

    /** Ordered LRU search history, kept outside [AppSettings] like v1. */
    val SEARCH_HISTORY = stringPreferencesKey("searchHistory")
}

internal object SettingsJson {
    val json: Json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun encodeStringList(values: List<String>): String =
        JsonArray(values.map { JsonPrimitive(it) }).toString()

    fun decodeStringList(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.parseToJsonElement(raw).jsonArray.mapNotNull { (it as? JsonPrimitive)?.content }
        }.getOrDefault(emptyList())
    }

    fun encodeStringMap(map: Map<String, String>): String =
        JsonObject(map.mapValues { JsonPrimitive(it.value) }).toString()

    fun decodeStringMap(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            json.parseToJsonElement(raw).jsonObject.mapNotNull { (key, value) ->
                (value as? JsonPrimitive)?.let { key to it.content }
            }.toMap()
        }.getOrDefault(emptyMap())
    }

    fun encodeScopeMap(map: Map<String, Map<String, JsonElement>>): String =
        JsonObject(map.mapValues { (_, layer) -> JsonObject(layer) }).toString()

    fun decodeScopeMap(raw: String?): Map<String, Map<String, JsonElement>> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            json.parseToJsonElement(raw).jsonObject.mapValues { (_, layer) -> layer.jsonObject.toMap() }
        }.getOrDefault(emptyMap())
    }

    fun encodeDailySelection(selection: DailySelection): String = JsonObject(
        mapOf(
            "enabled" to JsonPrimitive(selection.enabled),
            "sources" to JsonArray(selection.sources.map { JsonPrimitive(it) }),
            "tags" to JsonArray(selection.tags.map { JsonPrimitive(it) }),
        ),
    ).toString()

    fun decodeDailySelection(raw: String?): DailySelection {
        if (raw.isNullOrBlank()) return DailySelection.DEFAULT
        return runCatching {
            val obj = json.parseToJsonElement(raw).jsonObject
            DailySelection(
                enabled = obj["enabled"]?.jsonPrimitive?.booleanOrNull ?: true,
                sources = (obj["sources"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }
                    ?: emptyList(),
                tags = (obj["tags"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }
                    ?: emptyList(),
            )
        }.getOrDefault(DailySelection.DEFAULT)
    }
}

internal fun Preferences.toAppSettings(): AppSettings = AppSettings(
    themeMode = ThemeMode.fromKey(this[Prefs.THEME_MODE]),
    color = ThemeColorKey.fromKey(this[Prefs.COLOR]),
    manualColor = ThemeColorKey.fromKey(this[Prefs.MANUAL_COLOR] ?: ThemeColorKey.PURPLE.key),
    floatingBar = this[Prefs.FLOATING_BAR] ?: true,
    floatingBarSearch = this[Prefs.FLOATING_BAR_SEARCH] ?: true,
    hapticFeedback = this[Prefs.HAPTIC_FEEDBACK] ?: true,
    comicDisplayMode = ComicDisplayMode.fromKey(this[Prefs.COMIC_DISPLAY_MODE]),
    comicTileScale = this[Prefs.COMIC_TILE_SCALE] ?: 1.00f,
    comicListDisplayMode = ComicListDisplayMode.fromKey(this[Prefs.COMIC_LIST_DISPLAY_MODE]),
    initialPage = this[Prefs.INITIAL_PAGE]?.toIntOrNull() ?: 0,
    explorePages = SettingsJson.decodeStringList(this[Prefs.EXPLORE_PAGES]),
    categories = SettingsJson.decodeStringList(this[Prefs.CATEGORIES]),
    favorites = SettingsJson.decodeStringList(this[Prefs.FAVORITES]),
    searchSources = this[Prefs.SEARCH_SOURCES]?.let { SettingsJson.decodeStringList(it) },
    defaultSearchTarget = this[Prefs.DEFAULT_SEARCH_TARGET],
    autoAddLanguageFilter = LanguageFilter.fromKey(this[Prefs.AUTO_ADD_LANGUAGE_FILTER]),
    dailyRecommendations = SettingsJson.decodeDailySelection(this[Prefs.DAILY_RECOMMENDATIONS]),
    showFavoriteStatusOnTile = this[Prefs.SHOW_FAVORITE_STATUS_ON_TILE] ?: true,
    showHistoryStatusOnTile = this[Prefs.SHOW_HISTORY_STATUS_ON_TILE] ?: false,
    reverseChapterOrder = this[Prefs.REVERSE_CHAPTER_ORDER] ?: false,
    blockedWords = SettingsJson.decodeStringList(this[Prefs.BLOCKED_WORDS]),
    blockedCommentWords = SettingsJson.decodeStringList(this[Prefs.BLOCKED_COMMENT_WORDS]),
    readerMode = ReaderMode.fromKey(this[Prefs.READER_MODE]),
    readerScreenPicNumberForLandscape = this[Prefs.READER_SCREEN_PIC_NUMBER_FOR_LANDSCAPE] ?: 1,
    readerScreenPicNumberForPortrait = this[Prefs.READER_SCREEN_PIC_NUMBER_FOR_PORTRAIT] ?: 1,
    showSingleImageOnFirstPage = this[Prefs.SHOW_SINGLE_IMAGE_ON_FIRST_PAGE] ?: false,
    enableTapToTurnPages = this[Prefs.ENABLE_TAP_TO_TURN_PAGES] ?: true,
    reverseTapToTurnPages = this[Prefs.REVERSE_TAP_TO_TURN_PAGES] ?: false,
    enablePageAnimation = this[Prefs.ENABLE_PAGE_ANIMATION] ?: true,
    autoPageTurningInterval = this[Prefs.AUTO_PAGE_TURNING_INTERVAL] ?: 5,
    enableDoubleTapToZoom = this[Prefs.ENABLE_DOUBLE_TAP_TO_ZOOM] ?: true,
    enableLongPressToZoom = this[Prefs.ENABLE_LONG_PRESS_TO_ZOOM] ?: true,
    longPressZoomPosition = LongPressZoomPosition.fromKey(this[Prefs.LONG_PRESS_ZOOM_POSITION]),
    limitImageWidth = this[Prefs.LIMIT_IMAGE_WIDTH] ?: true,
    enableTurnPageByVolumeKey = this[Prefs.ENABLE_TURN_PAGE_BY_VOLUME_KEY] ?: true,
    enableClockAndBatteryInfoInReader = this[Prefs.ENABLE_CLOCK_AND_BATTERY_INFO_IN_READER] ?: true,
    showPageNumberInReader = this[Prefs.SHOW_PAGE_NUMBER_IN_READER] ?: true,
    showSystemStatusBar = this[Prefs.SHOW_SYSTEM_STATUS_BAR] ?: false,
    quickCollectImage = QuickCollectImageMode.fromKey(this[Prefs.QUICK_COLLECT_IMAGE]),
    preloadImageCount = this[Prefs.PRELOAD_IMAGE_COUNT] ?: 4,
    readerScrollSpeed = this[Prefs.READER_SCROLL_SPEED] ?: 1.0f,
    showChapterComments = this[Prefs.SHOW_CHAPTER_COMMENTS] ?: true,
    showChapterCommentsAtEnd = this[Prefs.SHOW_CHAPTER_COMMENTS_AT_END] ?: false,
    enableCustomImageProcessing = this[Prefs.ENABLE_CUSTOM_IMAGE_PROCESSING] ?: false,
    customImageProcessing = this[Prefs.CUSTOM_IMAGE_PROCESSING] ?: DEFAULT_CUSTOM_IMAGE_PROCESSING,
    comicSpecificSettings = SettingsJson.decodeScopeMap(this[Prefs.COMIC_SPECIFIC_SETTINGS]),
    deviceSpecificSettings = SettingsJson.decodeScopeMap(this[Prefs.DEVICE_SPECIFIC_SETTINGS]),
    localFavoritesFirst = this[Prefs.LOCAL_FAVORITES_FIRST] ?: true,
    autoCloseFavoritePanel = this[Prefs.AUTO_CLOSE_FAVORITE_PANEL] ?: false,
    newFavoriteAddTo = NewFavoritePosition.fromKey(this[Prefs.NEW_FAVORITE_ADD_TO]),
    moveFavoriteAfterRead = MoveFavoriteAfterRead.fromKey(this[Prefs.MOVE_FAVORITE_AFTER_READ]),
    quickFavorite = this[Prefs.QUICK_FAVORITE],
    onClickFavorite = FavoriteClickAction.fromKey(this[Prefs.ON_CLICK_FAVORITE]),
    followUpdatesFolder = this[Prefs.FOLLOW_UPDATES_FOLDER],
    comicSourceListUrl = this[Prefs.COMIC_SOURCE_LIST_URL] ?: OFFICIAL_CATALOG_URL,
    customComicSourceListUrl = this[Prefs.CUSTOM_COMIC_SOURCE_LIST_URL] ?: "",
    language = this[Prefs.LANGUAGE] ?: "system",
    cacheSize = this[Prefs.CACHE_SIZE] ?: 2048,
    checkUpdateOnStart = this[Prefs.CHECK_UPDATE_ON_START] ?: false,
    privateReading = this[Prefs.PRIVATE_READING] ?: false,
    authorizationRequired = this[Prefs.AUTHORIZATION_REQUIRED] ?: false,
    deviceId = this[Prefs.DEVICE_ID] ?: "",
    webdav = SettingsJson.decodeStringList(this[Prefs.WEBDAV]),
    disableSyncFields = this[Prefs.DISABLE_SYNC_FIELDS] ?: "",
    dataVersion = this[Prefs.DATA_VERSION] ?: 0,
    proxy = this[Prefs.PROXY] ?: "system",
    enableDnsOverrides = this[Prefs.ENABLE_DNS_OVERRIDES] ?: false,
    dnsOverrides = SettingsJson.decodeStringMap(this[Prefs.DNS_OVERRIDES]),
    sni = this[Prefs.SNI] ?: true,
    ignoreBadCertificate = this[Prefs.IGNORE_BAD_CERTIFICATE] ?: false,
    downloadThreads = this[Prefs.DOWNLOAD_THREADS] ?: 5,
)

internal fun MutablePreferences.writeAppSettings(settings: AppSettings) {
    this[Prefs.THEME_MODE] = settings.themeMode.key
    this[Prefs.COLOR] = settings.color.key
    this[Prefs.MANUAL_COLOR] = settings.manualColor.key
    this[Prefs.FLOATING_BAR] = settings.floatingBar
    this[Prefs.FLOATING_BAR_SEARCH] = settings.floatingBarSearch
    this[Prefs.HAPTIC_FEEDBACK] = settings.hapticFeedback
    this[Prefs.COMIC_DISPLAY_MODE] = settings.comicDisplayMode.key
    this[Prefs.COMIC_TILE_SCALE] = settings.comicTileScale
    this[Prefs.COMIC_LIST_DISPLAY_MODE] = settings.comicListDisplayMode.key
    this[Prefs.INITIAL_PAGE] = settings.initialPage.toString()
    this[Prefs.EXPLORE_PAGES] = SettingsJson.encodeStringList(settings.explorePages)
    this[Prefs.CATEGORIES] = SettingsJson.encodeStringList(settings.categories)
    this[Prefs.FAVORITES] = SettingsJson.encodeStringList(settings.favorites)
    if (settings.searchSources == null) {
        remove(Prefs.SEARCH_SOURCES)
    } else {
        this[Prefs.SEARCH_SOURCES] = SettingsJson.encodeStringList(settings.searchSources)
    }
    if (settings.defaultSearchTarget == null) {
        remove(Prefs.DEFAULT_SEARCH_TARGET)
    } else {
        this[Prefs.DEFAULT_SEARCH_TARGET] = settings.defaultSearchTarget
    }
    this[Prefs.AUTO_ADD_LANGUAGE_FILTER] = settings.autoAddLanguageFilter.key
    this[Prefs.DAILY_RECOMMENDATIONS] = SettingsJson.encodeDailySelection(settings.dailyRecommendations)
    this[Prefs.SHOW_FAVORITE_STATUS_ON_TILE] = settings.showFavoriteStatusOnTile
    this[Prefs.SHOW_HISTORY_STATUS_ON_TILE] = settings.showHistoryStatusOnTile
    this[Prefs.REVERSE_CHAPTER_ORDER] = settings.reverseChapterOrder
    this[Prefs.BLOCKED_WORDS] = SettingsJson.encodeStringList(settings.blockedWords)
    this[Prefs.BLOCKED_COMMENT_WORDS] = SettingsJson.encodeStringList(settings.blockedCommentWords)
    this[Prefs.READER_MODE] = settings.readerMode.key
    this[Prefs.READER_SCREEN_PIC_NUMBER_FOR_LANDSCAPE] = settings.readerScreenPicNumberForLandscape
    this[Prefs.READER_SCREEN_PIC_NUMBER_FOR_PORTRAIT] = settings.readerScreenPicNumberForPortrait
    this[Prefs.SHOW_SINGLE_IMAGE_ON_FIRST_PAGE] = settings.showSingleImageOnFirstPage
    this[Prefs.ENABLE_TAP_TO_TURN_PAGES] = settings.enableTapToTurnPages
    this[Prefs.REVERSE_TAP_TO_TURN_PAGES] = settings.reverseTapToTurnPages
    this[Prefs.ENABLE_PAGE_ANIMATION] = settings.enablePageAnimation
    this[Prefs.AUTO_PAGE_TURNING_INTERVAL] = settings.autoPageTurningInterval
    this[Prefs.ENABLE_DOUBLE_TAP_TO_ZOOM] = settings.enableDoubleTapToZoom
    this[Prefs.ENABLE_LONG_PRESS_TO_ZOOM] = settings.enableLongPressToZoom
    this[Prefs.LONG_PRESS_ZOOM_POSITION] = settings.longPressZoomPosition.key
    this[Prefs.LIMIT_IMAGE_WIDTH] = settings.limitImageWidth
    this[Prefs.ENABLE_TURN_PAGE_BY_VOLUME_KEY] = settings.enableTurnPageByVolumeKey
    this[Prefs.ENABLE_CLOCK_AND_BATTERY_INFO_IN_READER] = settings.enableClockAndBatteryInfoInReader
    this[Prefs.SHOW_PAGE_NUMBER_IN_READER] = settings.showPageNumberInReader
    this[Prefs.SHOW_SYSTEM_STATUS_BAR] = settings.showSystemStatusBar
    this[Prefs.QUICK_COLLECT_IMAGE] = settings.quickCollectImage.key
    this[Prefs.PRELOAD_IMAGE_COUNT] = settings.preloadImageCount
    this[Prefs.READER_SCROLL_SPEED] = settings.readerScrollSpeed
    this[Prefs.SHOW_CHAPTER_COMMENTS] = settings.showChapterComments
    this[Prefs.SHOW_CHAPTER_COMMENTS_AT_END] = settings.showChapterCommentsAtEnd
    this[Prefs.ENABLE_CUSTOM_IMAGE_PROCESSING] = settings.enableCustomImageProcessing
    this[Prefs.CUSTOM_IMAGE_PROCESSING] = settings.customImageProcessing
    this[Prefs.COMIC_SPECIFIC_SETTINGS] = SettingsJson.encodeScopeMap(settings.comicSpecificSettings)
    this[Prefs.DEVICE_SPECIFIC_SETTINGS] = SettingsJson.encodeScopeMap(settings.deviceSpecificSettings)
    this[Prefs.LOCAL_FAVORITES_FIRST] = settings.localFavoritesFirst
    this[Prefs.AUTO_CLOSE_FAVORITE_PANEL] = settings.autoCloseFavoritePanel
    this[Prefs.NEW_FAVORITE_ADD_TO] = settings.newFavoriteAddTo.key
    this[Prefs.MOVE_FAVORITE_AFTER_READ] = settings.moveFavoriteAfterRead.key
    if (settings.quickFavorite == null) {
        remove(Prefs.QUICK_FAVORITE)
    } else {
        this[Prefs.QUICK_FAVORITE] = settings.quickFavorite
    }
    this[Prefs.ON_CLICK_FAVORITE] = settings.onClickFavorite.key
    if (settings.followUpdatesFolder == null) {
        remove(Prefs.FOLLOW_UPDATES_FOLDER)
    } else {
        this[Prefs.FOLLOW_UPDATES_FOLDER] = settings.followUpdatesFolder
    }
    this[Prefs.COMIC_SOURCE_LIST_URL] = settings.comicSourceListUrl
    this[Prefs.CUSTOM_COMIC_SOURCE_LIST_URL] = settings.customComicSourceListUrl
    this[Prefs.LANGUAGE] = settings.language
    this[Prefs.CACHE_SIZE] = settings.cacheSize
    this[Prefs.CHECK_UPDATE_ON_START] = settings.checkUpdateOnStart
    this[Prefs.PRIVATE_READING] = settings.privateReading
    this[Prefs.AUTHORIZATION_REQUIRED] = settings.authorizationRequired
    this[Prefs.DEVICE_ID] = settings.deviceId
    this[Prefs.WEBDAV] = SettingsJson.encodeStringList(settings.webdav)
    this[Prefs.DISABLE_SYNC_FIELDS] = settings.disableSyncFields
    this[Prefs.DATA_VERSION] = settings.dataVersion
    this[Prefs.PROXY] = settings.proxy
    this[Prefs.ENABLE_DNS_OVERRIDES] = settings.enableDnsOverrides
    this[Prefs.DNS_OVERRIDES] = SettingsJson.encodeStringMap(settings.dnsOverrides)
    this[Prefs.SNI] = settings.sni
    this[Prefs.IGNORE_BAD_CERTIFICATE] = settings.ignoreBadCertificate
    this[Prefs.DOWNLOAD_THREADS] = settings.downloadThreads
}
