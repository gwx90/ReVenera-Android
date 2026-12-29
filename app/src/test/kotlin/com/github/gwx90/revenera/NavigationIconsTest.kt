package com.github.gwx90.revenera

import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationIconsTest {
    @Test
    fun localVectorsParseOnFirstUseAtMaterialSize() {
        val icons = with(NavigationIcons) {
            listOf(Bookmarks, BookmarksOutline, Explore, ExploreOutline, Category, CategoryOutline, Sources)
        }
        for (icon in icons) {
            assertEquals(icon.name, 24.dp, icon.defaultWidth)
            assertEquals(icon.name, 24.dp, icon.defaultHeight)
            assertTrue(icon.name, (icon.root[0] as VectorPath).pathData.isNotEmpty())
        }
        assertEquals(icons.size, icons.distinctBy { it.root }.size)
    }
}
