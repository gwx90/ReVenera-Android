package com.github.gwx90.revenera.feature.follow

import androidx.lifecycle.viewModelScope
import com.github.gwx90.revenera.core.model.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.GraphicsMode

@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class FollowRevocationTest : FollowUpdatesFixture() {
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
}
