package com.github.gwx90.revenera.push

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.work.Configuration
import androidx.work.WorkManager
import com.github.gwx90.revenera.BuildConfig
import com.github.gwx90.revenera.MainActivity
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.database.repository.LocalFavoritesRepository
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.model.DynamicEntry
import com.github.gwx90.revenera.core.model.DynamicResult
import com.github.gwx90.revenera.core.model.FollowCapabilities
import com.github.gwx90.revenera.core.model.FollowMode
import com.github.gwx90.revenera.core.model.FollowScript
import com.github.gwx90.revenera.core.model.FollowSource
import com.github.gwx90.revenera.core.model.FollowSubscription
import com.github.gwx90.revenera.core.model.FollowTestResult
import com.github.gwx90.revenera.core.network.push.PushStore
import com.github.gwx90.revenera.core.network.push.RelayHttpException
import com.github.gwx90.revenera.feature.follow.FollowConnection
import com.github.gwx90.revenera.feature.follow.FollowNotifier
import com.github.gwx90.revenera.feature.follow.FollowPushGateway
import com.github.gwx90.revenera.feature.follow.FollowScheduler
import com.github.gwx90.revenera.feature.follow.FollowSourceRegistrar
import com.github.gwx90.revenera.feature.follow.FollowUpdatesRepository
import com.sun.net.httpserver.HttpsServer
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FollowGatewayTest {
    private val app = RuntimeEnvironment.getApplication()
    private val store = PushStore(app)
    private val gateway = FollowGateway(store, PushChannel(app, store))
    private val foss = BuildConfig.REVENERA_EDITION == "foss"

    @Test fun corruptStartupDoesNotAuthorizeOrForgetAndObservationRecovers() = runBlocking {
        val file = File(app.noBackupFilesDir, "revenera_push.json")
        val id = "a".repeat(22)
        file.writeText("{")
        gateway.start()
        if (!WorkManager.isInitialized()) WorkManager.initialize(app, Configuration.Builder().build())
        val db = DatabaseModule.provideDatabase(app)
        val favorites = LocalFavoritesRepository(db.favoriteDao())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        fun preferences(name: String) = PreferenceDataStoreFactory.create(scope = scope) {
            File(app.filesDir, "$name.preferences_pb")
        }
        val connections = Channel<FollowConnection>(Channel.UNLIMITED)
        val observedGateway = object : FollowPushGateway by gateway {
            override val connection = gateway.connection.onEach { connections.send(it) }
        }
        val implicit = ImplicitDataStore(preferences("implicit"))
        val repository = FollowUpdatesRepository(
            favorites, AppSettingsStore(preferences("settings")), implicit,
            { error("No source required") }, observedGateway, FollowNotifier {}, Dispatchers.IO,
        )
        val scheduler = FollowScheduler(app, repository, favorites, Dispatchers.IO)
        // The production monitor has application lifetime. Join it before closing the test database.
        val monitor = FollowScheduler::class.java.getDeclaredField("monitor").apply { isAccessible = true }
            .get(scheduler) as kotlinx.coroutines.Job
        monitor.invokeOnCompletion { connections.close(it) }
        try {
            scheduler.start()
            // Periodic and subscription scheduling each collect the connection independently.
            repeat(2) { assertEquals(FollowConnection(), withTimeout(5000) { connections.receive() }) }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { gateway.forgetLocal(id) } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { gateway.unsubscribe(id, forget = true) } }
            val invite = gateway.parseInvite(
                """{"v":1,"endpoint":"https://127.0.0.1:443","pin":"${"a".repeat(64)}","code":"${"b".repeat(64)}"}""",
            )
            assertThrows(IllegalArgumentException::class.java) { runBlocking { invite.confirm(null) } }
            assertEquals("{", file.readText())

            val config = if (foss) """"unifiedPush":{"active":true}""" else """"project":"private-app","androidClient":{}"""
            file.writeText(
                """{"generation":1,"installation":"$id","endpoint":"https://127.0.0.1:443",
                    "pin":"${"0".repeat(64)}","secret":"${"ab".repeat(32)}","events":[],$config}""",
            )
            assertEquals(id, store.snapshot().relay?.installation)
            repeat(2) { assertEquals(FollowConnection(id, foss), withTimeout(5000) { connections.receive() }) }
            assertTrue(monitor.isActive)

            // A later read failure must invalidate the observed identity without reusing it for grants.
            implicit.resetFollowPairing(id, gateway.serverMode)
            implicit.setFollowSource(id, FollowSource.JM, true)
            file.writeText("{")
            assertThrows(IllegalArgumentException::class.java) { runBlocking { store.snapshot() } }
            repeat(2) { assertEquals(FollowConnection(), withTimeout(5000) { connections.receive() }) }
            val registrar = FollowSourceRegistrar(app, repository, implicit)
            assertThrows(IllegalArgumentException::class.java) { runBlocking { registrar.onSourceInstalled(FollowSource.COPY.key) } }
            assertThrows(IllegalArgumentException::class.java) { runBlocking { registrar.onSourceRemoved(FollowSource.JM.key) } }
            assertEquals(setOf(FollowSource.JM.key), implicit.current().enabledFollowSources(id))
            assertEquals("{", file.readText())
        } finally {
            monitor.cancelAndJoin()
            scope.coroutineContext.job.cancelAndJoin()
            db.close()
        }
    }

    @Test fun notificationRequiresPermissionAndOpensOnlyFollow() {
        val notifications = shadowOf(app.getSystemService(NotificationManager::class.java))
        val notifier = FollowNotifications(app)
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notifier.notifyUpdates(2)
        assertEquals(0, notifications.size())
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notifier.notifyUpdates(0)
        assertEquals(0, notifications.size())
        notifier.notifyUpdates(2)
        val notice = notifications.allNotifications.single()
        assertEquals("follow.updates", notice.channelId)
        assertTrue(notice.contentIntent.isImmutable)
        val intent = shadowOf(notice.contentIntent).savedIntent
        assertEquals(MainActivity::class.java.name, intent.component?.className)
        assertEquals("${app.packageName}.action.OPEN_FOLLOW", intent.action)
        assertNull(intent.extras)
        assertNull(intent.data)
        notifier.notifyTest()
        notifier.notifySessionExpired()
        assertEquals(3, notifications.size())
        assertTrue(notifications.allNotifications.all { it.contentIntent == notice.contentIntent })
        notifier.notifyUpdates(0)
        assertEquals(3, notifications.size())
    }

    @Test fun scannerAndPasteShareTheBoundedInvite() {
        val scan = gateway.scanner.createIntent(app, Unit)
        assertEquals(app.packageName, scan.component?.packageName)
        assertEquals(InviteScanActivity::class.java.name, scan.component?.className)
        val origin = "https://example.org:8443"
        val invite = """{"v":1,"endpoint":"$origin","pin":"${"a".repeat(64)}","code":"${"b".repeat(64)}"}"""
        fun scan(text: String) = gateway.scanner.parseResult(InviteScanActivity.SCANNED, Intent().putExtra(Intent.EXTRA_TEXT, text))
        assertEquals(origin, gateway.parseInvite(requireNotNull(scan(invite))).endpoint)
        assertEquals(342, scan("漫".repeat(341) + "a")?.length)
        assertNull(scan("漫".repeat(342)))
        assertNull(gateway.scanner.parseResult(Activity.RESULT_CANCELED, Intent().putExtra(Intent.EXTRA_TEXT, invite)))
        assertNull(gateway.scanner.parseResult(Activity.RESULT_CANCELED, null))
        assertThrows(IllegalArgumentException::class.java) { gateway.parseInvite(invite.replace("https:", "http:")) }
    }

    @Test fun syncResultsIncludeOnlyRequestedSourcesAndIds() {
        val reply = clientJson.parseToJsonElement(
            """{"changes":{"jm":{"42":1734000000,"24":100},"baihehui":{"1":123}},"issues":{"copy_manga":"login"}}""",
        ).jsonObject
        val sent = mapOf(FollowSource.JM to FollowSubscription(listOf("42")), FollowSource.COPY to FollowSubscription(listOf("a")))
        val result = decodeSync(reply, sent)
        assertEquals(sent.keys, result.changes.keys)
        assertEquals(mapOf("42" to 1734000000L), result.changes.getValue(FollowSource.JM))
        assertEquals(setOf(FollowSource.COPY), result.expiredSources)
        assertTrue(result.failedSources.isEmpty())
    }

    @Test fun fcmExpirationIsScopedToSubmittedSourcesAndRecovers() {
        val sent = mapOf(FollowSource.PICACG to FollowSubscription(listOf("id")), FollowSource.JM to FollowSubscription(listOf("1")))
        fun result(raw: String) = decodeSync(clientJson.parseToJsonElement(raw).jsonObject, sent)
        val sources = """{"picacg":{"expired":true},"copy_manga":{"expired":true}}"""
        val fcm = result("""{"sources":$sources}""")
        assertEquals(setOf(FollowSource.PICACG), fcm.expiredSources)
        assertTrue(fcm.failedSources.isEmpty())
        val mixed = result("""{"sources":$sources,"issues":{"picacg":"login","jm":"busy","ehentai":"login"}}""")
        assertEquals(fcm.expiredSources, mixed.expiredSources)
        assertEquals(setOf(FollowSource.JM), mixed.failedSources)
        assertTrue(result("""{"sources":{"picacg":{"expired":false}}}""").expiredSources.isEmpty())
        assertEquals(setOf(FollowSource.JM), result("""{"issues":["jm","ehentai"]}""").failedSources)
    }

    @Test fun dynamicSnapshotsUseThePairedChannelAndOnlyExplicitCredentials() =
        verifyDynamicSnapshots(registered = true)

    @Test fun dynamicOnlyCleanupDoesNotRegisterButFirstSubscriptionDoesOnFcm() =
        verifyDynamicSnapshots(registered = false)

    private fun verifyDynamicSnapshots(registered: Boolean) = runBlocking {
        val id = "i".repeat(22)
        val fid = "f".repeat(22)
        val registration = if (foss) id else fid
        val config = when {
            foss -> if (registered) """"unifiedPush":{}""" else """"unifiedPush":null"""
            registered -> """"project":"private-app","androidClient":{"fid":"$fid"}"""
            else -> """"project":"private-app","androidClient":{}"""
        }
        var registrations = 0
        val gateway = if (registered || foss) this@FollowGatewayTest.gateway else FollowGateway(store, PushChannel(app, store)) { state ->
            registrations++
            checkNotNull(store.updateClient(state, buildJsonObject { put("fid", fid) }))
            fid
        }
        val server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val bodies = ConcurrentLinkedQueue<String>()
        try {
            val pin = server.configureTls()
            server.createContext("/") { request ->
                if (request.requestMethod != "POST" ||
                    request.requestHeaders.getFirst("Authorization") != "Bearer ${"ab".repeat(32)}"
                ) {
                    request.sendResponseHeaders(403, -1)
                    request.close()
                    return@createContext
                }
                bodies.add(request.requestBody.use { it.readNBytes(4096).decodeToString() })
                val reply = when (request.requestURI.path) {
                    "/v2/capabilities" -> """{"builtIns":["jm"],"dynamicSourcesV1":true,"sourceRegistrationV1":true}"""
                    "/v2/dynamic-sync" -> if (bodies.size == 2) {
                        """{"revision":7,"accepted":["komiic"],"changes":{"komiic":{"42":1734000000}},
                            "issues":{"extra":"source_untrusted"}}"""
                    } else """{"revision":8,"accepted":[],"changes":{},"issues":{}}"""
                    "/v2/sync" -> {
                        request.sendResponseHeaders(503, -1)
                        request.close()
                        return@createContext
                    }
                    else -> error("Unexpected route")
                }.encodeToByteArray()
                request.sendResponseHeaders(200, reply.size.toLong())
                request.responseBody.use { it.write(reply) }
            }
            server.start()
            File(app.noBackupFilesDir, "revenera_push.json").writeText(
                """{"generation":1,"endpoint":"https://127.0.0.1:${server.address.port}","pin":"$pin",
                    "secret":"${"ab".repeat(32)}","events":[],"installation":"$id",$config}""",
            )
            assertThrows(IllegalStateException::class.java) { runBlocking { gateway.capabilities("stale") } }
            assertThrows(IllegalStateException::class.java) { runBlocking { gateway.syncDynamic("stale", 7, emptyList()) } }
            if (!foss && !registered) {
                assertEquals(
                    DynamicResult(6, emptySet(), emptyMap(), emptyMap()),
                    gateway.syncDynamic(id, 6, emptyList()),
                )
                assertEquals(0, registrations)
                assertNull(store.snapshot().client?.get("fid"))
                assertTrue(bodies.isEmpty())
            }
            assertEquals(FollowCapabilities(setOf("jm"), true, sourceRegistrationV1 = true), gateway.capabilities(id))
            val digest = "c".repeat(64)
            val entries = listOf(
                DynamicEntry(FollowScript("komiic", "1.0", digest), listOf("42"), "token", "sid=test"),
                DynamicEntry(FollowScript("extra", "2", digest), emptyList()),
            )
            assertEquals(
                DynamicResult(7, setOf("komiic"), mapOf("komiic" to mapOf("42" to 1734000000L)),
                    mapOf("extra" to "source_untrusted")),
                gateway.syncDynamic(id, 7, entries),
            )
            assertEquals(
                DynamicResult(8, emptySet(), emptyMap(), emptyMap()),
                gateway.syncDynamic(id, 8, emptyList()),
            )
            assertEquals(if (foss || registered) 0 else 1, registrations)
            if (!foss) assertEquals(JsonPrimitive(fid), store.snapshot().client?.get("fid"))
            // Dynamic cleanup succeeded. Failure to clear built-ins must leave the pairing retryable.
            val failure = assertThrows(RelayHttpException::class.java) {
                runBlocking { gateway.unsubscribe(id, forget = true) }
            }
            assertEquals(503, failure.status)
            assertEquals(id, gateway.connection.first().installation)
            val expected = listOf(
                "{}",
                """{"registration":"$registration","revision":7,"entries":[
                    {"key":"komiic","version":"1.0","sha256":"$digest","ids":["42"],"token":"token","cookie":"sid=test"},
                    {"key":"extra","version":"2","sha256":"$digest","ids":[]}]}""",
                """{"registration":"$registration","revision":8,"entries":[]}""",
                """{"registration":"$registration","sources":{}}""",
            )
            assertEquals(expected.map(clientJson::parseToJsonElement), bodies.map(clientJson::parseToJsonElement))
        } finally {
            server.stop(0)
        }
    }

    @Test fun builtInPushOnlyQueuesVerifiedUpdatesOnce() = verifyPush(dynamicOnly = false)

    @Test fun dynamicOnlyPushOnlyQueuesVerifiedUpdatesOnce() = verifyPush(dynamicOnly = true)

    private fun verifyPush(dynamicOnly: Boolean) = runBlocking {
        val work = try {
            WorkManager.getInstance(app)
        } catch (_: IllegalStateException) {
            WorkManager.initialize(app, Configuration.Builder().build())
            WorkManager.getInstance(app)
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        fun preferences(name: String) = PreferenceDataStoreFactory.create(scope = scope) {
            File(app.filesDir, "$name.preferences_pb")
        }
        try {
            val implicit = ImplicitDataStore(preferences("implicit"))
            val settings = AppSettingsStore(preferences("settings"))
            val notifications = mutableListOf<Int>()
            var previews = 0
            var expired = 0
            val delivery = PushDelivery(app, store, implicit, settings, object : FollowNotifier {
                override fun notifyUpdates(count: Int) { notifications.add(count) }
                override fun notifyTest() { previews++ }
                override fun notifySessionExpired() {
                    expired++
                }
            })
            val id = "o".repeat(22)
            val config = if (foss) """"unifiedPush":{"instance":"device"}"""
                else """"project":"private-app","androidClient":{}"""
            File(app.noBackupFilesDir, "revenera_push.json").writeText(
                """{"generation":1,"endpoint":"https://127.0.0.1:443","secret":"${"ab".repeat(32)}",
                "pin":"${"cd".repeat(32)}","installation":"$id","events":[],$config}""",
            )
            assertEquals(id, gateway.connection.first().installation)
            assertEquals(FollowTestResult.UNAVAILABLE, gateway.sendTest(id))
            assertThrows(IllegalStateException::class.java) { runBlocking { gateway.sendTest("stale") } }
            assertFalse(gateway.connection.first().unifiedPushActive)
            assertEquals(if (foss) FollowMode.SELF_HOSTED else FollowMode.PRIVATE_FCM, gateway.serverMode)
            val event = mapOf(
                "kind" to "follow_v1", "count" to "3", "eventId" to "1".padStart(32, '0'),
                "signature" to "bef35562a1b3084fec56b2e554c385fa9e7683cb2c54154dea6c4793e8770276",
            )
            fun zero(kind: String, number: Int): Map<String, String> {
                val eventId = number.toString().padStart(32, '0')
                val mac = Mac.getInstance("HmacSHA256")
                mac.init(SecretKeySpec(ByteArray(32) { 0xab.toByte() }, "HmacSHA256"))
                val sig = mac.doFinal("$kind\n$eventId\n0".encodeToByteArray()).toHexString()
                return mapOf("kind" to kind, "count" to "0", "eventId" to eventId, "signature" to sig)
            }
            val instance = if (foss) "device" else null
            fun queue(name: String = "follow.push") = work.getWorkInfosForUniqueWork(name).get(5, TimeUnit.SECONDS)
            settings.update { it.copy(followUpdatesFolder = "F") }
            implicit.updateFollow { it.copy(mode = gateway.serverMode, unifiedPush = foss) }
            delivery.receive(event, instance)
            implicit.setFollowSource(id, FollowSource.JM, true)
            delivery.receive(event, instance)
            assertTrue(notifications.isEmpty())
            val registered = buildJsonObject {
                if (foss) {
                    put("instance", "device")
                    put("active", true)
                } else {
                    put("fid", "f".repeat(22))
                }
            }
            checkNotNull(store.updateClient(store.snapshot(), registered))
            assertEquals(foss, gateway.connection.first().unifiedPushActive)
            implicit.setFollowSource(id, FollowSource.JM, false)
            delivery.receive(event, instance)
            if (dynamicOnly) {
                implicit.setDynamicFollowSource("other", "komiic", true)
                delivery.receive(event, instance)
                assertTrue(queue().isEmpty())
                implicit.setDynamicFollowSource(id, "komiic", true)
            } else {
                implicit.setFollowSource(id, FollowSource.JM, true)
            }
            delivery.receive(event, "stale")
            delivery.receive(event + ("count" to "4"), instance)
            assertTrue(queue().isEmpty())
            assertTrue(notifications.isEmpty())
            val preview = zero("follow_v1", 2)
            delivery.receive(preview + ("signature" to "0".repeat(64)), instance)
            delivery.receive(preview, "stale")
            assertEquals(0, previews)
            repeat(2) { delivery.receive(preview, instance) }
            assertEquals(1, previews)
            assertTrue(queue().isEmpty())
            delivery.receive(event, instance)
            val request = queue().single()
            delivery.receive(event, instance)
            assertEquals(request.id, queue().single().id)
            // A delayed session event cannot identify the revoked source.
            implicit.setDynamicFollowSource(id, "old", true)
            val delayed = zero("session_v1", 3)
            if (dynamicOnly) implicit.setDynamicFollowSource(id, "old", false)
            else implicit.removeFollowSource(id, "old")
            repeat(2) { delivery.receive(delayed, instance) }
            assertEquals(0, expired)
            assertEquals(1, previews)
            assertFalse(queue("follow.session").single().state.isFinished)
            assertFalse(queue().single().state.isFinished)
            assertTrue(notifications.isEmpty())
        } finally {
            scope.cancel()
            // Robolectric keeps the WorkManager singleton across both grant scenarios.
            work.cancelUniqueWork("follow.push").result.get(5, TimeUnit.SECONDS)
            work.cancelUniqueWork("follow.session").result.get(5, TimeUnit.SECONDS)
            work.pruneWork().result.get(5, TimeUnit.SECONDS)
        }
    }
}
