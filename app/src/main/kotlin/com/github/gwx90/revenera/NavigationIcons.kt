package com.github.gwx90.revenera

import androidx.compose.material.icons.materialIcon
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.addPathNodes

/** 24 dp Material vectors. Outlined states cut holes in the same silhouette. */
internal object NavigationIcons {
    private const val BOOKMARKS =
        "M19 18L21 19V3Q21 1 19 1H8Q6 1 6 3H19Z " +
            "M15 5H5Q3 5 3 7V23L10 20L17 23V7Q17 5 15 5Z"
    private const val COMPASS =
        "M12 2A10 10 0 1 1 12 22A10 10 0 1 1 12 2Z " +
            "M17.5 6.5L14.5 14.5L6.5 17.5L9.5 9.5Z " +
            "M12 11A1 1 0 1 1 12 13A1 1 0 1 1 12 11Z"
    private const val CATEGORY =
        "M12 2L6.5 11H17.5ZM3 13H11V21H3Z " +
            "M17.5 12.5A4.5 4.5 0 1 1 17.5 21.5A4.5 4.5 0 1 1 17.5 12.5Z"

    val Bookmarks by icon("Bookmarks", BOOKMARKS)
    val BookmarksOutline by icon("BookmarksOutline", BOOKMARKS + " M5 7H15V20L10 17.85L5 20Z")
    val Explore by icon("Explore", COMPASS)
    val ExploreOutline by icon("ExploreOutline", COMPASS + " M12 4A8 8 0 1 1 12 20A8 8 0 1 1 12 4Z")
    val Category by icon("Category", CATEGORY)
    val CategoryOutline by icon(
        "CategoryOutline",
        CATEGORY + " M12 5.84L10.07 9H13.93ZM5 15H9V19H5Z " +
            "M17.5 14.5A2.5 2.5 0 1 1 17.5 19.5A2.5 2.5 0 1 1 17.5 14.5Z",
    )
    val Sources by icon(
        "Sources",
        "M4 6H2V20Q2 22 4 22H18V20H4Z " +
            "M8 2H20Q22 2 22 4V16Q22 18 20 18H8Q6 18 6 16V4Q6 2 8 2Z " +
            "M9 5H19V7H9ZM9 9H19V11H9ZM9 13H16V15H9Z",
    )

    private fun icon(name: String, path: String) = lazy {
        materialIcon(name) {
            addPath(
                pathData = addPathNodes(path),
                pathFillType = PathFillType.EvenOdd,
                fill = SolidColor(Color.Black),
            )
        }
    }
}
