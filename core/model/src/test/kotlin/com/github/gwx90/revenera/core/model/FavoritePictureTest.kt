package com.github.gwx90.revenera.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FavoritePictureTest {
    private val picture = ImageFavoriteItem("comic", "source", "same", 1, "One", 2, "")

    @Test fun duplicateChapterIdsUseVolumeAndSourceStillReceivesItsOriginalId() {
        val main = picture.forGroup("Main")
        val extra = picture.copy(ep = 2).forGroup("Extras")
        val moved = ComicChapters.Grouped(linkedMapOf(
            "Empty" to linkedMapOf(),
            "Extras" to linkedMapOf("same" to "Two"),
            "Main" to linkedMapOf("same" to "One"),
        ))
        assertEquals("same", main.sourceEpisode)
        assertEquals(FavoritePosition("same", 2, 3, 1), main.positionIn(moved))
        assertEquals(FavoritePosition("same", 1, 2, 1), extra.positionIn(moved))
        assertNull(picture.positionIn(moved))
        assertNull(main.positionIn(ComicChapters.Flat(linkedMapOf("same" to "Two"))))
        assertNotEquals(main.pictureKey(), extra.pictureKey())
        assertEquals(main.pictureKey(), main.copy(ep = 2).pictureKey())
        assertNotEquals(main.pictureKey(), main.copy(page = 1).pictureKey())
    }

    @Test fun legacyBookmarksWithoutIdsKeepTheirOriginalOrdinals() {
        val first = picture.copy(eid = "")
        val second = first.copy(ep = 2)
        val grouped = ImageFavoriteItem.groupByEpisode(listOf(first, second))
        assertEquals(listOf(1, 2), grouped.map { it.ep })
        val local = second.copy(sourceKey = SourceKeys.LOCAL)
        assertEquals(FavoritePosition("2", 1, null, 1),
            local.positionIn(ComicChapters.Flat(linkedMapOf("2" to "Two"))))
    }
}
