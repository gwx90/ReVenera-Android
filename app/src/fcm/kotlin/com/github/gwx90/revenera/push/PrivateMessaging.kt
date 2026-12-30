package com.github.gwx90.revenera.push

import android.content.Context
import android.net.Uri
import com.github.gwx90.revenera.core.model.FollowMode
import com.github.gwx90.revenera.core.model.FollowSource
import com.github.gwx90.revenera.core.model.FollowSubscription
import com.github.gwx90.revenera.core.network.push.PushInvitation
import com.github.gwx90.revenera.core.network.push.PushRelay
import com.github.gwx90.revenera.core.network.push.PushState
import com.github.gwx90.revenera.core.network.push.PushStore
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.installations.FirebaseInstallations
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.InputStream
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

private const val MAX_CONFIG = 256 * 1024

private fun JsonObject.string(name: String) = getValue(name).jsonPrimitive.also { require(it.isString) }.content

/** Keep only the selected Android client. Never retain the document URI or the full project export. */
internal fun readClient(input: InputStream, packageName: String): JsonObject {
    val bytes = input.readNBytes(MAX_CONFIG + 1)
    require(bytes.size <= MAX_CONFIG)
    val root = clientJson.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
    val info = root.getValue("project_info").jsonObject
    val project = info.string("project_id")
    val sender = info.string("project_number")
    val client = root.getValue("client").jsonArray.single { entry ->
        val android = entry.jsonObject["client_info"]?.jsonObject?.get("android_client_info")?.jsonObject
        android?.get("package_name") == JsonPrimitive(packageName)
    }.jsonObject
    val appId = client.getValue("client_info").jsonObject.string("mobilesdk_app_id")
    val key = client.getValue("api_key").jsonArray.first().jsonObject.string("current_key")
    return buildJsonObject {
        put("projectId", project)
        put("senderId", sender)
        put("applicationId", appId)
        put("apiKey", key)
    }.also { it.validateClient() }
}

private fun JsonObject.validateClient() {
    val sender = string("senderId")
    require(string("projectId").matches(Regex("[a-z][a-z0-9-]{4,28}[a-z0-9]")))
    require(sender.matches(Regex("[0-9]{1,20}")))
    require(string("applicationId").matches(Regex("1:$sender:android:[0-9a-fA-F]{1,64}")))
    require(string("apiKey").matches(Regex("A[A-Za-z0-9_-]{38}")))
    if ("fid" in this) require(string("fid").matches(Regex("[A-Za-z0-9_-]{22}")))
}

internal fun JsonObject.options(project: String?): FirebaseOptions {
    validateClient()
    require(project == string("projectId"))
    return FirebaseOptions.Builder()
        .setProjectId(project)
        .setGcmSenderId(string("senderId"))
        .setApplicationId(string("applicationId"))
        .setApiKey(string("apiKey"))
        .build()
}

internal class PushChannel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val store: PushStore,
) {
    val mode = FollowMode.PRIVATE_FCM

    suspend fun pair(invitation: PushInvitation, document: Uri?): Pair<PushRelay, JsonObject> {
        val client = withContext(Dispatchers.IO) {
            require(document?.scheme == "content")
            requireNotNull(context.contentResolver.openInputStream(requireNotNull(document))).use {
                readClient(it, context.packageName)
            }
        }
        val relay = PushRelay.pair(invitation)
        client.options(relay.project)
        return relay to client
    }

    private fun defaultApp() = FirebaseApp.getApps(context).firstOrNull { it.name == FirebaseApp.DEFAULT_APP_NAME }

    // Complete local restoration before Android dispatches a cold-start data message.
    // Only subscription sync may register with FCM or obtain an installation ID.
    fun start(lock: Mutex) = runBlocking {
        lock.withLock {
            handlePush {
                val state = store.snapshot()
                val relay = state.relay ?: return@handlePush
                if (relay.project != null) initialize(state.client ?: return@handlePush, relay)
            }
        }
    }

    private fun initialize(client: JsonObject, relay: PushRelay): FirebaseApp {
        val options = client.options(relay.project)
        val previous = defaultApp()
        if (previous != null && previous.options == options) return previous
        previous?.delete()
        return FirebaseApp.initializeApp(context, options)
    }

    suspend fun sync(state: PushState, sources: Map<FollowSource, FollowSubscription>, unifiedPush: Boolean): JsonObject {
        require(!unifiedPush)
        return requireNotNull(state.relay).sync(sources, register(state))
    }

    suspend fun register(state: PushState): String {
        val relay = requireNotNull(state.relay)
        val client = requireNotNull(state.client)
        val app = initialize(client, relay)
        // FID registration mode disables legacy token callbacks. Read the current FID on each sync.
        FirebaseMessaging.getInstance().register().await()
        val fid = FirebaseInstallations.getInstance(app).id.await()
        require(fid.matches(Regex("[A-Za-z0-9_-]{22}")))
        if (client["fid"] != JsonPrimitive(fid)) {
            checkNotNull(store.updateClient(state, JsonObject(client + ("fid" to JsonPrimitive(fid)))))
        }
        return fid
    }

    fun forgetLocal() {
        // FID deletion and messaging unregistration need the network. Release only the loaded client.
        defaultApp()?.delete()
    }

    suspend fun unsubscribe(state: PushState, forget: Boolean) {
        val relay = requireNotNull(state.relay)
        val client = requireNotNull(state.client)
        val fid = client["fid"]?.jsonPrimitive?.content
        if (fid == null) {
            // Never granted, or already unsubscribed. Release a loaded client without initializing one.
            if (forget) forgetLocal()
            return
        }
        relay.sync(emptyMap(), fid)
        val app = initialize(client, relay)
        FirebaseMessaging.getInstance().unregister().await()
        if (forget) {
            FirebaseInstallations.getInstance(app).delete().await()
            app.delete()
        } else {
            checkNotNull(store.updateClient(state, JsonObject(client - "fid")))
        }
    }
}

@AndroidEntryPoint
internal class PrivateMessagingService : FirebaseMessagingService() {
    @Inject lateinit var delivery: PushDelivery

    override fun onMessageReceived(message: RemoteMessage) {
        // Firebase invokes this callback on its worker thread. Finish the durable enqueue before returning.
        runBlocking { handlePush { delivery.receive(message.data) } }
    }
}
