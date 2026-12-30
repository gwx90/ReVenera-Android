package com.github.gwx90.revenera.push

import android.app.Application
import android.content.ComponentName
import android.content.IntentFilter
import com.github.gwx90.revenera.core.model.FollowSource
import com.github.gwx90.revenera.core.model.FollowSubscription
import com.github.gwx90.revenera.core.model.FollowTestResult
import com.github.gwx90.revenera.core.network.push.PushStore
import com.sun.net.httpserver.HttpsServer
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.unifiedpush.android.connector.UnifiedPush
import org.unifiedpush.android.connector.data.PushEndpoint

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DistributorServiceTest {
    @Test fun changedPinAllowsOnlyExplicitLocalRecovery() = recover(offline = false)
    @Test fun offlineRelayAllowsOnlyExplicitLocalRecovery() = recover(offline = true)

    private fun recover(offline: Boolean) {
        val app = RuntimeEnvironment.getApplication()
        saveDistributor(app)
        verifyLocalRecovery(app, null, offline) { UnifiedPush.getSavedDistributor(app) == "test.distributor" }
    }

    private fun saveDistributor(app: Application) {
        val receiver = ComponentName("test.distributor", "test.distributor.Receiver")
        shadowOf(app.packageManager).apply {
            addReceiverIfNotPresent(receiver).exported = true
            addIntentFilterForReceiver(receiver, IntentFilter("org.unifiedpush.android.distributor.REGISTER"))
        }
        UnifiedPush.saveDistributor(app, receiver.packageName)
    }

    @Test fun offlineRotationClearsActiveAndRetriesWithoutLosingPolledChanges() = rotate(disable = false)
    @Test fun disablingDuringPendingRotationRevokesBothPossibleEndpoints() = rotate(disable = true)

    private fun rotate(disable: Boolean) = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val store = PushStore(app)
        val channel = PushChannel(app, store)
        val gateway = FollowGateway(store, channel)
        val id = "m".repeat(22)
        val url = "https://1.1.1.1/rotated"
        val server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val endpoints = ConcurrentLinkedQueue<String>()
        val removed = ConcurrentLinkedQueue<String>()
        val attempts = AtomicInteger()
        try {
            val pin = server.configureTls()
            server.createContext("/") { request ->
                val raw = request.requestBody.use { it.readNBytes(4096).decodeToString() }
                var status = 200
                val reply = when (request.requestURI.path) {
                    "/v2/sync" -> """{"changes":{"jm":{"42":1734000000}}}"""
                    "/v1/test" -> { status = 202; "{}" }
                    "/v2/push-endpoint" -> {
                        val address = clientJson.parseToJsonElement(raw).jsonObject.getValue("endpoint").jsonPrimitive.content
                        if (request.requestMethod == "DELETE") removed.add(address) else {
                            endpoints.add(address)
                            when (attempts.incrementAndGet()) {
                                1 -> { request.close(); return@createContext }
                                2 -> status = 503
                            }
                        }
                        "{}"
                    }
                    else -> error("Unexpected route")
                }.encodeToByteArray()
                request.sendResponseHeaders(status, reply.size.toLong())
                request.responseBody.use { it.write(reply) }
            }
            server.start()
            val origin = "https://127.0.0.1:${server.address.port}"
            File(app.noBackupFilesDir, "revenera_push.json").writeText(
                """{"generation":1,"endpoint":"$origin","pin":"$pin","secret":"${"ab".repeat(32)}",
                    "events":[],"installation":"$id","unifiedPush":{"instance":"saved","active":true,
                    "endpoint":"https://1.1.1.1/previous"}}""",
            )
            gateway.start()
            assertTrue(gateway.connection.first().unifiedPushActive)
            val endpoint = PushEndpoint(url, null, false)
            channel.endpoint("stale", endpoint)
            assertEquals(0, attempts.get())
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { channel.endpoint("saved", PushEndpoint("https://127.0.0.1/invalid", null, false)) }
            }
            assertTrue(gateway.connection.first().unifiedPushActive)
            assertThrows(IOException::class.java) { runBlocking { channel.endpoint("saved", endpoint) } }
            assertFalse(gateway.connection.first().unifiedPushActive)
            assertEquals(FollowTestResult.UNAVAILABLE, gateway.sendTest(id))
            val pending = requireNotNull(PushStore(app).snapshot().client)
            assertEquals(JsonPrimitive(url), pending["endpoint"])
            assertFalse("active" in pending)
            val sent = mapOf(FollowSource.JM to FollowSubscription(listOf("42"), ""))
            if (disable) {
                gateway.sync(id, sent, false)
                assertEquals(setOf(url, "https://1.1.1.1/previous"), removed.toSet())
                assertEquals(null, store.snapshot().client)
                return@runBlocking
            }
            for (success in listOf(false, true)) {
                val changes = gateway.sync(id, sent, true).changes
                assertEquals(1734000000L, changes[FollowSource.JM]?.get("42"))
                assertEquals(success, gateway.connection.first().unifiedPushActive)
            }
            assertEquals(List(3) { url }, endpoints.toList())
            assertEquals(FollowTestResult.SENT, gateway.sendTest(id))
            gateway.sync(id, sent, false)
            assertEquals(listOf(url), removed.toList())
        } finally {
            server.stop(0)
        }
    }

    // Robolectric has no AndroidKeyStore. Keep the real connector registration and broadcast.
    @Implements(className = "org.unifiedpush.android.connector.keys.DefaultKeyManager", isInAndroidSdk = false)
    class ExistingWebPushKeys {
        @Implementation
        fun exists(instance: String): Boolean = instance.isNotBlank()
    }

    @Config(shadows = [ExistingWebPushKeys::class])
    @Test fun registrationForwardsPairedVapid() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        saveDistributor(app)
        val store = PushStore(app)
        val gateway = FollowGateway(store, PushChannel(app, store))
        val server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val point = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair().public.encoded.takeLast(65).toByteArray()
        val vapid = Base64.getUrlEncoder().withoutPadding().encodeToString(point)
        try {
            val pin = server.configureTls()
            server.createContext("/") { request ->
                val reply = if (request.requestURI.path == "/v2/pair") {
                    """{"secret":"${"ab".repeat(32)}","transport":"poll","vapid":"$vapid"}"""
                } else "{}"
                val bytes = reply.encodeToByteArray()
                request.sendResponseHeaders(200, bytes.size.toLong())
                request.responseBody.use { it.write(bytes) }
            }
            server.start()
            val origin = "https://127.0.0.1:${server.address.port}"
            val id = gateway.parseInvite("""{"v":1,"endpoint":"$origin","pin":"$pin","code":"${"a".repeat(64)}"}""").confirm(null)
            gateway.sync(id, emptyMap(), true)
            val registration = shadowOf(app).broadcastIntents.last {
                it.action == "org.unifiedpush.android.distributor.REGISTER"
            }
            assertEquals(vapid, registration.getStringExtra("vapid"))
        } finally {
            server.stop(0)
        }
    }

    @Test fun signedFieldsStayUnchangedAndOversizePayloadsAreRejected() {
        val bytes = """{"kind":"follow_v1","eventId":"sample","count":3,"signature":"sample"}""".encodeToByteArray()
        assertEquals(mapOf("kind" to "follow_v1", "eventId" to "sample", "count" to "3", "signature" to "sample"),
            decodeMessage(bytes))
        assertThrows(IllegalArgumentException::class.java) { decodeMessage(ByteArray(4097)) }
        assertThrows(IllegalArgumentException::class.java) { decodeMessage("bad".encodeToByteArray()) }
    }
}
