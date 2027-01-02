package com.github.gwx90.revenera.feature.follow

import android.net.Uri
import com.github.gwx90.revenera.core.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.GraphicsMode

@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class FollowRegistrationTest : FollowUpdatesFixture() {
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
}
