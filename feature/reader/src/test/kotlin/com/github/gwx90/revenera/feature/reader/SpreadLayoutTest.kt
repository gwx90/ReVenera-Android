package com.github.gwx90.revenera.feature.reader

import org.junit.Assert.*
import org.junit.Test

class SpreadLayoutTest {
    @Test fun orientationChangeKeepsOriginalAndFooterHasNoImage() {
        // The core covers the full grid. Here page numbers start at one and the footer is a screen.
        val portrait = SpreadLayout(13, columns = 1, comments = true)
        val landscape = portrait.copy(columns = 3, firstSingle = true)
        val page = portrait.images(12).single()
        assertEquals(1..1, landscape.images(1))
        assertEquals(11..13, landscape.images(landscape.screenFor(page)))
        assertEquals(6, landscape.screens)
        assertTrue(landscape.images(landscape.screens).isEmpty())
        assertNull(landscape.at(landscape.screens, 0.5f))
    }

    @Test fun rtlMirrorsCellsIncludingShortFinalScreen() {
        val layout = SpreadLayout(6, 3, firstSingle = true, rtl = true)
        assertEquals(4, layout.at(2, 0f))
        assertEquals(2, layout.at(2, .99f))
        assertEquals(5, layout.at(3, .75f))
        assertEquals(6, layout.copy(rtl = false).at(3, .75f))
    }
}
