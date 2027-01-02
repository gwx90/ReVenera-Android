package com.github.gwx90.revenera.core.network

import android.content.Context
import android.security.NetworkSecurityPolicy
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.brotli.BrotliInterceptor

data class HttpResponse(
    val statusCode: Int,
    val headers: Map<String, List<String>>,
    val bodyBytes: ByteArray,
    val finalUrl: String,
)

interface OkHttpClientProvider {
    suspend fun currentClient(): OkHttpClient
}

class ReVeneraHttpClientFactory @Inject constructor(
    private val appSettingsStore: AppSettingsStore,
    private val implicitDataStore: ImplicitDataStore,
    private val cookieJar: RoomCookieJar,
    @ApplicationContext context: Context,
) : OkHttpClientProvider {
    private val engine by lazy { embeddedEngine(context) }

    private data class Snapshot(val config: NetworkConfig, val client: OkHttpClient)

    @Volatile
    private var current: Snapshot? = null
    private val lock = Any()

    override suspend fun currentClient(): OkHttpClient =
        clientFor(NetworkConfig.read(appSettingsStore, implicitDataStore))

    internal fun clientFor(config: NetworkConfig): OkHttpClient {
        current?.takeIf { it.config == config }?.let { return it.client }
        return synchronized(lock) {
            current?.takeIf { it.config == config }?.client
                ?: build(config).also { current = Snapshot(config, it) }
        }
    }

    fun build(config: NetworkConfig): OkHttpClient {
        val parsedProxy = ProxySpecParser.parse(config.proxy)
        return OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .cookieJar(cookieJar)
            .proxySelector(ReVeneraProxySelector(parsedProxy))
            .proxyAuthenticator(ReVeneraProxyAuthenticator(parsedProxy))
            .dns(OverrideDns(config.enableDnsOverrides, config.dnsOverrides))
            .sourceUserAgent(config.userAgent)
            .apply {
                if (config.transportRoute(cronetAvailable = true) == HttpTransportRoute.CRONET_H3) {
                    engine?.let {
                        addInterceptor(CronetTransport(cookieJar, parsedProxy.mode == ProxyMode.DIRECT, exchange = it::exchange))
                    }
                }
            }
            .addInterceptor(BrotliInterceptor)
            .also { ReVeneraTlsConfigurator.apply(it, config) }
            .build()
    }
}

internal fun defaultCleartextPermitted(host: String): Boolean = try {
    // The plain JVM Android stub can return null or throw instead of supplying a policy.
    val policy: NetworkSecurityPolicy? = NetworkSecurityPolicy.getInstance()
    policy?.isCleartextTrafficPermitted(host) ?: true
} catch (_: LinkageError) {
    true
} catch (_: RuntimeException) {
    true
}

internal fun HttpUrl.upgradeBlockedCleartext(cleartextPermitted: (String) -> Boolean): HttpUrl =
    if (!isHttps && scheme == "http" && port == 80 && !cleartextPermitted(host)) {
        newBuilder().scheme("https").port(443).build()
    } else this

