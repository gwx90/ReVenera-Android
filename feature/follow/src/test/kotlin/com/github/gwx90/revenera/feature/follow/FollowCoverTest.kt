package com.github.gwx90.revenera.feature.follow

import com.github.gwx90.revenera.core.designsystem.sharedCoverKey
import com.github.gwx90.revenera.core.model.FollowBook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class FollowCoverTest {
    private val book = FollowBook("A:书", "1/?", "源", "t", "标题", "cover", null, true, null)

    @Test
    fun clickMarksTheShownBookReadAndOpensWithItsOriginalKey() {
        val events = mutableListOf<String>()
        val cover = FollowCover(book, unread = true)
        cover.open({ read ->
            assertEquals(book, read)
            events += "read"
        }) { source, id, title, url, key ->
            assertEquals(listOf("源", "1/?", "标题", "cover"), listOf(source, id, title, url))
            events += key
        }
        assertEquals(sharedCoverKey("follow.unread:A:书", "源", "1/?"), cover.sharedKey)
        assertEquals(listOf("read", cover.sharedKey), events)
    }

    @Test
    fun keyDependsOnSectionAndFolderButNotReadStateOrTitle() {
        val key = FollowCover(book, false).sharedKey
        assertEquals(key, FollowCover(book.copy(hasNewUpdate = false, name = "改名"), false).sharedKey)
        assertNotEquals(key, FollowCover(book, true).sharedKey)
        assertNotEquals(key, FollowCover(book.copy(folderName = "A"), false).sharedKey)
        assertNotEquals(key, sharedCoverKey("favorites.folder:A:书", "源", "1/?"))
    }
}
