package com.github.gwx90.revenera.core.datastore

/**
 * Keep the 70 preference names identical to the keys in the `settings` object
 * of Flutter's `appdata.json` so existing backups remain readable.
 */
object AppSettingsKeys {
    const val THEME_MODE = "theme_mode"
    const val COLOR = "color"
    const val MANUAL_COLOR = "manualColor"
    const val FLOATING_BAR = "floatingBar"
    const val FLOATING_BAR_SEARCH = "floatingBarSearch"
    const val HAPTIC_FEEDBACK = "hapticFeedback"
    const val COMIC_DISPLAY_MODE = "comicDisplayMode"
    const val COMIC_TILE_SCALE = "comicTileScale"
    const val COMIC_LIST_DISPLAY_MODE = "comicListDisplayMode"
    const val INITIAL_PAGE = "initialPage"
    const val EXPLORE_PAGES = "explore_pages"
    const val CATEGORIES = "categories"
    const val FAVORITES = "favorites"
    const val SEARCH_SOURCES = "searchSources"
    const val DEFAULT_SEARCH_TARGET = "defaultSearchTarget"
    const val AUTO_ADD_LANGUAGE_FILTER = "autoAddLanguageFilter"
    const val DAILY_RECOMMENDATIONS = "dailyRecommendations"
    const val SHOW_FAVORITE_STATUS_ON_TILE = "showFavoriteStatusOnTile"
    const val SHOW_HISTORY_STATUS_ON_TILE = "showHistoryStatusOnTile"
    const val REVERSE_CHAPTER_ORDER = "reverseChapterOrder"
    const val BLOCKED_WORDS = "blockedWords"
    const val BLOCKED_COMMENT_WORDS = "blockedCommentWords"
    const val READER_MODE = "readerMode"
    const val READER_SCREEN_PIC_NUMBER_FOR_LANDSCAPE = "readerScreenPicNumberForLandscape"
    const val READER_SCREEN_PIC_NUMBER_FOR_PORTRAIT = "readerScreenPicNumberForPortrait"
    const val SHOW_SINGLE_IMAGE_ON_FIRST_PAGE = "showSingleImageOnFirstPage"
    const val ENABLE_TAP_TO_TURN_PAGES = "enableTapToTurnPages"
    const val REVERSE_TAP_TO_TURN_PAGES = "reverseTapToTurnPages"
    const val ENABLE_PAGE_ANIMATION = "enablePageAnimation"
    const val AUTO_PAGE_TURNING_INTERVAL = "autoPageTurningInterval"
    const val ENABLE_DOUBLE_TAP_TO_ZOOM = "enableDoubleTapToZoom"
    const val ENABLE_LONG_PRESS_TO_ZOOM = "enableLongPressToZoom"
    const val LONG_PRESS_ZOOM_POSITION = "longPressZoomPosition"
    const val LIMIT_IMAGE_WIDTH = "limitImageWidth"
    const val ENABLE_TURN_PAGE_BY_VOLUME_KEY = "enableTurnPageByVolumeKey"
    const val ENABLE_CLOCK_AND_BATTERY_INFO_IN_READER = "enableClockAndBatteryInfoInReader"
    const val SHOW_PAGE_NUMBER_IN_READER = "showPageNumberInReader"
    const val SHOW_SYSTEM_STATUS_BAR = "showSystemStatusBar"
    const val QUICK_COLLECT_IMAGE = "quickCollectImage"
    const val PRELOAD_IMAGE_COUNT = "preloadImageCount"
    const val READER_SCROLL_SPEED = "readerScrollSpeed"
    const val SHOW_CHAPTER_COMMENTS = "showChapterComments"
    const val SHOW_CHAPTER_COMMENTS_AT_END = "showChapterCommentsAtEnd"
    const val ENABLE_CUSTOM_IMAGE_PROCESSING = "enableCustomImageProcessing"
    const val CUSTOM_IMAGE_PROCESSING = "customImageProcessing"
    const val COMIC_SPECIFIC_SETTINGS = "comicSpecificSettings"
    const val DEVICE_SPECIFIC_SETTINGS = "deviceSpecificSettings"
    const val LOCAL_FAVORITES_FIRST = "localFavoritesFirst"
    const val AUTO_CLOSE_FAVORITE_PANEL = "autoCloseFavoritePanel"
    const val NEW_FAVORITE_ADD_TO = "newFavoriteAddTo"
    const val MOVE_FAVORITE_AFTER_READ = "moveFavoriteAfterRead"
    const val QUICK_FAVORITE = "quickFavorite"
    const val ON_CLICK_FAVORITE = "onClickFavorite"
    const val FOLLOW_UPDATES_FOLDER = "followUpdatesFolder"
    const val COMIC_SOURCE_LIST_URL = "comicSourceListUrl"
    const val CUSTOM_COMIC_SOURCE_LIST_URL = "customComicSourceListUrl"
    const val LANGUAGE = "language"
    const val CACHE_SIZE = "cacheSize"
    const val CHECK_UPDATE_ON_START = "checkUpdateOnStart"
    const val PRIVATE_READING = "privateReading"
    const val AUTHORIZATION_REQUIRED = "authorizationRequired"
    const val DEVICE_ID = "deviceId"
    const val WEBDAV = "webdav"
    const val DISABLE_SYNC_FIELDS = "disableSyncFields"
    const val DATA_VERSION = "dataVersion"
    const val PROXY = "proxy"
    const val ENABLE_DNS_OVERRIDES = "enableDnsOverrides"
    const val DNS_OVERRIDES = "dnsOverrides"
    const val SNI = "sni"
    const val IGNORE_BAD_CERTIFICATE = "ignoreBadCertificate"
    const val DOWNLOAD_THREADS = "downloadThreads"

