package com.github.gwx90.revenera.feature.follow

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.inspector.WindowInspector
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.core.view.allViews
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker.Result as WorkResult
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.database.repository.LocalFavoritesRepository
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.jsengine.ComicSourceParser
import com.github.gwx90.revenera.core.jsengine.JsMessageDispatcher
import com.github.gwx90.revenera.core.jsengine.QuickJsRuntime
import com.github.gwx90.revenera.core.model.*
import com.github.gwx90.revenera.core.network.*
import java.io.File
import java.io.IOException
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FollowUpdatesTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val db = DatabaseModule.provideDatabase(app)
    private val favorites = LocalFavoritesRepository(db.favoriteDao())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private fun store(name: String) = PreferenceDataStoreFactory.create(scope = scope) {
        File(app.filesDir, "$name.preferences_pb")
    }
    private val settings = AppSettingsStore(store("settings"))
    private val preferences = store("implicit")
    private val implicit = ImplicitDataStore(preferences)
    private val http = ReVeneraHttpClient(object : OkHttpClientProvider {
        override suspend fun currentClient() = error("Unexpected external request")
    }, MemoryResponseCache(), CloudflareChallengeCoordinator())
    private val dispatcher = JsMessageDispatcher(app, http, RoomCookieJar(db.cookieDao()))
    private val runtime = QuickJsRuntime(app, dispatcher)
    private val sources = ComicSourceManager(app, ComicSourceParser(app, runtime), runtime)
    private val gateway = TestGateway()
    private val notifications = mutableListOf<Int>()
    private var sessionAlerts = 0
    private val repository = FollowUpdatesRepository(
        favorites, settings, implicit, { sources }, gateway, object : FollowNotifier {
            override fun notifyUpdates(count: Int) { notifications.add(count) }
            override fun notifySessionExpired() { sessionAlerts++ }
        }, Dispatchers.IO,
    )
    private val registrar: FollowSourceRegistration = FollowSourceRegistrar(app, repository, implicit)

    @Before
    fun prepare() = runBlocking {
        favorites.createFolder("F")
        settings.update { it.copy(followUpdatesFolder = "F") }
    }

    @After
    fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        // WorkManager outlives the test's scheduler and DataStore in Robolectric.
        if (WorkManager.isInitialized()) {
            val work = WorkManager.getInstance(app)
            work.cancelUniqueWork(SUBSCRIPTION_WORK).result.get(5, TimeUnit.SECONDS)
            work.cancelUniqueWork(PERIODIC_WORK).result.get(5, TimeUnit.SECONDS)
        }
        runtime.close()
        dispatcher.close()
        db.close()
    }

    @Test
    fun localUsesRealQuickJsAndKeepsFailedBooksIndependent() = runBlocking {
        sources.install("""
            class Demo extends ComicSource {
                name = "Demo"
                key = "demo"
                version = "1.0.0"
                day = 1
                active = 0
                peak = 0
                comic = {loadInfo: async id => {
                    if (id === "bad") throw Error("offline")
                    this.peak = Math.max(this.peak, ++this.active)
                    await new Promise(resolve => setTimeout(resolve, 30))
                    this.active--
                    return { title: id, updateTime: "2026-3-" + this.day }
                }}
            }
        """.trimIndent(), "demo.js")
        for (id in (1..7).map { it.toString() } + "bad") favorites.addToFolder("F", Comic(id, id, "demo"))
        assertNull(repository.check(CheckReason.PERIODIC))
        assertTrue(repository.check(CheckReason.MANUAL)!!.message.contains("失败 1 本"))
        val books = favorites.folderItems("F")
        assertEquals(7, books.count { it.lastUpdateTime == "2026-03-01" })
        assertTrue(books.none { it.hasNewUpdate })
        assertTrue((runtime.eval("ComicSource.sources.demo.peak") as Number).toInt() in 1..3)
        runtime.eval("ComicSource.sources.demo.day = 2")
        implicit.updateFollow { it.copy(localEnabled = true) }
        repository.check(CheckReason.PERIODIC)
        assertEquals(7, favorites.observeFollowing("F", true, 100).first().size)
        favorites.markAllFollowRead("F")
        repository.check(CheckReason.PERIODIC)
        assertEquals(listOf(7), notifications)
        assertTrue(favorites.observeFollowing("F", true, 100).first().isEmpty())
    }

    private fun workManager() = try {
        WorkManager.getInstance(app)
    } catch (_: IllegalStateException) {
        WorkManager.initialize(app, Configuration.Builder().build())
        WorkManager.getInstance(app)
    }

    @Test
    fun scheduleUpdatesInPlaceAndStopsWhenDisabledOrFolderDeleted() = runBlocking {
        val work = workManager()
        val scheduler = FollowScheduler(app, repository, favorites, Dispatchers.IO)
        val watch = scope.launch { scheduler.observe(work) }
        fun scheduled() = work.getWorkInfosForUniqueWork(PERIODIC_WORK).get(5, TimeUnit.SECONDS)
            .filterNot { it.state.isFinished }

        suspend fun awaitHours(hours: Long): WorkInfo? = withTimeout(8_000) {
            while (true) {
                val requests = scheduled()
                if (hours == 0L && requests.isEmpty()) break
                if (requests.singleOrNull()?.periodicityInfo?.repeatIntervalMillis == TimeUnit.HOURS.toMillis(hours)) break
                delay(25)
            }
            scheduled().singleOrNull()
        }
        try {
            assertFalse(repository.configuration.first().periodic)
            assertTrue(scheduled().isEmpty())
            implicit.updateFollow { it.copy(localEnabled = true) }
            val first = requireNotNull(awaitHours(6))
            assertTrue(first.constraints.requiresBatteryNotLow())
            assertEquals(NetworkType.UNMETERED, first.constraints.requiredNetworkType)
            implicit.updateFollow { it.copy(intervalHours = 1, wifiOnly = false) }
            val changed = requireNotNull(awaitHours(1))
            assertEquals(first.id, changed.id)
            assertEquals(NetworkType.CONNECTED, changed.constraints.requiredNetworkType)
            assertTrue(changed.constraints.requiresBatteryNotLow())
            implicit.updateFollow { it.copy(localEnabled = false) }
            assertNull(awaitHours(0))
            implicit.updateFollow { it.copy(localEnabled = true, intervalHours = 24) }
            assertNotNull(awaitHours(24))
            favorites.createFolder("other")
            settings.update { it.copy(followUpdatesFolder = "other") }
            favorites.deleteFolder("F")
            assertEquals("other", repository.configuration.first().folder)
            assertNotNull(awaitHours(24))
            favorites.deleteFolder("other")
            assertNull(awaitHours(0))
            withTimeout(3_000) { settings.settings.first { it.followUpdatesFolder == null } }
            favorites.createFolder("other")
            assertNull(repository.configuration.first().folder)
        } finally {
            watch.cancelAndJoin()
        }
    }

    @Test
    fun runtimeNetworkCheckRejectsUnmeteredCellularAndMeteredWifiByDefault() {
        fun network(transport: Int, free: Boolean) = ShadowNetworkCapabilities.newInstance().apply {
            val shadow = shadowOf(this)
            shadow.addTransportType(transport)
            shadow.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            if (free) shadow.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }
        val cellular = network(NetworkCapabilities.TRANSPORT_CELLULAR, true)
        assertFalse(FollowCheckWorker.canCheck(null, false))
        assertFalse(FollowCheckWorker.canCheck(cellular, true))
        assertFalse(FollowCheckWorker.canCheck(network(NetworkCapabilities.TRANSPORT_WIFI, false), true))
        assertTrue(FollowCheckWorker.canCheck(network(NetworkCapabilities.TRANSPORT_WIFI, true), true))
        assertTrue(FollowCheckWorker.canCheck(cellular, false))
    }

    private fun localScript(name: String = "独立源") = """
        class Extra extends ComicSource {
            name = "$name"
            key = "extra"
            version = "1.0.0"
            day = 1
            calls = 0
            comic = {loadInfo: async id => {
                this.calls++
                return { title: id, updateTime: "2026-3-" + this.day }
            }}
        }
    """.trimIndent()

    private suspend fun installExtra() {
        sources.install(localScript(), "extra.js")
        registrar.onSourceInstalled("extra")
        favorites.addToFolder("F", Comic("x", "Extra", "extra"))
    }

    private suspend fun localCalls() = (runtime.eval("ComicSource.sources.extra.calls") as Number).toInt()

    private fun failingRegistrar(fail: () -> Boolean): FollowSourceRegistrar {
        val store = object : DataStore<Preferences> by preferences {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                if (fail()) throw IOException("storage unavailable")
                return preferences.updateData(transform)
            }
        }
        return FollowSourceRegistrar(app, repository, ImplicitDataStore(store))
    }

    @Test fun fcmRetriesLocalGrantFailuresBeforeSync() = verifySourceWriteRetry(FollowMode.PRIVATE_FCM)
    @Test fun fossRetriesLocalGrantFailuresBeforeSync() = verifySourceWriteRetry(FollowMode.SELF_HOSTED)

    private fun verifySourceWriteRetry(mode: FollowMode) = runBlocking {
        gateway.registration = true
        pairDynamic(mode)
        var failures = 1
        val events = failingRegistrar { failures-- > 0 }
        sources.install(localScript(), "extra.js")
        events.onSourceInstalled("extra")
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertEquals("extra", gateway.snapshots.single().second.single().script.key)
        implicit.setFollowCredential("device", "extra", true)
        failures = 1
        sources.remove("extra")
        events.onSourceRemoved("extra")
        assertNotNull(implicit.pendingDynamicRevocation("device"))
        sources.install(localScript().replace("extra", "other"), "other.js")
        events.onSourceInstalled("other")
        assertEquals(FollowSyncState.SYNCED, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertEquals("other", gateway.snapshots.last().second.single().script.key)
        sources.install(localScript(), "extra.js")
        events.onSourceInstalled("extra")
        assertFalse("extra" in implicit.current().followCredentials["device"].orEmpty())
    }

    @Test fun freshInstallAfterInterruptedRemovalCannotReuseCredentialConsent() = runBlocking {
        gateway.registration = true
        pairDynamic()
        installExtra()
        implicit.setFollowCredential("device", "extra", true)
        sources.remove("extra") // Process stopped before dispatching onSourceRemoved.
        sources.install(localScript(), "extra.js")
        workManager()
        registrar.onSourceInstalled("extra")
        assertFalse("extra" in implicit.current().followCredentials["device"].orEmpty())
        assertTrue("extra" in implicit.current().dynamicFollowSources["device"].orEmpty())
    }

    @Test fun sourceLifecyclePreservesOptOutOnUpdateAndKeepsBooksOnRemoval() = runBlocking {
        val history = HistoryRepository(db.historyDao())
        val visit = HistoryRecord("x", "Extra", "", 1234L, "extra", page = 12)
        history.recordVisit(visit)
        implicit.setLocalFollowSourceEnabled("extra", false)
        assertTrue(repository.configuration.first().localKeys.isEmpty())
        assertEquals(setOf("extra"), implicit.disabledLocalFollowSources.first())
        installExtra()
        assertEquals(setOf("extra"), repository.configuration.first().localKeys)
        implicit.setLocalFollowSourceEnabled("extra", false)
        sources.replace(requireNotNull(sources.find("extra")), localScript("改名"))
        registrar.onSourceInstalled("extra", isFreshInstall = false)
        registrar.onSourceAuthenticated("extra")
        assertEquals("改名", repository.sourceNames.first()["extra"])
        assertTrue(repository.configuration.first().localKeys.isEmpty())
        repository.check(CheckReason.MANUAL)
        assertEquals(0, localCalls())
        assertTrue(sources.remove("extra"))
        registrar.onSourceRemoved("extra")
        assertTrue(implicit.disabledLocalFollowSources.first().isEmpty())
        assertTrue(repository.sourceNames.first().isEmpty())
        assertEquals("x", favorites.folderItems("F").single().comicId)
        assertEquals(visit, history.find("x", "extra"))
        sources.install(localScript(), "extra.js")
        registrar.onSourceInstalled("extra")
        repository.check(CheckReason.MANUAL)
        assertEquals(1, localCalls())
        assertTrue(implicit.current().privateFollowSources.isEmpty())
    }

    @Test fun mixedSelfHostedCountsBothOnceAndKeepsPushAndSubscriptionsRemoteOnly() = runBlocking {
        prepareServer()
        installExtra()
        installCopy()
        favorites.addToFolder("F", Comic("chapter", "Copy", "copy_manga"))
        gateway.changes.clear()
        repository.check(CheckReason.MANUAL)
        assertEquals(1, localCalls())
        assertEquals(setOf(FollowSource.JM), gateway.sent.keys)
        assertNull(favorites.folderItems("F").single { it.sourceKey == "copy_manga" }.lastUpdateTime)
        runtime.eval("ComicSource.sources.extra.day = 2")
        gateway.changes[FollowSource.JM] = mapOf("123" to 1_800_000_000L)
        assertEquals(FollowSyncState.SYNCED, repository.check(CheckReason.PERIODIC)?.state)
        assertEquals(listOf(2), notifications)
        gateway.changes[FollowSource.JM] = mapOf("123" to 1_800_000_100L)
        repository.check(CheckReason.PUSH)
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertEquals(2, localCalls())
        assertEquals(listOf(2, 1), notifications)
        gateway.offline = true
        runtime.eval("ComicSource.sources.extra.day = 3")
        assertEquals(FollowSyncState.RETRYING, repository.check(CheckReason.PERIODIC)?.state)
        assertEquals(listOf(2, 1, 1), notifications)
        repository.updatePolicy { it.copy(mode = FollowMode.LOCAL) }
        implicit.setLocalFollowSourceEnabled("extra", false)
        repository.check(CheckReason.MANUAL)
        assertEquals(3, localCalls())
        assertEquals("2026-03-01", favorites.folderItems("F").single { it.sourceKey == "copy_manga" }.lastUpdateTime)
    }

    @Test fun selfHostedFallbackSurvivesLastGrantRevocation() = runBlocking {
        verifyFallbackRevocation(FollowMode.SELF_HOSTED)
    }

    @Test fun privateFcmFallbackSurvivesLastGrantRevocation() = runBlocking {
        verifyFallbackRevocation(FollowMode.PRIVATE_FCM)
    }

    private suspend fun verifyFallbackRevocation(mode: FollowMode) {
        gateway.serverMode = mode
        repository.pair(gateway.parseInvite("invite"), Uri.parse("content://test/config"))
        installExtra()
        assertTrue(repository.configuration.first().periodic)
        assertEquals(FollowSyncState.LOCAL, repository.check(CheckReason.MANUAL)?.state)
        assertEquals(1, localCalls())
        installCopy()
        favorites.addToFolder("F", Comic("chapter", "Copy", "copy_manga"))
        registrar.onSourceInstalled("copy_manga")
        implicit.setPrivateFollowCopySession("device", true)
        assertEquals(FollowSyncState.SYNCED, repository.check(CheckReason.MANUAL)?.state)
        assertEquals(setOf(FollowSource.COPY), gateway.sent.keys)
        assertTrue(implicit.current().allowCopySession("device"))
        runtime.eval("ComicSource.sources.extra.day = 2")
        repository.check(CheckReason.PERIODIC)
        assertEquals(if (mode == FollowMode.PRIVATE_FCM) 1 else 2, gateway.calls.get())
        assertEquals(listOf(1), notifications)
        implicit.setFollowSource("device", FollowSource.COPY, false)
        val revision = requireNotNull(implicit.pendingFollowRevocation("device"))
        gateway.offline = true
        assertEquals(FollowSyncState.RETRYING, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        runtime.eval("ComicSource.sources.extra.day = 3")
        assertEquals(FollowSyncState.LOCAL, repository.check(CheckReason.MANUAL)?.state)
        runtime.eval("ComicSource.sources.extra.day = 4")
        assertEquals(FollowSyncState.LOCAL, repository.check(CheckReason.PERIODIC)?.state)
        assertEquals(listOf(1, 1), notifications)
        assertEquals(5, localCalls())
        assertNull(favorites.folderItems("F").single { it.sourceKey == "copy_manga" }.lastUpdateTime)
        gateway.offline = false
        repository.check(CheckReason.MANUAL)
        repository.check(CheckReason.PERIODIC)
        assertEquals(revision, implicit.pendingFollowRevocation("device"))
        assertEquals(0, gateway.unsubscribeCount)
        assertEquals(FollowSyncState.REMOVED, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertEquals(1, gateway.unsubscribeCount)
        assertNull(implicit.pendingFollowRevocation("device"))
        assertEquals(7, localCalls())
        implicit.setLocalFollowSourceEnabled("extra", false)
        assertFalse(repository.configuration.first().periodic)
        assertNull(repository.check(CheckReason.PERIODIC))
    }

    private suspend fun installJm() {
        sources.install("""
            class Demo extends ComicSource {
                name = "Demo"
                key = "jm"
                version = "1.0.0"
            }
        """.trimIndent(), "jm.js")
        favorites.addToFolder("F", Comic("JM123", "One", "jm"))
        favorites.addToFolder("F", Comic("123", "One alias", "jm"))
    }

    private suspend fun prepareServer() {
        installJm()
        repository.pair(gateway.parseInvite("invite"), null)
        assertTrue(repository.configuration.first().permissions.isEmpty())
        implicit.setFollowSource("device", FollowSource.JM, true)
    }

    @Test fun freshInstallsGrantOnlySupportedPairedSourcesAndNeverOptIntoCopyTokens() = runBlocking {
        registrar.onSourceInstalled("jm")
        assertTrue(implicit.current().privateFollowSources.isEmpty())
        repository.pair(gateway.parseInvite("invite"), null)
        registrar.onSourceInstalled("other")
        registrar.onSourceInstalled("jm", isFreshInstall = false)
        assertTrue(repository.configuration.first().permissions.isEmpty())
        val keys = setOf("jm", "baihehui", "ehentai", "copy_manga", "picacg")
        keys.forEach { registrar.onSourceInstalled(it) }
        assertEquals(keys, implicit.current().enabledFollowSources("device"))
        assertFalse(repository.configuration.first().copySession)
        implicit.setPrivateFollowCopySession("device", true)
        registrar.onSourceRemoved("copy_manga")
        assertEquals(keys - "copy_manga", implicit.current().enabledFollowSources("device"))
        registrar.onSourceInstalled("copy_manga")
        assertEquals(keys, implicit.current().enabledFollowSources("device"))
        assertFalse(repository.configuration.first().copySession)
    }

    private fun pendingSubscriptions() = workManager().getWorkInfosForUniqueWork(SUBSCRIPTION_WORK)
        .get(5, TimeUnit.SECONDS).filterNot { it.state.isFinished }

    @Test fun reinstallAndLoginRefreshOnlySubscribedGrantsAndRespectManualOptOut() = runBlocking {
        val work = workManager()
        prepareServer()
        registrar.onSourceInstalled("jm")
        val first = pendingSubscriptions().single()
        registrar.onSourceAuthenticated("jm")
        val second = pendingSubscriptions().single()
        assertNotEquals(first.id, second.id)
        work.cancelUniqueWork(SUBSCRIPTION_WORK).result.get(5, TimeUnit.SECONDS)
        registrar.onSourceInstalled("baihehui")
        repository.withPair("device") { implicit.setFollowSource("device", FollowSource.JM, false) }
        registrar.onSourceInstalled("jm", isFreshInstall = false)
        registrar.onSourceAuthenticated("jm")
        assertEquals(setOf(FollowSource.YAMIBO), repository.configuration.first().permissions)
        assertTrue(pendingSubscriptions().isEmpty())
    }

    private fun observeWork(work: WorkManager) = scope.launch {
        FollowScheduler(app, repository, favorites, Dispatchers.IO).observe(work)
    }

    private suspend fun awaitSubscription(previous: WorkInfo? = null) = withTimeout(5_000) {
        workManager().getWorkInfosForUniqueWorkFlow(SUBSCRIPTION_WORK).first { requests ->
            requests.singleOrNull { !it.state.isFinished }?.let { it.id != previous?.id } == true
        }.single { !it.state.isFinished }
    }

    @Test fun folderlessInstallOnlyProbesLegacyServerAndLocalModeStopsWork() = runBlocking {
        val work = workManager()
        prepareServer()
        settings.update { it.copy(followUpdatesFolder = null) }
        registrar.onSourceInstalled("jm")
        registrar.onSourceAuthenticated("jm")
        registrar.onSourceInstalled("copy_manga")
        assertEquals(setOf("jm", "copy_manga"), implicit.current().enabledFollowSources("device"))
        assertNull(implicit.pendingFollowRevocation("device"))
        assertEquals(FollowSyncState.LOCAL, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertEquals(0, gateway.calls.get())
        assertTrue(gateway.snapshots.isEmpty())
        val watch = observeWork(work)
        try {
            repository.updatePolicy { it.copy(mode = FollowMode.LOCAL, localEnabled = true) }
            settings.update { it.copy(followUpdatesFolder = "F") }
            registrar.onSourceInstalled("picacg")
            registrar.onSourceInstalled("jm")
            registrar.onSourceAuthenticated("jm")
            withTimeout(5_000) {
                work.getWorkInfosForUniqueWorkFlow(PERIODIC_WORK).first { requests -> requests.any { !it.state.isFinished } }
            }
            assertEquals(setOf("jm", "copy_manga"), implicit.current().enabledFollowSources("device"))
            assertTrue(pendingSubscriptions().isEmpty())
            assertNull(repository.check(CheckReason.SUBSCRIPTIONS))
            assertEquals(0, gateway.unsubscribeCount)
        } finally {
            watch.cancelAndJoin()
        }
    }

    @Test fun stoppingSubscriptionWithoutRevocationOnlyCleansThePreviousPairing() = runBlocking {
        shareCopy()
        val watch = observeWork(workManager())
        try {
            val before = awaitSubscription()
            settings.update { it.copy(followUpdatesFolder = null) }
            awaitSubscription(before)
            assertNull(implicit.pendingFollowRevocation("device"))
            assertNull(repository.check(CheckReason.SUBSCRIPTIONS, stoppedInstallation = "old"))
            assertEquals(0, gateway.unsubscribeCount)
            val report = repository.check(CheckReason.SUBSCRIPTIONS, stoppedInstallation = "device")
            assertEquals(FollowSyncState.REMOVED, report?.state)
            assertEquals(1, gateway.unsubscribeCount)
            assertEquals("device", gateway.connection.value.installation)
        } finally {
            watch.cancelAndJoin()
        }
    }

    @Test fun offlineCopyRevocationSurvivesStoppingFolder() = runBlocking {
        checkOfflineRevocation(switchToLocal = false)
    }

    @Test fun offlineCopyRevocationSurvivesSwitchingToLocal() = runBlocking {
        checkOfflineRevocation(switchToLocal = true)
    }

    @Test fun offlineRevocationDoesNotBlockManualOrPeriodicLocalChecks() = runBlocking {
        shareCopy()
        gateway.offline = true
        implicit.setPrivateFollowCopySession("device", false)
        val revision = requireNotNull(implicit.pendingFollowRevocation("device"))
        repository.updatePolicy { it.copy(mode = FollowMode.LOCAL, localEnabled = true) }
        assertEquals(FollowSyncState.RETRYING, repository.check(CheckReason.SUBSCRIPTIONS)?.state)

        assertEquals(FollowSyncState.LOCAL, repository.check(CheckReason.MANUAL)?.state)
        assertEquals("2026-03-01", favorites.folderItems("F").single().lastUpdateTime)
        assertEquals(revision, implicit.pendingFollowRevocation("device"))
        runtime.eval("ComicSource.sources.copy_manga.day = 2")
        assertEquals(FollowSyncState.LOCAL, repository.check(CheckReason.PERIODIC)?.state)
        assertEquals("2026-03-02", favorites.folderItems("F").single().lastUpdateTime)
        assertEquals(listOf(1), notifications)
        assertEquals(revision, implicit.pendingFollowRevocation("device"))

        gateway.offline = false
        assertEquals(FollowSyncState.REMOVED, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertEquals(1, gateway.unsubscribeCount)
        assertTrue(gateway.sent.isEmpty())
        assertEquals("device", gateway.connection.value.installation)
        assertNull(implicit.pendingFollowRevocation("device"))
    }

    private suspend fun checkOfflineRevocation(switchToLocal: Boolean) {
        val work = workManager()
        shareCopy()
        installJm()
        registrar.onSourceInstalled("jm")
        gateway.offline = true
        implicit.setPrivateFollowCopySession("device", false)
        assertEquals(FollowSyncState.RETRYING, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        val revision = requireNotNull(implicit.pendingFollowRevocation("device"))
        val watch = observeWork(work)
        try {
            val before = awaitSubscription()
            if (switchToLocal) repository.updatePolicy { it.copy(mode = FollowMode.LOCAL) }
            else settings.update { it.copy(followUpdatesFolder = null) }
            awaitSubscription(before)
            assertEquals(FollowSyncState.RETRYING, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
            assertEquals(revision, implicit.pendingFollowRevocation("device"))
            assertEquals("test-copy-token", gateway.sent.getValue(FollowSource.COPY).token)
        } finally {
            watch.cancelAndJoin()
        }
        // Simulate a fresh scheduler with only the persisted revision left to recover.
        work.cancelUniqueWork(SUBSCRIPTION_WORK).result.get(5, TimeUnit.SECONDS)
        val restarted = observeWork(work)
        try {
            awaitSubscription()
            gateway.offline = false
            assertEquals(FollowSyncState.REMOVED, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
            assertNull(implicit.pendingFollowRevocation("device"))
            assertTrue(gateway.sent.isEmpty())
            assertEquals("device", gateway.connection.value.installation)
            assertEquals(setOf("jm", "copy_manga"), implicit.current().enabledFollowSources("device"))
            assertNull(repository.check(CheckReason.SUBSCRIPTIONS))
            assertEquals(1, gateway.unsubscribeCount)
        } finally {
            restarted.cancelAndJoin()
        }
        settings.update { it.copy(followUpdatesFolder = "F") }
        repository.updatePolicy { it.copy(mode = FollowMode.SELF_HOSTED) }
        assertEquals(FollowSyncState.SYNCED, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertEquals(setOf(FollowSource.COPY, FollowSource.JM), gateway.sent.keys)
        assertEquals("", gateway.sent.getValue(FollowSource.COPY).token)
    }

    @Test fun localUninstallDropsGrantsAndCopyConsentBeforeReturningToServer() = runBlocking {
        shareCopy()
        installJm()
        registrar.onSourceInstalled("jm")
        registrar.onSourceInstalled("baihehui")
        repository.updatePolicy { it.copy(mode = FollowMode.LOCAL) }
        assertTrue(sources.remove("copy_manga"))
        registrar.onSourceRemoved("copy_manga")
        registrar.onSourceRemoved("baihehui")
        assertEquals(setOf("jm"), implicit.current().enabledFollowSources("device"))
        assertNull(implicit.current().privateFollowCopySession["device"])
        assertNotNull(implicit.pendingFollowRevocation("device"))
        repository.updatePolicy { it.copy(mode = FollowMode.SELF_HOSTED) }
        assertEquals(FollowSyncState.SYNCED, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertNull(implicit.pendingFollowRevocation("device"))
        assertEquals(FollowSyncState.SYNCED, repository.check(CheckReason.MANUAL)?.state)
        assertEquals(setOf(FollowSource.JM), gateway.sent.keys)
        installCopy()
        registrar.onSourceInstalled("copy_manga")
        assertFalse(repository.configuration.first().copySession)
        assertEquals(FollowSyncState.SYNCED, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertEquals("", gateway.sent.getValue(FollowSource.COPY).token)
    }

    @Test fun manualRevocationsStillApplyAfterSwitchingToLocalButGrantsDoNot() = runBlocking {
        shareCopy()
        registrar.onSourceInstalled("jm")
        repository.updatePolicy { it.copy(mode = FollowMode.LOCAL) }
        val vm = FollowViewModel(settings, implicit, favorites, repository, gateway)
        try {
            vm.authorize("device", FollowSource.PICACG, true)
            vm.allowCopySession("device", false)
            vm.authorize("device", FollowSource.JM, false)
            withTimeout(5_000) {
                while (implicit.current().let { it.allowCopySession("device") || "jm" in it.enabledFollowSources("device") }) {
                    frames()
                    delay(5)
                }
            }
            assertFalse(implicit.current().allowCopySession("device"))
            assertEquals(setOf("copy_manga"), implicit.current().enabledFollowSources("device"))
            assertNotNull(implicit.pendingFollowRevocation("device"))
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test fun queuedInstallCannotCrossPairingsOrSurviveCancellation() = runBlocking {
        repository.pair(gateway.parseInvite("invite"), null)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val replacement = async {
            repository.pair(FollowPairing("https://test.invalid") {
                entered.complete(Unit)
                release.await()
                gateway.connection.value = FollowConnection("replacement")
                "replacement"
            }, null)
        }
        withTimeout(5_000) { entered.await() }
        implicit.setLocalFollowSourceEnabled("jm", false)
        implicit.setLocalFollowSourceEnabled("copy_manga", false)
        val stale = async(start = CoroutineStart.UNDISPATCHED) { registrar.onSourceInstalled("jm") }
        val removed = async(start = CoroutineStart.UNDISPATCHED) { registrar.onSourceRemoved("copy_manga") }
        val cancelled = launch(start = CoroutineStart.UNDISPATCHED) { registrar.onSourceInstalled("picacg") }
        try {
            withTimeout(5_000) { implicit.disabledLocalFollowSources.first { it.isEmpty() } }
            assertFalse(stale.isCompleted)
            assertFalse(removed.isCompleted)
            cancelled.cancelAndJoin()
            assertTrue(cancelled.isCancelled)
        } finally {
            release.complete(Unit)
        }
        replacement.await()
        stale.await()
        removed.await()
        assertNull(implicit.pendingFollowRevocation("replacement"))
        repository.withPair("device") { fail("stale manual grant") }
        assertTrue(implicit.current().privateFollowSources.isEmpty())
        registrar.onSourceInstalled("jm")
        assertEquals(setOf("jm"), implicit.current().enabledFollowSources("replacement"))
    }

    @Test fun unrelatedLocalKeysDoNotCancelRemoteWorkButInvalidateQueuedMixedChecks() = runBlocking {
        prepareServer()
        installExtra()
        gateway.hold = true
        val remote = launch { repository.check(CheckReason.SUBSCRIPTIONS) }
        try {
            withTimeout(5_000) { gateway.entered.await() }
            val snapshot = repository.configuration.first()
            val mixed = launch { repository.check(CheckReason.MANUAL, snapshot) }
            yield()
            implicit.setLocalFollowSourceEnabled("extra", false)
            withTimeout(5_000) { mixed.join() }
            assertTrue(mixed.isCancelled)
            assertTrue(remote.isActive)
            assertEquals(0, localCalls())
            assertEquals(1, gateway.calls.get())
            implicit.setFollowSource("device", FollowSource.JM, false)
            withTimeout(5_000) { remote.join() }
            assertTrue(remote.isCancelled)
            assertNotNull(implicit.pendingFollowRevocation("device"))
        } finally {
            remote.cancelAndJoin()
        }
    }

    @Test fun manualRevocationCancelsASlowSyncWithoutWaitingForItsNetworkLock() = runBlocking {
        prepareServer()
        val vm = FollowViewModel(settings, implicit, favorites, repository, gateway)
        gateway.hold = true
        val sync = launch { repository.check(CheckReason.SUBSCRIPTIONS) }
        try {
            withTimeout(5_000) {
                gateway.entered.await()
                vm.authorize("device", FollowSource.JM, false)
                while (!sync.isCompleted) {
                    frames()
                    delay(5)
                }
            }
            assertTrue(sync.isCancelled)
            assertTrue(repository.configuration.first().permissions.isEmpty())
            assertNotNull(implicit.pendingFollowRevocation("device"))
        } finally {
            vm.viewModelScope.cancel()
            sync.cancelAndJoin()
        }
    }

    @Test fun missingPicaTokenPreservesExistingSubscriptionsAndRequestsLogin() = runBlocking {
        prepareServer()
        assertEquals(FollowSyncState.SYNCED, repository.check(CheckReason.MANUAL)?.state)
        val previous = gateway.sent
        sources.install("""
            class Pica extends ComicSource {
                name = "Pica"
                key = "picacg"
                version = "1.0.0"
                get isLogged() { return true }
                loadData(key) { return null }
            }
        """.trimIndent(), "picacg.js")
        favorites.addToFolder("F", Comic("1234567890abcdef12345678", "Pica", "picacg"))
        registrar.onSourceInstalled("picacg")
        implicit.setFollowCredential("device", "picacg", true)
        val report = requireNotNull(repository.check(CheckReason.SUBSCRIPTIONS))
        assertEquals(FollowSyncState.UNAVAILABLE, report.state)
        assertEquals("请重新登录", report.sources[FollowSource.PICACG])
        assertTrue(report.message.contains("哔卡请重新登录"))
        assertTrue(report.message.contains("保留原订阅"))
        assertSame(previous, gateway.sent)
        assertEquals(1, gateway.calls.get())
        assertEquals(0, gateway.unsubscribeCount)
    }

    @Test
    fun serverRejectsAnOversizedRosterWithoutReplacingPreviousSubscriptions() = runBlocking {
        prepareServer()
        val book = favorites.folderItems("F").first()
        favorites.importFolder("many", (1..500).map { book.copy(comicId = it.toString()) })
        settings.update { it.copy(followUpdatesFolder = "many") }
        assertEquals(FollowSyncState.SYNCED, repository.check(CheckReason.MANUAL)?.state)
        assertEquals(500, gateway.sent.getValue(FollowSource.JM).ids.size)
        favorites.addToFolder("many", Comic("JM501", "Extra", "jm"))
        val report = requireNotNull(repository.check(CheckReason.SUBSCRIPTIONS))
        assertTrue(report.message.contains("500"))
        assertEquals(FollowSyncState.UNAVAILABLE, report.state)
        assertEquals(1, gateway.calls.get())
        assertEquals(0, gateway.unsubscribeCount)
        implicit.setFollowSource("device", FollowSource.COPY, true)
        implicit.setFollowSource("device", FollowSource.COPY, false)
        assertEquals(FollowSyncState.REMOVED, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertEquals(1, gateway.unsubscribeCount)
        assertNull(implicit.pendingFollowRevocation("device"))
    }

    private suspend fun FollowViewModel.awaitPairing() = withTimeout(5_000) {
        while (pairing.value) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(10)
        }
    }

    private suspend fun FollowViewModel.awaitTest() = withTimeout(5_000) {
        while (sendingTest) {
            shadowOf(Looper.getMainLooper()).idle()
            delay(10)
        }
    }

    private fun frames(count: Int = 1) = repeat(count) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))
    }

    private fun nodes() = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
        .filter { it.isAttachedToWindow }.filterIsInstance<RootForTest>().flatMap {
            it.measureAndLayoutForTest()
            it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
        }.toList()

    private fun textNode(text: String) = nodes().singleOrNull {
        it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text == text
    }

    private fun label(text: String) = textNode(text)?.config

    private fun button(text: String) = checkNotNull(label(text)) { text }

    private fun awaitUi(ready: () -> Boolean) {
        // Advancing the test clock alone can starve real DataStore and source IO.
        repeat(200) {
            frames()
            if (ready()) return
            Thread.sleep(10)
        }
        error("Follow options did not settle")
    }

    @Test
    @Config(qualifiers = "w400dp-h820dp-mdpi")
    fun emptyUnreadGridPullIsSingleFlightAndChangingFolderStopsIt() = runBlocking {
        prepareServer()
        favorites.createFolder("other")
        gateway.hold = true
        val vm = FollowViewModel(settings, implicit, favorites, repository, gateway)
        ShadowChoreographer.setPaused(true)
        suspend fun waitFor(ready: () -> Boolean) = withTimeout(5_000) {
            while (!ready()) {
                frames()
                delay(5)
            }
        }
        try {
            Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                host.get().setContent { FollowContent(vm, {}, { _, _, _, _, _ -> }) }
                frames()
                waitFor { label("暂无更新") != null && vm.config.value.folder == "F" }
                assertFalse(vm.isRefreshing)
                val view = host.get().window.decorView
                val down = SystemClock.uptimeMillis()
                for (i in 0..15) {
                    val action = when (i) {
                        0 -> MotionEvent.ACTION_DOWN
                        15 -> MotionEvent.ACTION_UP
                        else -> MotionEvent.ACTION_MOVE
                    }
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                        view.width / 2f, view.height - 340f + 20f * i, 0)
                    event.source = InputDevice.SOURCE_TOUCHSCREEN
                    view.dispatchTouchEvent(event)
                    event.recycle()
                    frames()
                }
                waitFor { gateway.entered.isCompleted && label("取消检查") != null }
                assertTrue(vm.isRefreshing)
                vm.refresh()
                frames(4)
                assertTrue(vm.isRefreshing)
                assertEquals(1, gateway.calls.get())
                vm.select("other")
                waitFor { vm.config.value.folder == "other" && !vm.isRefreshing }
                assertNull(repository.progress.value)
                assertEquals(1, gateway.calls.get())
            }
        } finally {
            vm.viewModelScope.cancel()
            frames()
        }
    }

    @Test fun privateFcmSchedulesFallbackAndRenegotiatesLegacySupportInWorker() = runBlocking {
        gateway.serverMode = FollowMode.PRIVATE_FCM
        repository.pair(gateway.parseInvite("invite"), Uri.parse("content://test/config"))
        installCopy()
        favorites.addToFolder("F", Comic("chapter", "Copy", "copy_manga"))
        registrar.onSourceInstalled("copy_manga")
        implicit.setPrivateFollowCopySession("device", true)
        val work = workManager()
        val watch = observeWork(work)
        suspend fun periodic(enabled: Boolean) = withTimeout(5_000) {
            work.getWorkInfosForUniqueWorkFlow(PERIODIC_WORK).first { jobs ->
                jobs.count { !it.state.isFinished } == if (enabled) 1 else 0
            }.singleOrNull { !it.state.isFinished }
        }
        try {
            val subscription = awaitSubscription()
            assertNull(periodic(false))
            installExtra()
            val first = requireNotNull(periodic(true))
            assertTrue(first.constraints.requiresBatteryNotLow())
            assertEquals(NetworkType.UNMETERED, first.constraints.requiredNetworkType)
            assertEquals(TimeUnit.HOURS.toMillis(6), first.periodicityInfo?.repeatIntervalMillis)
            sources.replace(requireNotNull(sources.find("extra")), localScript("改名"))
            implicit.setLocalFollowSourceEnabled("extra", false)
            assertNull(periodic(false))
            implicit.setLocalFollowSourceEnabled("extra", true)
            assertNotNull(periodic(true))
            assertTrue(sources.remove("extra"))
            registrar.onSourceRemoved("extra")
            assertNull(periodic(false))
            awaitSubscription(subscription)
            assertEquals(setOf("copy_manga"), implicit.current().enabledFollowSources("device"))
            assertTrue(implicit.current().allowCopySession("device"))
            assertNull(implicit.pendingFollowRevocation("device"))
        } finally {
            watch.cancelAndJoin()
        }
    }

    @Test fun privateFcmOptionsFollowLiveSourcesAndOnlyOfferRemovalForMissingGrants() = runBlocking {
        gateway.serverMode = FollowMode.PRIVATE_FCM
        repository.pair(gateway.parseInvite("invite"), Uri.parse("content://test/config"))
        implicit.setFollowSource("device", FollowSource.JM, true)
        val vm = FollowViewModel(settings, implicit, favorites, repository, gateway)
        ShadowChoreographer.setPaused(true)
        try {
            Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                host.get().setContent {
                    // Opening settings on a cold start can precede the first saved configuration.
                    FollowOptions(vm, vm.config.collectAsState().value) {}
                }
                val missing = "禁漫天堂"
                val local = "独立源"
                val timer = "每 6 小时检查一次"
                awaitUi { label(missing) != null }
                assertNull(label(timer))
                button(missing)[SemanticsActions.OnClick].action!!.invoke()
                awaitUi { label(missing) == null }
                assertNotNull(implicit.pendingFollowRevocation("device"))
                installExtra()
                awaitUi { label(local) != null && label(timer) != null }
                assertNotNull(label("定期检查仅用非计费 Wi-Fi"))
                assertNotNull(label("电量不足时暂停定期检查"))
                button(local)[SemanticsActions.OnClick].action!!.invoke()
                awaitUi { label(timer) == null }
                assertEquals(ToggleableState.Off, button(local)[SemanticsProperties.ToggleableState])
                sources.replace(requireNotNull(sources.find("extra")), localScript("改名"))
                awaitUi { label("改名") != null }
                assertNull(label(timer))
                assertTrue(sources.remove("extra"))
                registrar.onSourceRemoved("extra")
                awaitUi { label("改名") == null }
                assertNull(label(timer))
            }
        } finally {
            vm.viewModelScope.cancel()
            frames()
        }
    }

    @Test fun followOptionsLocalAndSelfHostedScrollToLastHourAndDismiss() {
        val vm = FollowViewModel(settings, implicit, favorites, repository, gateway)
        val open = mutableStateOf(true)
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent {
                if (open.value) FollowOptions(vm, vm.config.collectAsState().value) { open.value = false }
            }
            frames(20)
            fun click(text: String) {
                button(text)[SemanticsActions.OnClick].action!!.invoke()
                frames(12)
            }
            assertEquals(Role.Switch, button("定期检查")[SemanticsProperties.Role])
            assertEquals(ToggleableState.Off, button("定期检查")[SemanticsProperties.ToggleableState])
            click("定期检查")
            awaitUi { label("定期检查")?.getOrNull(SemanticsProperties.ToggleableState) == ToggleableState.On }
            click("定期检查")
            awaitUi { label("定期检查")?.getOrNull(SemanticsProperties.ToggleableState) == ToggleableState.Off }
            click("自建服务器")
            assertNotNull(label("扫码"))
            assertNull(label("选择 google-services.json"))
            click("每 6 小时检查一次")
            assertTrue(button("6 小时")[SemanticsProperties.Selected])
            assertFalse(button("24 小时")[SemanticsProperties.Selected])
            val scroll = nodes().last { SemanticsActions.ScrollBy in it.config }.config
            val range = scroll[SemanticsProperties.VerticalScrollAxisRange]
            assertTrue(range.maxValue() > 0)
            scroll[SemanticsActions.ScrollBy].action!!.invoke(0f, range.maxValue())
            awaitUi { range.value() == range.maxValue() }
            assertFalse(checkNotNull(textNode("24 小时")).boundsInRoot.isEmpty)
            click("24 小时")
            awaitUi { label("每 24 小时检查一次") != null }
            click("每 24 小时检查一次")
            assertTrue(button("24 小时")[SemanticsProperties.Selected])
            click("24 小时")
            click("完成")
            awaitUi { !open.value }
        }
        frames()
    }

    @Test fun followOptionsPredictiveBackCancelsThenClosesSheet() {
        val vm = FollowViewModel(settings, implicit, favorites, repository, gateway)
        val open = mutableStateOf(true)
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent {
                if (open.value) FollowOptions(vm, FollowConfig()) { open.value = false }
            }
            frames(20)
            val dialog = ShadowDialog.getLatestDialog()
            assertTrue(nodes().any { SemanticsActions.Dismiss in it.config })
            val back = (dialog as OnBackPressedDispatcherOwner).onBackPressedDispatcher
            fun drag() {
                back.dispatchOnBackStarted(BackEventCompat(0f, 80f, 0f, BackEventCompat.EDGE_LEFT))
                back.dispatchOnBackProgressed(BackEventCompat(100f, 80f, .6f, BackEventCompat.EDGE_LEFT))
                frames(3)
            }
            drag()
            back.dispatchOnBackCancelled()
            frames(15)
            assertTrue(dialog.isShowing && open.value)
            drag()
            back.onBackPressed()
            frames(20)
            assertFalse(open.value)
            assertFalse(dialog.isShowing)
            assertFalse(host.get().isFinishing)
        }
        frames()
    }

    @Test fun privateFcmDocumentSurvivesPrivacyLockBeforePasting() = pairingAcrossLock(fileFirst = true)

    @Test fun privateFcmInviteSurvivesPrivacyLockBeforeChoosingFile() = pairingAcrossLock(fileFirst = false)

    private fun pairingAcrossLock(fileFirst: Boolean) = runBlocking {
        gateway.serverMode = FollowMode.PRIVATE_FCM
        val vm = FollowViewModel(settings, implicit, favorites, repository, gateway)
        val config = FollowConfig(policy = FollowPreferences(mode = gateway.serverMode))
        val unlocked = mutableStateOf(true)
        val document = Uri.parse("content://test/google-services.json")
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get()
            activity.setContent {
                if (unlocked.value) FollowOptions(vm, config) {}
            }
            awaitUi { label("选择 google-services.json") != null }
            val preview = "即将配对 https://test.invalid"
            fun chooseFile() {
                button("选择 google-services.json")[SemanticsActions.OnClick].action!!.invoke()
                val picker = shadowOf(activity).nextStartedActivityForResult.intent
                shadowOf(activity).receiveResult(picker, Activity.RESULT_OK, Intent().setData(document))
                awaitUi { label("已选择配置，点击重选") != null }
            }
            fun paste() {
                fun field() = nodes().single { SemanticsActions.SetText in it.config }.config
                assertTrue(SemanticsProperties.Password in field())
                val setText = checkNotNull(field()[SemanticsActions.SetText].action)
                // Below the character limit but over the invitation's UTF-8 byte limit.
                setText(AnnotatedString("测".repeat(342)))
                awaitUi { SemanticsProperties.Error in field() }
                assertTrue(SemanticsProperties.Disabled in button("确认配对"))
                setText(AnnotatedString("new"))
                awaitUi { label(preview) != null }
                assertFalse(SemanticsProperties.Error in field())
                assertEquals("new", vm.pendingInvite.value)
            }
            if (fileFirst) chooseFile() else paste()
            unlocked.value = false
            awaitUi { nodes().none { SemanticsActions.SetText in it.config } }
            unlocked.value = true
            awaitUi { nodes().any { SemanticsActions.SetText in it.config } }
            if (fileFirst) paste() else chooseFile()
            fun ready() = SemanticsProperties.Disabled !in button("确认配对")
            assertTrue("input lost after lock", ready())
            assertEquals(document, vm.pendingDocument.value)
            assertEquals("new", vm.pendingInvite.value)
            vm.pair(FollowPairing("https://test.invalid") { throw IOException("pairing failed") })
            vm.awaitPairing()
            awaitUi { label("确认配对") != null }
            assertNotNull(vm.message.value)
            assertTrue(ready())
            button("确认配对")[SemanticsActions.OnClick].action!!.invoke()
            vm.awaitPairing()
            awaitUi { label("确认配对") != null && label("选择 google-services.json") != null }
            assertEquals("replacement", gateway.connection.value.installation)
            assertEquals(document, gateway.pairedDocument)
            assertNull(vm.pendingDocument.value)
            assertEquals("", vm.pendingInvite.value)
            assertFalse(ready())
            assertNull(label(preview))
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(48))
    }

    @Test
    fun privateFcmRequiresTheDocumentAndDoesNotScheduleLocalChecks() = runBlocking {
        gateway.serverMode = FollowMode.PRIVATE_FCM
        implicit.updateFollow { it.copy(localEnabled = true) }
        val pairing = gateway.parseInvite("invite")
        assertTrue(tryFollow { repository.pair(pairing, null) }.isFailure)
        assertNull(gateway.connection.value.installation)
        repository.pair(pairing, Uri.parse("content://test/google-services.json"))
        assertEquals("device", gateway.connection.value.installation)
        assertTrue(repository.configuration.first().permissions.isEmpty())
        implicit.setFollowSource("device", FollowSource.JM, true)
        val config = repository.configuration.first()
        assertEquals(FollowMode.PRIVATE_FCM, config.policy.mode)
        assertTrue(config.subscribed)
        assertFalse(config.periodic)
        assertNull(repository.check(CheckReason.PERIODIC))
    }

    @Test
    fun testNotificationPanelChecksChannelAndStopsWhenDismissed() = runBlocking {
        prepareServer()
        implicit.updateFollow { it.copy(unifiedPush = true) }
        val config = repository.configuration.first()
        val vm = FollowViewModel(settings, implicit, favorites, repository, gateway)
        val open = mutableStateOf(true)
        val send = "发送测试通知"
        val manager = checkNotNull(app.getSystemService(NotificationManager::class.java))
        shadowOf(app as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ShadowChoreographer.setPaused(true)
        try {
            Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                host.get().setContent {
                    if (open.value) FollowOptions(vm, config) { open.value = false }
                }
                awaitUi { label(send) != null }
                assertTrue(SemanticsProperties.Disabled in button(send))
                assertNotNull(label("UnifiedPush 未连接，当前使用定期同步。请先启用并连接分发器再测试。"))
                gateway.connection.value = FollowConnection("device", unifiedPushActive = true)
                awaitUi { SemanticsProperties.Disabled !in button(send) }
                shadowOf(manager).setNotificationsEnabled(false)
                button(send)[SemanticsActions.OnClick].action!!.invoke()
                awaitUi { label("请在系统设置中允许应用发送通知") != null }
                assertEquals(0, gateway.testCalls.get())
                shadowOf(manager).setNotificationsEnabled(true)
                vm.message.value = "通知权限未授予，仍可在追更页查看更新"
                val entered = CompletableDeferred<Unit>()
                gateway.onTest = {
                    entered.complete(Unit)
                    awaitCancellation()
                }
                button(send)[SemanticsActions.OnClick].action!!.invoke()
                awaitUi { label("正在发送…") != null }
                assertNull(vm.message.value)
                assertTrue(SemanticsProperties.Disabled in button("正在发送…"))
                withTimeout(5_000) { entered.await() }
                button("完成")[SemanticsActions.OnClick].action!!.invoke()
                frames(3)
                vm.awaitTest()
                assertFalse(open.value)
                assertNull(vm.testMessage)
                assertEquals(1, gateway.testCalls.get())
                manager.createNotificationChannel(
                    NotificationChannel("follow.updates", "漫画追更", NotificationManager.IMPORTANCE_NONE),
                )
                open.value = true
                awaitUi { label(send) != null && SemanticsProperties.Disabled !in button(send) }
                button(send)[SemanticsActions.OnClick].action!!.invoke()
                awaitUi { label("请在系统设置中开启「漫画追更」通知渠道") != null }
                assertEquals(1, gateway.testCalls.get())
            }
        } finally {
            vm.viewModelScope.cancel()
            frames()
        }
    }

    @Test
    fun testNotificationMapsResultsAndLimitsOnlyTheCurrentPairing() = runBlocking {
        gateway.serverMode = FollowMode.PRIVATE_FCM
        val document = Uri.parse("content://test/config")
        repository.pair(gateway.parseInvite("invite"), document)
        val vm = FollowViewModel(settings, implicit, favorites, repository, gateway)
        try {
            suspend fun send(id: String = "device") {
                vm.sendTest(id)
                vm.awaitTest()
            }
            val reply = CompletableDeferred<FollowTestResult>()
            gateway.onTest = { reply.await() }
            vm.sendTest("device")
            vm.sendTest("device")
            assertTrue(vm.sendingTest)
            assertNull(repository.progress.value)
            reply.complete(FollowTestResult.SENT)
            vm.awaitTest()
            assertEquals("已发送，请检查系统通知", vm.testMessage)
            assertEquals(1, gateway.testCalls.get())
            send()
            assertTrue(vm.testMessage.orEmpty().contains("10 秒"))
            assertEquals(1, gateway.testCalls.get())
            for ((result, text) in listOf(
                FollowTestResult.RATE_LIMITED to "10 秒",
                FollowTestResult.UNAVAILABLE to "FCM 通道尚未就绪",
                FollowTestResult.UPSTREAM_FAILED to "推送服务发送失败",
            )) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
                gateway.onTest = { result }
                send()
                assertTrue(vm.testMessage.orEmpty().contains(text))
            }
            assertEquals(4, gateway.testCalls.get())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
            gateway.onTest = { throw IOException("not for display") }
            send()
            assertEquals("无法连接追更服务器，请检查网络与配对状态", vm.testMessage)
            vm.unpair("device")
            vm.awaitPairing()
            assertNull(vm.testMessage)
            repository.pair(gateway.parseInvite("new"), document)
            gateway.onTest = { FollowTestResult.SENT }
            assertEquals(FollowTestResult.UNAVAILABLE, repository.sendTest("device"))
            send("replacement")
            assertEquals("已发送，请检查系统通知", vm.testMessage)
            assertEquals(6, gateway.testCalls.get())
            assertTrue(notifications.isEmpty())
        } finally {
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun testNotificationUnpairCancelsInFlightAndRejectsLateSuccess() = runBlocking {
        prepareServer()
        implicit.updateFollow { it.copy(unifiedPush = true) }
        gateway.connection.value = FollowConnection("device", unifiedPushActive = true)
        val entered = CompletableDeferred<Unit>()
        val reply = CompletableDeferred<FollowTestResult>()
        gateway.onTest = {
            entered.complete(Unit)
            withContext(NonCancellable) { reply.await() }
        }
        val vm = FollowViewModel(settings, implicit, favorites, repository, gateway)
        try {
            vm.sendTest("device")
            withTimeout(5_000) { entered.await() }
            vm.unpair("device")
            vm.sendTest("device")
            reply.complete(FollowTestResult.SENT)
            vm.awaitPairing()
            vm.awaitTest()
            assertNull(vm.testMessage)
            assertNull(gateway.connection.value.installation)
            assertEquals(1, gateway.testCalls.get())
        } finally {
            reply.cancel()
            vm.viewModelScope.cancel()
        }
    }

    @Test
    fun testNotificationRequiresActiveUnifiedPushAndPropagatesCancellation() = runBlocking {
        prepareServer()
        assertEquals(FollowTestResult.UNAVAILABLE, repository.sendTest("device"))
        implicit.updateFollow { it.copy(unifiedPush = true) }
        assertEquals(FollowTestResult.UNAVAILABLE, repository.sendTest("device"))
        assertEquals(0, gateway.testCalls.get())
        gateway.connection.value = FollowConnection("device", unifiedPushActive = true)
        val entered = CompletableDeferred<Unit>()
        gateway.onTest = {
            entered.complete(Unit)
            awaitCancellation()
        }
        val test = async { repository.sendTest("device") }
        withTimeout(5_000) {
            entered.await()
            repository.unpair("device")
            test.join()
        }
        assertTrue(test.isCancelled)
        assertNull(gateway.connection.value.installation)
    }

    @Test
    fun privateFcmSkipsOnlySubmittedExpiredSourcesAndRecoversOnFreshLogin() = runBlocking {
        gateway.serverMode = FollowMode.PRIVATE_FCM
        repository.pair(gateway.parseInvite("invite"), Uri.parse("content://test/config"))
        installJm()
        sources.install("""
            class Demo extends ComicSource {
                name = "Demo"
                key = "picacg"
                version = "1.0.0"
                length = 16
                get isLogged() { return true }
                loadData() { return "x".repeat(this.length) }
            }
        """.trimIndent(), "picacg.js")
        val id = "1234567890abcdef12345678"
        val source = FollowSource.PICACG
        favorites.addToFolder("F", Comic(id, "Pica", source.key))
        implicit.setFollowSource("device", source, true)
        implicit.setFollowCredential("device", source.key, true)
        implicit.setFollowSource("device", FollowSource.JM, true)
        gateway.changes[source] = mapOf(id to 1_800_000_000L)
        gateway.expiredSources = setOf(source, FollowSource.COPY)
        gateway.failedSources = setOf(source)
        val expired = requireNotNull(repository.check(CheckReason.PUSH))
        assertEquals(FollowSyncState.UNAVAILABLE, expired.state)
        assertEquals("登录已过期，请重新登录", expired.sources[source])
        assertTrue(expired.message.contains("重新登录"))
        assertFalse(FollowSource.COPY in expired.sources)
        assertEquals(0, sessionAlerts)
        repository.check(CheckReason.SESSION)
        assertEquals(1, sessionAlerts)
        assertTrue(favorites.folderItems("F").filter { it.sourceKey == "jm" }.all { it.hasNewUpdate })
        assertFalse(favorites.folderItems("F").single { it.sourceKey == source.key }.hasNewUpdate)
        gateway.failedSources = setOf(FollowSource.JM)
        val mixed = requireNotNull(repository.check(CheckReason.MANUAL))
        assertEquals(FollowSyncState.RETRYING, mixed.state)
        assertEquals("同步失败", mixed.sources[FollowSource.JM])
        assertEquals("登录已过期，请重新登录", mixed.sources[source])
        assertEquals(1, sessionAlerts)
        runtime.eval("ComicSource.sources.picacg.length = 17")
        gateway.expiredSources = setOf(FollowSource.COPY)
        gateway.failedSources = emptySet()
        val recovered = requireNotNull(repository.check(CheckReason.MANUAL))
        assertEquals(FollowSyncState.SYNCED, recovered.state)
        assertEquals("1 本", recovered.sources[source])
        assertTrue(favorites.folderItems("F").single { it.sourceKey == source.key }.hasNewUpdate)
        assertEquals(listOf(1), notifications)
    }

    @Test
    fun subscriptionsRequireAnInitializedSourceAndSendOnlyAuthorizedIds() = runBlocking {
        prepareServer()
        favorites.addToFolder("F", Comic("42", "Private", "baihehui"))
        implicit.setFollowSource("device", FollowSource.YAMIBO, true)
        assertEquals(FollowSyncState.UNAVAILABLE, repository.check(CheckReason.MANUAL)?.state)
        assertEquals(0, gateway.calls.get())
        assertEquals(0, gateway.unsubscribeCount)
        implicit.setFollowSource("device", FollowSource.YAMIBO, false)
        implicit.updateFollow { it.copy(unifiedPush = true) }
        gateway.failedSources = setOf(FollowSource.JM)
        assertEquals(FollowSyncState.RETRYING, repository.check(CheckReason.PERIODIC)?.state)
        assertNotNull(implicit.pendingFollowRevocation("device"))
        assertTrue(favorites.observeFollowing("F", true, 100).first().isEmpty())
        gateway.failedSources = emptySet()
        assertEquals(FollowSyncState.SYNCED, repository.check(CheckReason.PUSH)?.state)
        assertNull(implicit.pendingFollowRevocation("device"))
        assertTrue(gateway.useEndpoint)
        assertEquals(setOf(FollowSource.JM), gateway.sent.keys)
        assertEquals(listOf("123"), gateway.sent.getValue(FollowSource.JM).ids)
        assertEquals("", gateway.sent.getValue(FollowSource.JM).token)
        assertEquals(2, favorites.observeFollowing("F", true, 100).first().size)
        favorites.markAllFollowRead("F")
        repository.check(CheckReason.PERIODIC)
        assertTrue(favorites.observeFollowing("F", true, 100).first().isEmpty())
        implicit.setFollowSource("device", FollowSource.JM, false)
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertEquals(1, gateway.unsubscribeCount)
        assertNull(repository.check(CheckReason.PUSH))
    }

    private suspend fun installCopy() {
        sources.install("""
            class Demo extends ComicSource {
                name = "Demo"
                key = "copy_manga"
                version = "1.0.0"
                day = 1
                comic = {loadInfo: async id => ({ title: id, updateTime: "2026-3-" + this.day })}
                get isLogged() { return true }
                loadData(key) { return key === "token" ? "test-copy-token" : null }
            }
        """.trimIndent(), "copy_manga.js")
    }

    private suspend fun prepareCopy() {
        installCopy()
        favorites.addToFolder("F", Comic("chapter", "Copy", "copy_manga"))
        repository.pair(gateway.parseInvite("invite"), null)
        implicit.setFollowSource("device", FollowSource.COPY, true)
    }

    private suspend fun shareCopy() {
        prepareCopy()
        implicit.setPrivateFollowCopySession("device", true)
        assertEquals(FollowSyncState.SYNCED, repository.check(CheckReason.MANUAL)?.state)
        assertEquals("test-copy-token", gateway.sent.getValue(FollowSource.COPY).token)
    }

    @Test
    fun copySessionNeedsSeparateConsentAndCannotSurviveRevocation() = runBlocking {
        prepareCopy()
        suspend fun token(): String {
            repository.check(CheckReason.MANUAL)
            return gateway.sent.getValue(FollowSource.COPY).token
        }
        assertEquals("", token())
        implicit.setPrivateFollowCopySession("device", true)
        assertEquals("test-copy-token", token())
        implicit.setFollowSource("device", FollowSource.COPY, false)
        implicit.setFollowSource("device", FollowSource.COPY, true)
        assertEquals("", token())
    }

    @Test
    fun revokedSessionSendsEmptyTokenDespiteMissingSourceThenResumesNormalProtection() = runBlocking {
        shareCopy()
        implicit.setFollowSource("device", FollowSource.YAMIBO, true)
        // A routine refresh must leave all remote subscriptions alone while a source is missing.
        assertEquals(FollowSyncState.UNAVAILABLE, repository.check(CheckReason.MANUAL)?.state)
        assertEquals(1, gateway.calls.get())
        implicit.setPrivateFollowCopySession("device", false)
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertEquals("", gateway.sent.getValue(FollowSource.COPY).token)
        assertEquals(2, gateway.calls.get())
        assertEquals(FollowSyncState.UNAVAILABLE, repository.check(CheckReason.MANUAL)?.state)
        assertEquals(2, gateway.calls.get())
    }

    @Test
    fun revokedSourceClearsServerWithoutForgettingPairWhenRemainingSourceIsLoggedOut() = runBlocking {
        shareCopy()
        sources.install("""
            class Unauthenticated extends ComicSource {
                name = "Picacg"
                key = "picacg"
                version = "1.0.0"
                get isLogged() { return false }
            }
        """.trimIndent(), "picacg.js")
        favorites.addToFolder("F", Comic("1234567890abcdef12345678", "Pica", "picacg"))
        implicit.setFollowSource("device", FollowSource.PICACG, true)
        implicit.setFollowSource("device", FollowSource.COPY, false)
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertEquals(1, gateway.unsubscribeCount)
        assertTrue(gateway.sent.isEmpty())
        assertEquals("device", gateway.connection.value.installation)
        assertEquals(FollowSyncState.UNAVAILABLE, repository.check(CheckReason.MANUAL)?.state)
        assertEquals(1, gateway.unsubscribeCount)
    }

    @Test
    fun offlineRevocationRetriesWithoutDroppingReadySources() = runBlocking {
        shareCopy()
        installJm()
        implicit.setFollowSource("device", FollowSource.JM, true)
        implicit.setFollowSource("device", FollowSource.YAMIBO, true)
        implicit.setFollowSource("device", FollowSource.COPY, false)
        gateway.offline = true
        assertEquals(FollowSyncState.RETRYING, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertTrue(FollowSource.COPY in gateway.sent)
        gateway.offline = false
        repository.check(CheckReason.MANUAL)
        assertEquals(setOf(FollowSource.JM), gateway.sent.keys)
        assertEquals(0, gateway.unsubscribeCount)
        assertEquals(FollowSyncState.UNAVAILABLE, repository.check(CheckReason.MANUAL)?.state)
    }

    @Test
    fun lastSourceRevocationCanRetryEvenWithoutAnActiveSubscription() = runBlocking {
        shareCopy()
        implicit.setFollowSource("device", FollowSource.COPY, false)
        gateway.offline = true
        assertEquals(FollowSyncState.RETRYING, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        gateway.offline = false
        repository.check(CheckReason.MANUAL)
        assertTrue(gateway.sent.isEmpty())
        assertEquals("device", gateway.connection.value.installation)
        repository.check(CheckReason.MANUAL)
        assertEquals(1, gateway.unsubscribeCount)
    }

    @Test
    fun coldStartSchedulesFailedRemovalEvenWhenLastGrantIsGone() = runBlocking {
        shareCopy()
        implicit.setFollowSource("device", FollowSource.COPY, false)
        gateway.offline = true
        assertEquals(FollowSyncState.RETRYING, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        val work = workManager()
        val scheduler = FollowScheduler(app, repository, favorites, Dispatchers.IO)
        val watch = scope.launch { scheduler.observe(work) }
        try {
            awaitSubscription()
            assertFalse(repository.configuration.first().periodic)
        } finally {
            watch.cancelAndJoin()
        }
    }

    @Test
    fun normalUnpairWaitsForRemoteAcknowledgement() = runBlocking {
        shareCopy()
        implicit.updateFollow { it.copy(unifiedPush = true) }
        val before = implicit.current()
        gateway.offline = true
        assertTrue(tryFollow { repository.unpair("device") }.isFailure)
        assertEquals(before, implicit.current())
        assertEquals("device", gateway.connection.value.installation)
        gateway.offline = false
        repository.unpair("device")
        assertNull(gateway.connection.value.installation)
        val after = implicit.current()
        assertTrue(after.enabledFollowSources("device").isEmpty())
        assertFalse(after.allowCopySession("device"))
        assertFalse(after.follow.unifiedPush)
        assertEquals(FollowMode.LOCAL, after.follow.mode)
    }

    @Test
    fun failedUnpairOffersLocalRemovalAndAllowsImmediatePairing() = runBlocking {
        shareCopy()
        implicit.updateFollow { it.copy(unifiedPush = true) }
        val vm = FollowViewModel(settings, implicit, favorites, repository, gateway)
        vm.unpairLocal("device")
        vm.awaitPairing()
        assertNull(gateway.forgotten)
        gateway.offline = true
        vm.unpair("device")
        vm.awaitPairing()
        assertTrue(vm.message.value.orEmpty().contains("远端"))
        assertEquals("device", gateway.connection.value.installation)
        assertTrue(implicit.current().allowCopySession("device"))
        assertEquals("device", vm.unconfirmedUnpair.value)
        vm.unpairLocal("device")
        vm.awaitPairing()
        assertEquals("device", gateway.forgotten)
        assertEquals("test-copy-token", gateway.sent.getValue(FollowSource.COPY).token)
        assertNull(vm.message.value)
        assertNull(vm.unconfirmedUnpair.value)
        assertNull(gateway.connection.value.installation)
        val local = implicit.current()
        assertEquals(FollowMode.LOCAL, local.follow.mode)
        assertFalse(local.follow.unifiedPush)
        assertFalse(local.allowCopySession("device"))
        assertTrue(local.enabledFollowSources("device").isEmpty())

        vm.pair(gateway.parseInvite("new"))
        vm.awaitPairing()
        val replacement = repository.configuration.first()
        assertEquals("replacement", replacement.installation)
        assertEquals(FollowMode.SELF_HOSTED, replacement.policy.mode)
        assertTrue(replacement.permissions.isEmpty())
        assertFalse(replacement.copySession)
    }

    @Test
    fun manualPeriodicAndPushSerializeAndChangingFolderCancelsTheGeneration() = runBlocking {
        prepareServer()
        favorites.createFolder("other")
        gateway.hold = true
        val manual = async { repository.check(CheckReason.MANUAL) }
        withTimeout(5_000) { gateway.entered.await() }
        val periodic = async { repository.check(CheckReason.PERIODIC) }
        val push = async { repository.check(CheckReason.PUSH) }
        delay(100)
        assertEquals(1, gateway.calls.get())
        settings.update { it.copy(followUpdatesFolder = "other") }
        withTimeout(5_000) { joinAll(manual, periodic, push) }
        assertTrue(manual.isCancelled)
        assertEquals(1, gateway.calls.get())
        assertTrue(favorites.folderItems("F").none { it.hasNewUpdate })
        assertNull(repository.progress.value)
        gateway.hold = false
        settings.update { it.copy(followUpdatesFolder = "F") }
        assertEquals(FollowSyncState.SYNCED, repository.check(CheckReason.MANUAL)?.state)
        assertEquals(2, gateway.calls.get())
    }

    private suspend fun pairDynamic(mode: FollowMode = FollowMode.SELF_HOSTED) {
        gateway.dynamicEnabled = true
        gateway.serverMode = mode
        repository.pair(gateway.parseInvite("invite"), Uri.parse("content://test/config"))
    }

    @Test fun subscriptionAndPushNotifyOnceInEitherOrderAndManualStaysSilent() = runBlocking {
        prepareServer()
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertEquals(listOf(1), notifications)
        repository.check(CheckReason.PUSH)
        assertEquals(listOf(1), notifications)
        gateway.changes[FollowSource.JM] = mapOf("123" to 1_800_000_001L)
        repository.check(CheckReason.PUSH)
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertEquals(listOf(1, 1), notifications)
        gateway.changes[FollowSource.JM] = mapOf("123" to 1_800_000_002L)
        repository.check(CheckReason.MANUAL)
        repository.check(CheckReason.PUSH)
        assertTrue(favorites.followPage("F", null).all { it.lastRemoteUpdate == 1_800_000_002L })
        assertEquals(listOf(1, 1), notifications)
    }

    @Test fun partiallyFailedSourceRetainsBothIdsAndHealthyBaselineUntilOtherBookRecovers() = runBlocking {
        pairDynamic()
        installExtra()
        favorites.addToFolder("F", Comic("y", "Other", "extra"))
        // A partial failure has no source-level issue. The relay returns only the successful book's mark.
        gateway.dynamicChanges = mapOf("extra" to mapOf("x" to 1_800_000_000L))
        repository.check(CheckReason.SUBSCRIPTIONS)
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertTrue(repository.configuration.first().accepted("extra"))
        val books = favorites.followPage("F", null).associateBy { it.comicId }
        assertEquals(1_800_000_000L, books.getValue("x").lastRemoteUpdate)
        assertNull(books.getValue("y").lastRemoteUpdate)
        assertEquals(listOf(1), notifications)
        gateway.dynamicChanges = mapOf("extra" to mapOf("x" to 1_800_000_000L, "y" to 1_800_000_001L))
        repository.check(CheckReason.PUSH)
        assertEquals(3, gateway.snapshots.size)
        gateway.snapshots.forEach { assertEquals(setOf("x", "y"), it.second.single().ids.toSet()) }
        assertEquals(1_800_000_001L, favorites.followPage("F", null).single { it.comicId == "y" }.lastRemoteUpdate)
        assertEquals(listOf(1, 1), notifications)
        assertEquals(0, localCalls())
    }

    @Test fun pushNotifiesOnceForFreshDynamicLoginAndIgnoresCachedIssue() = runBlocking {
        gateway.registration = true
        pairDynamic(FollowMode.PRIVATE_FCM)
        installExtra()
        runtime.eval("ComicSource.sources.extra.loadData = key => key + '_private'")
        implicit.setFollowCredential("device", "extra", true)
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertTrue(repository.configuration.first().accepted("extra"))
        gateway.issue = "login"
        repository.check(CheckReason.SESSION)
        assertEquals("token_private", gateway.snapshots.first().second.single().token)
        assertEquals(1, sessionAlerts)
        gateway.issue = null
        repository.check(CheckReason.SESSION)
        assertEquals("login", repository.configuration.first().routes.issues["extra"])
        assertEquals(1, sessionAlerts)
    }

    @Test fun cleanupKeepsHealthyMarksEvenWhenResubmissionOmitsThem() = runBlocking {
        pairDynamic()
        installExtra()
        sources.install(localScript("Blocked").replace("extra", "blocked"), "blocked.js")
        registrar.onSourceInstalled("blocked")
        favorites.addToFolder("F", Comic("b", "Blocked", "blocked"))
        gateway.reply = { revision, keys ->
            if ("blocked" in keys) DynamicResult(
                revision, keys, mapOf("extra" to mapOf("x" to 1_800_000_000L)), mapOf("blocked" to "check_failed"),
            ) else DynamicResult(revision, keys, emptyMap(), emptyMap())
        }
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertEquals(2, gateway.snapshots.size)
        assertEquals("extra", gateway.snapshots.last().second.single().script.key)
        assertEquals(setOf("blocked"), repository.configuration.first().localKeys)
        assertEquals(1_800_000_000L, favorites.followPage("F", null).single { it.comicId == "x" }.lastRemoteUpdate)
        assertEquals(listOf(1), notifications)
    }

    @Test fun acceptedPrivateSourceKeepsTimerAndFallsBackOnSilentFailure() = runBlocking {
        pairDynamic(FollowMode.PRIVATE_FCM)
        installExtra()
        favorites.recordCheck(favorites.followPage("F", null).single(), java.time.LocalDate.of(2026, 3, 1))
        repository.check(CheckReason.SUBSCRIPTIONS)
        val accepted = repository.configuration.first()
        assertTrue(accepted.accepted("extra"))
        assertTrue(accepted.localKeys.isEmpty())
        assertTrue(accepted.periodic)
        val work = workManager()
        val watch = observeWork(work)
        try {
            withTimeout(5_000) {
                work.getWorkInfosForUniqueWorkFlow(PERIODIC_WORK).first { jobs -> jobs.any { !it.state.isFinished } }
            }
            runtime.eval("ComicSource.sources.extra.day = 2")
            gateway.issue = "check_failed"
            repository.check(CheckReason.PERIODIC)
            assertEquals(3, gateway.snapshots.size)
            assertTrue(gateway.snapshots.last().second.isEmpty())
            assertEquals(setOf("extra"), repository.configuration.first().localKeys)
            assertEquals(1, localCalls())
            assertEquals("2026-03-02", favorites.folderItems("F").single().lastUpdateTime)
            assertEquals(listOf(1), notifications)
            repository.check(CheckReason.PERIODIC)
            assertEquals(3, gateway.snapshots.size)
            assertEquals(listOf(1), notifications)
        } finally {
            watch.cancelAndJoin()
        }
    }

    @Test fun unsentDynamicGrantsNeverBlockBuiltinSyncOrUnpair() = runBlocking {
        pairDynamic(FollowMode.PRIVATE_FCM)
        installJm()
        registrar.onSourceInstalled("jm")
        installExtra()
        implicit.setFollowCredential("device", "extra", true)
        implicit.setFollowCredential("device", "extra", false)
        implicit.setDynamicFollowSource("device", "extra", false)
        assertNull(implicit.pendingDynamicRevocation("device"))
        implicit.setDynamicFollowSource("device", "extra", true)
        sources.remove("extra")
        registrar.onSourceRemoved("extra")
        assertNull(implicit.pendingDynamicRevocation("device"))
        assertEquals(FollowSyncState.SYNCED, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertEquals(setOf(FollowSource.JM), gateway.sent.keys)
        repository.unpair("device")
        assertNull(gateway.connection.value.installation)
        assertTrue(gateway.snapshots.isEmpty())
    }

    @Test fun clearingLastDynamicGrantPrecedesDeviceUnsubscribeEvenWithEmptyBuiltinRoster() = runBlocking {
        pairDynamic(FollowMode.PRIVATE_FCM)
        installExtra()
        installJm()
        registrar.onSourceInstalled("jm")
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertTrue(implicit.hasDynamicSnapshot("device"))
        favorites.createFolder("empty")
        settings.update { it.copy(followUpdatesFolder = "empty") }
        implicit.setDynamicFollowSource("device", "extra", false)
        gateway.reply = { revision, keys ->
            assertEquals(0, gateway.unsubscribeAttempts)
            assertTrue(keys.isEmpty())
            DynamicResult(revision, keys, emptyMap(), emptyMap())
        }
        assertEquals(FollowSyncState.REMOVED, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertEquals(2, gateway.snapshots.size)
        assertEquals(1, gateway.unsubscribeCount)
        assertNull(implicit.pendingDynamicRevocation("device"))
    }

    @Test fun legacyRelayDiscardsStaleDynamicFlagsWithoutCallingUnsupportedEndpoint() = runBlocking {
        prepareServer()
        implicit.setDynamicFollowSource("device", "extra", true)
        implicit.setDynamicFollowSource("device", "extra", false)
        assertNull(implicit.pendingDynamicRevocation("device"))
        suspend fun staleFlags() {
            implicit.setDynamicFollowSource("device", "extra", true)
            implicit.reserveDynamicRevision("device", true)
            implicit.setDynamicFollowSource("device", "extra", false)
            assertNotNull(implicit.pendingDynamicRevocation("device"))
        }
        staleFlags()
        assertEquals(FollowSyncState.SYNCED, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertEquals(setOf(FollowSource.JM), gateway.sent.keys)
        assertFalse(implicit.hasDynamicSnapshot("device"))
        assertNull(implicit.pendingDynamicRevocation("device"))
        staleFlags()
        repository.unpair("device")
        assertNull(gateway.connection.value.installation)
        assertTrue(gateway.snapshots.isEmpty())
    }

    @Test fun stopOnlySurvivesClearingFolderAndFourFailedWorkerAttempts() = runBlocking {
        verifyStopRetry(switchToLocal = false)
    }

    @Test fun stopOnlySurvivesLocalModeAndFourFailedWorkerAttempts() = runBlocking {
        verifyStopRetry(switchToLocal = true)
    }

    private suspend fun verifyStopRetry(switchToLocal: Boolean) {
        shareCopy()
        val work = workManager()
        val watch = observeWork(work)
        try {
            val before = awaitSubscription()
            gateway.offline = true
            if (switchToLocal) repository.updatePolicy { it.copy(mode = FollowMode.LOCAL) }
            else settings.update { it.copy(followUpdatesFolder = null) }
            awaitSubscription(before)
        } finally {
            watch.cancelAndJoin()
        }
        val stop = requireNotNull(implicit.pendingFollowStop("device"))
        work.cancelUniqueWork(SUBSCRIPTION_WORK).result.get(5, TimeUnit.SECONDS)
        val restarted = FollowUpdatesRepository(
            favorites, settings, ImplicitDataStore(preferences), { sources }, gateway, {}, Dispatchers.IO,
        )
        val scheduler = scope.launch { FollowScheduler(app, restarted, favorites, Dispatchers.IO).observe(work) }
        try {
            val request = awaitSubscription()
            val network = ShadowNetworkCapabilities.newInstance().apply {
                shadowOf(this).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }
            repeat(4) { attempt ->
                assertNull(implicit.pendingFollowRevocation("device"))
                assertNull(implicit.pendingDynamicRevocation("device"))
                val result = FollowCheckWorker.runCheck(restarted, CheckReason.SUBSCRIPTIONS, null, attempt, network)
                assertEquals(WorkResult.retry(), result)
                assertEquals(attempt + 1, gateway.unsubscribeAttempts)
                assertEquals(stop, implicit.pendingFollowStop("device"))
                assertEquals(request.id, pendingSubscriptions().single().id)
                assertEquals("test-copy-token", gateway.sent.getValue(FollowSource.COPY).token)
            }
            gateway.offline = false
            assertEquals(WorkResult.success(), FollowCheckWorker.runCheck(restarted, CheckReason.SUBSCRIPTIONS, null, 4, network))
            assertNull(implicit.pendingFollowStop("device"))
            assertTrue(gateway.sent.isEmpty())
            assertEquals(1, gateway.unsubscribeCount)
        } finally {
            scheduler.cancelAndJoin()
        }
        restarted.unpair("device")
        restarted.pair(gateway.parseInvite("new"), null)
        assertNull(implicit.pendingFollowStop("replacement"))
        assertNull(restarted.check(CheckReason.SUBSCRIPTIONS, stoppedInstallation = "device"))
        assertEquals(2, gateway.unsubscribeCount)
    }

    @Test fun incompleteScriptsKeepDynamicSnapshotWhileBuiltinsStillUpdate() = runBlocking {
        pairDynamic()
        installJm()
        registrar.onSourceInstalled("jm")
        installExtra()
        gateway.changes.clear()
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertEquals(1, gateway.snapshots.size)
        File(app.filesDir, "comic_source/broken.js").writeText("invalid script")
        sources.reload()
        assertFalse(sources.installedScripts.value.isComplete)
        gateway.changes[FollowSource.JM] = mapOf("123" to 1_800_000_000L)
        assertEquals(FollowSyncState.RETRYING, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertEquals(2, gateway.calls.get())
        assertEquals(listOf("123"), gateway.sent.getValue(FollowSource.JM).ids)
        assertEquals(listOf(1), notifications)
        assertEquals(1, gateway.snapshots.size)
        assertTrue(implicit.hasDynamicSnapshot("device"))
        assertEquals(0, gateway.unsubscribeCount)
    }

    @Test fun localOnlyBooksDoNotConsumeTheRemoteLimit() = runBlocking {
        gateway.registration = true
        pairDynamic(FollowMode.PRIVATE_FCM)
        installJm()
        registrar.onSourceInstalled("jm")
        sources.install(localScript("哔卡").replace("extra", "picacg"), "picacg.js")
        registrar.onSourceInstalled("picacg")
        val jm = favorites.folderItems("F").first()
        val local = (1..500).map { jm.copy(sourceKey = "picacg", comicId = it.toString().padStart(24, '0')) }
        favorites.importFolder("mixed", local + jm)
        settings.update { it.copy(followUpdatesFolder = "mixed") }
        assertEquals(FollowSyncState.SYNCED, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertEquals(listOf("123"), gateway.sent.getValue(FollowSource.JM).ids)
        assertTrue(gateway.sent.getValue(FollowSource.PICACG).ids.isEmpty())
        assertEquals(setOf("picacg"), repository.configuration.first().localKeys)
    }

    @Test fun invalidBookChangesRescheduleTheAffectedDynamicSource() = runBlocking {
        gateway.registration = true
        pairDynamic(FollowMode.PRIVATE_FCM)
        installExtra()
        val watch = observeWork(workManager())
        try {
            val valid = awaitSubscription()
            favorites.addToFolder("F", Comic("invalid/id", "Bad", "extra"))
            val invalid = awaitSubscription(valid)
            repository.check(CheckReason.SUBSCRIPTIONS)
            assertTrue(gateway.snapshots.last().second.single().ids.isEmpty())
            assertTrue(favorites.removeFromFolder("F", "invalid/id", "extra"))
            awaitSubscription(invalid)
            repository.check(CheckReason.SUBSCRIPTIONS)
            assertEquals(listOf("x"), gateway.snapshots.last().second.single().ids)
        } finally {
            watch.cancelAndJoin()
        }
    }

    @Test fun trustedAgainResumesAutomaticChecksAfterMetadataProbe() = runBlocking {
        gateway.registration = true
        pairDynamic(FollowMode.PRIVATE_FCM)
        installExtra()
        gateway.issue = "source_untrusted"
        repository.check(CheckReason.SUBSCRIPTIONS)
        gateway.issue = null
        repository.check(CheckReason.PERIODIC)
        assertTrue(gateway.snapshots[1].second.single().ids.isEmpty())
        repository.check(CheckReason.PERIODIC)
        assertEquals(listOf("x"), gateway.snapshots.last().second.single().ids)
        assertTrue(repository.configuration.first().accepted("extra"))
    }

    @Test fun independentRosterLimitsPreserveTheOtherChannelInBothDirections() = runBlocking {
        pairDynamic()
        installJm()
        registrar.onSourceInstalled("jm")
        installExtra()
        val book = favorites.folderItems("F").first()
        fun books(key: String, count: Int) = (1..count).map { book.copy(sourceKey = key, comicId = it.toString()) }
        favorites.importFolder("dynamicFull", books("extra", 501) + books("jm", 123))
        favorites.importFolder("builtinsFull", books("jm", 501) + books("extra", 1))
        settings.update { it.copy(followUpdatesFolder = "dynamicFull") }
        assertEquals(FollowSyncState.UNAVAILABLE, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertEquals(123, gateway.sent.getValue(FollowSource.JM).ids.size)
        assertEquals(listOf(1), notifications)
        assertTrue(gateway.snapshots.isEmpty())
        settings.update { it.copy(followUpdatesFolder = "builtinsFull") }
        gateway.dynamicChanges = mapOf("extra" to mapOf("1" to 1_800_000_000L))
        assertEquals(FollowSyncState.UNAVAILABLE, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertEquals(1, gateway.calls.get())
        assertEquals(listOf("1"), gateway.snapshots.single().second.single().ids)
        assertEquals(listOf(1, 1), notifications)
        assertEquals(0, gateway.unsubscribeCount)
    }

    @Test fun coldAndIncompleteSnapshotsCannotReplaceOrRevokeRemoteBooks() = runBlocking {
        pairDynamic()
        implicit.setDynamicFollowSource("device", "extra", true)
        implicit.reserveDynamicRevision("device", true)
        assertFalse(sources.installedScripts.value.isComplete)
        assertEquals(FollowSyncState.RETRYING, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertTrue(gateway.snapshots.isEmpty())
        assertEquals(0, gateway.unsubscribeCount)
        val broken = File(app.filesDir, "comic_source/broken.js")
        broken.parentFile!!.mkdirs()
        broken.writeText("invalid script")
        sources.reload()
        assertFalse(sources.installedScripts.value.isComplete)
        workManager()
        installExtra()
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertTrue(gateway.snapshots.isEmpty())
        assertTrue(sources.remove("extra"))
        registrar.onSourceRemoved("extra")
        val pending = requireNotNull(implicit.pendingDynamicRevocation("device"))
        assertEquals(FollowSyncState.RETRYING, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertEquals(pending, implicit.pendingDynamicRevocation("device"))
        assertTrue(gateway.snapshots.isEmpty())
        assertEquals(0, gateway.unsubscribeCount)
        assertTrue(broken.delete())
        sources.reload()
        assertTrue(sources.installedScripts.value.isComplete)
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertTrue(gateway.snapshots.single().second.isEmpty())
        assertNull(implicit.pendingDynamicRevocation("device"))
    }

    @Test fun lastRemovalRetriesOfflineAcrossModesWithoutTouchingBooksOrHistory() = runBlocking {
        pairDynamic()
        installExtra()
        val history = HistoryRepository(db.historyDao())
        val visit = HistoryRecord("x", "Extra", "", 1234L, "extra", page = 12)
        history.recordVisit(visit)
        repository.check(CheckReason.SUBSCRIPTIONS)
        val first = gateway.snapshots.single().first
        implicit.setFollowCredential("device", "extra", true)
        implicit.setLocalFollowSourceEnabled("extra", false)
        repository.updatePolicy { it.copy(mode = FollowMode.LOCAL) }
        sources.remove("extra")
        registrar.onSourceRemoved("extra")
        assertTrue(implicit.disabledLocalFollowSources.first().isEmpty())
        assertTrue(implicit.current().followCredentials.isEmpty())
        assertTrue(implicit.current().dynamicFollowSources.isEmpty())
        val pending = requireNotNull(implicit.pendingDynamicRevocation("device"))
        gateway.offline = true
        assertEquals(FollowSyncState.RETRYING, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertEquals(pending, implicit.pendingDynamicRevocation("device"))
        gateway.offline = false
        assertEquals(FollowSyncState.REMOVED, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertTrue(gateway.snapshots.last().first > first)
        assertTrue(gateway.snapshots.last().second.isEmpty())
        assertNull(implicit.pendingDynamicRevocation("device"))
        assertEquals("x", favorites.folderItems("F").single().comicId)
        assertEquals(visit, history.find("x", "extra"))
        repository.unpair("device")
        repository.pair(gateway.parseInvite("new"), null)
        assertNull(repository.check(CheckReason.SUBSCRIPTIONS))
        assertNull(implicit.pendingDynamicRevocation("replacement"))
        assertTrue(repository.configuration.first().dynamic.isEmpty())
    }

    @Test fun sameNameAndSameVersionEditsRefreshDigestWithExplicitConsentOnly() = runBlocking {
        pairDynamic()
        val script = localScript().replace("day = 1", """
            day = 1
            loadData(key) { return key + "_private" }
        """.trimIndent())
        val first = sources.install(script, "extra.js")
        registrar.onSourceInstalled("extra")
        favorites.addToFolder("F", Comic("x", "Extra", "extra"))
        repository.check(CheckReason.MANUAL)
        val initial = gateway.snapshots.single().second.single()
        assertNull(initial.token)
        assertNull(initial.cookie)
        assertEquals(0, localCalls())
        implicit.setFollowCredential("device", "extra", true)
        val watch = observeWork(workManager())
        try {
            val before = awaitSubscription()
            val edited = sources.replace(first, script.replace("day = 1", "day = 2"))
            awaitSubscription(before)
            repository.check(CheckReason.SUBSCRIPTIONS)
            val next = gateway.snapshots.last().second.single()
            assertNotEquals(initial.script.scriptDigest, next.script.scriptDigest)
            assertEquals(edited.scriptDigest, next.script.scriptDigest)
            assertEquals("token_private", next.token)
            assertEquals("cookie_private", next.cookie)
            assertFalse(next.toString().contains("_private"))
            sources.replace(edited, script.replace("1.0.0", "1.0.1"))
            repository.check(CheckReason.SUBSCRIPTIONS)
            assertEquals("1.0.1", gateway.snapshots.last().second.single().script.version)
            assertEquals(setOf("extra"), implicit.current().followCredentials["device"])
            assertEquals(1, gateway.discoveries)
        } finally {
            watch.cancelAndJoin()
        }
    }

    @Test fun fcmRefreshesStaleCapabilitiesAndRegistersWithoutSecrets() = verifyEmptyRegistration(FollowMode.PRIVATE_FCM)
    @Test fun fossRefreshesStaleCapabilitiesAndRegistersWithoutSecrets() = verifyEmptyRegistration(FollowMode.SELF_HOSTED)

    private fun verifyEmptyRegistration(mode: FollowMode) = runBlocking {
        gateway.serverMode = mode
        repository.pair(gateway.parseInvite("invite"), Uri.parse("content://test/config"))
        gateway.dynamicEnabled = true
        gateway.registration = true
        installCopy()
        registrar.onSourceInstalled("copy_manga")
        sources.install(localScript().replace("day = 1", "loadData(key) { return key + '_private' }"), "extra.js")
        registrar.onSourceInstalled("extra")
        implicit.setFollowCredential("device", "extra", true)
        implicit.setPrivateFollowCopySession("device", true)
        assertEquals(1, gateway.discoveries)
        gateway.failedSources = setOf(FollowSource.COPY)
        assertEquals(FollowSyncState.RETRYING, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        val empty = gateway.snapshots.single().second.single()
        assertTrue(empty.ids.isEmpty())
        assertNull(empty.token)
        assertNull(empty.cookie)
        assertTrue(repository.configuration.first().accepted("extra"))
        assertEquals("", gateway.sent.getValue(FollowSource.COPY).token)
        assertTrue(gateway.sent.getValue(FollowSource.COPY).ids.isEmpty())
        gateway.failedSources = emptySet()
        val registered = repository.check(CheckReason.SUBSCRIPTIONS)
        assertEquals("已注册，等待收藏", registered?.sources?.get(FollowSource.COPY))
        favorites.addToFolder("F", Comic("x", "Extra", "extra"))
        favorites.addToFolder("F", Comic("chapter", "Copy", "copy_manga"))
        assertEquals(FollowSyncState.SYNCED, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertEquals(listOf("chapter"), gateway.sent.getValue(FollowSource.COPY).ids)
        assertEquals("test-copy-token", gateway.sent.getValue(FollowSource.COPY).token)
        val active = gateway.snapshots.last().second.single()
        assertEquals(listOf("x"), active.ids)
        assertEquals("token_private", active.token)
        assertEquals("cookie_private", active.cookie)
        assertTrue(repository.configuration.first().accepted("extra"))
        implicit.setFollowCredential("device", "extra", false)
        implicit.setPrivateFollowCopySession("device", false)
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertNull(gateway.snapshots.last().second.single().token)
        assertEquals("", gateway.sent.getValue(FollowSource.COPY).token)
        assertFalse(repository.cleanupPending(repository.remoteConfiguration.first()))
    }

    @Test fun fcmFolderlessInstallSurvivesRestartAndStopsOnFolderDeletion() = verifyFolderlessInstall(FollowMode.PRIVATE_FCM)
    @Test fun fossFolderlessInstallSurvivesRestartAndStopsOnFolderDeletion() = verifyFolderlessInstall(FollowMode.SELF_HOSTED)

    private fun verifyFolderlessInstall(mode: FollowMode) = runBlocking {
        settings.update { it.copy(followUpdatesFolder = null) }
        gateway.registration = true
        pairDynamic(mode)
        installJm()
        val watch = observeWork(workManager())
        try {
            registrar.onSourceInstalled("jm")
            val request = awaitSubscription()
            val restarted = FollowUpdatesRepository(
                favorites, settings, implicit, { sources }, gateway, {}, Dispatchers.IO,
            )
            assertFalse(restarted.configuration.first().periodic)
            gateway.offline = true
            assertEquals(FollowSyncState.RETRYING, restarted.check(CheckReason.SUBSCRIPTIONS)?.state)
            gateway.offline = false
            assertEquals(FollowSyncState.SYNCED, restarted.check(CheckReason.SUBSCRIPTIONS)?.state)
            assertTrue(gateway.sent.getValue(FollowSource.JM).ids.isEmpty())
            settings.update { it.copy(followUpdatesFolder = "F") }
            val active = awaitSubscription(request)
            restarted.check(CheckReason.SUBSCRIPTIONS)
            assertEquals(listOf("123"), gateway.sent.getValue(FollowSource.JM).ids)
            favorites.deleteFolder("F")
            awaitSubscription(active)
            assertEquals(FollowSyncState.REMOVED, restarted.check(CheckReason.SUBSCRIPTIONS)?.state)
            assertNull(restarted.check(CheckReason.SUBSCRIPTIONS))
            assertEquals(1, gateway.unsubscribeCount)
            installCopy()
            registrar.onSourceInstalled("copy_manga")
            restarted.check(CheckReason.SUBSCRIPTIONS)
            assertEquals(setOf(FollowSource.COPY), gateway.sent.keys)
            assertTrue(gateway.sent.getValue(FollowSource.COPY).ids.isEmpty())
        } finally {
            watch.cancelAndJoin()
        }
    }

    @Test fun fcmUntrustedRegistrationSurvivesUntilRemoval() = verifyPendingRegistration(FollowMode.PRIVATE_FCM)
    @Test fun fossUntrustedRegistrationSurvivesUntilRemoval() = verifyPendingRegistration(FollowMode.SELF_HOSTED)

    private fun verifyPendingRegistration(mode: FollowMode) = runBlocking {
        gateway.registration = true
        pairDynamic(mode)
        installExtra()
        implicit.setFollowCredential("device", "extra", true)
        gateway.issue = "source_untrusted"
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertTrue(implicit.hasDynamicSnapshot("device"))
        repository.check(CheckReason.PERIODIC)
        val retained = gateway.snapshots.last().second.single()
        assertTrue(retained.ids.isEmpty())
        assertNull(retained.token)
        assertNull(retained.cookie)
        assertEquals(1, localCalls())
        assertEquals("source_untrusted", repository.configuration.first().routes.issues["extra"])
        assertTrue(implicit.hasDynamicSnapshot("device"))
        sources.remove("extra")
        registrar.onSourceRemoved("extra")
        assertNotNull(implicit.pendingDynamicRevocation("device"))
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertTrue(gateway.snapshots.last().second.isEmpty())
        assertFalse(implicit.hasDynamicSnapshot("device"))
        assertNull(implicit.pendingDynamicRevocation("device"))
    }

    @Test fun registrationNeverLeaksUnapprovedPicaIdsAndRespectsOptOutOnUpdate() = runBlocking {
        gateway.registration = true
        pairDynamic(FollowMode.PRIVATE_FCM)
        sources.install(localScript().replace("extra", "picacg"), "picacg.js")
        registrar.onSourceInstalled("picacg")
        val id = "1234567890abcdef12345678"
        favorites.addToFolder("F", Comic(id, "Pica", "picacg"))
        gateway.changes[FollowSource.PICACG] = mapOf(id to 1_800_000_000L)
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertTrue(gateway.sent.getValue(FollowSource.PICACG).ids.isEmpty())
        assertEquals("", gateway.sent.getValue(FollowSource.PICACG).token)
        assertFalse(favorites.folderItems("F").single().hasNewUpdate)
        assertEquals(setOf("picacg"), repository.configuration.first().localKeys)
        repository.withPair("device") {
            implicit.setFollowSource("device", FollowSource.PICACG, false)
        }
        registrar.onSourceAuthenticated("picacg")
        registrar.onSourceInstalled("picacg", isFreshInstall = false)
        assertTrue(repository.remoteConfiguration.first().permissions.isEmpty())
    }

    @Test fun dynamicOnlyFcmSkipsEmptyBuiltInsUnlessRevokingTheLastGrant() = runBlocking {
        gateway.registration = true
        pairDynamic(FollowMode.PRIVATE_FCM)
        installExtra()
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertEquals(listOf("x"), gateway.snapshots.single().second.single().ids)
        assertEquals(0, gateway.calls.get())
        installJm()
        registrar.onSourceInstalled("jm")
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertEquals(setOf(FollowSource.JM), gateway.sent.keys)
        assertTrue(sources.remove("jm"))
        registrar.onSourceRemoved("jm")
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertTrue(gateway.sent.isEmpty())
        assertEquals(2, gateway.calls.get())
        assertFalse(repository.cleanupPending(repository.remoteConfiguration.first()))
        assertEquals(listOf("x"), gateway.snapshots.last().second.single().ids)
    }

    @Test fun fcmRemovingEmptySourcesRetriesAndPreservesOtherBooks() = verifyRemoval(FollowMode.PRIVATE_FCM)
    @Test fun fossRemovingEmptySourcesRetriesAndPreservesOtherBooks() = verifyRemoval(FollowMode.SELF_HOSTED)

    private fun verifyRemoval(mode: FollowMode) = runBlocking {
        gateway.registration = true
        pairDynamic(mode)
        installJm()
        registrar.onSourceInstalled("jm")
        installCopy()
        registrar.onSourceInstalled("copy_manga")
        installExtra()
        // A script already on disk without an install event or grant must never be uploaded.
        sources.install(localScript().replace("extra", "ungranted"), "ungranted.js")
        val key = "Reader_237"
        sources.install(localScript("另一个源").replace("extra", key), "reader.js")
        registrar.onSourceInstalled(key)
        repository.check(CheckReason.SUBSCRIPTIONS)
        val before = gateway.snapshots.single().second.associateBy { it.script.key }
        assertEquals(setOf("extra", key), before.keys)
        assertTrue(before.getValue(key).ids.isEmpty())
        assertEquals(setOf(FollowSource.JM, FollowSource.COPY), gateway.sent.keys)
        for (removed in listOf(key, "copy_manga")) {
            assertTrue(sources.remove(removed))
            registrar.onSourceRemoved(removed)
        }
        gateway.offline = true
        assertEquals(FollowSyncState.RETRYING, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        gateway.offline = false
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertEquals(listOf(before.getValue("extra")), gateway.snapshots.last().second)
        assertEquals(setOf(FollowSource.JM), gateway.sent.keys)
        assertEquals(listOf("123"), gateway.sent.getValue(FollowSource.JM).ids)
        assertEquals(0, gateway.unsubscribeCount)
        assertFalse(repository.cleanupPending(repository.remoteConfiguration.first()))
    }

    @Test fun failedAndInvalidBooksKeepOnlyMetadataAndNeverOverrideLocalFallback() = runBlocking {
        gateway.registration = true
        pairDynamic(FollowMode.PRIVATE_FCM)
        installExtra()
        gateway.issue = "check_failed"
        repository.check(CheckReason.MANUAL)
        assertEquals(2, gateway.snapshots.size)
        assertTrue(gateway.snapshots.last().second.single().ids.isEmpty())
        gateway.issue = null
        repository.check(CheckReason.PERIODIC)
        assertTrue(gateway.snapshots.last().second.single().ids.isEmpty())
        assertEquals("check_failed", repository.configuration.first().routes.issues["extra"])
        assertEquals(2, localCalls())
        favorites.addToFolder("F", Comic("invalid/id", "Bad", "extra"))
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertTrue(gateway.snapshots.last().second.single().ids.isEmpty())
        val config = repository.configuration.first()
        assertEquals("unsupported", config.routes.issues["extra"])
        assertFalse(config.accepted("extra"))
        assertTrue("extra" in config.localKeys)
    }

    @Test fun fcmLastFolderlessScriptIsRemovedBeforeUnsubscribe() = verifyLastEmptyRemoval(FollowMode.PRIVATE_FCM)
    @Test fun fossLastFolderlessScriptIsRemovedBeforeUnsubscribe() = verifyLastEmptyRemoval(FollowMode.SELF_HOSTED)

    private fun verifyLastEmptyRemoval(mode: FollowMode) = runBlocking {
        settings.update { it.copy(followUpdatesFolder = null) }
        gateway.registration = true
        pairDynamic(mode)
        sources.install(localScript(), "extra.js")
        registrar.onSourceInstalled("extra")
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertTrue(gateway.snapshots.single().second.single().ids.isEmpty())
        assertTrue(sources.remove("extra"))
        registrar.onSourceRemoved("extra")
        repository.trackSubscription(repository.remoteConfiguration.first())
        gateway.reply = { revision, keys ->
            assertEquals(0, gateway.unsubscribeAttempts)
            assertTrue(keys.isEmpty())
            DynamicResult(revision, keys, emptyMap(), emptyMap())
        }
        assertEquals(FollowSyncState.REMOVED, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertTrue(gateway.snapshots.last().second.isEmpty())
        assertEquals(1, gateway.unsubscribeCount)
        assertFalse(implicit.hasDynamicSnapshot("device"))
        assertNull(repository.check(CheckReason.SUBSCRIPTIONS))
    }

    @Test fun fossDynamicOnlyInstallDetectsRelayUpgradeAndKeepsUnifiedPushInSync() = runBlocking {
        pairDynamic()
        gateway.registration = true
        sources.install(localScript(), "extra.js")
        registrar.onSourceInstalled("extra")
        for (enabled in listOf(true, false)) {
            repository.updatePolicy { it.copy(unifiedPush = enabled) }
            assertEquals(FollowSyncState.SYNCED, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
            assertEquals(enabled, gateway.useEndpoint)
            val entry = gateway.snapshots.last().second.single()
            assertEquals("extra", entry.script.key)
            assertTrue(entry.ids.isEmpty())
        }
        assertEquals(2, gateway.discoveries)
    }

    @Test fun neitherModeSendsEmptyRegistrationsToLegacyRelays() = runBlocking {
        for (mode in listOf(FollowMode.SELF_HOSTED, FollowMode.PRIVATE_FCM)) {
            pairDynamic(mode)
            if (sources.find("extra") == null) {
                sources.install(localScript(), "extra.js")
                installCopy()
            }
            registrar.onSourceInstalled("extra")
            registrar.onSourceInstalled("copy_manga")
            repository.check(CheckReason.SUBSCRIPTIONS)
            assertTrue(gateway.sent.isEmpty())
            assertTrue(gateway.snapshots.isEmpty())
            repository.unpair("device")
        }
    }

    @Test fun privateFcmShowsOnlySourceNamesAndOptOutStillStopsBothChannels() = runBlocking {
        gateway.registration = true
        pairDynamic(FollowMode.PRIVATE_FCM)
        installExtra()
        gateway.issue = "source_untrusted"
        repository.check(CheckReason.MANUAL)
        assertEquals(1, localCalls())
        assertTrue(repository.configuration.first().periodic)
        installCopy()
        registrar.onSourceInstalled("copy_manga")
        sources.install(localScript("哔卡").replace("extra", "picacg"), "picacg.js")
        registrar.onSourceInstalled("picacg")
        implicit.setFollowCredential("device", "picacg", true)
        val vm = FollowViewModel(settings, implicit, favorites, repository, gateway)
        ShadowChoreographer.setPaused(true)
        try {
            Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                host.get().setContent { FollowOptions(vm, vm.config.collectAsState().value) {} }
                val names = listOf("哔卡", "Demo", "独立源")
                awaitUi { names.all { label(it) != null } }
                for (name in names) assertEquals(ToggleableState.On, button(name)[SemanticsProperties.ToggleableState])
                val labels = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                assertFalse(labels.any { "令牌" in it.text || "Cookie" in it.text || "凭据" in it.text })
                assertEquals(setOf("picacg"), implicit.current().followCredentials["device"])
                assertFalse(implicit.current().allowCopySession("device"))
                button("独立源")[SemanticsActions.OnClick].action!!.invoke()
                awaitUi { label("独立源")?.getOrNull(SemanticsProperties.ToggleableState) == ToggleableState.Off }
                assertFalse(repository.configuration.first().periodic)
                repository.check(CheckReason.MANUAL)
                assertEquals(1, localCalls())
            }
        } finally {
            vm.viewModelScope.cancel()
            frames()
        }
    }

    @Test fun acceptedButBlockedScriptIsWithdrawnBeforeLocalFallback() = runBlocking {
        pairDynamic(FollowMode.PRIVATE_FCM)
        installExtra()
        gateway.issue = "check_failed"
        repository.check(CheckReason.MANUAL)
        assertEquals(2, gateway.snapshots.size)
        assertTrue(gateway.snapshots.last().second.isEmpty())
        assertTrue(repository.configuration.first().periodic)
        assertEquals(1, localCalls())
        repository.check(CheckReason.PERIODIC)
        assertEquals(2, localCalls())
        gateway.issue = null
        repository.check(CheckReason.PUSH)
        assertEquals(2, gateway.snapshots.size)
        assertTrue(repository.configuration.first().periodic)
        repository.check(CheckReason.MANUAL)
        assertTrue(repository.configuration.first().periodic)
        assertTrue(repository.configuration.first().localKeys.isEmpty())
        assertEquals(2, localCalls())
    }

    @Test fun mixedDynamicAndBuiltinPushNotifiesOnceAfterRoomCasAndNeverChecksAcceptedLocally() = runBlocking {
        pairDynamic()
        installJm()
        registrar.onSourceInstalled("jm")
        installExtra()
        gateway.dynamicChanges = mapOf("extra" to mapOf("x" to 1_800_000_000L))
        repository.check(CheckReason.PUSH)
        repository.check(CheckReason.PUSH)
        repository.check(CheckReason.PERIODIC)
        assertEquals(listOf(2), notifications)
        assertEquals(0, localCalls())
        assertEquals(listOf("123"), gateway.sent.getValue(FollowSource.JM).ids)
        assertEquals(listOf("x"), gateway.snapshots.last().second.single().ids)
        assertTrue(favorites.folderItems("F").all { it.hasNewUpdate })
        assertEquals(1, gateway.discoveries)
    }

    @Test fun legacyRelayNeverReceivesDynamicEntriesAndPicaRequiresSeparateConsent() = runBlocking {
        repository.pair(gateway.parseInvite("invite"), null)
        installExtra()
        sources.install("""
            class Pica extends ComicSource {
                name = "Pica"
                key = "picacg"
                version = "1.0.0"
                reads = 0
                get isLogged() { return true }
                loadData() { this.reads++; return "x".repeat(16) }
            }
        """.trimIndent(), "picacg.js")
        favorites.addToFolder("F", Comic("1234567890abcdef12345678", "Pica", "picacg"))
        registrar.onSourceInstalled("picacg")
        repository.check(CheckReason.MANUAL)
        assertEquals(setOf("picacg", "extra"), repository.configuration.first().localKeys)
        assertEquals(0, (runtime.eval("ComicSource.sources.picacg.reads") as Number).toInt())
        assertEquals(1, localCalls())
        assertTrue(gateway.snapshots.isEmpty())
        assertTrue(gateway.sent.isEmpty())
        implicit.setFollowCredential("device", "picacg", true)
        repository.check(CheckReason.MANUAL)
        assertEquals("x".repeat(16), gateway.sent.getValue(FollowSource.PICACG).token)
        implicit.setFollowCredential("device", "picacg", false)
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertTrue(gateway.sent.isEmpty())
        assertNull(implicit.pendingFollowRevocation("device"))
    }

    @Test fun upgradingLegacyPicaQueuesAndConfirmsRemovalWithoutLosingIdGrant() = runBlocking {
        preferences.edit {
            it[stringPreferencesKey("privateFollowSources")] = """{"device":"picacg"}"""
            it[stringPreferencesKey("followMode")] = "SELF_HOSTED"
        }
        gateway.connection.value = FollowConnection("device")
        assertEquals(setOf(FollowSource.PICACG), repository.remoteConfiguration.first().permissions)
        assertNotNull(implicit.pendingFollowRevocation("device"))
        gateway.offline = true
        assertEquals(FollowSyncState.RETRYING, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertNotNull(implicit.pendingFollowRevocation("device"))
        gateway.offline = false
        repository.check(CheckReason.SUBSCRIPTIONS)
        assertEquals(1, gateway.unsubscribeCount)
        assertNull(implicit.pendingFollowRevocation("device"))
        assertEquals(setOf("picacg"), implicit.current().enabledFollowSources("device"))
        assertTrue(implicit.current().followCredentials.isEmpty())
    }

    @Test fun staleReceiptCannotClearRevocationOrCrossToNewPairing() = runBlocking {
        pairDynamic()
        installExtra()
        repository.check(CheckReason.SUBSCRIPTIONS)
        implicit.setDynamicFollowSource("device", "extra", false)
        val pending = requireNotNull(implicit.pendingDynamicRevocation("device"))
        gateway.staleReceipt = true
        assertEquals(FollowSyncState.RETRYING, repository.check(CheckReason.SUBSCRIPTIONS)?.state)
        assertEquals(pending, implicit.pendingDynamicRevocation("device"))
        val old = repository.remoteConfiguration.first()
        val attempts = gateway.snapshots.size
        repository.unpairLocal("device")
        repository.pair(gateway.parseInvite("new"), null)
        // The generation watcher may cancel the job before the locked stale-input check returns null.
        val stale = async { repository.check(CheckReason.SUBSCRIPTIONS, old, "device") }
        stale.join()
        if (!stale.isCancelled) assertNull(stale.await())
        assertEquals(0, gateway.unsubscribeCount)
        assertEquals(attempts, gateway.snapshots.size)
        assertEquals(2, gateway.discoveries)
        assertTrue(repository.configuration.first().dynamic.isEmpty())
    }

    @Test fun absentBuiltinFallsBackAndNotifiesNormalizedAliasesOnce() = runBlocking {
        gateway.omitted = setOf("jm")
        pairDynamic(FollowMode.PRIVATE_FCM)
        sources.install(localScript("别名").replace("extra", "jm"), "jm.js")
        registrar.onSourceInstalled("jm")
        for (id in listOf("JM123", "123")) favorites.addToFolder("F", Comic(id, "Alias", "jm"))
        repository.check(CheckReason.MANUAL)
        assertEquals(setOf("jm"), repository.configuration.first().localKeys)
        runtime.eval("ComicSource.sources.jm.day = 2")
        repository.check(CheckReason.PERIODIC)
        assertEquals(listOf(1), notifications)
        assertTrue(gateway.sent.isEmpty())
        assertTrue(favorites.folderItems("F").all { it.hasNewUpdate })
        implicit.setFollowSource("device", FollowSource.JM, false)
        assertTrue(repository.configuration.first().localKeys.isEmpty())
    }

    private class TestGateway : FollowPushGateway {
        override var serverMode = FollowMode.SELF_HOSTED
        override val connection = MutableStateFlow(FollowConnection())
        override val scanner = object : ActivityResultContract<Unit, String?>() {
            override fun createIntent(context: Context, input: Unit) = Intent("scan")
            override fun parseResult(resultCode: Int, intent: Intent?) = intent?.getStringExtra("invite")
        }
        var registration = false
        var dynamicEnabled = false
        var discoveries = 0
        var staleReceipt = false
        var omitted = emptySet<String>()
        var issue: String? = null
        var reply: ((Long, Set<String>) -> DynamicResult)? = null
        var dynamicChanges = emptyMap<String, Map<String, Long>>()
        val snapshots = mutableListOf<Pair<Long, List<DynamicEntry>>>()

        override suspend fun capabilities(installation: String): FollowCapabilities {
            check(connection.value.installation == installation)
            discoveries++
            val legacy = super.capabilities(installation)
            return FollowCapabilities(legacy.builtIns - omitted, dynamicEnabled, registration)
        }

        override suspend fun syncDynamic(installation: String, revision: Long, entries: List<DynamicEntry>): DynamicResult {
            check(connection.value.installation == installation && dynamicEnabled)
            snapshots += revision to entries
            if (offline) throw IOException("offline")
            val keys = entries.map { it.script.key }.toSet()
            reply?.let { return it(revision, keys) }
            val accepted = if (issue == "source_untrusted") emptySet() else keys
            return DynamicResult(if (staleReceipt) revision - 1 else revision, accepted, dynamicChanges.filterKeys { it in accepted },
                issue?.let { reason -> keys.associateWith { reason } }.orEmpty())
        }

        var pairedDocument: Uri? = null
        val calls = AtomicInteger()
        val testCalls = AtomicInteger()
        var onTest: suspend () -> FollowTestResult = { FollowTestResult.UNAVAILABLE }
        val entered = CompletableDeferred<Unit>()
        var sent: Map<FollowSource, FollowSubscription> = emptyMap()
        var failedSources = emptySet<FollowSource>()
        var expiredSources = emptySet<FollowSource>()
        val changes = mutableMapOf(FollowSource.JM to mapOf("123" to 1_800_000_000L))
        var useEndpoint = false
        var hold = false
        var unsubscribeAttempts = 0
        var unsubscribeCount = 0
        var offline = false
        var forgotten: String? = null

        override fun parseInvite(raw: String) = FollowPairing("https://test.invalid") {
            check(connection.value.installation == null)
            pairedDocument = it
            val id = if (raw == "new") "replacement" else "device"
            connection.value = FollowConnection(id)
            id
        }

        override suspend fun sendTest(installation: String): FollowTestResult {
            check(installation == connection.value.installation)
            testCalls.incrementAndGet()
            return onTest()
        }

        override suspend fun sync(
            installation: String,
            sources: Map<FollowSource, FollowSubscription>,
            unifiedPush: Boolean,
        ): FollowSyncResult {
            entered.complete(Unit)
            calls.incrementAndGet()
            useEndpoint = unifiedPush
            if (hold) awaitCancellation()
            if (offline) throw IOException("relay offline")
            sent = sources
            return FollowSyncResult(changes, failedSources, expiredSources)
        }

        override suspend fun forgetLocal(installation: String) {
            check(connection.value.installation == installation)
            forgotten = installation
            connection.value = FollowConnection()
        }

        override suspend fun unsubscribe(installation: String, forget: Boolean) {
            unsubscribeAttempts++
            if (offline) throw IOException("relay offline")
            unsubscribeCount++
            sent = emptyMap()
            if (forget) connection.value = FollowConnection()
        }
    }
}
