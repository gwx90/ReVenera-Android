package com.github.gwx90.revenera.feature.reader

import com.github.gwx90.revenera.core.model.ReaderRules

/** Only the viewport sees screen numbers. History, downloads and selections use original pages. */
internal data class SpreadLayout(
    val count: Int,
    val columns: Int = 1,
    val firstSingle: Boolean = false,
    val rtl: Boolean = false,
    val comments: Boolean = false,
) {
    fun screenFor(page: Int) = ReaderRules.screenFor(page, columns, firstSingle)
    val imageScreens = screenFor(count)
    val screens = imageScreens + if (comments) 1 else 0

    fun images(screen: Int): IntRange =
        if (screen in 1..imageScreens) ReaderRules.images(screen, count, columns, firstSingle) else IntRange.EMPTY

    fun at(screen: Int, x: Float): Int? {
        val row = images(screen)
        if (row.isEmpty()) return null
        val n = row.last - row.first + 1
        val cell = (x * n).toInt().coerceIn(0, n - 1)
        return if (rtl) row.last - cell else row.first + cell
    }
}
