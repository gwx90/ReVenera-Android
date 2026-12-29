package com.github.gwx90.revenera.core.model

/** `theme_mode` values. */
enum class ThemeMode(val key: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark");

    companion object {
        fun fromKey(key: String?): ThemeMode = entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}

/** `color` / `manualColor` values: system (Monet) plus the 8 preset seeds. */
enum class ThemeColorKey(val key: String, val argb: Long?) {
    SYSTEM("system", null),
    PURPLE("purple", 0xFF6750A4),
    BLUE("blue", 0xFF2765C6),
    CYAN("cyan", 0xFF00889F),
    GREEN("green", 0xFF24854A),
    YELLOW("yellow", 0xFFD4A51D),
    ORANGE("orange", 0xFFDE651D),
    RED("red", 0xFFC43137),
    PINK("pink", 0xFFC94581);

    val isSystem: Boolean get() = this == SYSTEM

    companion object {
        /** The 8 manual seeds, in palette order. */
        val PRESETS: List<ThemeColorKey> = entries.filterNot { it.isSystem }

        fun fromKey(key: String?): ThemeColorKey = entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}

/** `readerMode` values; the keys must match the Flutter enum exactly. */
enum class ReaderMode(val key: String) {
    GALLERY_LEFT_TO_RIGHT("galleryLeftToRight"),
    GALLERY_RIGHT_TO_LEFT("galleryRightToLeft"),
    GALLERY_TOP_TO_BOTTOM("galleryTopToBottom"),
    CONTINUOUS_TOP_TO_BOTTOM("continuousTopToBottom"),
    CONTINUOUS_LEFT_TO_RIGHT("continuousLeftToRight"),
    CONTINUOUS_RIGHT_TO_LEFT("continuousRightToLeft");

    val isGallery: Boolean get() = key.startsWith("gallery")
    val isContinuous: Boolean get() = key.startsWith("continuous")

    companion object {
        fun fromKey(key: String?): ReaderMode =
            entries.firstOrNull { it.key == key } ?: GALLERY_LEFT_TO_RIGHT
    }
}

/** `comicDisplayMode` values. */
enum class ComicDisplayMode(val key: String) {
    DETAILED("detailed"),
    BRIEF("brief");

    companion object {
        fun fromKey(key: String?): ComicDisplayMode = entries.firstOrNull { it.key == key } ?: DETAILED
    }
}

/** `comicListDisplayMode` values. */
enum class ComicListDisplayMode(val key: String) {
    PAGING("paging"),
    CONTINUOUS("continuous");

    companion object {
        fun fromKey(key: String?): ComicListDisplayMode =
            entries.firstOrNull { it.key == key } ?: PAGING
    }
}

/** `quickCollectImage` values (case preserved: v1 stores "No"/"DoubleTap"/"Swipe"). */
enum class QuickCollectImageMode(val key: String) {
    NO("No"),
    DOUBLE_TAP("DoubleTap"),
    SWIPE("Swipe");

    companion object {
        fun fromKey(key: String?): QuickCollectImageMode = entries.firstOrNull { it.key == key } ?: NO
    }
}

/** `longPressZoomPosition` values. */
enum class LongPressZoomPosition(val key: String) {
    PRESS("press"),
    CENTER("center");

    companion object {
        fun fromKey(key: String?): LongPressZoomPosition =
            entries.firstOrNull { it.key == key } ?: PRESS
    }
}

/** `onClickFavorite` values. */
enum class FavoriteClickAction(val key: String) {
    VIEW_DETAIL("viewDetail"),
    READ("read");

    companion object {
        fun fromKey(key: String?): FavoriteClickAction =
            entries.firstOrNull { it.key == key } ?: VIEW_DETAIL
    }
}

/** `moveFavoriteAfterRead` values. */
enum class MoveFavoriteAfterRead(val key: String) {
    NONE("none"),
    END("end"),
    START("start");

    companion object {
        fun fromKey(key: String?): MoveFavoriteAfterRead =
            entries.firstOrNull { it.key == key } ?: NONE
    }
}

/** `newFavoriteAddTo` values. */
enum class NewFavoritePosition(val key: String) {
    START("start"),
    END("end");

    companion object {
        fun fromKey(key: String?): NewFavoritePosition =
            entries.firstOrNull { it.key == key } ?: END
    }
}

/** `autoAddLanguageFilter` values. */
enum class LanguageFilter(val key: String) {
    NONE("none"),
    CHINESE("chinese"),
    ENGLISH("english"),
    JAPANESE("japanese");

    companion object {
        fun fromKey(key: String?): LanguageFilter = entries.firstOrNull { it.key == key } ?: NONE
    }
}
