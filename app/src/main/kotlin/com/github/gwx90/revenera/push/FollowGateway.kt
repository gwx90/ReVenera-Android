package com.github.gwx90.revenera.push

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.activity.result.contract.ActivityResultContract
import com.github.gwx90.revenera.core.model.DynamicEntry
import com.github.gwx90.revenera.core.model.DynamicResult
import com.github.gwx90.revenera.core.model.FollowCapabilities
import com.github.gwx90.revenera.core.model.FollowMode
import com.github.gwx90.revenera.core.model.FollowSource
import com.github.gwx90.revenera.core.model.FollowSourceRegistration
import com.github.gwx90.revenera.core.model.FollowSubscription
import com.github.gwx90.revenera.core.model.FollowTestResult
import com.github.gwx90.revenera.core.network.push.PushInvitation
import com.github.gwx90.revenera.core.network.push.PushState
import com.github.gwx90.revenera.core.network.push.PushStore
import com.github.gwx90.revenera.feature.follow.FollowConnection
import com.github.gwx90.revenera.feature.follow.FollowNotifier
import com.github.gwx90.revenera.feature.follow.FollowPairing
import com.github.gwx90.revenera.feature.follow.FollowPushGateway
import com.github.gwx90.revenera.feature.follow.FollowSourceRegistrar
import com.github.gwx90.revenera.feature.follow.FollowSyncResult
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

internal fun interface PushStartup {
    fun start()
}

@Module
@InstallIn(SingletonComponent::class)
internal interface FollowBindings {
    @Binds fun startup(impl: FollowGateway): PushStartup
    @Binds fun gateway(impl: FollowGateway): FollowPushGateway
    @Binds fun sourceRegistration(impl: FollowSourceRegistrar): FollowSourceRegistration
    @Binds fun notifier(impl: FollowNotifications): FollowNotifier
}

@OptIn(ExperimentalSerializationApi::class)
internal val clientJson = Json {
    maxNestingDepth = 16
    exceptionsWithDebugInfo = false
}

internal object InviteScanner : ActivityResultContract<Unit, String?>() {
    override fun createIntent(context: Context, input: Unit) = Intent(context, InviteScanActivity::class.java)

    override fun parseResult(resultCode: Int, intent: Intent?): String? =
        if (resultCode == InviteScanActivity.SCANNED) intent?.getStringExtra(Intent.EXTRA_TEXT)?.takeIf(::fits)
        else null

    fun fits(text: String) = text.length in 1..1024 && text.encodeToByteArray().size <= 1024
}

@Singleton
internal class FollowGateway(
    private val store: PushStore,
    private val channel: PushChannel,
    private val register: suspend (PushState) -> String,
) : FollowPushGateway, PushStartup {
    @Inject constructor(store: PushStore, channel: PushChannel) : this(store, channel, channel::register)

    private val lock = Mutex()
    override val scanner = InviteScanner
    override val serverMode = channel.mode
    // Only observers may degrade to no usable identity. Pairing and device operations read strictly.
    override val connection = store.states.map { result ->
        val state = result.getOrElse {
            // Never log the exception message or snapshot contents.
            Log.w("FollowGateway", "Push snapshot unavailable (${it.javaClass.simpleName})")
            return@map FollowConnection()
        }
        FollowConnection(state.relay?.installation, state.client?.get("active") == JsonPrimitive(true))
    }.distinctUntilChanged()

    override suspend fun pairedInstallation() = store.snapshot().relay?.installation

    override fun start() = channel.start(lock)

    override fun parseInvite(raw: String): FollowPairing {
        val invitation = PushInvitation.parse(raw)
        return FollowPairing(invitation.endpoint) { document ->
            lock.withLock {
                val previous = store.snapshot()
                check(previous.relay == null)
                val (relay, config) = channel.pair(invitation, document)
                check(store.replace(previous, relay, config))
                relay.installation
            }
        }
    }

    private suspend fun paired(installation: String): PushState =
        store.snapshot().also { check(it.relay?.installation == installation) }

    override suspend fun sendTest(installation: String): FollowTestResult = lock.withLock {
        val state = paired(installation)
        val relay = requireNotNull(state.relay)
        val ready = if (relay.project == null) {
            state.client?.get("active") == JsonPrimitive(true)
        } else {
            state.client?.containsKey("fid") == true
        }
        if (ready) relay.sendTest() else FollowTestResult.UNAVAILABLE
    }

    override suspend fun capabilities(installation: String): FollowCapabilities = lock.withLock {
        requireNotNull(paired(installation).relay).capabilities()
    }

    override suspend fun syncDynamic(
        installation: String,
        revision: Long,
        entries: List<DynamicEntry>,
    ): DynamicResult = lock.withLock {
        val state = paired(installation)
        val relay = requireNotNull(state.relay)
        val fid = state.client?.get("fid")?.jsonPrimitive?.content
        // Acquiring an FID must never publish an empty built-in roster, nor should cleanup acquire one.
        if (serverMode == FollowMode.PRIVATE_FCM && fid == null && entries.isEmpty()) {
            return@withLock DynamicResult(revision, emptySet(), emptyMap(), emptyMap())
        }
        relay.syncDynamic(fid ?: register(state), revision, entries)
    }

    override suspend fun sync(
        installation: String,
        sources: Map<FollowSource, FollowSubscription>,
        unifiedPush: Boolean,
    ): FollowSyncResult = lock.withLock {
        val state = paired(installation)
        decodeSync(channel.sync(state, sources, unifiedPush), sources)
    }

    override suspend fun forgetLocal(installation: String) = lock.withLock {
        val state = paired(installation)
        // Only SDK cleanup is best effort. Never suppress cancellation or a failed pairing update.
        handlePush { channel.forgetLocal() }
        check(store.replace(state, null))
    }

    override suspend fun unsubscribe(installation: String, forget: Boolean) = lock.withLock {
        val state = paired(installation)
        channel.unsubscribe(state, forget)
        if (forget) check(store.replace(state, null))
    }
}

internal fun decodeSync(reply: JsonObject, sent: Map<FollowSource, FollowSubscription>): FollowSyncResult {
    val changes = reply["changes"]?.jsonObject.orEmpty()
    val sources = reply["sources"]?.jsonObject.orEmpty()
    val issues = reply["issues"]
    val expired = sent.keys.filterTo(mutableSetOf()) { source ->
        sources[source.key]?.jsonObject?.get("expired") == JsonPrimitive(true) ||
            (issues as? JsonObject)?.get(source.key) == JsonPrimitive("login")
    }
    val failed = when (issues) {
        is JsonObject -> issues.keys
        is JsonArray -> issues.map { it.jsonPrimitive.content }
        null -> emptyList()
        else -> error("Invalid relay status")
    }
    return FollowSyncResult(
        changes = sent.mapValues { (source, subscription) ->
            val updates = changes[source.key]?.jsonObject.orEmpty()
            subscription.ids.mapNotNull { id ->
                updates[id]?.let { id to it.jsonPrimitive.long }
            }.toMap()
        },
        failedSources = sent.keys.filterTo(mutableSetOf()) { it !in expired && it.key in failed },
        expiredSources = expired,
    )
}
