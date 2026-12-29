package com.github.gwx90.revenera.feature.favorites

import com.github.gwx90.revenera.core.model.FavoriteComic
import com.github.gwx90.revenera.feature.favorites.ui.FavoriteFolderJson
import com.github.gwx90.revenera.feature.favorites.ui.FavoriteSelection
import com.github.gwx90.revenera.feature.favorites.ui.itemKey
import com.github.gwx90.revenera.feature.favorites.ui.refreshFavorites
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FavoriteSelectionTest {
    private val books = List(12) {
        FavoriteComic("A", "$it", "書 $it", "", "2026-12-22 12:00:00", "source",
            tags = listOf("tag:\"中文\""), displayOrder = it)
    }

    @Test
    fun reverseRangeUsesVisibleOrderAndPreservesEarlierSelection() {
        val selection = FavoriteSelection().toggle(books[0].itemKey).toggle(books[6].itemKey)
            .extend(books, books[3].itemKey)
        assertEquals(setOf(0, 3, 4, 5, 6).map { books[it].itemKey }.toSet(), selection.keys)
        assertTrue(books[0].copy(folderName = "B").itemKey !in selection.keys)
        assertTrue(books[0].copy(sourceKey = "other").itemKey !in selection.keys)
    }

    @Test
    fun jsonPreservesSourceTagsAndOrderAndAcceptsLegacyId() {
        val encoded = FavoriteFolderJson.encode("A", books)
        val (name, decoded) = FavoriteFolderJson.decode(encoded.inputStream(), emptySet())
        assertEquals("A" to books, name to decoded)
        val legacy = """{"name":"旧","comics":[{"target":"42","type":2,"name":"漫画"}]}"""
        val comic = FavoriteFolderJson.decode(legacy.byteInputStream(), emptySet()).second.single()
        assertEquals("42", comic.comicId)
        assertEquals("jm", comic.sourceKey)
    }

    @Test
    fun legacyTypeZeroDistinguishesLocalCoversFromPicacg() {
        val text = """{"name":"旧书架","comics":[
            {"target":"12","type":0,"name":"本地","coverPath":"cover.jpg"},
            {"id":"13","type":0,"name":"线上","coverPath":"https://example.com/a.jpg"}
        ]}"""
        val (_, items) = FavoriteFolderJson.decode(text.byteInputStream(), emptySet())
        assertEquals(listOf("local", "picacg"), items.map { it.sourceKey })
    }

    @Test
    fun unknownDartSourceCannotSilentlyBecomeLocal() {
        val text = """{"name":"旧","comics":[{"id":"42","type":-123,"name":"漫画"}]}"""
        assertTrue(runCatching { FavoriteFolderJson.decode(text.byteInputStream(), emptySet()) }.isFailure)
    }

    @Test
    fun refreshRunsFourWorkersAndContinuesAfterOneFailure() = runTest {
        var active = 0
        var peak = 0
        val seen = mutableListOf<String>()
        val count = refreshFavorites(books) {
            seen += it.comicId
            peak = maxOf(peak, ++active)
            delay(10)
            active--
            check(it.comicId != "1")
        }
        assertEquals(4, peak)
        assertEquals(11, count)
        assertEquals(books.size, seen.distinct().size)
    }
}
