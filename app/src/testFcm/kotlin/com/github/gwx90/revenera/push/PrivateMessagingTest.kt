package com.github.gwx90.revenera.push

import android.app.Application
import android.net.Uri
import com.github.gwx90.revenera.BuildConfig
import com.github.gwx90.revenera.core.network.push.PushStore
import com.google.firebase.FirebaseApp
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class PrivateMessagingTest {
    private val name = BuildConfig.APPLICATION_ID
    private val config = """
        {"project_info":{"project_id":"private-app","project_number":"123456789","storage_bucket":"unused"},
         "client":[{"client_info":{"android_client_info":{"package_name":"other"}}},
            {"client_info":{"android_client_info":{"package_name":"$name"},"mobilesdk_app_id":"1:123456789:android:1234abcd"},
             "api_key":[{"current_key":"A${"x".repeat(38)}"}],"oauth_client":[{"client_id":"unused"}]}]}
    """.trimIndent()

    @Test fun changedPinAllowsOnlyExplicitLocalRecovery() = recover(offline = false)
    @Test fun offlineRelayAllowsOnlyExplicitLocalRecovery() = recover(offline = true)

    private fun recover(offline: Boolean) {
        val app = RuntimeEnvironment.getApplication()
        val document = Uri.parse("content://settings/client")
        shadowOf(app.contentResolver).registerInputStream(document, config.byteInputStream())
        val client = FirebaseApp.initializeApp(app, readClient(config.byteInputStream(), name).options("private-app"))
        try {
            verifyLocalRecovery(app, document, offline) { FirebaseApp.getApps(app).contains(client) }
        } finally {
            client.delete()
        }
    }

    @Test fun importValidatesPackageAndPairedProjectWithoutAutoInit() {
        val app = RuntimeEnvironment.getApplication()
        assertTrue(FirebaseApp.getApps(app).isEmpty())
        val client = readClient(config.byteInputStream(), name)
        assertEquals(setOf("projectId", "senderId", "applicationId", "apiKey"), client.keys)
        assertFalse(client.toString().contains("unused"))
        assertEquals("123456789", client.options("private-app").gcmSenderId)
        assertThrows(IllegalArgumentException::class.java) { client.options("other-project") }
        assertThrows(IllegalArgumentException::class.java) { client.options(null) }
        assertThrows(NoSuchElementException::class.java) { readClient(config.byteInputStream(), "wrong.package") }
        assertThrows(IllegalArgumentException::class.java) {
            readClient(config.replace("1:123456789:", "1:999:").byteInputStream(), name)
        }
        assertTrue(FirebaseApp.getApps(app).isEmpty())
    }

    @Test fun coldStartRestoresOnlyValidPrivatePairingWithoutRegistration() {
        val app = RuntimeEnvironment.getApplication()
        val store = PushStore(app)
        val gateway: PushStartup = FollowGateway(store, PushChannel(app, store))
        val file = File(app.noBackupFilesDir, "revenera_push.json")
        val client = readClient(config.byteInputStream(), name)
        val valid = """{"generation":1,"installation":"${"d".repeat(22)}","endpoint":"https://127.0.0.1:1",
            "pin":"${"0".repeat(64)}","secret":"${"ab".repeat(32)}","events":[],
            "project":"private-app","androidClient":$client}"""
        gateway.start()
        assertTrue(FirebaseApp.getApps(app).isEmpty())
        for (bad in listOf("{", " ".repeat(16385), """{"generation":2}""",
            valid.replace("private-app", "invalid!"), valid.replace("1234abcd", "xyz"),
            valid.replace("projectId", "other"), valid.replace("androidClient", "unifiedPush"))) {
            file.writeText(bad)
            gateway.start()
            assertTrue(FirebaseApp.getApps(app).isEmpty())
            assertTrue(file.readText() == bad)
        }
        file.writeText(valid)
        try {
            gateway.start()
            val initialized = FirebaseApp.getInstance()
            assertEquals(client.options("private-app"), initialized.options)
            gateway.start()
            assertTrue(initialized === FirebaseApp.getInstance())
            assertTrue(file.readText() == valid)
        } finally {
            FirebaseApp.getApps(app).forEach { it.delete() }
        }
    }

    @Test fun readsNoMoreThanOneByteBeyond256KiB() {
        val exact = config.padEnd(256 * 1024)
        readClient(exact.byteInputStream(), name)
        val stream = (exact + "  ").byteInputStream()
        assertThrows(IllegalArgumentException::class.java) { readClient(stream, name) }
        assertEquals(1, stream.available())
    }
}
