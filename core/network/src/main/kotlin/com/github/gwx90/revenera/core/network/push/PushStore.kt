package com.github.gwx90.revenera.core.network.push

import android.content.Context
import android.util.AtomicFile
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

class PushState internal constructor(
    internal val generation: Long = 0,
    val relay: PushRelay? = null,
    internal val events: List<String> = emptyList(),
    // Only this installation's minimal runtime configuration. Never part of the sync payload.
    val client: JsonObject? = null,
)

class VerifiedPush internal constructor(val kind: String, val eventId: String, val count: Int)

private fun PushRelay.verify(message: Map<String, String>): VerifiedPush? {
    if (message.size != 4) return null
    val kind = message["kind"] ?: return null
    val id = message["eventId"] ?: return null
    val count = message["count"] ?: return null
    val signature = message["signature"] ?: return null
    if (kind != "follow_v1" && kind != "session_v1") return null
    if (!id.matches(Regex("[0-9a-f]{32}")) || !hex64.matches(signature)) return null
    if (!count.matches(Regex("0|[1-9][0-9]{0,2}")) || count.toInt() > 500) return null
    if (kind == "session_v1" && count != "0") return null

    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(secret.hexToByteArray(), "HmacSHA256"))
    val expected = mac.doFinal("$kind\n$id\n$count".encodeToByteArray())
    if (!MessageDigest.isEqual(expected, signature.hexToByteArray())) return null
    return VerifiedPush(kind, id, count.toInt())
}

/** Network operations run outside the lock. A result may commit only to its original pairing. */
@Singleton
class PushStore @Inject constructor(@ApplicationContext context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "revenera_push.json"))

    private val revision = MutableStateFlow(0L)
    private var unreadable = false

    /** A failed read is distinct from a successfully read, unpaired installation. */
    val states = revision.map { withSnapshot { it } }

    suspend fun snapshot(): PushState = locked { it }

    /** Clearing also advances the generation so a pending old pairing cannot restore credentials. */
    suspend fun replace(expected: PushState, relay: PushRelay?, client: JsonObject? = null): Boolean = locked { current ->
        if (expected.generation != current.generation) return@locked false
        require(relay != null || client == null)
        write(PushState(current.generation + 1, relay, client = client))
        revision.value++
        true
    }

    /** A late distributor callback may not replace a newer endpoint or reset the replay window. */
    suspend fun updateClient(expected: PushState, client: JsonObject?): PushState? = locked { current ->
        if (current.relay == null || current.generation != expected.generation ||
            current.client != expected.client
        ) return@locked null
        val committed = PushState(current.generation, current.relay, current.events, client)
        write(committed)
        revision.value++
        committed
    }

    suspend fun accept(expected: PushState, message: Map<String, String>): VerifiedPush? = locked { current ->
        if (expected.generation != current.generation || expected.client != current.client) return@locked null
        val event = current.relay?.verify(message) ?: return@locked null
        if (event.eventId in current.events) return@locked null
        write(PushState(current.generation, current.relay, (current.events + event.eventId).takeLast(64), current.client))
        event
    }

    private suspend fun <T> locked(action: suspend (PushState) -> T): T =
        withSnapshot { action(it.getOrThrow()) }

    private suspend fun <T> withSnapshot(action: suspend (Result<PushState>) -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            val result = try {
                Result.success(read())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            // Wake existing collectors on loss or recovery, even when a strict read discovered it.
            if (unreadable != result.isFailure) {
                unreadable = result.isFailure
                revision.value++
            }
            action(result)
        }
    }

    private fun read(): PushState {
        val bytes = try {
            file.openRead().use {
                if (it.channel.size() > MAX_BYTES) throw IOException("Push state too large")
                it.readNBytes(MAX_BYTES)
            }
        } catch (e: FileNotFoundException) {
            if (file.baseFile.exists()) throw e
            return PushState()
        }
        val json = parseObject(bytes.decodeToString())
        val generation = json.getValue("generation").jsonPrimitive.long
        if ("endpoint" !in json) {
            require(json.size == 1)
            return PushState(generation)
        }
        val relay = PushRelay(
            json.string("endpoint"), json.string("pin"), json.string("secret"), json.string("installation"),
            if ("project" in json) json.string("project") else null,
            if ("vapid" in json) json.string("vapid") else null,
        )
        val events = json.getValue("events").jsonArray.takeLast(64).map { it.jsonPrimitive.content }
        val client = json[relay.clientKey]?.takeUnless { it == JsonNull }?.jsonObject
        return PushState(generation, relay, events, client)
    }

    private val PushRelay.clientKey: String get() = if (project == null) "unifiedPush" else "androidClient"

    private suspend fun write(state: PushState) {
        val bytes = buildJsonObject {
            put("generation", state.generation)
            state.relay?.let { relay ->
                put("endpoint", relay.endpoint)
                put("pin", relay.pin)
                put("secret", relay.secret)
                put("installation", relay.installation)
                relay.project?.let { put("project", it) }
                relay.vapid?.let { put("vapid", it) }
                state.client?.let { put(relay.clientKey, it) }
                put("events", buildJsonArray { state.events.forEach { add(JsonPrimitive(it)) } })
            }
        }.toString().encodeToByteArray()
        require(bytes.size <= MAX_BYTES)
        val context = currentCoroutineContext()
        context.ensureActive()
        val out = file.startWrite()
        try {
            out.write(bytes)
            context.ensureActive()
            file.finishWrite(out)
        } catch (e: Throwable) {
            file.failWrite(out)
            throw e
        }
    }

    private companion object {
        const val MAX_BYTES = 16 * 1024
        val mutex = Mutex()
    }
}
