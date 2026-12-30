package com.github.gwx90.revenera.push

import android.content.Context
import android.net.Uri
import com.github.gwx90.revenera.core.model.FollowMode
import com.github.gwx90.revenera.core.model.FollowSource
import com.github.gwx90.revenera.core.model.FollowSubscription
import com.github.gwx90.revenera.core.network.push.EndpointSupport
import com.github.gwx90.revenera.core.network.push.PushInvitation
import com.github.gwx90.revenera.core.network.push.PushRelay
import com.github.gwx90.revenera.core.network.push.PushState
import com.github.gwx90.revenera.core.network.push.PushStore
import com.github.gwx90.revenera.core.network.push.validatePushEndpoint
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.UnifiedPush
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage
import org.unifiedpush.android.connector.data.ResolvedDistributor

@Singleton
internal class PushChannel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val store: PushStore,
) {
    val mode = FollowMode.SELF_HOSTED
    private val lock = Mutex()
    private var registeredInstance: String? = null

    fun start(@Suppress("UNUSED_PARAMETER") lock: Mutex) = Unit

    suspend fun pair(invitation: PushInvitation, document: Uri?): Pair<PushRelay, JsonObject?> {
        require(document == null)
        val relay = PushRelay.pair(invitation)
        require(relay.project == null)
        return relay to null
    }

    suspend fun register(state: PushState): String = requireNotNull(state.relay).installation

    suspend fun sync(state: PushState, sources: Map<FollowSource, FollowSubscription>, unifiedPush: Boolean): JsonObject {
        val reply = requireNotNull(state.relay).sync(sources)
        lock.withLock {
            val current = store.snapshot()
            check(current.relay?.installation == state.relay?.installation)
            if (unifiedPush) enable(current) else disable(current)
        }
        return reply
    }

    suspend fun forgetLocal() = lock.withLock {
        registeredInstance = null
        // The connector unregisters all local instances without contacting the relay.
        UnifiedPush.removeDistributor(context)
    }

    suspend fun unsubscribe(state: PushState, forget: Boolean) {
        requireNotNull(state.relay).sync(emptyMap())
        lock.withLock {
            val current = store.snapshot()
            check(current.relay?.installation == state.relay?.installation)
            disable(current)
            if (forget) UnifiedPush.removeDistributor(context)
        }
    }

    // A worker must not launch a picker in the background. Without a default keep polling.
    private suspend fun enable(state: PushState) {
        val client = state.client
        if (client?.containsKey("endpoint") == true && "active" !in client) {
            // This optional retry must not discard a successful /v2/sync response.
            handlePush { publish(state) }
            return
        }
        if (UnifiedPush.getSavedDistributor(context).isNullOrEmpty()) {
            val selected = UnifiedPush.resolveDefaultDistributor(context) as? ResolvedDistributor.Found
            val distributor = selected?.packageName ?: UnifiedPush.getDistributors(context).singleOrNull()
            if (distributor == null) {
                disable(state)
                return
            }
            UnifiedPush.saveDistributor(context, distributor)
        }
        val instance = client?.get("instance")?.jsonPrimitive?.content ?: UUID.randomUUID().toString()
        // Refresh once per process. Replaying a push must not re-register the same endpoint.
        if (instance == registeredInstance && client?.containsKey("active") == true) return
        if (client == null) checkNotNull(store.updateClient(state, buildJsonObject { put("instance", instance) }))
        UnifiedPush.register(context, instance = instance, vapid = state.relay?.vapid)
        registeredInstance = instance
    }

    // A failed rotation may have reached the relay. DELETE only affects its exact current URL.
    private fun JsonObject.endpoints() = get("previous")?.jsonArray.orEmpty() + listOfNotNull(get("endpoint"))

    private suspend fun disable(state: PushState) {
        val client = state.client ?: return
        for (url in client.endpoints()) requireNotNull(state.relay).updateEndpoint(url.jsonPrimitive.content, remove = true)
        checkNotNull(store.updateClient(state, null))
        UnifiedPush.unregister(context, client.getValue("instance").jsonPrimitive.content)
    }

    suspend fun endpoint(instance: String, endpoint: PushEndpoint?) = lock.withLock {
        val state = store.snapshot()
        val client = state.client ?: return@withLock
        if (client["instance"] != JsonPrimitive(instance)) return@withLock
        if (endpoint == null) {
            disable(state)
            return@withLock
        }
        validatePushEndpoint(endpoint.url, endpoint.pubKeySet?.pubKey, endpoint.pubKeySet?.auth)
        val pending = buildJsonObject {
            put("instance", instance)
            put("endpoint", endpoint.url)
            val previous = client.endpoints() - JsonPrimitive(endpoint.url)
            if (previous.isNotEmpty()) put("previous", JsonArray(previous))
            endpoint.pubKeySet?.let {
                put("p256dh", it.pubKey)
                put("auth", it.auth)
            }
        }
        if (client == pending + ("active" to JsonPrimitive(true))) return@withLock
        // Persist the rotation before DNS or HTTP. A disconnect or cancellation leaves it pending.
        val committed = store.updateClient(state, pending) ?: return@withLock
        publish(committed)
    }

    private suspend fun publish(state: PushState) {
        val pending = requireNotNull(state.client)
        val support = requireNotNull(state.relay).updateEndpoint(
            pending.getValue("endpoint").jsonPrimitive.content,
            p256dh = pending["p256dh"]?.jsonPrimitive?.content,
            auth = pending["auth"]?.jsonPrimitive?.content,
        )
        val client = buildJsonObject {
            if (support == EndpointSupport.SUPPORTED) (pending - "previous").forEach { (key, value) -> put(key, value) }
            else put("instance", pending.getValue("instance"))
            put("active", support == EndpointSupport.SUPPORTED)
        }
        checkNotNull(store.updateClient(state, client))
    }
}

internal fun decodeMessage(bytes: ByteArray): Map<String, String> {
    require(bytes.size <= 4096)
    val json = clientJson.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
    return json.mapValues { it.value.jsonPrimitive.content }
}

@AndroidEntryPoint
internal class DistributorService : PushService() {
    @Inject lateinit var channel: PushChannel
    @Inject lateinit var delivery: PushDelivery
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        io.launch { handlePush { channel.endpoint(instance, endpoint) } }
    }

    override fun onMessage(message: PushMessage, instance: String) {
        io.launch { handlePush { delivery.receive(decodeMessage(message.content), instance) } }
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) = onUnregistered(instance)

    override fun onUnregistered(instance: String) {
        io.launch { handlePush { channel.endpoint(instance, null) } }
    }
}
