package com.github.gwx90.revenera.feature.reader

/** Only the viewport sees screen numbers. History, downloads and selections use original pages. */
internal data class SpreadLayout(
    val count: Int,
    val columns: Int = 1,
    val firstSingle: Boolean = false,
    val rtl: Boolean = false,
    val comments: Boolean = false,
) {
    private val lead = if (firstSingle) 1 else 0
    fun screenFor(page: Int) = if (page <= lead) 1 else lead + 1 + (page - lead - 1) / columns
    val imageScreens = screenFor(count)
    val screens = imageScreens + if (comments) 1 else 0

    fun images(screen: Int): IntRange {
        if (screen !in 1..imageScreens) return IntRange.EMPTY
        if (screen <= lead) return 1..1
        val start = lead + 1 + (screen - lead - 1) * columns
        return start..minOf(count, start + columns - 1)
    }

    fun at(screen: Int, x: Float): Int? {
        val row = images(screen)
        if (row.isEmpty()) return null
        val n = row.last - row.first + 1
        val cell = (x * n).toInt().coerceIn(0, n - 1)
        return if (rtl) row.last - cell else row.first + cell
    }
}
