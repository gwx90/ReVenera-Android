package com.github.gwx90.revenera.core.network.push

import com.github.gwx90.revenera.core.model.FollowInvite
import com.github.gwx90.revenera.core.model.FollowSource
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal val hex64 = Regex("[0-9a-f]{64}")
private val registrationId = Regex("[A-Za-z0-9_-]{22}")

internal fun JsonObject.string(key: String): String =
    requireNotNull((get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content)

class PushInvitation private constructor(private val invite: FollowInvite, private val deadline: Instant) {
    val endpoint: String get() = invite.endpoint
    private val redeemed = AtomicBoolean()

    internal fun claim(): FollowInvite {
        require(Instant.now() < deadline && redeemed.compareAndSet(false, true)) { "Expired or used invitation" }
        return invite
    }

    companion object {
        fun parse(text: String): PushInvitation = parse(text, Instant.now())

        internal fun parse(text: String, scannedAt: Instant): PushInvitation {
            require(text.length <= 1024 && text.encodeToByteArray().size <= 1024)
            val json = parseObject(text)
            require(json.size == 4 && json["v"] == JsonPrimitive(1))
            val invite = FollowInvite(json.string("endpoint"), json.string("pin"), json.string("code"))
            relayOrigin(invite.endpoint)
            require(hex64.matches(invite.pin) && hex64.matches(invite.code))
            // V1 has no issue time. The server enforces the actual single-use, five-minute TTL.
            return PushInvitation(invite, scannedAt.plusSeconds(300))
        }
    }
}

class PushSubscription(val ids: List<String>, val token: String = "") {
    internal fun encode(source: FollowSource) = buildJsonObject {
        require(ids.size <= 500 && ids.all { id ->
            id.length <= 150 && source.normalize(
                if (source == FollowSource.EHENTAI) "https://e-hentai.org/g/$id" else id,
            ) == id
        })
        require(token.isEmpty() || ids.isNotEmpty())
        require(when (source) {
            FollowSource.PICACG -> ids.isEmpty() || token.matches(Regex("[A-Za-z0-9._~-]{16,4096}"))
            FollowSource.COPY -> token.matches(Regex("[A-Za-z0-9._~+/=\\-]{0,4096}"))
            else -> token.isEmpty()
        })
        put("ids", buildJsonArray { ids.forEach { add(JsonPrimitive(it)) } })
        put("token", token)
    }
}

enum class PushTestResult { SENT, UNAVAILABLE, RATE_LIMITED, UPSTREAM_FAILED }

enum class EndpointSupport { SUPPORTED, POLL_ONLY }

/** One installation is bound to one relay origin, TLS identity and secret. */
class PushRelay internal constructor(
    val endpoint: String,
    internal val pin: String,
    internal val secret: String,
    val installation: String,
    val project: String?,
    val vapid: String? = null,
) {
    init {
        if (vapid != null) {
            require(project == null && vapid.length == 87)
            val point = Base64.getUrlDecoder().decode(vapid)
            require(point.size == 65 && point[0] == 4.toByte())
            require(Base64.getUrlEncoder().withoutPadding().encodeToString(point) == vapid)
        }
        require(hex64.matches(pin) && hex64.matches(secret) && registrationId.matches(installation))
        require(project == null || project.matches(Regex("[a-z][a-z0-9-]{4,28}[a-z0-9]")))
    }

    private val transport = RelayTransport(relayOrigin(endpoint), pin)

    suspend fun sendTest(): PushTestResult = try {
        transport.send("/v1/test", JsonObject(emptyMap()), secret, expectedStatus = 202)
        PushTestResult.SENT
    } catch (e: RelayHttpException) {
        when (e.status) {
            409 -> if (e.reason == "rate_limited") PushTestResult.RATE_LIMITED else PushTestResult.UNAVAILABLE
            502 -> PushTestResult.UPSTREAM_FAILED
            else -> throw e
        }
    }

    suspend fun sync(
        sources: Map<FollowSource, PushSubscription>,
        firebaseInstallation: String? = null,
    ): JsonObject {
        val registration = if (project == null) installation else requireNotNull(firebaseInstallation)
        require(registrationId.matches(registration))
        require(sources.values.sumOf { it.ids.size } <= 500)
        val body = buildJsonObject {
            put("registration", registration)
            put("sources", buildJsonObject {
                sources.forEach { (source, subscription) -> put(source.key, subscription.encode(source)) }
            })
        }
        return transport.send("/v2/sync", body, secret)
    }

    suspend fun updateEndpoint(
        url: String,
        remove: Boolean = false,
        p256dh: String? = null,
        auth: String? = null,
    ): EndpointSupport {
        require(project == null)
        validatePushEndpoint(url, p256dh, auth)
        checkPushEndpoint(url)
        val body = buildJsonObject {
            put("registration", installation)
            put("endpoint", url)
            if (p256dh != null && auth != null) {
                put("p256dh", p256dh)
                put("auth", auth)
            }
        }
        return try {
            transport.send("/v2/push-endpoint", body, secret, if (remove) "DELETE" else "POST")
            EndpointSupport.SUPPORTED
        } catch (e: RelayHttpException) {
            when (e.status) {
                404, 405, 501 -> EndpointSupport.POLL_ONLY
                else -> throw e
            }
        }
    }

    companion object {
        suspend fun pair(invitation: PushInvitation): PushRelay {
            val invite = invitation.claim()
            val transport = RelayTransport(relayOrigin(invite.endpoint), invite.pin)
            val reply = transport.send("/v2/pair", buildJsonObject { put("code", invite.code) })
            val project = when (reply.string("transport")) {
                "poll" -> null
                "fcm" -> reply.string("project")
                else -> throw IllegalArgumentException("Unknown relay transport")
            }
            val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val installation = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
            val vapid = if ("vapid" in reply) reply.string("vapid") else null
            return PushRelay(invite.endpoint, invite.pin, reply.string("secret"), installation, project, vapid)
        }
    }
}
