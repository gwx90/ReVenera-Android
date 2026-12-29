package com.github.gwx90.revenera.core.network

import java.net.Proxy
import java.net.ProxySelector
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.brotli.BrotliInterceptor
import okio.Buffer
import org.chromium.net.UrlRequest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ReVeneraHttpClientTest {
    private lateinit var server: MockWebServer
    private lateinit var client: ReVeneraHttpClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val http = OkHttpClient.Builder()
            .addInterceptor(BrotliInterceptor)
            .sourceUserAgent("TestAgent/1")
            .build()
        client = clientFor(http, MemoryResponseCache())
    }

    @After
    fun tearDown() = server.close()

    @Test
    fun blockedHttpUsesHttpsBeforeCookiesAgentAndCacheLookup() = runBlocking {
        val secure = Cookie.Builder().hostOnlyDomain("images.example").secure()
            .name("cf_clearance").value("test").build()
        val jar = object : CookieJar {
            override fun loadForRequest(url: HttpUrl) = listOf(secure).filter { it.matches(url) }
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
        }
        val requests = mutableListOf<Request>()
        val transport = CronetTransport(jar, direct = false) { request, _ ->
            requests += request
            Response.Builder().request(request).protocol(Protocol.QUIC).code(200)
                .message("OK").body("page".toResponseBody()).build()
        }
        val http = OkHttpClient.Builder().cookieJar(jar).sourceUserAgent("WebView/1")
            .addInterceptor(transport).addInterceptor { error("unexpected cleartext request") }.build()
        val api = clientFor(http, MemoryResponseCache(), cleartextPermitted = { false })
        val legacy = "http://images.example:80/a%20b.jpg?q=1%2F2"
        val target = "https://images.example/a%20b.jpg?q=1%2F2"
        for (url in listOf(legacy, target, legacy)) {
            assertEquals(target, api.request("GET", url).finalUrl)
        }
        assertEquals("cf_clearance=test", requests.single().header("Cookie"))
        assertEquals("WebView/1", requests.single().header("User-Agent"))
        api.invalidateCache(legacy)
        api.request("GET", target)
        assertEquals(2, requests.size)
    }

    @Test
    fun allowedLocalHttpAndCustomPortsStayUnchanged() = runBlocking {
        val http = OkHttpClient.Builder().addInterceptor {
            Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("local".toResponseBody()).build()
        }.build()
        val allowed = listOf("localhost", "127.0.0.1", "nas.local", "nas.lan", "nas.home.arpa", "10.0.2.2")
        val api = clientFor(http, MemoryResponseCache(), cleartextPermitted = { it in allowed })
        for (url in allowed.map { "http://$it/page" } + "http://example.com:8080/page") {
            assertEquals(url, api.request("GET", url).finalUrl)
        }
    }

    @Test
    fun cronetUpgradesBlockedCdnRedirectButNeverReplaysASelfDowngrade() = runBlocking {
        val sent = mutableListOf<String>()
        val transport = CronetTransport(CookieJar.NO_COOKIES, direct = false, cleartextPermitted = { false }) { request, _ ->
            sent += request.url.toString()
            val response = Response.Builder().request(request).protocol(Protocol.QUIC)
                .message("").body("".toResponseBody())
            when (request.url.encodedPath) {
                "/go" -> response.code(302).header("Location", "http://cdn.example/img.jpg")
                "/x" -> response.code(302).header("Location", "http://origin.example/x")
                else -> {
                    assertNull(request.header("Authorization"))
                    response.code(200)
                }
            }.build()
        }
        val http = OkHttpClient.Builder().addInterceptor(transport).addInterceptor {
            assertEquals("http://origin.example/x", it.request().url.toString())
            assertNull(it.request().header("Authorization"))
            throw java.io.IOException("blocked downgrade")
        }.build()
        val api = clientFor(http, MemoryResponseCache())
        val auth = mapOf("Authorization" to "demo")
        val start = "https://origin.example/go"
        val self = "https://origin.example/x"
        val target = "https://cdn.example/img.jpg"
        assertEquals(target, api.request("GET", start, auth).finalUrl)
        val failure = runCatching { api.request("GET", self, auth) }.exceptionOrNull()
        assertEquals("blocked downgrade", failure?.message)
        assertEquals(listOf(start, target, self), sent)
    }

    @Test
    fun okHttpChoosesAgentAfterCookiesAndDoesNotForwardCallerCredentials() {
        val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
            .sourceUserAgent("WebView/1").build()
        MockWebServer().use { other ->
            other.start()
            val target = other.url("/end")
            server.enqueue(MockResponse.Builder().code(302).addHeader("Location", target.toString()).build())
            other.enqueue(MockResponse.Builder().body("ok").build())
            http.newCall(Request.Builder().url(server.url("/first")).header("Authorization", "demo")
                .header("Cookie", "sid=1; cf_clearance=test").header("Proxy-Authorization", "test")
                .build()).execute().close()
            val first = server.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals("WebView/1", first.headers["User-Agent"])
            assertEquals("sid=1; cf_clearance=test", first.headers["Cookie"])
            val redirected = other.takeRequest(2, TimeUnit.SECONDS)!!
            assertNull(redirected.headers["Cookie"])
            assertNull(redirected.headers["Authorization"])
            assertNull(redirected.headers["Proxy-Authorization"])
            assertTrue(redirected.headers["User-Agent"]!!.contains("Windows NT 10.0"))
        }
    }

    @Test
    fun okHttpRedirectUsesTheTargetJarEvenWhenCallerSetCookies() {
        val jar = object : CookieJar {
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
            override fun loadForRequest(url: HttpUrl) = if (url.port == server.port) emptyList()
                else listOf(Cookie.Builder().hostOnlyDomain(url.host).name("cf_clearance").value("target").build())
        }
        val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).cookieJar(jar)
            .sourceUserAgent("WebView/1").build()
        MockWebServer().use { target ->
            target.start()
            server.enqueue(MockResponse.Builder().code(302).addHeader("Location", target.url("/").toString()).build())
            target.enqueue(MockResponse.Builder().code(302).addHeader("Location", server.url("/end").toString()).build())
            server.enqueue(MockResponse.Builder().build())
            http.newCall(Request.Builder().url(server.url("/")).header("Cookie", "sid=caller").build()).execute().close()
            assertEquals("sid=caller", server.takeRequest().headers["Cookie"])
            val redirected = target.takeRequest().headers
            assertEquals("cf_clearance=target", redirected["Cookie"])
            assertEquals("WebView/1", redirected["User-Agent"])
            val end = server.takeRequest().headers
            assertNull(end["Cookie"])
            assertEquals(WEB_USER_AGENT, end["User-Agent"])
        }
    }

    @Test
    fun matchesExactClearanceNameAndNonEmptyValueAndPreservesCustomAgent() = runBlocking {
        for (cookies in listOf("not_cf_clearance=test", "sid=cf_clearance=test", "cf_clearance=; sid=1", "cf_clearance=\"\"")) {
            server.enqueue(MockResponse.Builder().build())
            client.request("GET", server.url("/").toString(), mapOf("Cookie" to cookies), cacheTimeSeconds = 0)
            assertTrue(server.takeRequest().headers["User-Agent"]!!.contains("Chrome/119.0.0.0"))
        }
        server.enqueue(MockResponse.Builder().build())
        client.request("GET", server.url("/custom").toString(),
            mapOf("uSeR-aGeNt" to "Explicit/1", "Cookie" to "cf_clearance=test"))
        assertEquals("Explicit/1", server.takeRequest().headers["User-Agent"])
    }

    @Test
    fun brotliAndGzipAreDecodedBeforeCaching() = runBlocking {
        val text = "hello brotli"
        val gzip = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(gzip).use { it.write(text.toByteArray()) }
        for ((encoding, bytes) in mapOf(
            "br" to Base64.getDecoder().decode("iwWAaGVsbG8gYnJvdGxpAw=="),
            "gzip" to gzip.toByteArray(),
        )) {
            server.enqueue(MockResponse.Builder().addHeader("Content-Encoding", encoding)
                .body(Buffer().write(bytes)).build())
            repeat(2) {
                val response = client.request("GET", server.url("/$encoding").toString())
                assertEquals(text, response.bodyBytes.decodeToString())
                assertEquals(null, response.headers["content-encoding"])
            }
            val accepted = server.takeRequest().headers["Accept-Encoding"].orEmpty()
            assertTrue(accepted.contains(encoding))
        }
        assertEquals(2, server.requestCount)
    }

    @Test
    fun cancellingStaleHeadStopsSocketAndSkipsFallbackGet() = runBlocking {
        var now = 0L
        val api = clientFor(OkHttpClient(), MemoryResponseCache(clock = { now }))
        val url = server.url("/head").toString()
        server.enqueue(MockResponse.Builder().addHeader("ETag", "v1").body("cached").build())
        api.request("GET", url, cacheTimeSeconds = 1)
        now = 2_000
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.Stall).build())
        server.enqueue(MockResponse.Builder().body("unexpected").build())
        val pending = async(start = CoroutineStart.UNDISPATCHED) { api.request("GET", url) }
        assertEquals("GET", server.takeRequest(2, TimeUnit.SECONDS)!!.method)
        assertEquals("HEAD", server.takeRequest(2, TimeUnit.SECONDS)!!.method)
        withTimeout(2_000) { pending.cancelAndJoin() }
        assertEquals(2, server.requestCount)
    }

    @Test
    fun cancellingCronetAfterRedirectStopsActiveRequestWithoutWaitingForCallback() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val call = object : UrlRequest() {
            override fun start() { started.complete(Unit) }
            override fun cancel() { stopped.complete(Unit) }
            override fun isDone() = stopped.isCompleted
            override fun followRedirect() = error("unexpected redirect")
            override fun read(buffer: ByteBuffer) = error("unexpected read")
            override fun getStatus(listener: StatusListener) = error("unexpected status")
        }
        val transport = CronetTransport(CookieJar.NO_COOKIES, direct = false) { request, timeout ->
            if (request.url.encodedPath == "/first") {
                Response.Builder().request(request).protocol(Protocol.QUIC).message("").code(302)
                    .header("Location", "/second").body("".toResponseBody()).build()
            } else {
                call.awaitResponse(CompletableFuture(), timeout, request.tag(TransportOptions::class.java)!!.signal)
            }
        }
        val cache = MemoryResponseCache()
        val api = clientFor(OkHttpClient.Builder().addInterceptor(transport).build(), cache)
        val failure = CompletableDeferred<Throwable?>()
        val pending = async {
            failure.complete(runCatching { api.request("GET", "https://images.test/first") }.exceptionOrNull())
        }
        withTimeout(2_000) {
            started.await()
            pending.cancelAndJoin()
        }
        assertTrue(stopped.isCompleted)
        assertTrue(failure.await() is CancellationException)
        assertEquals(0L, cache.sizeBytes())
    }

    @Test
    fun onlyCompatibleNetworksUseEmbeddedCronet() {
        val base = NetworkConfig()
        val overrides = mapOf("images.test" to "127.0.0.1")
        for (config in listOf(base, base.copy(proxy = "direct"), base.copy(enableDnsOverrides = true),
            base.copy(dnsOverrides = overrides))) {
            assertEquals(HttpTransportRoute.CRONET_H3, config.transportRoute(cronetAvailable = true))
            assertEquals(HttpTransportRoute.OKHTTP5, config.transportRoute(cronetAvailable = false))
        }
        for (config in listOf(
            base.copy(proxy = "user:pass@proxy.test:8080"),
            base.copy(proxy = "socks5://localhost:1080"),
            base.copy(enableDnsOverrides = true, dnsOverrides = overrides),
            base.copy(sni = false),
            base.copy(ignoreBadCertificate = true),
        )) assertEquals(HttpTransportRoute.OKHTTP5, config.transportRoute(cronetAvailable = true))
    }

    @Test
    fun directModeBypassesCronetForSystemProxyAndUntaggedUploads() {
        fun reply(request: Request, protocol: Protocol) = Response.Builder()
            .request(request).protocol(protocol).code(200).message("").body("".toResponseBody()).build()

        val transport = CronetTransport(CookieJar.NO_COOKIES, direct = true) { request, _ ->
            reply(request, Protocol.QUIC)
        }
        val http = OkHttpClient.Builder().addInterceptor(transport)
            .addInterceptor { reply(it.request(), Protocol.HTTP_1_1) }.build()
        fun route(request: Request) = http.newCall(request).execute().use { it.protocol }

        val get = Request.Builder().url("https://images.test/page").build()
        val original = ProxySelector.getDefault()
        try {
            ProxySelector.setDefault(ReVeneraProxySelector(ProxySpecParser.parse("direct")))
            assertEquals(Protocol.QUIC, route(get))
            assertEquals(Protocol.HTTP_1_1, route(get.newBuilder().post("data".toRequestBody()).build()))
            ProxySelector.setDefault(ReVeneraProxySelector(ProxySpecParser.parse("proxy.test:8080")))
            assertEquals(Protocol.HTTP_1_1, route(get))
        } finally {
            ProxySelector.setDefault(original)
        }
    }

    @Test
    fun httpAndDowngradedRedirectsReachOkHttpWithoutForwardingCredentials() {
        val target = server.url("/page")
        val transport = CronetTransport(CookieJar.NO_COOKIES, direct = false) { request, _ ->
            assertEquals("https", request.url.scheme)
            Response.Builder().request(request).protocol(Protocol.QUIC).code(302).message("")
                .header("Location", target.toString()).body("".toResponseBody()).build()
        }
        val http = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).addInterceptor(transport).build()
        val start = Request.Builder().url("https://images.test/start")
            .header("Authorization", "demo").header("Cookie", "fixture=demo")
            .header("Proxy-Authorization", "demo").build()
        for (request in listOf(Request.Builder().url(target).build(), start)) {
            server.enqueue(MockResponse.Builder().body("page").build())
            http.newCall(request).execute().use { assertEquals("page", it.body.string()) }
            val sent = server.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals(target, sent.url)
            assertNull(sent.headers["Authorization"])
            assertNull(sent.headers["Cookie"])
            assertNull(sent.headers["Proxy-Authorization"])
        }
    }

    @Test
    fun getPostHeadersAndBinaryBody() = runBlocking {
        server.enqueue(MockResponse.Builder().code(200).addHeader("X-Test", "yes").body("hello").build())
        val get = client.request(
            method = "GET",
            url = server.url("/get").toString(),
            headers = mapOf("X-Custom" to "value"),
            cacheTimeSeconds = 0,
        )
        assertEquals(200, get.statusCode)
        assertEquals("hello", get.bodyBytes.toString(StandardCharsets.UTF_8))
        val getRequest = server.takeRequest(2, TimeUnit.SECONDS)
        assertEquals("value", getRequest!!.headers["X-Custom"])
        assertEquals(WEB_USER_AGENT, getRequest.headers["User-Agent"])

        val binary = byteArrayOf(0, 1, 2, 127, -1)
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(binary)).build())
        val post = client.request(
            method = "POST",
            url = server.url("/post").toString(),
            headers = mapOf("Content-Type" to "application/octet-stream"),
            body = binary,
            cacheTimeSeconds = 0,
        )
        assertArrayEquals(binary, post.bodyBytes)
        val postRequest = server.takeRequest(2, TimeUnit.SECONDS)
        assertEquals("POST", postRequest!!.method)
        assertArrayEquals(binary, postRequest.body!!.toByteArray())
    }

    private class SessionJar : CookieJar {
        var session: String? = "one"
        var loads = 0
        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            loads++
            val value = session ?: return emptyList()
            return listOf(Cookie.Builder().hostOnlyDomain(url.host).name("sid").value(value).build())
        }
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            session = cookies.single().value
        }
    }

    private fun clientFor(
        http: OkHttpClient,
        cache: MemoryResponseCache,
        cloudflare: CloudflareChallengeCoordinator = CloudflareChallengeCoordinator(),
        cleartextPermitted: (String) -> Boolean = ::defaultCleartextPermitted,
    ) = ReVeneraHttpClient(object : OkHttpClientProvider {
        override suspend fun currentClient() = http
    }, cache, cloudflare, cleartextPermitted)

    @Test
    fun challengeRetriesOnceAndNeverCachesTheNewSessionUnderTheOldKey() = runBlocking {
        val url = server.url("/challenge").toString()
        val challenge = MockResponse.Builder().code(403).addHeader("cf-mitigated", "challenge").build()
        var solved = 0
        val handler = CloudflareChallengeHandler {
            solved++
            CloudflareChallengeResult()
        }
        val api = clientFor(OkHttpClient(), MemoryResponseCache(), CloudflareChallengeCoordinator(handler))
        server.enqueue(challenge)
        server.enqueue(MockResponse.Builder().body("after login").build())
        assertEquals("after login", api.request("GET", url).bodyBytes.decodeToString())
        server.enqueue(challenge)
        server.enqueue(challenge)
        server.enqueue(MockResponse.Builder().body("unexpected second retry").build())
        val failure = runCatching { api.request("GET", url) }.exceptionOrNull()
        assertEquals(url, (failure as CloudflareException).url)
        assertEquals(2, solved)
        assertEquals(4, server.requestCount)
    }

    @Test
    fun okHttpCookieRoundTripCannotCacheUnderOriginalSession() = runBlocking {
        val jar = SessionJar()
        val cache = MemoryResponseCache()
        val api = clientFor(OkHttpClient.Builder().cookieJar(jar).build(), cache)
        val url = server.url("/account")
        val key = ResponseCacheKey.forRequest("GET", url.toString(), emptyMap(), jar.loadForRequest(url))
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/switch")
            .addHeader("Set-Cookie", "sid=two; Path=/").build())
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/account")
            .addHeader("Set-Cookie", "sid=one; Path=/").build())
        server.enqueue(MockResponse.Builder().body("redirected").build())
        assertEquals(url.toString(), api.request("GET", url.toString()).finalUrl)
        assertEquals(listOf("sid=one", "sid=two", "sid=one"), List(3) {
            server.takeRequest(2, TimeUnit.SECONDS)!!.headers["Cookie"]
        })
        assertNull(cache.getStale(key))
    }

    @Test
    fun cronetCookieRoundTripCannotCacheUnderOriginalSession() = runBlocking {
        val jar = SessionJar()
        val cache = MemoryResponseCache()
        val url = server.url("/account").newBuilder().scheme("https").build()
        val key = ResponseCacheKey.forRequest("GET", url.toString(), emptyMap(), jar.loadForRequest(url))
        val sent = mutableListOf<String?>()
        val transport = CronetTransport(jar, direct = false) { request, _ ->
            sent += request.header("Cookie")
            val response = Response.Builder().request(request).protocol(Protocol.QUIC).message("")
                .body("redirected".toResponseBody())
            when (sent.size) {
                1 -> response.code(302).header("Location", "/switch")
                2 -> response.code(302).header("Location", "/restore").header("Set-Cookie", "sid=two; Path=/")
                3 -> response.code(302).header("Location", "/account").header("Set-Cookie", "sid=one; Path=/")
                else -> response.code(200)
            }.build()
        }
        val api = clientFor(OkHttpClient.Builder().cookieJar(jar).addInterceptor(transport).build(), cache)
        val result = api.request("GET", url.toString())
        assertEquals(url.toString(), result.finalUrl)
        assertEquals(listOf("sid=one", "sid=one", "sid=two", "sid=one"), sent)
        assertNull(cache.getStale(key))
    }

    @Test
    fun sessionChangedOutsideExchangeSkipsCacheWrite() = runBlocking {
        val jar = SessionJar()
        val cache = MemoryResponseCache()
        val http = OkHttpClient.Builder().cookieJar(jar).addInterceptor { chain ->
            chain.proceed(chain.request()).also { jar.session = "other" }
        }.build()
        server.enqueue(MockResponse.Builder().body("one").build())
        clientFor(http, cache).request("GET", server.url("/account").toString())
        assertEquals(0L, cache.sizeBytes())
    }

    @Test
    fun accountSwitchAndLogoutIsolateFreshAndStaleResponses() = runBlocking {
        var now = 0L
        val jar = SessionJar()
        val api = clientFor(OkHttpClient.Builder().cookieJar(jar).build(), MemoryResponseCache(clock = { now }))
        val url = server.url("/account").toString()
        suspend fun get(ttl: Long = 1) = api.request("GET", url, cacheTimeSeconds = ttl).bodyBytes.decodeToString()
        for (value in listOf("one", "two", null)) {
            jar.session = value
            val expected = value ?: "guest"
            server.enqueue(MockResponse.Builder().body(expected).build())
            repeat(2) { assertEquals(expected, get()) }
            val sent = server.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals("GET", sent.method)
            assertEquals(value?.let { "sid=$it" }, sent.headers["Cookie"])
            if (value == "two") now += 2_000
        }
        now += 2_000
        server.enqueue(MockResponse.Builder().addHeader("Set-Cookie", "sid=three").build())
        server.enqueue(MockResponse.Builder().body("three").build())
        repeat(2) { assertEquals("three", get()) }
        assertEquals("HEAD", server.takeRequest(2, TimeUnit.SECONDS)!!.method)
        assertEquals("sid=three", server.takeRequest(2, TimeUnit.SECONDS)!!.headers["Cookie"])

        val before = jar.loads
        server.enqueue(MockResponse.Builder().body("uncached").build())
        assertEquals("uncached", get(0))
        assertEquals(before + 1, jar.loads)
    }

    @Test
    fun cacheHitAndConditionalHeadRefreshAvoidsSecondGet() = runBlocking {
        var now = 0L
        val cache = MemoryResponseCache(clock = { now })
        client = clientFor(OkHttpClient.Builder().cookieJar(SessionJar()).build(), cache)
        val url = server.url("/cached").toString()
        server.enqueue(MockResponse.Builder().code(200).addHeader("ETag", "v1").body("cached").build())
        assertEquals("cached", client.request("GET", url, cacheTimeSeconds = 1)
            .bodyBytes.toString(StandardCharsets.UTF_8))
        assertEquals("cached", client.request("GET", url, cacheTimeSeconds = 1)
            .bodyBytes.toString(StandardCharsets.UTF_8))
        server.enqueue(MockResponse.Builder().code(200).addHeader("ETag", "v1").build())
        now = 2_000L
        assertEquals("cached", client.request("GET", url, cacheTimeSeconds = 1)
            .bodyBytes.toString(StandardCharsets.UTF_8))
        assertEquals(2, server.requestCount)
        assertEquals("GET", server.takeRequest(2, TimeUnit.SECONDS)!!.method)
        assertEquals("HEAD", server.takeRequest(2, TimeUnit.SECONDS)!!.method)
        // Even a cookie write restoring the same key invalidates this HEAD validation.
        now += 2_000L
        server.enqueue(MockResponse.Builder().addHeader("ETag", "v1").addHeader("Set-Cookie", "sid=one").build())
        server.enqueue(MockResponse.Builder().body("fresh").build())
        assertEquals("fresh", client.request("GET", url, cacheTimeSeconds = 1).bodyBytes.decodeToString())
        assertEquals("HEAD", server.takeRequest(2, TimeUnit.SECONDS)!!.method)
        assertEquals("GET", server.takeRequest(2, TimeUnit.SECONDS)!!.method)
    }
}
