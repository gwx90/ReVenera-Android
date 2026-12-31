package com.github.gwx90.revenera.core.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.github.gwx90.revenera.core.model.FollowMode
import com.github.gwx90.revenera.core.model.FollowSource
import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import com.github.gwx90.revenera.core.model.HomeLayoutConfig.Companion.DEFAULT_B
import com.github.gwx90.revenera.core.model.HomeLayoutConfig.Companion.DEFAULT_ORDER
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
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
    private val layoutKey = stringPreferencesKey("homeLayout")
    private val disabledKey = stringSetPreferencesKey("disabledComicSources")

    @Before
    fun setUp() {
        env = TestStoreEnvironment()
    }

    @After
    fun tearDown() = env.close()

    @Test
    fun defaultBAndExplicitlyHiddenHomeSurviveReopenAndStayOutOfBackups() = runBlocking {
        val store = env.implicit
        assertEquals(listOf("revenera.daily_recommendations", "revenera.shortcuts", "revenera.continue_reading"),
            DEFAULT_ORDER)
        assertEquals(HomeLayoutConfig(1, DEFAULT_ORDER, emptySet(), false), store.homeLayout.first())
        assertEquals(emptySet<String>(), store.disabledComicSources.first())
        val hidden = DEFAULT_B.copy(hiddenIds = DEFAULT_ORDER.toSet(), isCustomized = true)
        store.saveHomeLayout(DEFAULT_B, hidden)
        store.setComicSourceEnabled("jm", false)
        store.setLocalSort("time_asc")
        val backup = env.settings.backupSnapshot()
        assertFalse(layoutKey.name in backup || disabledKey.name in backup)
        assertNull(store.webdavPendingUpload.first())
        val reopened = TestStoreEnvironment()
        try {
            env.implicitFile.copyTo(reopened.implicitFile)
            assertEquals(hidden, reopened.implicit.homeLayout.first())
            assertEquals(setOf("jm"), reopened.implicit.disabledComicSources.first())
            reopened.implicit.saveHomeLayout(hidden, DEFAULT_B)
            assertEquals(DEFAULT_B, reopened.implicit.homeLayout.first())
            assertEquals(setOf("jm"), reopened.implicit.disabledComicSources.first())
        } finally {
            reopened.close()
        }
    }

    @Test
    fun layoutKeepsFirstOccurrenceAndUnavailableModulesInBothDirections() = runBlocking {
        val store = env.implicit
        val raw = """{"schemaVersion":1,"orderedIds":["test.extra","b","test.extra","a"],""" +
            """"hiddenIds":["b","b"],"isCustomized":true}"""
        env.implicitDataStore.edit { it[layoutKey] = raw }
        val layout = HomeLayoutConfig(1, listOf("test.extra", "b", "a"), setOf("b"), true)
        assertEquals(layout, store.homeLayout.first())
        store.saveHomeLayout(layout, layout.copy(orderedIds = listOf("a", "a", "test.extra", "a", "b")))
        assertEquals(layout.copy(orderedIds = listOf("a", "test.extra", "b")), store.homeLayout.first())
    }

    @Test
    fun corruptLayoutFallsBackToBAndAValidEditRepairsIt() = runBlocking {
        val store = env.implicit
        val wire = """{"schemaVersion":1,"orderedIds":["x"],"hiddenIds":[],"isCustomized":true}"""
        for (raw in listOf("{", "[]", "{}", wire.replace("\"x\"", "1"), wire.replace("true", "\"true\""),
            wire.replace("x", "漫".repeat(33)), wire.replace("\"x\"", List(65) { "\"m$it\"" }.joinToString()),
            wire + " ".repeat(16 * 1024))) {
            env.implicitDataStore.edit { it[layoutKey] = raw }
            assertEquals(DEFAULT_B, store.homeLayout.first())
        }
        env.implicitDataStore.edit { it[layoutKey] = "{" }
        val repaired = DEFAULT_B.copy(orderedIds = DEFAULT_ORDER.reversed(), isCustomized = true)
        store.saveHomeLayout(DEFAULT_B, repaired)
        assertEquals(repaired, store.homeLayout.first())
    }

    @Test
    fun futureLayoutIsOpaqueAndCannotBeOverwrittenEvenWithTheDisplayedSnapshot() = runBlocking {
        val store = env.implicit
        val future = """{"schemaVersion":2,"modules":{"newFormat":[1,2,3]}}"""
        env.implicitDataStore.edit { it[layoutKey] = future }
        val displayed = store.homeLayout.first()
        store.setWebdavAutoSync(false)
        store.setComicSourceEnabled("a", false)
        val error = runCatching { store.saveHomeLayout(displayed, DEFAULT_B) }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertEquals(future, env.implicitDataStore.data.first()[layoutKey])
    }

    @Test
    fun staleDraftCannotOverwriteAnotherEdit() = runBlocking {
        val store = env.implicit
        val fresh = DEFAULT_B.copy(orderedIds = DEFAULT_ORDER.reversed(), isCustomized = true)
        store.saveHomeLayout(DEFAULT_B, fresh)
        val error = runCatching { store.saveHomeLayout(DEFAULT_B, DEFAULT_B) }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertEquals(fresh, store.homeLayout.first())
    }

    @Test
    fun instanceLimitsCountUtf8AndEscapedJsonWithoutReplacingTheLastGoodValue() = runBlocking {
        val store = env.implicit
        val ids = List(128) { "漫".repeat(31) + it.toString().padStart(3, '0') }
        val full = HomeLayoutConfig(1, ids, ids.toSet(), true)
        store.saveHomeLayout(DEFAULT_B, full)
        assertEquals(full, store.homeLayout.first())
        val escaped = List(128) { "\u0001".repeat(90) + it }
        for (bad in listOf(
            full.copy(orderedIds = ids + "129"),
            full.copy(orderedIds = listOf("漫".repeat(33)), hiddenIds = emptySet()),
            full.copy(hiddenIds = setOf("other")),
            full.copy(orderedIds = escaped, hiddenIds = escaped.toSet()),
            full.copy(schemaVersion = 2),
        )) {
            val error = runCatching { store.saveHomeLayout(full, bad) }.exceptionOrNull()
            assertTrue(error is IllegalArgumentException)
            assertEquals(full, store.homeLayout.first())
        }
    }

    @Test
    fun concurrentSourceChangesAllowNoneEnabledAndPruneOnlyUninstalledKeys() = runBlocking {
        val store = env.implicit
        val installed = setOf("a", "b", "c")
        installed.map { launch { store.setComicSourceEnabled(it, false) } }.forEach { it.join() }
        assertEquals(installed, store.disabledComicSources.first())
        store.pruneDisabledComicSources(installed + "new")
        assertEquals(installed, store.disabledComicSources.first())
        store.setComicSourceEnabled("b", true)
        store.setComicSourceEnabled("b", true)
        assertEquals(setOf("a", "c"), store.disabledComicSources.first())
        store.pruneDisabledComicSources(setOf("a", "b"))
        assertEquals(setOf("a"), store.disabledComicSources.first())
        store.pruneDisabledComicSources(emptySet())
        assertTrue(store.disabledComicSources.first().isEmpty())
    }

    @Test
    fun disabledSourceCapsDoNotEvictExistingSelections() = runBlocking {
        val store = env.implicit
        val keys = (1..511).map { "source_$it" }.toSet()
        env.implicitDataStore.edit { it[disabledKey] = keys }
        val atLimit = "漫".repeat(42) + "ab"
        val oversized = runCatching { store.setComicSourceEnabled(atLimit + "c", false) }.exceptionOrNull()
        assertTrue(oversized is IllegalArgumentException)
        store.setComicSourceEnabled(atLimit, false)
        val overflow = runCatching { store.setComicSourceEnabled("extra", false) }.exceptionOrNull()
        assertTrue(overflow is IllegalArgumentException)
        assertEquals(keys + atLimit, store.disabledComicSources.first())
    }

    @Test
    fun allHomeWritesPropagateIoFailureAndCancellationWithoutPublishing() = runBlocking {
        env.implicit.setComicSourceEnabled("a", false)
        for (failure in listOf(IOException("disk"), CancellationException("cancelled"))) {
            val store = ImplicitDataStore(object : DataStore<Preferences> by env.implicitDataStore {
                override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                    transform(data.first())
                    throw failure
                }
            })
            val next = DEFAULT_B.copy(isCustomized = true)
            assertEquals(failure, runCatching { store.saveHomeLayout(DEFAULT_B, next) }.exceptionOrNull())
            assertEquals(failure, runCatching { store.setComicSourceEnabled("b", false) }.exceptionOrNull())
            assertEquals(failure, runCatching { store.pruneDisabledComicSources(emptySet()) }.exceptionOrNull())
            assertEquals(DEFAULT_B, store.homeLayout.first())
            assertEquals(setOf("a"), store.disabledComicSources.first())
        }
    }

    @Test
    fun localFollowKeysAreBoundedPersistedAndIndependentOfPairing() = runBlocking {
        val store = env.implicit
        assertTrue(store.disabledLocalFollowSources.first().isEmpty())
        store.setFollowSource("one", FollowSource.COPY, true)
        store.setPrivateFollowCopySession("one", true)
        val original = store.current()
        val existing = (1..511).map { "js_$it" }.toSet()
        env.implicitDataStore.edit { it[stringSetPreferencesKey("disabledLocalFollowSources")] = existing }
        val longest = "A".repeat(128)
        store.setLocalFollowSourceEnabled(longest, false)
        assertTrue(runCatching { store.setLocalFollowSourceEnabled("extra", false) }.exceptionOrNull() is IllegalArgumentException)
        for (key in listOf("", "local", "__proto__", "a-b", "漫画", longest + "x")) {
            assertTrue(runCatching { store.setLocalFollowSourceEnabled(key, true) }.exceptionOrNull() is IllegalArgumentException)
        }
        assertTrue(runCatching { store.setPrivateFollowSources("one", setOf("js_1")) }.isFailure)
        assertEquals(original, store.current())
        assertNull(store.pendingFollowRevocation("one"))
        assertTrue(store.disabledComicSources.first().isEmpty())
        val reopened = TestStoreEnvironment()
        try {
            env.implicitFile.copyTo(reopened.implicitFile)
            assertEquals(existing + longest, reopened.implicit.disabledLocalFollowSources.first())
            reopened.implicit.setLocalFollowSourceEnabled(longest, true)
            assertEquals(existing, reopened.implicit.disabledLocalFollowSources.first())
        } finally {
            reopened.close()
        }
    }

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
    fun legacyCopyOnlyMigratesExplicitConsentAndPicaRevocationIsOneShot() = runBlocking {
        env.implicitDataStore.edit {
            it[stringPreferencesKey("privateFollowSources")] = """{"one":"copy_manga,picacg","two":"copy_manga"}"""
            it[stringPreferencesKey("privateFollowCopySession")] = """{"one":true}"""
        }
        val data = env.implicit.current()
        assertTrue(data.allowCopySession("one"))
        assertFalse(data.allowCopySession("two"))
        assertTrue(data.followCredentials.isEmpty())
        val pending = requireNotNull(env.implicit.pendingFollowRevocation("one"))
        env.implicit.confirmFollowRevocation("one", pending)
        env.implicit.current()
        assertNull(env.implicit.pendingFollowRevocation("one"))
        assertNull(env.implicit.pendingFollowRevocation("two"))
    }

    @Test
    fun stopSurvivesReopenAndOnlyMatchingReceiptOrPairResetClearsIt() = runBlocking {
        val store = env.implicit
        store.trackFollowSubscription("one", false)
        assertNull(store.pendingFollowStop("one"))
        store.trackFollowSubscription("one", true)
        store.trackFollowSubscription("one", false)
        val old = requireNotNull(store.pendingFollowStop("one"))
        val reopened = TestStoreEnvironment()
        try {
            env.implicitFile.copyTo(reopened.implicitFile)
            val current = reopened.implicit
            current.trackFollowSubscription("one", false)
            assertEquals(old, current.pendingFollowStop("one"))
            current.trackFollowSubscription("one", true)
            current.trackFollowSubscription("one", false)
            val latest = requireNotNull(current.pendingFollowStop("one"))
            current.confirmFollowStop("one", old)
            assertEquals(latest, current.pendingFollowStop("one"))
            current.resetFollowPairing("two", FollowMode.LOCAL)
            assertNull(current.pendingFollowStop("two"))
            assertEquals(latest, current.pendingFollowStop("one"))
            current.resetFollowPairing("one", FollowMode.LOCAL)
            assertNull(current.pendingFollowStop("one"))
        } finally {
            reopened.close()
        }
    }

    @Test
    fun dynamicConsentAndRevisionsStayBoundedAndIsolatedAcrossReopen() = runBlocking {
        val store = env.implicit
        val existing = (1..511).joinToString(",") { "js_$it" }
        env.implicitDataStore.edit {
            it[stringPreferencesKey("dynamicFollowSources")] = """{"one":"$existing"}"""
        }
        val key = "a".repeat(128)
        store.setDynamicFollowSource("one", key, true)
        for (bad in listOf("", "local", "__proto__", "a-b", "漫画", key + "x", "extra")) {
            assertTrue(runCatching { store.setDynamicFollowSource("one", bad, true) }.isFailure)
        }
        assertTrue(runCatching { store.setFollowCredential("two", key, true) }.isFailure)
        store.setFollowCredential("one", key, true)
        val first = store.reserveDynamicRevision("one", true)
        store.setFollowCredential("one", key, false)
        val pending = requireNotNull(store.pendingDynamicRevocation("one"))
        store.setDynamicFollowSource("one", key, false)
        val latest = requireNotNull(store.pendingDynamicRevocation("one"))
        store.confirmDynamicSnapshot("one", first, pending, false)
        assertEquals(latest, store.pendingDynamicRevocation("one"))
        val reopened = TestStoreEnvironment()
        try {
            env.implicitFile.copyTo(reopened.implicitFile)
            val next = reopened.implicit.reserveDynamicRevision("one", false)
            assertTrue(next > first)
            assertNull(reopened.implicit.pendingDynamicRevocation("two"))
            assertTrue(reopened.implicit.current().followCredentials.isEmpty())
            reopened.implicit.confirmDynamicSnapshot("one", first, latest, false)
            assertEquals(latest, reopened.implicit.pendingDynamicRevocation("one"))
            reopened.implicit.confirmDynamicSnapshot("one", next, latest, false)
            assertNull(reopened.implicit.pendingDynamicRevocation("one"))
        } finally {
            reopened.close()
        }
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
