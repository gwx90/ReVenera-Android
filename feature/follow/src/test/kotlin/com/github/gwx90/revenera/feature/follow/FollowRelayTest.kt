package com.github.gwx90.revenera.feature.follow

import android.net.NetworkCapabilities
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.work.ListenableWorker.Result as WorkResult
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.model.*
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.annotation.GraphicsMode

@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class FollowRelayTest : FollowUpdatesFixture() {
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
}
