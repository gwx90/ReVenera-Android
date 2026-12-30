package com.github.gwx90.revenera.push

import android.content.Context
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.model.FollowMode
import com.github.gwx90.revenera.core.network.push.PushStore
import com.github.gwx90.revenera.feature.follow.FollowCheckWorker
import com.github.gwx90.revenera.feature.follow.FollowNotifier
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonPrimitive

/** The worker fetches changes itself. Neither the notification nor WorkData carries the message. */
internal class PushDelivery @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val store: PushStore,
    private val implicit: ImplicitDataStore,
    private val settings: AppSettingsStore,
    private val notifier: FollowNotifier,
) {
    suspend fun receive(data: Map<String, String>, instance: String? = null) {
        val state = store.snapshot()
        val relay = state.relay ?: return
        val policy = implicit.current()
        // A preview needs a live channel but does not read subscriptions or schedule a sync.
        val preview = data["kind"] == "follow_v1" && data["count"] == "0"
        if (!preview) {
            val subscribed = policy.enabledFollowSources(relay.installation).isNotEmpty() ||
                !policy.dynamicFollowSources[relay.installation].isNullOrEmpty()
            if (!subscribed || settings.current().followUpdatesFolder == null) return
        }
        if (instance != null) {
            if (policy.follow.mode != FollowMode.SELF_HOSTED || !policy.follow.unifiedPush ||
                state.client?.get("instance") != JsonPrimitive(instance) ||
                state.client?.get("active") != JsonPrimitive(true)
            ) return
        } else if (policy.follow.mode != FollowMode.PRIVATE_FCM || relay.project == null ||
            state.client?.containsKey("fid") != true
        ) return
        val event = store.accept(state, data) ?: return
        if (preview) {
            notifier.notifyTest()
            return
        }
        // session_v1 has no source key. Only a fresh check can confirm a current session.
        FollowCheckWorker.onPush(context, session = event.kind == "session_v1")
    }
}

// Services must not surface malformed input, secrets or upstream exceptions in crash logs.
internal suspend inline fun handlePush(block: () -> Unit) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // A signed future event or periodic sync can still refresh the library.
    }
}
