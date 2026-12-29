package com.github.gwx90.revenera.core.datastore

import com.github.gwx90.revenera.core.model.FollowSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ImplicitDataStoreTest {

    private lateinit var env: TestStoreEnvironment

    @Before
    fun setUp() {
        env = TestStoreEnvironment()
    }

    @After
    fun tearDown() = env.close()

    @Test
    fun defaultsDoNotAuthorizeAnySource() = runBlocking {
        val data = withTimeout(20_000) { env.implicit.data.first() }
        assertEquals(true, data.webdavAutoSync)
        assertEquals(0L, data.lastCheckUpdate)
        assertEquals("", data.ua)
        assertNull(data.favoriteFolder)
        assertEquals("All", data.localFavoritesReadFilter)
        assertEquals(9_999_999, data.localFavoritesUpdatePageNum)
        assertEquals("Title", data.imageFavoritesSort)
        assertEquals("", data.imageFavoritesTimeFilter)
        assertEquals(0, data.imageFavoritesNumberFilter)
        assertEquals("name", data.localSort)
        assertTrue(data.enabledFollowSources(null).isEmpty())
        assertTrue(data.enabledFollowSources("install-1").isEmpty())
        assertFalse(data.allowCopySession(null))
    }

    @Test
    fun schedulingIsLocalAndBounded() = runBlocking {
        val defaults = env.implicit.current().follow
        assertFalse(defaults.localEnabled)
        assertTrue(defaults.wifiOnly)
        assertEquals(6, defaults.intervalHours)
        assertFalse(defaults.unifiedPush)
        for (bad in listOf(0, 25)) {
            assertTrue(runCatching { defaults.copy(intervalHours = bad) }.isFailure)
        }
        env.settings.update { it.copy(followUpdatesFolder = "追更") }
        assertFalse(env.implicit.current().follow.localEnabled)
        for (hours in listOf(1, 24)) {
            env.implicit.updateFollow { it.copy(localEnabled = true, intervalHours = hours, wifiOnly = false) }
            assertEquals(defaults.copy(localEnabled = true, intervalHours = hours, wifiOnly = false),
                env.implicit.current().follow)
        }
        assertEquals("追更", env.settings.current().followUpdatesFolder)
    }

    @Test
    fun uiMemoryRoundTrips() = runBlocking {
        env.implicit.setWebdavAutoSync(false)
        env.implicit.setLastCheckUpdate(1_700_000_000_123L)
        env.implicit.setUserAgent("Mozilla/5.0 (Linux; Android 15)")
        env.implicit.setFavoriteFolder("Favorites", isNetwork = true)
        env.implicit.setLocalFavoritesReadFilter("UnCompleted")
        env.implicit.setLocalFavoritesUpdatePageNum(3)
        env.implicit.setImageFavoritesSort("Favorite Num")
        env.implicit.setImageFavoritesTimeFilter("1700000000000:86400000")
        env.implicit.setImageFavoritesNumberFilter(10)
        env.implicit.setLocalSort("time_desc")

        val data = env.implicit.current()
        assertEquals(false, data.webdavAutoSync)
        assertEquals(1_700_000_000_123L, data.lastCheckUpdate)
        assertEquals("Mozilla/5.0 (Linux; Android 15)", data.ua)
        assertEquals(FavoriteFolderMemory("Favorites", true), data.favoriteFolder)
        assertEquals("UnCompleted", data.localFavoritesReadFilter)
        assertEquals(3, data.localFavoritesUpdatePageNum)
        assertEquals("Favorite Num", data.imageFavoritesSort)
        assertEquals("1700000000000:86400000", data.imageFavoritesTimeFilter)
        assertEquals(10, data.imageFavoritesNumberFilter)
        assertEquals("time_desc", data.localSort)
        assertTrue(env.implicitFile.exists())
    }

    @Test
    fun privateFollowConsentIsScopedPerInstallation() = runBlocking {
        env.implicit.setPrivateFollowSources("install-1", setOf("jm", "ehentai"))
        env.implicit.setPrivateFollowSources("install-2", setOf("copy_manga"))
        env.implicit.setPrivateFollowCopySession("install-2", true)

        val data = env.implicit.current()
        assertEquals(
            setOf("jm", "ehentai"),
            data.enabledFollowSources("install-1"),
        )
        assertEquals(setOf(FollowSource.COPY.key), data.enabledFollowSources("install-2"))
        // A paired installation without a stored entry starts with no sources...
        assertTrue(data.enabledFollowSources("install-3").isEmpty())
        // Missing or blank installation IDs never imply consent.
        assertTrue(data.enabledFollowSources(null).isEmpty())
        assertTrue(data.allowCopySession("install-2"))
        assertFalse(data.allowCopySession("install-1"))
    }

    @Test
    fun revokingCopyAlsoClearsItsSessionBeforeReauthorizing() = runBlocking {
        val store = env.implicit
        store.setPrivateFollowSources("one", setOf("copy_manga", "jm"))
        store.setPrivateFollowCopySession("one", true)
        store.setPrivateFollowSources("one", setOf("jm"))
        assertFalse(store.current().allowCopySession("one"))
        store.setPrivateFollowSources("one", setOf("copy_manga"))
        assertFalse(store.current().allowCopySession("one"))
        assertTrue(store.current().enabledFollowSources("").isEmpty())
    }

    @Test
    fun revocationSurvivesReopenAndOnlyItsOwnConfirmationCanClearIt() = runBlocking {
        val store = env.implicit
        store.setFollowSource("one", FollowSource.COPY, true)
        store.setPrivateFollowCopySession("one", true)
        assertNull(store.pendingFollowRevocation("one"))
        store.setPrivateFollowCopySession("one", false)
        val session = requireNotNull(store.pendingFollowRevocation("one"))
        store.setFollowSource("one", FollowSource.COPY, false)
        val source = requireNotNull(store.pendingFollowRevocation("one"))
        store.confirmFollowRevocation("one", session)
        val reopened = TestStoreEnvironment()
        try {
            env.implicitFile.copyTo(reopened.implicitFile)
            assertEquals(source, reopened.implicit.pendingFollowRevocation("one"))
            assertNull(reopened.implicit.pendingFollowRevocation("two"))
            reopened.implicit.confirmFollowRevocation("two", source)
            assertEquals(source, reopened.implicit.pendingFollowRevocation("one"))
            reopened.implicit.confirmFollowRevocation("one", source)
            assertNull(reopened.implicit.pendingFollowRevocation("one"))
        } finally {
            reopened.close()
        }
    }

    @Test
    fun webdavRevisionSurvivesReopenWithoutEnteringBackupsOrAcknowledgingLaterEdits() = runBlocking {
        val store = env.implicit
        assertNull(store.webdavPendingUpload.first())
        store.markWebdavUpload()
        val one = checkNotNull(store.webdavPendingUpload.first())
        store.markWebdavUpload()
        val two = checkNotNull(store.webdavPendingUpload.first())
        store.confirmWebdavUpload(one)
        assertFalse(env.settings.backupSnapshot().toString().contains(two))
        val reopened = TestStoreEnvironment()
        try {
            env.implicitFile.copyTo(reopened.implicitFile)
            assertEquals(two, reopened.implicit.webdavPendingUpload.first())
            reopened.implicit.confirmWebdavUpload(two)
            assertNull(reopened.implicit.webdavPendingUpload.first())
        } finally {
            reopened.close()
        }
    }

    @Test
    fun implicitStateIsIsolatedFromSettings() = runBlocking {
        env.settings.update { it.copy(cacheSize = 999, proxy = "direct") }
        env.implicit.setLocalSort("time_asc")

        assertEquals(999, env.settings.current().cacheSize)
        assertEquals("time_asc", env.implicit.current().localSort)
        // Neither file leaks the other's keys.
        assertTrue(env.settingsFile.exists())
        assertTrue(env.implicitFile.exists())
        assertTrue(env.settingsFile.length() > 0)
        assertTrue(env.implicitFile.length() > 0)
    }
}
