package com.github.gwx90.revenera.core.network.push

import java.io.IOException
import java.net.Proxy
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class RelayHttpException(val status: Int, val reason: String? = null) : IOException("Relay HTTP $status")

@OptIn(ExperimentalSerializationApi::class)
private val pushJson = Json {
    maxNestingDepth = 16
    exceptionsWithDebugInfo = false
}

internal fun parseObject(raw: String): JsonObject = try {
    pushJson.parseToJsonElement(raw).jsonObject
} catch (_: IllegalArgumentException) {
    throw IllegalArgumentException("Invalid push JSON")
} catch (_: IllegalStateException) {
    throw IllegalArgumentException("Expected push object")
}

/** The original self-hosted server uses a self-signed leaf. Its pin covers DER, not SPKI. */
private class RelayTrust(pin: String) : X509TrustManager {
    private val expected = pin.hexToByteArray()

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        val leaf = chain.firstOrNull() ?: throw CertificateException("Missing relay certificate")
        leaf.checkValidity()
        val actual = MessageDigest.getInstance("SHA-256").digest(leaf.encoded)
        if (!MessageDigest.isEqual(expected, actual)) throw CertificateException("Relay certificate mismatch")
    }

    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
        throw CertificateException("Client certificates unsupported")
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

internal class RelayTransport(private val origin: HttpUrl, pin: String) {
    private val client by lazy {
        val trust = RelayTrust(pin)
        val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        OkHttpClient.Builder()
            .sslSocketFactory(context.socketFactory, trust)
            // The QR binds this exact host to the leaf checked in the TLS handshake.
            .hostnameVerifier { host, _ -> host == origin.host }
            .proxy(Proxy.NO_PROXY)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    suspend fun send(
        path: String,
        body: JsonObject,
        secret: String? = null,
        method: String = "POST",
        expectedStatus: Int? = null,
    ): JsonObject = withContext(Dispatchers.IO) {
        val bytes = body.toString().encodeToByteArray()
        require(bytes.size <= 96 * 1024)
        val request = Request.Builder().url(origin.newBuilder().encodedPath(path).build())
            .method(method, bytes.toRequestBody("application/json".toMediaType()))
            .apply { if (secret != null) header("Authorization", "Bearer $secret") }
            .build()
        val call = client.newCall(request)
        val signal = Job(coroutineContext.job)
        signal.invokeOnCompletion { if (it != null) call.cancel() }
        try {
            ensureActive()
            call.execute().use { response ->
                if (response.code == 409 && path == "/v1/test") {
                    val error = response.body.byteStream().readNBytes(1025)
                    val reason = if (error.size in 1..1024) try {
                        parseObject(error.decodeToString())["reason"] as? JsonPrimitive
                    } catch (_: IllegalArgumentException) {
                        null
                    } else null
                    throw RelayHttpException(409, reason?.content?.takeIf { it == "rate_limited" || it == "unavailable" })
                }
                if (!response.isSuccessful || expectedStatus != null && response.code != expectedStatus) {
                    throw RelayHttpException(response.code)
                }
                val data = response.body.byteStream().readNBytes(MAX_RESPONSE + 1)
                if (data.size > MAX_RESPONSE) throw IOException("Relay response too large")
                if (data.isEmpty()) JsonObject(emptyMap()) else parseObject(data.decodeToString())
            }
        } finally {
            signal.complete()
            ensureActive()
        }
    }

    private companion object {
        const val MAX_RESPONSE = 128 * 1024
    }
}
