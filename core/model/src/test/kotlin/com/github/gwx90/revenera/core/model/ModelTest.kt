package com.github.gwx90.revenera.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelTest {

    @Test
    fun flatChaptersKeepSourceOrder() {
        val chapters = linkedMapOf("c" to "3", "a" to "1", "b" to "2")
        val flat = ComicChapters.Flat(chapters)
        assertEquals(listOf("c", "a", "b"), flat.chapterIds)
        assertEquals(3, flat.chapterCount)
        assertEquals("2", flat.chapterName("b"))
        assertFalse(flat.isEmpty)
    }

    @Test
    fun groupedChaptersKeepGroupAndChapterOrder() {
        val groups = linkedMapOf(
            "G2" to linkedMapOf("e7" to "7", "e8" to "8"),
            "G1" to linkedMapOf("e1" to "1"),
        )
        val grouped = ComicChapters.Grouped(groups)
        assertEquals(listOf("G2", "G1"), grouped.groupNames)
        assertEquals(listOf("e7", "e8", "e1"), grouped.chapterIds)
        assertEquals(3, grouped.chapterCount)
        assertEquals("1", grouped.chapterName("e1"))
        assertNull(grouped.chapterName("missing"))
    }

    @Test
    fun comicDefaultsToLocalSourceKeyNeverIntHash() {
        val comic = Comic(id = "abc", title = "T")
        assertEquals("local", comic.sourceKey)
        assertTrue(comic.isLocal)
        assertEquals("local", SourceKeys.LOCAL)
    }

    @Test
    fun historyRecordIsOneBasedByDefault() {
        val record = HistoryRecord(
            comicId = "1",
            title = "t",
            cover = "c",
            updatedAtEpochMs = 0L,
        )
        assertEquals(1, record.ep)
        assertEquals(1, record.page)
        assertNull(record.chapterGroup)
        assertEquals("local", record.sourceKey)
    }

    @Test
    fun opaqueIdsSurvivePackedHistoryAlongsideLegacyPositions() {
        val ids = listOf("1", "1-2", "a,b", "a", "b", " eid:2:, 第三章 ")
        val marks = ids.map { checkNotNull(ReadEpisodesCodec.idKey(it)) }.toSet() + "1-2"
        assertEquals(ids.size + 1, marks.size)
        val row = HistoryRecord("book", "", "", 1, readEpisodes = ReadEpisodesCodec.decode(ReadEpisodesCodec.encode(marks)))
        assertEquals(marks, row.readEpisodes)
        ids.forEach { assertTrue(row.isRead(it, 3, null, false)) }
        assertTrue(row.isRead(null, 2, 1, false))
        assertFalse(row.isRead("missing", 1, null, false))
        assertNull(ReadEpisodesCodec.idKey(""))
    }

    @Test
    fun readEpisodesUseNumericOrder() {
        val encoded = ReadEpisodesCodec.encode(setOf("10", "2", "1-3", "1-2"))
        assertEquals("1-2,1-3,2,10", encoded)
        assertEquals(setOf("1", "2", "10"), ReadEpisodesCodec.decode(" 1,2, 10 ,,"))
        assertTrue(ReadEpisodesCodec.decode(null).isEmpty())
    }

    @Test
    fun followSourcesMatchReferencePatterns() {
        assertEquals(5, FollowSource.entries.size)
        assertEquals("12345/abcdef1234", FollowSource.EHENTAI.normalize("https://e-hentai.org/g/12345/ABCDEF1234/"))
        assertEquals("12345", FollowSource.JM.normalize("JM12345"))
        assertEquals("12345", FollowSource.JM.normalize("12345"))
        assertNull(FollowSource.JM.normalize("JM0"))
        assertEquals("abcdefabcdefabcdefabcdef", FollowSource.PICACG.normalize("ABCDEFABCDEFABCDEFABCDEF"))
        assertNull(FollowSource.PICACG.normalize("xyz"))
        assertEquals("user_id-1", FollowSource.COPY.normalize("user_id-1"))
        assertNull(FollowSource.COPY.normalize("bad id!"))
        assertEquals("123456", FollowSource.YAMIBO.normalize("123456"))
        assertNull(FollowSource.YAMIBO.normalize("abc"))
        assertTrue(FollowSource.PICACG.usesSession)
        assertTrue(FollowSource.COPY.usesSession)
        assertFalse(FollowSource.JM.usesSession)
    }

    @Test
    fun settingsEnumsUseReferenceKeys() {
        assertEquals(6, ReaderMode.entries.size)
        assertEquals("galleryRightToLeft", ReaderMode.GALLERY_RIGHT_TO_LEFT.key)
        assertEquals(ReaderMode.CONTINUOUS_LEFT_TO_RIGHT, ReaderMode.fromKey("continuousLeftToRight"))
        assertEquals(ReaderMode.GALLERY_LEFT_TO_RIGHT, ReaderMode.fromKey("nope"))

        assertEquals(8, ThemeColorKey.PRESETS.size)
        assertEquals(0xFF6750A4, ThemeColorKey.PURPLE.argb)
        assertEquals(ThemeColorKey.SYSTEM, ThemeColorKey.fromKey("system"))

        assertEquals("No", QuickCollectImageMode.NO.key)
        assertEquals(QuickCollectImageMode.SWIPE, QuickCollectImageMode.fromKey("Swipe"))
        assertEquals("viewDetail", FavoriteClickAction.VIEW_DETAIL.key)
        assertEquals("end", NewFavoritePosition.END.key)
        assertEquals(LanguageFilter.JAPANESE, LanguageFilter.fromKey("japanese"))
        assertEquals(MoveFavoriteAfterRead.START, MoveFavoriteAfterRead.fromKey("start"))
        assertEquals(LongPressZoomPosition.CENTER, LongPressZoomPosition.fromKey("center"))
        assertEquals(ComicListDisplayMode.CONTINUOUS, ComicListDisplayMode.fromKey("continuous"))
        assertEquals(ComicDisplayMode.BRIEF, ComicDisplayMode.fromKey("brief"))
        assertEquals(ThemeMode.DARK, ThemeMode.fromKey("dark"))
    }

    @Test
    fun imageFavoritesUseFlatNumbersAndHistoryUsesTheGroup() {
        val chapters = ComicChapters.Grouped(linkedMapOf(
            "Main" to linkedMapOf("a" to "First"),
            "Extras" to linkedMapOf("b" to "First", "c" to "Second"),
        ))
        val item = ImageFavoriteItem("comic", "source", "b", 2, "First", 1, "")
        val expected = FavoritePosition("b", flatEp = 2, group = 2, ep = 1)
        assertEquals(expected, item.positionIn(chapters))
        assertEquals(expected, item.copy(ep = 1).positionIn(chapters))
        assertEquals(expected, item.copy(eid = "").positionIn(chapters))
        assertNull(item.copy(eid = "gone").positionIn(chapters))
        assertEquals(FavoritePosition("b", 1, null, 1),
            item.positionIn(ComicChapters.Flat(linkedMapOf("b" to "First"))))
        assertEquals(FavoritePosition(null, 1, null, 1), item.copy(eid = "", ep = 1).positionIn(null))
    }

    @Test
    fun imageFavoriteItemsGroupByEpisode() {
        fun item(eid: String, ep: Int, page: Int) = ImageFavoriteItem(
            comicId = "c",
            sourceKey = "picacg",
            eid = eid,
            ep = ep,
            epName = "ep$ep",
            page = page,
            imageKey = "k$page",
            epMaxPage = 20,
        )
        val episodes = ImageFavoriteItem.groupByEpisode(
            listOf(item("b", 2, 3), item("b", 2, 1), item("a", 1, 5)),
        )
        assertEquals(listOf("a", "b"), episodes.map { it.eid })
        assertEquals(listOf(1, 3), episodes[1].pages)
        assertEquals(20, episodes[1].epMaxPage)
    }

    @Test
    fun downloadTaskTypesRoundTrip() {
        assertEquals(DownloadTaskType.ARCHIVE, DownloadTaskType.fromKey("ARCHIVE"))
        assertEquals(DownloadTaskType.IMAGES, DownloadTaskType.fromKey("bogus"))
        assertEquals(DownloadTaskStatus.PAUSED, DownloadTaskStatus.fromKey("PAUSED"))
        assertTrue(DownloadTask(taskId = "t", comicId = "c", title = "x", type = DownloadTaskType.ARCHIVE).isArchive)
    }
}
