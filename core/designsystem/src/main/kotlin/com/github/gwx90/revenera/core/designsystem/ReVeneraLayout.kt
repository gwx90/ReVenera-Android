package com.github.gwx90.revenera.core.designsystem

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.gwx90.revenera.core.model.ComicDisplayMode
import kotlin.math.ceil
import kotlin.math.floor

enum class ReVeneraWindowClass {
    COMPACT,
    MEDIUM,
    EXPANDED,
}

object ReVeneraBreakpoints {
    val CompactMaxWidth = 600.dp
    val MediumMaxWidth = 1300.dp
    val DualPaneMinWidth = 720.dp
    val PopupDialogMinWidth = 500.dp
    val MediumRailWidth = 84.dp
    val ExpandedRailWidth = 280.dp

    fun classify(width: Dp): ReVeneraWindowClass = when {
        width <= CompactMaxWidth -> ReVeneraWindowClass.COMPACT
        width <= MediumMaxWidth -> ReVeneraWindowClass.MEDIUM
        else -> ReVeneraWindowClass.EXPANDED
    }

    fun isDualPane(width: Dp): Boolean = width > DualPaneMinWidth

    fun isPopupDialog(width: Dp): Boolean = width > PopupDialogMinWidth

    fun railWidth(windowClass: ReVeneraWindowClass): Dp = when (windowClass) {
        ReVeneraWindowClass.COMPACT -> 0.dp
        ReVeneraWindowClass.MEDIUM -> MediumRailWidth
        ReVeneraWindowClass.EXPANDED -> ExpandedRailWidth
    }
}

data class ComicGridSpec(
    val columns: Int,
    val itemWidth: Dp,
    val itemHeight: Dp,
    val coverWidth: Dp,
    val childAspectRatio: Float,
) {
    companion object {
        fun forMode(
            width: Dp,
            displayMode: ComicDisplayMode,
            scale: Float = 1f,
        ): ComicGridSpec = when (displayMode) {
            ComicDisplayMode.DETAILED -> detailed(width, scale)
            ComicDisplayMode.BRIEF -> brief(width, scale)
        }

        fun detailed(width: Dp, scale: Float = 1f): ComicGridSpec {
            val safeScale = scale.coerceIn(0.5f, 1.5f)
            val columns = maxOf(1, floor(width.value / 360f).toInt())
            val itemWidth = width / columns
            val itemHeight = 152.dp * safeScale
            val coverWidth = minOf(itemHeight * 0.68f, itemWidth * 0.40f)
            return ComicGridSpec(
                columns = columns,
                itemWidth = itemWidth,
                itemHeight = itemHeight,
                coverWidth = coverWidth,
                childAspectRatio = itemWidth.value / itemHeight.value,
            )
        }

        fun brief(width: Dp, scale: Float = 1f): ComicGridSpec {
            val w = width.value / scale.coerceIn(0.5f, 1.5f)
            val columns = maxOf(if (w >= 320f) 3 else 1, ceil(w / 192f).toInt())
            val itemWidth = width / columns
            val itemHeight = itemWidth / 0.64f
            return ComicGridSpec(
                columns = columns,
                itemWidth = itemWidth,
                itemHeight = itemHeight,
                coverWidth = itemWidth,
                childAspectRatio = 0.64f,
            )
        }
    }
}
