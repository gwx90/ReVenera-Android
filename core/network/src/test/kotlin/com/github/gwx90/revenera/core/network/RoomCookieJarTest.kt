package com.github.gwx90.revenera.core.network

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.database.entity.CookieEntity
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import java.net.InetSocketAddress
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttp
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RoomCookieJarTest {
    private lateinit var database: ReVeneraDatabase
    private lateinit var jar: RoomCookieJar

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        OkHttp.initialize(context)
        database = Room.inMemoryDatabaseBuilder(context, ReVeneraDatabase::class.java)
            .allowMainThreadQueries().build()
        jar = RoomCookieJar(database.cookieDao())
    }

    @After
    fun tearDown() = database.close()

    @Test
    fun loadsExactHostBeforeLongestDomainAndRemovesExpiredRows() = runBlocking {
        val dao = database.cookieDao()
        dao.upsert(CookieEntity("same", "parent", ".example.com"))
        dao.upsert(CookieEntity("same", "exact", "sub.example.com"))
        dao.upsert(CookieEntity("old", "gone", "sub.example.com", expires = 1L))
        val cookies = jar.getCookies("https://sub.example.com/read/page")
        assertEquals("exact", cookies.single { it.name == "same" }.value)
        assertTrue(cookies.none { it.name == "old" })
        assertEquals(2, dao.count())
    }

    @Test
    fun webViewCookiesAreStoredAtRootDomain() = runBlocking {
        val imported = jar.importWebViewCookies(
            "https://img.sub.example.com/challenge",
            "cf_clearance=token; sid=abc",
        )
        assertEquals(2, imported)
        val rows = database.cookieDao().all()
        assertEquals(setOf("cf_clearance", "sid"), rows.map { it.name }.toSet())
        assertTrue(rows.all { it.domain == ".example.com" })
        assertEquals(setOf("token", "abc"), jar.getCookies("https://www.example.com/").map { it.value }.toSet())
        assertTrue(jar.getCookies("http://www.example.com/").isEmpty())
    }

    @Test
    fun secureCookiesAreOnlyLoadedForHttps() {
        val url = "https://example.com/".toHttpUrl()
        val plain = Cookie.Builder().hostOnlyDomain(url.host).name("plain").value("1").build()
        jar.setCookies(url, listOf(plain, plain.newBuilder().name("sid").secure().build()))
        assertEquals(setOf("plain", "sid"), jar.getCookies(url).map { it.name }.toSet())
        assertEquals("plain", jar.getCookies("http://example.com/").single().name)
    }

    @Test
    fun webViewImportsRespectPublicAndPrivateSuffixes() = runBlocking {
        assertEquals(".example.co.uk", normalizeCookieDomain("https://sub.example.co.uk"))
        assertEquals("a.github.io", normalizeCookieDomain("https://a.github.io"))
        assertEquals("github.io", normalizeCookieDomain("https://github.io"))
        assertEquals("co.uk", normalizeCookieDomain("https://co.uk"))
        jar.importWebViewCookies("https://a.github.io", "sid=a")
        jar.importWebViewCookies("https://github.io", "root=1")
        database.cookieDao().upsert(CookieEntity("legacy", "secret", ".github.io"))
        assertTrue(jar.getCookies("https://b.github.io").isEmpty())
        assertEquals("a", jar.getCookies("https://a.github.io").single().value)
        assertTrue(jar.getCookies("https://sub.a.github.io").isEmpty())
    }

    @Test
    fun hostOnlyCookieDoesNotReuseLegacyPublicSuffixRow() = runBlocking {
        val dao = database.cookieDao()
        dao.upsert(CookieEntity("sid", "legacy", ".github.io"))
        val url = "https://a.github.io/".toHttpUrl()
        val cookie = Cookie.Builder().hostOnlyDomain(url.host).name("sid").value("new").secure().build()
        jar.saveFromResponse(url, listOf(cookie))
        val saved = jar.loadForRequest(url).single()
        assertTrue(saved.hostOnly && saved.secure)
        assertEquals(url.host, saved.domain)
        assertEquals("new", saved.value)
        assertTrue(jar.loadForRequest("https://b.github.io/".toHttpUrl()).isEmpty())
        assertEquals("legacy", dao.all().single { it.domain == ".github.io" }.value)
    }

    @Test
    fun savingAndDeletingUsesRoomPrimaryKey() = runBlocking {
        val url = "https://example.com/".toHttpUrl()
        val cookie = Cookie.Builder().hostOnlyDomain("example.com").name("sid").value("one").path("/").build()
        jar.saveFromResponse(url, listOf(cookie))
        jar.saveFromResponse(url, listOf(cookie.newBuilder().value("two").build()))
        assertEquals(listOf("two"), jar.getCookies(url).map { it.value })
        assertEquals(1, jar.deleteCookies(url, "sid"))
        assertTrue(jar.getCookies(url).isEmpty())
    }

    @Test
    fun concurrentConfigChangesAlwaysSelectTheMatchingProxy() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val factory = ReVeneraHttpClientFactory(
            AppSettingsStore(PreferenceDataStoreFactory.create { app.filesDir.resolve("test-settings.preferences_pb") }),
            ImplicitDataStore(PreferenceDataStoreFactory.create { app.filesDir.resolve("test-ua.preferences_pb") }),
            jar, app,
        )
        val target = URI("https://example.org/")
        repeat(4) { index ->
            launch(Dispatchers.Default) {
                repeat(30) { turn ->
                    val port = 8000 + (turn + index) % 2
                    val client = factory.clientFor(NetworkConfig(proxy = "proxy.test:$port"))
                    val address = client.proxySelector.select(target).single().address() as InetSocketAddress
                    assertEquals(port, address.port)
                }
            }
        }
    }

    @Test
    fun cronetSharesCookiesUserAgentCacheAndChallengeHandling() = runBlocking {
        val sent = mutableListOf<Request>()
        val transport = CronetTransport(jar, direct = false) { request, _ ->
            sent += request
            val response = Response.Builder().request(request).protocol(Protocol.QUIC)
                .message("").body("bytes".toResponseBody())
            when (request.url.encodedPath) {
                "/start" -> response.code(302).header("Set-Cookie", "cf_clearance=abc; Path=/; Secure")
                    .header("Location", "/same")
                "/same" -> response.code(302).header("Location", "https://other.test/final")
                "/blocked" -> response.code(403).header("cf-mitigated", "challenge")
                else -> response.code(200)
            }.build()
        }
        val client = ReVeneraHttpClient(object : OkHttpClientProvider {
            private val okHttp = OkHttpClient.Builder().cookieJar(jar)
                .sourceUserAgent("Mobile/Test").addInterceptor(transport).build()
            override suspend fun currentClient() = okHttp
        }, MemoryResponseCache(), CloudflareChallengeCoordinator())
        val url = "https://image.test/start"
        val headers = mapOf("Authorization" to "demo")
        repeat(2) {
            assertEquals("bytes", client.request("GET", url, headers).bodyBytes.decodeToString())
        }
        assertEquals(6, sent.size)
        assertNull(sent[0].header("Cookie"))
        assertEquals("cf_clearance=abc", sent[3].header("Cookie"))
        assertEquals(listOf(WEB_USER_AGENT, "Mobile/Test", WEB_USER_AGENT, "Mobile/Test", "Mobile/Test", WEB_USER_AGENT),
            sent.map { it.header("User-Agent") })
        assertEquals("cf_clearance=abc", sent[1].header("Cookie"))
        assertEquals("demo", sent[1].header("Authorization"))
        assertNull(sent[2].header("Cookie"))
        assertNull(sent[2].header("Authorization"))
        jar.importWebViewCookies("https://other.test/final", "viewer=second")
        client.request("GET", url, headers)
        assertEquals("viewer=second", sent[8].header("Cookie"))
        repeat(2) { client.request("GET", "https://other.test/final") }
        assertEquals(10, sent.size)
        assertEquals(302, client.request("GET", url, headers, followRedirects = false).statusCode)
        assertEquals(11, sent.size)
        client.request("GET", url, headers + ("Cookie" to "caller=1"), cacheTimeSeconds = 0)
        assertEquals(listOf("caller=1", "caller=1", "viewer=second"), sent.takeLast(3).map { it.header("Cookie") })
        assertTrue(sent.takeLast(3).all { it.header("User-Agent") == WEB_USER_AGENT })
        assertNull(sent.last().header("Authorization"))
        val blocked = "https://image.test/blocked"
        val failure = runCatching { client.request("GET", blocked) }.exceptionOrNull()
        assertTrue(failure is CloudflareException)
        assertEquals(blocked, (failure as CloudflareException).url)
    }
}
