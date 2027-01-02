package com.github.gwx90.revenera.feature.follow

import android.net.NetworkCapabilities
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.work.NetworkType
import androidx.work.WorkInfo
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.model.*
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.annotation.GraphicsMode

@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class FollowUpdatesTest : FollowUpdatesFixture() {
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
}
