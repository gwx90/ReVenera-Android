package com.github.gwx90.revenera.feature.follow

import android.net.Uri
import com.github.gwx90.revenera.core.model.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.GraphicsMode

@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class FollowSubscriptionTest : FollowUpdatesFixture() {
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
}