class ReVeneraHttpClient internal constructor(
    private val clientProvider: OkHttpClientProvider,
    private val cache: MemoryResponseCache,
    private val cloudflare: CloudflareChallengeCoordinator,
    private val cleartextPermitted: (String) -> Boolean,
) {
    @Inject constructor(
        clientProvider: OkHttpClientProvider,
        cache: MemoryResponseCache,
        cloudflare: CloudflareChallengeCoordinator,
    ) : this(clientProvider, cache, cloudflare, ::defaultCleartextPermitted)

    suspend fun request(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        cacheTimeSeconds: Long? = null,
        followRedirects: Boolean = true,
        pendingCookies: CookieJar? = null,
        sourceScope: String? = null,
    ): HttpResponse = withContext(Dispatchers.IO) {
        val normalizedMethod = method.uppercase()
        val cleanHeaders = headers.filterKeys { !it.equals("cache-time", ignoreCase = true) }
        val ttlSeconds = cacheTimeSeconds ?: cacheTimeFromHeader(headers)
        val cacheable = pendingCookies == null && normalizedMethod == "GET" && followRedirects && ttlSeconds > 0
        suspend fun scopedClient(): OkHttpClient {
            val current = clientProvider.currentClient()
            return if (pendingCookies == null) current else current.newBuilder().cookieJar(pendingCookies).build()
        }
        val client = scopedClient()
        val target = url.toHttpUrl().upgradeBlockedCleartext(cleartextPermitted)
        val targetUrl = target.toString()
        fun keyFor(cookies: List<Cookie>) = ResponseCacheKey.forRequest(normalizedMethod, targetUrl, cleanHeaders, cookies).copy(sourceScope = sourceScope)

        var cacheKey: ResponseCacheKey? = null
        var cookiesChanged = false
        var requestClient = client
        if (cacheable) {
            val jar = client.cookieJar
            var cookies = jar.loadForRequest(target).toList()
            fun pinnedClient() = client.withCookies(target, cookies) { cookiesChanged = true }
            var key = keyFor(cookies)
            cache.get(key)?.let { return@withContext it.toHttpResponse(targetUrl) }
            val stale = cache.getStale(key)
            if (stale != null) {
                val valid = tryConditionalHead(pinnedClient(), target, cleanHeaders, stale)
                // HEAD may rotate the session, even on a failed validation.
                cookies = jar.loadForRequest(target).toList()
                val nextKey = keyFor(cookies)
                if (valid && !cookiesChanged && nextKey == key) {
                    cache.refresh(key, ttlSeconds)
                    return@withContext stale.toHttpResponse(targetUrl)
                }
                key = nextKey
                cookiesChanged = false
            }
            cacheKey = key
            requestClient = pinnedClient()
        }

        val response = execute(requestClient, normalizedMethod, target, cleanHeaders, body, followRedirects)
        cloudflare.retryIfChallenged(response) {
            execute(scopedClient(), normalizedMethod, target, cleanHeaders, body, followRedirects)
        }?.let { return@withContext it }
        // Redirects can restore the original URL and cookies. Also check for concurrent account changes.
        if (cacheKey != null && !cookiesChanged && response.statusCode in 200..399 &&
            response.finalUrl == targetUrl && "set-cookie" !in response.headers &&
            keyFor(client.cookieJar.loadForRequest(target).toList()) == cacheKey
        ) {
            cache.put(
                key = cacheKey,
                statusCode = response.statusCode,
                headers = response.headers,
                bodyBytes = response.bodyBytes,
                ttlSeconds = ttlSeconds,
            )
        }
        response
    }

    fun invalidateCache(url: String? = null) =
        cache.invalidate(url?.toHttpUrlOrNull()?.upgradeBlockedCleartext(cleartextPermitted)?.toString() ?: url)

    private suspend fun tryConditionalHead(
        client: OkHttpClient,
        url: HttpUrl,
        headers: Map<String, String>,
        stale: CachedResponse,
    ): Boolean {
        val request = Request.Builder()
            .url(url)
            .headers(headers.toOkHttpHeaders())
            .head()
        return try {
            client.newBuilder().followRedirects(true).build().read(request) { response ->
                val responseHeaders = response.headers.toHeaderMap()
                response.isSuccessful && response.request.url == url && "set-cookie" !in responseHeaders &&
                    cache.hasSameValidationHeaders(stale.headers, responseHeaders)
            }
        } catch (_: IOException) {
            false
        }
    }

    private suspend fun execute(
        client: OkHttpClient,
        method: String,
        url: HttpUrl,
        headers: Map<String, String>,
        body: ByteArray?,
        followRedirects: Boolean,
    ): HttpResponse {
        val mediaType = headers.entries.firstOrNull { it.key.equals("Content-Type", true) }
            ?.value?.toMediaTypeOrNull() ?: "application/octet-stream".toMediaType()
        val requestBody = body?.toRequestBody(mediaType)
            ?: if (method in METHODS_REQUIRING_BODY) ByteArray(0).toRequestBody(mediaType) else null
        val request = Request.Builder()
            .url(url)
            .headers(headers.toOkHttpHeaders())
            .method(method, requestBody)
        val effectiveClient = if (followRedirects) client else client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        return effectiveClient.read(request, body, followRedirects) { response ->
            HttpResponse(
                statusCode = response.code,
                headers = response.headers.toHeaderMap(),
                bodyBytes = response.body.bytes(),
                finalUrl = response.request.url.toString(),
            )
        }
    }

    private suspend fun <T> OkHttpClient.read(
        request: Request.Builder,
        body: ByteArray? = null,
        followRedirects: Boolean = true,
        consume: (Response) -> T,
    ): T {
        val context = currentCoroutineContext()
        // An idle child completes on cancellation even while the IO coroutine is blocked in execute/bytes.
        val signal = Job(context.job)
        try {
            val call = newCall(request.tag(CookieJar::class.java, cookieJar)
                .tag(TransportOptions::class.java, TransportOptions(body, followRedirects, signal)).build())
            signal.invokeOnCompletion { cause -> if (cause != null) call.cancel() }
            return call.execute().use(consume)
        } finally {
            signal.complete()
            context.ensureActive() // Prefer the caller's cancellation over a socket or interceptor failure.
        }
    }

    private fun cacheTimeFromHeader(headers: Map<String, String>): Long =
        when (val value = headers.entries.firstOrNull { it.key.equals("cache-time", true) }?.value?.trim()?.lowercase()) {
            "no", "none", "0" -> 0L
            "long" -> LONG_CACHE_SECONDS
            else -> value?.toLongOrNull()?.coerceAtLeast(0L) ?: DEFAULT_CACHE_SECONDS
        }

    private fun CachedResponse.toHttpResponse(fallbackUrl: String): HttpResponse = HttpResponse(
        statusCode = statusCode,
        headers = headers,
        bodyBytes = bodyBytes,
        finalUrl = fallbackUrl,
    )

    companion object {
        private const val DEFAULT_CACHE_SECONDS = 5L
        private const val LONG_CACHE_SECONDS = 6L * 60L * 60L
        private val METHODS_REQUIRING_BODY = setOf("POST", "PUT", "PATCH")
    }
}

// Pin only the initial exchange to the cache lookup. Redirects and writes use the live jar.
private fun OkHttpClient.withCookies(target: HttpUrl, cookies: List<Cookie>, onChange: () -> Unit): OkHttpClient {
    val delegate = cookieJar
    return newBuilder().cookieJar(object : CookieJar {
        private var first = true

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val useSnapshot = first && url == target
            first = false
            if (useSnapshot) return cookies
            val live = delegate.loadForRequest(url)
            if (live != cookies) onChange()
            return live
        }

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            first = false
            onChange()
            delegate.saveFromResponse(url, cookies)
        }
    }).build()
}

private fun Map<String, String>.toOkHttpHeaders(): okhttp3.Headers = okhttp3.Headers.Builder()
    .also { builder -> forEach { (name, value) -> builder.add(name, value) } }
    .build()

private fun okhttp3.Headers.toHeaderMap(): Map<String, List<String>> =
    toMultimap().mapKeys { it.key.lowercase() }.mapValues { it.value.toList() }