    /** All preference keys in [AppSettings] declaration order. */
    val ALL: List<String> = listOf(
        THEME_MODE, COLOR, MANUAL_COLOR, FLOATING_BAR, FLOATING_BAR_SEARCH, HAPTIC_FEEDBACK,
        COMIC_DISPLAY_MODE, COMIC_TILE_SCALE, COMIC_LIST_DISPLAY_MODE, INITIAL_PAGE,
        EXPLORE_PAGES, CATEGORIES, FAVORITES, SEARCH_SOURCES, DEFAULT_SEARCH_TARGET,
        AUTO_ADD_LANGUAGE_FILTER, DAILY_RECOMMENDATIONS, SHOW_FAVORITE_STATUS_ON_TILE,
        SHOW_HISTORY_STATUS_ON_TILE, REVERSE_CHAPTER_ORDER, BLOCKED_WORDS,
        BLOCKED_COMMENT_WORDS, READER_MODE, READER_SCREEN_PIC_NUMBER_FOR_LANDSCAPE,
        READER_SCREEN_PIC_NUMBER_FOR_PORTRAIT, SHOW_SINGLE_IMAGE_ON_FIRST_PAGE,
        ENABLE_TAP_TO_TURN_PAGES, REVERSE_TAP_TO_TURN_PAGES, ENABLE_PAGE_ANIMATION,
        AUTO_PAGE_TURNING_INTERVAL, ENABLE_DOUBLE_TAP_TO_ZOOM, ENABLE_LONG_PRESS_TO_ZOOM,
        LONG_PRESS_ZOOM_POSITION, LIMIT_IMAGE_WIDTH, ENABLE_TURN_PAGE_BY_VOLUME_KEY,
        ENABLE_CLOCK_AND_BATTERY_INFO_IN_READER, SHOW_PAGE_NUMBER_IN_READER,
        SHOW_SYSTEM_STATUS_BAR, QUICK_COLLECT_IMAGE, PRELOAD_IMAGE_COUNT, READER_SCROLL_SPEED,
        SHOW_CHAPTER_COMMENTS, SHOW_CHAPTER_COMMENTS_AT_END, ENABLE_CUSTOM_IMAGE_PROCESSING,
        CUSTOM_IMAGE_PROCESSING, COMIC_SPECIFIC_SETTINGS, DEVICE_SPECIFIC_SETTINGS,
        LOCAL_FAVORITES_FIRST, AUTO_CLOSE_FAVORITE_PANEL, NEW_FAVORITE_ADD_TO,
        MOVE_FAVORITE_AFTER_READ, QUICK_FAVORITE, ON_CLICK_FAVORITE, FOLLOW_UPDATES_FOLDER,
        COMIC_SOURCE_LIST_URL, CUSTOM_COMIC_SOURCE_LIST_URL, LANGUAGE, CACHE_SIZE,
        CHECK_UPDATE_ON_START, PRIVATE_READING, AUTHORIZATION_REQUIRED, DEVICE_ID, WEBDAV, DISABLE_SYNC_FIELDS,
        DATA_VERSION, PROXY, ENABLE_DNS_OVERRIDES, DNS_OVERRIDES, SNI, IGNORE_BAD_CERTIFICATE,
        DOWNLOAD_THREADS,
    )

    /** Keys that the per-comic / per-device reader override layers may contain. */
    val READER_OVERRIDABLE: List<String> = listOf(
        READER_MODE, READER_SCREEN_PIC_NUMBER_FOR_LANDSCAPE,
        READER_SCREEN_PIC_NUMBER_FOR_PORTRAIT, SHOW_SINGLE_IMAGE_ON_FIRST_PAGE,
        ENABLE_TAP_TO_TURN_PAGES, REVERSE_TAP_TO_TURN_PAGES, ENABLE_PAGE_ANIMATION,
        AUTO_PAGE_TURNING_INTERVAL, ENABLE_DOUBLE_TAP_TO_ZOOM, ENABLE_LONG_PRESS_TO_ZOOM,
        LONG_PRESS_ZOOM_POSITION, LIMIT_IMAGE_WIDTH, ENABLE_TURN_PAGE_BY_VOLUME_KEY,
        ENABLE_CLOCK_AND_BATTERY_INFO_IN_READER, SHOW_PAGE_NUMBER_IN_READER,
        SHOW_SYSTEM_STATUS_BAR, QUICK_COLLECT_IMAGE, PRELOAD_IMAGE_COUNT, READER_SCROLL_SPEED,
        SHOW_CHAPTER_COMMENTS, SHOW_CHAPTER_COMMENTS_AT_END,
    )
}
