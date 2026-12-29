package com.github.gwx90.revenera.core.datastore

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Locks the `initialPage` storage contract: 0=Home, 1=Favorites, 2=Explore,
 * 3=Categories, exactly like the Flutter main page pages list.
 */
class DiscoveryTabTest {

    @Test
    fun indexOrderMatchesTheMainTabContract() {
        assertEquals(0, DiscoveryTab.HOME.index)
        assertEquals(1, DiscoveryTab.FAVORITES.index)
        assertEquals(2, DiscoveryTab.EXPLORE.index)
        assertEquals(3, DiscoveryTab.CATEGORIES.index)
        assertEquals(4, DiscoveryTab.entries.size)
    }

    @Test
    fun fromIndexMapsEveryPersistedInitialPageValue() {
        assertEquals(DiscoveryTab.HOME, DiscoveryTab.fromIndex(0))
        assertEquals(DiscoveryTab.FAVORITES, DiscoveryTab.fromIndex(1))
        assertEquals(DiscoveryTab.EXPLORE, DiscoveryTab.fromIndex(2))
        assertEquals(DiscoveryTab.CATEGORIES, DiscoveryTab.fromIndex(3))
    }

    @Test
    fun persistedInitialPageStringsMapToTheContract() {
        // initialPage is stored as "0".."3" and parsed with toIntOrNull, defaulting to 0.
        assertEquals(DiscoveryTab.HOME, DiscoveryTab.fromIndex("0".toIntOrNull() ?: 0))
        assertEquals(DiscoveryTab.FAVORITES, DiscoveryTab.fromIndex("1".toIntOrNull() ?: 0))
        assertEquals(DiscoveryTab.EXPLORE, DiscoveryTab.fromIndex("2".toIntOrNull() ?: 0))
        assertEquals(DiscoveryTab.CATEGORIES, DiscoveryTab.fromIndex("3".toIntOrNull() ?: 0))
        // A corrupt persisted value must launch Home instead of crashing.
        assertEquals(DiscoveryTab.HOME, DiscoveryTab.fromIndex("bogus".toIntOrNull() ?: 0))
    }

    @Test
    fun outOfRangeFallsBackToHome() {
        assertEquals(DiscoveryTab.HOME, DiscoveryTab.fromIndex(-1))
        assertEquals(DiscoveryTab.HOME, DiscoveryTab.fromIndex(4))
        assertEquals(DiscoveryTab.HOME, DiscoveryTab.fromIndex(99))
        assertEquals(DiscoveryTab.HOME, DiscoveryTab.fromIndex(Int.MIN_VALUE))
        assertEquals(DiscoveryTab.HOME, DiscoveryTab.fromIndex(Int.MAX_VALUE))
    }
}
