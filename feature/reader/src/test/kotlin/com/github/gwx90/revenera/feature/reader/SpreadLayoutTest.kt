package com.github.gwx90.revenera.feature.reader

import org.junit.Assert.*
import org.junit.Test

class SpreadLayoutTest {
    @Test fun orientationChangeKeepsOriginalAndFooterHasNoImage() {
        for (columns in 1..5) for (single in listOf(true, false)) for (count in listOf(1, 2, 13, 24)) {
            val layout = SpreadLayout(count, columns, single, comments = true)
            assertEquals((1..count).toList(), (1..layout.screens).flatMap(layout::images))
            if (single) assertEquals(1..1, layout.images(1))
            assertNull(layout.at(layout.screens, 0.5f))
            for (anchor in 1..count) assertTrue(anchor in layout.images(layout.screenFor(anchor)))
        }
    }

    @Test fun rtlMirrorsCellsIncludingShortFinalScreen() {
        val layout = SpreadLayout(6, 3, firstSingle = true, rtl = true)
        assertEquals(4, layout.at(2, 0f))
        assertEquals(2, layout.at(2, .99f))
        assertEquals(5, layout.at(3, .75f))
        assertEquals(6, layout.copy(rtl = false).at(3, .75f))
    }
}
