package com.github.gwx90.revenera.core.network.push

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.IOException
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PushStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val file = File(context.noBackupFilesDir, "revenera_push.json")
    private val store = PushStore(context)
    private val relay = PushRelay("https://127.0.0.1:443", "cd".repeat(32), "ab".repeat(32), "a".repeat(22), null)

    private fun signed(index: Int, kind: String = "follow_v1", count: String = "3"): Map<String, String> {
        val id = index.toString(16).padStart(32, '0')
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(ByteArray(32) { 0xab.toByte() }, "HmacSHA256"))
        val signature = mac.doFinal(listOf(kind, id, count).joinToString("\n").encodeToByteArray()).toHexString()
        return mapOf("kind" to kind, "eventId" to id, "count" to count, "signature" to signature)
    }

    private suspend fun paired(): PushState {
        val initial = store.snapshot()
        assertNull(initial.relay)
        assertTrue(store.replace(initial, relay))
        return store.snapshot()
    }

    @Test fun verifiesBeforeRecordingAndRejectsMalformedEvents() = runBlocking {
        val state = paired()
        val valid = signed(1)
        // Independent Python hmac.digest vector, 32 bytes of 0xab, event 1.
        assertEquals("bef35562a1b3084fec56b2e554c385fa9e7683cb2c54154dea6c4793e8770276", valid["signature"])
        val before = file.readBytes()
        for (bad in listOf(
            valid + ("signature" to "0".repeat(64)), valid + ("count" to "1"), valid - "signature",
            valid + ("eventId" to "x"), signed(1, "other"), signed(1, "session_v1"),
            signed(1, count = "501"), signed(1, count = "03"), signed(1, count = "-1"),
        )) assertNull(store.accept(state, bad))
        assertTrue(before.contentEquals(file.readBytes()))
        val event = requireNotNull(store.accept(state, valid))
        assertEquals("follow_v1", event.kind)
        assertEquals(3, event.count)
        assertNull(store.accept(state, valid))
        assertEquals("session_v1", store.accept(state, signed(2, "session_v1", "0"))?.kind)
    }

    @Test fun concurrentRetransmissionsUseOneDurableSlot() = runBlocking {
        val state = paired()
        val signed = signed(7)
        val results = List(12) { async(Dispatchers.IO) { store.accept(state, signed) } }.awaitAll()
        assertEquals(1, results.count { it != null })
        val restored = PushStore(context)
        val next = restored.snapshot()
        assertEquals(listOf(signed["eventId"]), next.events)
        assertNull(restored.accept(next, signed))
    }

    @Test fun remembersTheMostRecent64EventsAcrossRestarts() = runBlocking {
        val state = paired()
        for (i in 1..65) assertNotNull(store.accept(state, signed(i)))
        val restored = PushStore(context)
        val next = restored.snapshot()
        assertEquals(64, next.events.size)
        assertNull(restored.accept(next, signed(2)))
        assertNull(restored.accept(next, signed(65)))
        assertNotNull(restored.accept(next, signed(1)))
    }

    @Test fun persistsOnlyUnderNoBackupAndRefusesStaleCompletions() = runBlocking {
        val initial = store.snapshot()
        val state = paired()
        assertTrue(file.isFile)
        assertFalse(File(context.filesDir, file.name).exists())
        val restored = PushStore(context).snapshot()
        assertEquals(relay.installation, restored.relay?.installation)
        assertEquals(relay.endpoint, restored.relay?.endpoint)
        assertFalse(restored.toString().contains(relay.secret))
        assertTrue(store.replace(state, null))
        assertFalse(file.readText().contains(relay.secret))
        assertFalse(store.replace(initial, relay))
        val cleared = store.snapshot()
        assertNull(cleared.relay)
        assertTrue(store.replace(cleared, relay))
        assertFalse(store.replace(state, null))
        assertNull(store.accept(state, signed(8)))
        assertNotNull(store.accept(store.snapshot(), signed(8)))
    }

    @Test fun atomicRecoveryAndCancellationDoNotDestroyActiveCredentials() = runBlocking {
        val state = paired()
        val before = file.readBytes()
        File(file.path + ".new").writeText("{")
        val restored = PushStore(context)
        assertEquals(relay.installation, restored.snapshot().relay?.installation)
        val job = launch {
            cancel()
            restored.replace(state, null)
        }
        job.join()
        assertTrue(job.isCancelled)
        assertTrue(before.contentEquals(file.readBytes()))
        assertTrue(restored.replace(state, null))
        assertFalse(File(file.path + ".new").exists())
    }

    @Test fun pairingConfigAndReplayWindowShareOneAtomicGeneration() = runBlocking {
        val pending = paired()
        val client = buildJsonObject { put("instance", "one") }
        assertNotNull(store.accept(pending, signed(1)))
        val committed = requireNotNull(store.updateClient(pending, client))
        assertEquals(client, committed.client)
        assertEquals(1, committed.events.size)
        assertNull(store.updateClient(pending, null))
        val registered = PushStore(context).snapshot()
        assertEquals(client, registered.client)
        assertNull(store.accept(pending, signed(2)))
        assertNull(store.accept(registered, signed(1)))
        assertNotNull(store.accept(registered, signed(2)))
        assertEquals(client, store.snapshot().client)
        val fcm = PushRelay(relay.endpoint, relay.pin, relay.secret, relay.installation, "private-app")
        val config = buildJsonObject { put("apiKey", "fixture-secret") }
        assertTrue(store.replace(registered, fcm, config))
        assertNull(store.updateClient(registered, null))
        assertEquals(config, store.snapshot().client)
        assertTrue(file.readText().contains("androidClient"))
        assertFalse(file.readText().contains("unifiedPush"))
        assertTrue(store.replace(store.snapshot(), null))
        assertFalse(file.readText().contains("fixture-secret"))
    }

    @Test fun pollVapidSurvivesClientUpdatesAndRestart() = runBlocking {
        val bytes = java.security.KeyPairGenerator.getInstance("EC").apply {
            initialize(java.security.spec.ECGenParameterSpec("secp256r1"))
        }.generateKeyPair().public.encoded.takeLast(65).toByteArray()
        val key = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        val poll = PushRelay(relay.endpoint, relay.pin, relay.secret, relay.installation, null, key)
        assertTrue(store.replace(store.snapshot(), poll))
        val next = requireNotNull(store.updateClient(store.snapshot(), buildJsonObject { put("instance", "id") }))
        assertEquals(key, next.relay?.vapid)
        assertEquals(key, PushStore(context).snapshot().relay?.vapid)
    }

    @Test fun partialPairingCannotBeReadAsClearedOrOverwritten() = runBlocking {
        val state = paired()
        val damaged = """{"generation":1,"installation":"${relay.installation}"}"""
        file.writeText(damaged)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { store.snapshot() } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { store.replace(state, null) } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { store.updateClient(state, null) } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { store.accept(state, signed(1)) } }
        assertEquals(damaged, file.readText())
    }

    @Test fun failedObservationIsDistinctFromAnUnpairedSnapshot() = runBlocking {
        assertNull(store.states.first().getOrThrow().relay)
        val state = paired()
        val valid = file.readText()
        for (bad in listOf("{", "{}", " ".repeat(16385), valid.replace("\"events\"", "\"missing\""),
            valid.replace("\"events\"", "\"unifiedPush\":false,\"events\""))) {
            file.writeText(bad)
            assertTrue(store.states.first().isFailure)
            assertEquals(bad, file.readText())
        }
        file.writeText(valid)
        assertEquals(relay.installation, store.states.first().getOrThrow().relay?.installation)
        assertTrue(store.replace(state, null))
        assertNull(store.states.first().getOrThrow().relay)
    }

    @Test fun cancelledObservationDoesNotEmitAReadFailure() = runBlocking {
        file.writeText("{")
        launch {
            cancel()
            try {
                store.states.first()
                error("Cancelled read emitted a state")
            } catch (_: CancellationException) {
                // Cancellation must propagate even when the snapshot is unreadable.
            }
        }.join()
        assertEquals("{", file.readText())
    }

    @Test fun oversizedStateCannotBeMistakenForAnEmptyInstallation() {
        val data = ByteArray(16 * 1024 + 1)
        file.writeBytes(data)
        assertThrows(IOException::class.java) { runBlocking { store.snapshot() } }
        assertTrue(data.contentEquals(file.readBytes()))
    }
}
