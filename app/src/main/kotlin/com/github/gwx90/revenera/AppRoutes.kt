package com.github.gwx90.revenera

import kotlinx.serialization.Serializable

/** Stable top-level destinations. Feature modules can add nested routes later. */
@Serializable
data class MainTabRoute(val index: Int)

@Serializable
sealed interface IncomingRoute

@Serializable
data class SearchRoute(
    val sourceKey: String? = null,
    val query: String = "",
    val options: List<String> = emptyList(),
    val sharedText: String? = null,
) : IncomingRoute

@Serializable
data object FollowRoute : IncomingRoute

@Serializable
data object HistoryRoute

@Serializable
data object LibraryRoute

@Serializable
data object ImageFavoritesRoute

@Serializable
data object DownloadsRoute

@Serializable
data class CategoryComicsRoute(
    val sourceKey: String,
    val category: String,
    val param: String? = null,
    val options: List<String> = emptyList(),
)

@Serializable
data class ComicDetailsRoute(
    val sourceKey: String,
    val comicId: String,
    val title: String = "",
    val coverUrl: String = "",
    val sharedKey: String = "",
) : IncomingRoute

@Serializable
data object SettingsRoute

@Serializable
data class SettingsSectionRoute(val sectionId: String)

@Serializable
data object SourcesRoute

@Serializable
data class SourceCatalogRoute(val address: String)

@Serializable
data class SourceDetailRoute(val sourceKey: String)

@Serializable
data object DebugEvaluatorRoute

@Serializable
data class ReaderRootRoute(
    val sourceKey: String,
    val comicId: String,
    val ep: Int = 1,
    val page: Int = 1,
    val chapterGroup: Int? = null,
    val resume: Boolean = false,
    val favoriteEid: String? = null,
    /** Null for other entrances, empty for a single-volume comic opened from details. */
    val detailEid: String? = null,
)

enum class MainTab(
    val index: Int,
    val title: String,
    val usesLowSurface: Boolean = false,
) {
    HOME(0, "首页", usesLowSurface = true),
    FAVORITES(1, "收藏"),
    EXPLORE(2, "发现"),
    CATEGORIES(3, "分类"),
    FOLLOW(4, "追更"),
    ;

    companion object {
        val compactTabs = listOf(HOME, FAVORITES, EXPLORE, CATEGORIES)

        fun fromIndex(index: Int): MainTab = entries.firstOrNull { it.index == index } ?: HOME
    }
}

fun clampInitialPage(initialPage: Int): Int = initialPage.coerceIn(
    MainTab.HOME.index,
    MainTab.CATEGORIES.index,
)
