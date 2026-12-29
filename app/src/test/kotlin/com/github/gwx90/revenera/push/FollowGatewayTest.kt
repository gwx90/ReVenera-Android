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
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.model.FollowMode
import com.github.gwx90.revenera.core.model.FollowSource
import com.github.gwx90.revenera.core.network.push.PushStore
import com.github.gwx90.revenera.core.network.push.PushSubscription
import com.github.gwx90.revenera.feature.follow.FollowNotifier
import com.github.gwx90.revenera.feature.follow.FollowTestResult
import java.io.File
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
        notifier.notifySessionExpired(emptySet())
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
        val sent = mapOf(FollowSource.JM to PushSubscription(listOf("42")), FollowSource.COPY to PushSubscription(listOf("a")))
        val result = decodeSync(reply, sent)
        assertEquals(sent.keys, result.changes.keys)
        assertEquals(mapOf("42" to 1734000000L), result.changes.getValue(FollowSource.JM))
        assertEquals(setOf(FollowSource.COPY), result.expiredSources)
        assertTrue(result.failedSources.isEmpty())
    }

    @Test fun fcmExpirationIsScopedToSubmittedSourcesAndRecovers() {
        val sent = mapOf(FollowSource.PICACG to PushSubscription(listOf("id")), FollowSource.JM to PushSubscription(listOf("1")))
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

    @Test fun verifiedPushIsEnqueuedAndNotifiedOnlyOnceForTheCurrentGrant() = runBlocking {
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
                override fun notifySessionExpired(sources: Set<FollowSource>) {
                    assertTrue(sources.isEmpty())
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
            fun queue() = work.getWorkInfosForUniqueWork("follow.push").get(5, TimeUnit.SECONDS)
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
            implicit.setFollowSource(id, FollowSource.JM, true)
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
            repeat(2) { delivery.receive(zero("session_v1", 3), instance) }
            assertEquals(1, expired)
            assertEquals(1, previews)
            assertTrue(queue().any { it.id != request.id })
            assertEquals(listOf(3), notifications)
        } finally {
            scope.cancel()
        }
    }
}
