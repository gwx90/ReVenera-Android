package com.github.gwx90.revenera.feature.favorites.ui

import com.github.gwx90.revenera.core.model.FavoriteComic

internal val FavoriteComic.itemKey: String
    get() = "${folderName.length}:$folderName${sourceKey.length}:$sourceKey$comicId"

internal data class FavoriteSelection(val keys: Set<String> = emptySet(), val anchor: String? = null) {
    fun toggle(key: String): FavoriteSelection {
        val next = if (key in keys) keys - key else keys + key
        return FavoriteSelection(next, next.lastOrNull())
    }

    fun extend(items: List<FavoriteComic>, key: String): FavoriteSelection {
        val start = items.indexOfFirst { it.itemKey == anchor }
        val end = items.indexOfFirst { it.itemKey == key }
        if (start < 0 || end < 0 || start == end) return toggle(key)
        val range = minOf(start, end)..maxOf(start, end)
        return FavoriteSelection(keys + range.map { items[it].itemKey }, key)
    }
}
