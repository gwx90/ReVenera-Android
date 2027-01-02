package com.github.gwx90.revenera.feature.follow

import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.model.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.robolectric.annotation.GraphicsMode

@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class FollowDynamicSyncTest : FollowUpdatesFixture() {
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
}
