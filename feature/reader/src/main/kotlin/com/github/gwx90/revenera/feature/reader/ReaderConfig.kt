package com.github.gwx90.revenera.feature.reader

import com.github.gwx90.revenera.core.datastore.AppSettings
import com.github.gwx90.revenera.core.datastore.ReaderConfigResolver
import com.github.gwx90.revenera.core.model.LongPressZoomPosition
import com.github.gwx90.revenera.core.model.QuickCollectImageMode
import com.github.gwx90.revenera.core.model.ReaderMode

internal data class ReaderConfig(
    val mode: ReaderMode,
    val tap: Boolean,
    val reverse: Boolean,
    val animate: Boolean,
    val doubleTap: Boolean,
    val longPress: Boolean,
    val zoomCenter: Boolean,
    val limitWidth: Boolean,
    val volume: Boolean,
    val clock: Boolean,
    val pageNumber: Boolean,
    val statusBar: Boolean,
    val preload: Int,
    val seconds: Int,
    val reverseChapters: Boolean,
    private val portraitColumns: Int,
    private val landscapeColumns: Int,
    val singleFirst: Boolean = false,
    val quickCollect: QuickCollectImageMode = QuickCollectImageMode.NO,
    val comments: Boolean = true,
    private val appendComments: Boolean,
    val script: String? = null,
    val scrollSpeed: Float = 1f,
) {
    // Temporary HUD mode changes must not discard the saved gallery preferences.
    val portrait get() = if (mode.isGallery) portraitColumns else 1
    val landscape get() = if (mode.isGallery) landscapeColumns else 1
    val commentsAtEnd get() = comments && appendComments && mode.isGallery && !mode.vertical
}

internal fun ReaderConfigResolver.readerConfig(s: AppSettings, comicId: String, key: String): ReaderConfig {
    fun flag(name: String, default: Boolean) = resolveBoolean(s, comicId, key, name, default)
    val mode = ReaderMode.fromKey(resolveString(s, comicId, key, "readerMode", s.readerMode.key))
    val comments = flag("showChapterComments", s.showChapterComments)
    fun pageSize(name: String, default: Int) =
        resolveInt(s, comicId, key, name, default).coerceIn(1, 5)
    return ReaderConfig(
        mode = mode,
        tap = flag("enableTapToTurnPages", s.enableTapToTurnPages),
        reverse = flag("reverseTapToTurnPages", s.reverseTapToTurnPages),
        animate = flag("enablePageAnimation", s.enablePageAnimation),
        doubleTap = flag("enableDoubleTapToZoom", s.enableDoubleTapToZoom),
        longPress = flag("enableLongPressToZoom", s.enableLongPressToZoom),
        zoomCenter = resolveString(s, comicId, key, "longPressZoomPosition", s.longPressZoomPosition.key) ==
            LongPressZoomPosition.CENTER.key,
        limitWidth = flag("limitImageWidth", s.limitImageWidth),
        volume = flag("enableTurnPageByVolumeKey", s.enableTurnPageByVolumeKey),
        clock = flag("enableClockAndBatteryInfoInReader", s.enableClockAndBatteryInfoInReader),
        pageNumber = flag("showPageNumberInReader", s.showPageNumberInReader),
        statusBar = flag("showSystemStatusBar", s.showSystemStatusBar),
        preload = resolveInt(s, comicId, key, "preloadImageCount", s.preloadImageCount).coerceIn(1, 16),
        seconds = resolveInt(s, comicId, key, "autoPageTurningInterval", s.autoPageTurningInterval).coerceIn(1, 20),
        reverseChapters = s.reverseChapterOrder,
        portraitColumns = pageSize("readerScreenPicNumberForPortrait", s.readerScreenPicNumberForPortrait),
        landscapeColumns = pageSize("readerScreenPicNumberForLandscape", s.readerScreenPicNumberForLandscape),
        singleFirst = flag("showSingleImageOnFirstPage", s.showSingleImageOnFirstPage),
        quickCollect = QuickCollectImageMode.fromKey(
            resolveString(s, comicId, key, "quickCollectImage", s.quickCollectImage.key),
        ),
        comments = comments,
        appendComments = flag("showChapterCommentsAtEnd", s.showChapterCommentsAtEnd),
        script = s.customImageProcessing.takeIf { s.enableCustomImageProcessing },
        scrollSpeed = resolveFloat(s, comicId, key, "readerScrollSpeed", s.readerScrollSpeed)
            .takeIf { it.isFinite() }?.coerceIn(0.5f, 3f) ?: 1f,
    )
}
