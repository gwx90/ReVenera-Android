package com.github.gwx90.revenera.core.jsengine

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.network.CloudflareChallengeCoordinator
import com.github.gwx90.revenera.core.network.CloudflareChallengeHandler
import com.github.gwx90.revenera.core.network.MemoryResponseCache
import com.github.gwx90.revenera.core.network.OkHttpClientProvider
import com.github.gwx90.revenera.core.network.ReVeneraHttpClient
import com.github.gwx90.revenera.core.network.RoomCookieJar
import com.github.gwx90.revenera.core.network.sourceUserAgent
import java.net.InetAddress
import java.net.ServerSocket
import java.security.KeyPairGenerator
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class QuickJsEngineContractTest {
    private lateinit var context: Context
    private lateinit var database: ReVeneraDatabase
    private lateinit var bridge: JsMessageDispatcher
    private lateinit var runtime: QuickJsRuntime
    private lateinit var server: MockWebServer
    private lateinit var httpClient: ReVeneraHttpClient
    private var challengeHandler = CloudflareChallengeHandler { null }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, ReVeneraDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        server = MockWebServer()
        server.start()
        val cookies = RoomCookieJar(database.cookieDao())
        httpClient = ReVeneraHttpClient(
            clientProvider = object : OkHttpClientProvider {
                private val client = OkHttpClient.Builder().cookieJar(cookies)
                    .sourceUserAgent("WebView/1").build()
                override suspend fun currentClient(): OkHttpClient = client
            },
            cache = MemoryResponseCache(),
            cloudflare = CloudflareChallengeCoordinator { challengeHandler.solve(it) },
        )
        bridge = JsMessageDispatcher(context, httpClient, cookies)
        runtime = QuickJsRuntime(context, bridge)
    }

    @After
    fun tearDown() {
        runtime.close()
        bridge.close()
        server.close()
        database.close()
    }

    @Test
    fun realQuickJsEvaluatesExpressionsAndPumpsPromiseJobs() = runBlocking {
        assertEquals(3L, runtime.eval("1 + 2"))
        assertEquals(7L, runtime.eval("new Promise(resolve => setTimeout(() => resolve(7), 1))"))
    }

    @Test
    fun convertRoundTripsUtf8HashesAndSlicedUint8Array() = runBlocking {
        val utf8 = runtime.eval("Convert.encodeUtf8('漫画')") as ByteArray
        assertArrayEquals("漫画".toByteArray(Charsets.UTF_8), utf8)
        assertEquals("漫画", runtime.eval("Convert.decodeUtf8(new Uint8Array([230,188,171,231,148,187]).buffer)"))
        assertEquals("900150983cd24fb0d6963f7d28e17f72", runtime.eval("Convert.hexEncode(Convert.md5(Convert.encodeUtf8('abc')))"))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", runtime.eval("Convert.hexEncode(Convert.sha256(Convert.encodeUtf8('abc')))"))
        val sliced = runtime.eval("new Uint8Array(new Uint8Array([9, 8, 7, 6]).buffer, 1, 2)") as ByteArray
        assertArrayEquals(byteArrayOf(8, 7), sliced)
    }

    @Test
    fun htmlDocumentSelectorsAndNodesUseJsoupBridge() = runBlocking {
        val result = runtime.eval(
            """
            (() => {
                const document = new HtmlDocument('<div id="root"><span class="item">One</span> <span class="item">Two</span></div>');
                const root = document.getElementById('root');
                return {
                    text: root.text,
                    count: document.querySelectorAll('.item').length,
                    id: root.id,
                    childType: root.nodes[0].type,
                };
            })()
            """.trimIndent(),
        ) as Map<*, *>
        assertEquals("One Two", result["text"])
        assertEquals(2L, result["count"])
        assertEquals("root", result["id"])
        assertEquals("element", result["childType"])
    }

    @Test
    fun networkFetchUsesMockWebServerAndPreservesBinaryBody() = runBlocking {
        val bytes = byteArrayOf(0, 1, 2, 127, -1)
        server.enqueue(MockResponse.Builder().code(200).body(Buffer().write(bytes)).build())
        val result = runtime.eval(
            "fetch(${JsValueCodec.encode(server.url("/bytes").toString())}).then(response => response.arrayBuffer())",
        ) as ByteArray
        assertArrayEquals(bytes, result)
    }

    @Test
    fun fourWorkerPoolExecutesIndependentQuickJsRuntimes() = runBlocking {
        val pool = QuickJsWorkerPool(context, bridge)
        try {
            val results = (0 until 8).map { index ->
                async { pool.compute("(value) => value * 2", listOf(index)) }
            }.awaitAll()
            assertEquals((0 until 8).map { (it * 2).toLong() }, results)
        } finally {
            pool.close()
        }
    }

    @Test
    fun releaseAllReturnsNestedResultsToTheirOwnVmsEvenWhenCancelled() = runBlocking {
        QuickJsRuntime(context, bridge).use { second ->
            val value = runtime.eval("({items: [() => ({nested:[() => 42]}), {fn(){}}]})") as Map<*, *>
            val callback = (value["items"] as List<*>).first() as JsCallbackRef
            val nested = callback.invoke()
            val other = second.eval("Promise.resolve([()=>42])")
            assertEquals(3, runtime.callbackCount())
            assertEquals(1, second.callbackCount())
            val started = CompletableDeferred<Unit>()
            val job = async {
                try {
                    started.complete(Unit)
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    JsValues.releaseAll(arrayOf(value, listOf(nested, other), callback))
                }
            }
            started.await()
            job.cancel()
            job.join()
            assertEquals(0, runtime.callbackCount())
            assertEquals(0, second.callbackCount())
            assertTrue(runCatching { callback.invoke() }.isFailure)
        }
    }

    @Test
    fun discardedResultsAndEncodingFailuresLeaveNoNativeHandles() = runBlocking {
        assertTrue(runCatching { runtime.eval("({f(){}, get bad(){throw 'bad'}})") }.isFailure)
        assertTrue(runCatching { runtime.eval("({f(){}, bad: 42n})") }.isFailure)
        assertTrue(runCatching { runtime.modifyImage("({f(){}})", 1) }.isFailure)
        assertEquals(emptyList<Any>(), runtime.eval("Object.assign([], {hidden(){}})"))
        assertEquals(0L, runtime.eval("UI.showLoading(()=>{})"))
        assertEquals(0, runtime.callbackCount())
        val pending = async { runtime.eval("new Promise(r=>globalThis.late=r)") }
        withTimeout(5_000) { while (runtime.eval("typeof late") != "function") kotlinx.coroutines.yield() }
        pending.cancel()
        pending.join()
        runtime.eval("late([{f(){}}])")
        assertEquals(0, runtime.callbackCount())
    }

    @Test
    fun imageCallsOutsideModifyImageNeverReachTheCanvas() = runBlocking {
        var allocations = 0
        bridge.imageBridge = object : JsImageCanvasBridge by MemoryImageCanvasBridge {
            override fun empty(width: Int, height: Int): Long = (++allocations).toLong()
        }
        for (script in listOf("Image.empty(2, 2)", "new Image(1).width", "compute('()=>Image.empty(2,2)')")) {
            val error = runCatching { runtime.eval(script) }.exceptionOrNull()
            assertTrue(error?.message.orEmpty().contains("modifyImage"))
        }
        assertEquals(0, allocations)
    }

    @Test
    fun callbackHandlesCanBeInvokedRepeatedlyAndReleased() = runBlocking {
        val callback = runtime.eval("(value) => value + 1") as JsCallbackRef
        assertEquals(5L, runtime.invokeCallback(callback, listOf(4)))
        assertEquals(8L, runtime.invokeCallback(callback, listOf(7)))
        runtime.releaseCallback(callback)
        val failure = runCatching { runtime.invokeCallback(callback, listOf(1)) }.exceptionOrNull()
        assertNotNull(failure)
    }

    @Test
    fun sourceParserInstantiatesPersistsAndInvokesVeneraSource() = runBlocking {
        val parser = ComicSourceParser(context, runtime)
        val sourceText = """
            class DemoSource extends ComicSource {
                constructor() {
                    super();
                    this.name = 'Demo';
                    this.key = 'demo_source';
                    this.version = '1.2.3';
                    this.settings = { theme: 'dark' };
                    this.explore = {};
                    this.account = { login: (user, password) => this.saveData('account', [user, password]) };
                }
                greet(value) { return value + '!'; }
            }
        """.trimIndent()
        val file = parser.sourceDirectory().resolve("demo_source.js")
        val source = parser.parse(sourceText, file)
        assertEquals("Demo", source.name)
        assertEquals("demo_source", source.key)
        assertTrue(source.capabilities["explore"] == true)
        assertTrue(source.capabilities["account"] == true)
        assertEquals("hello!", source.invoke("greet", listOf("hello")))
        source.saveData("token", "abc")
        assertEquals("abc", source.loadData("token"))
        assertFalse(source.isLogged())
        source.login("user", "password")
        assertTrue(source.isLogged())
        assertTrue(file.isFile)
    }

    @Test
    fun builtInCatalogsParseWithoutNetwork() = runBlocking {
        val parser = ComicSourceParser(context, runtime)
        val venera = parser.parseCatalog(
            context.assets.open("catalogs/venera.json").bufferedReader().use { it.readText() },
        )
        val community = parser.parseCatalog(
            context.assets.open("catalogs/community.json").bufferedReader().use { it.readText() },
        )
        assertEquals(33, venera.size)
        assertEquals(48, community.size)
        assertEquals("copy_manga", venera.first().key)
        assertTrue(community.first().url.startsWith("https://"))
    }
    @Test
    fun gbkBase64ShaAndHmacVectors() = runBlocking {
        assertEquals("c2febbad", runtime.eval("Convert.hexEncode(Convert.encodeGbk('漫画'))"))
        assertEquals("漫画", runtime.eval("Convert.decodeGbk(Convert.encodeGbk('漫画'))"))
        assertEquals("YWJj", runtime.eval("Convert.encodeBase64(Convert.encodeUtf8('abc'))"))
        assertArrayEquals("abc".toByteArray(), runtime.eval("Convert.decodeBase64('YWJj')") as ByteArray)
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d",
            runtime.eval("Convert.hexEncode(Convert.sha1(Convert.encodeUtf8('abc')))"))
        assertEquals(
            "ddaf35a193617abacc417349ae20413112e6fa4e89a97ea20a9eeee64b55d39a" +
                "2192992a274fc1a836ba3c23a3feebbd454d4423643ce80e2a9ac94fa54ca49f",
            runtime.eval("Convert.hexEncode(Convert.sha512(Convert.encodeUtf8('abc')))"),
        )
        val args = "Convert.encodeUtf8('key'), Convert.encodeUtf8('The quick brown fox jumps over the lazy dog')"
        for ((hash, expected) in mapOf(
            "md5" to "80070713463e7749b90c2dc24911e275",
            "sha1" to "de7c9b85b8b78aa6bc8a7a36f70a90701c9db4d9",
            "sha256" to "f7bc83f430538424b13298e6aa6fb143ef4d59a14946175997479dbc2d1a3cd8",
            "sha512" to "b42af09057bac1e2d41708e48a902e09b5ff7f12ab428a4fe86653c73dd248fb" +
                "82f948a549f7b791a5b41915ee4d1ec3935357e4e2317250d0372afa2ebeeb3a",
        )) {
            assertEquals(expected, runtime.eval("Convert.hmacString($args, '$hash')"))
            assertEquals(expected, runtime.eval("Convert.hexEncode(Convert.hmac($args, '$hash'))"))
        }
    }

    @Test
    fun aesModesUseExactSegmentsNoPaddingAndZeroIvForOfb() = runBlocking {
        val key = ByteArray(16) { it.toByte() }
        val iv = ByteArray(16) { (it * 3 + 1).toByte() }
        val plain = ByteArray(32) { (it * 17).toByte() }
        for ((method, transformation, args) in listOf(
            Triple("Ecb", "ECB", listOf(key)),
            Triple("Cbc", "CBC", listOf(key, iv)),
            Triple("Cfb", "CFB128", listOf(key, iv, 16)),
            Triple("Cfb", "CFB8", listOf(key, iv, 1)),
            Triple("Ofb", "OFB128", listOf(key, 16)),
            Triple("Ofb", "OFB64", listOf(key, 8)),
        )) {
            val oracle = Cipher.getInstance("AES/$transformation/NoPadding")
            val spec = SecretKeySpec(key, "AES")
            if (method == "Ecb") oracle.init(Cipher.ENCRYPT_MODE, spec)
            else oracle.init(Cipher.ENCRYPT_MODE, spec, IvParameterSpec(if (method == "Ofb") ByteArray(16) else iv))
            val encrypted = runtime.call("(...a) => Convert.encryptAes$method(...a)", listOf(plain) + args) as ByteArray
            assertArrayEquals(transformation, oracle.doFinal(plain), encrypted)
            assertEquals(plain.size, encrypted.size)
            assertArrayEquals(plain,
                runtime.call("(...a) => Convert.decryptAes$method(...a)", listOf(encrypted) + args) as ByteArray)
        }
        assertNull(runtime.eval("Convert.encryptAesEcb(new Uint8Array(15), new Uint8Array(16))"))
        assertNull(runtime.eval("Convert.encryptAesCbc(new Uint8Array(17), new Uint8Array(16), new Uint8Array(16))"))
    }

    @Test
    fun rsaDecryptsMultipleBlocksWithBarePkcs8Der() = runBlocking {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding").apply { init(Cipher.ENCRYPT_MODE, pair.public) }
        val first = "漫画🚀".toByteArray()
        val second = byteArrayOf(0, 1, 2, 127, -1)
        val payload = cipher.doFinal(first) + cipher.doFinal(second)
        val der = Base64.getEncoder().encodeToString(pair.private.encoded)
        assertArrayEquals(first + second, runtime.call("Convert.decryptRsa", listOf(payload, der)) as ByteArray)
    }

    @Test
    fun nestedSlicesAndUnicodeSurviveBothDirections() = runBlocking {
        val bytes = ByteArray(65_538) { it.toByte() }
        val result = runtime.call(
            "(b) => ({slice:new Uint8Array(b,1,65536),empty:new Uint8Array(b,2,0),buffer:b instanceof ArrayBuffer})",
            listOf(bytes),
        ) as Map<*, *>
        assertEquals(true, result["buffer"])
        assertArrayEquals(bytes.copyOfRange(1, 65_537), result["slice"] as ByteArray)
        assertArrayEquals(byteArrayOf(), result["empty"] as ByteArray)
        assertEquals("🦋\u0000中文", runtime.eval("Convert.decodeUtf8(Convert.encodeUtf8('🦋\\0中文'))"))
        assertEquals("AgM=", runtime.eval("Convert.encodeBase64(new Uint8Array([1,2,3,4]).subarray(1,3))"))
    }

    @Test
    fun htmlAccessOrderEvictionDisposeAndTraversal() = runBlocking {
        val result = runtime.eval(
            """
            (() => {
                const docs = Array.from({length:8}, (_, i) => new HtmlDocument('<i>'+i+'</i>'));
                docs[0].querySelector('i');
                const last = new HtmlDocument('<div id="r">A<!--c--><b class="red big">x</b><b>y</b></div>');
                const root = last.getElementById('r'), first = root.querySelector('b');
                const nodes = root.nodes;
                const result = [docs[0].querySelector('i').text, docs[1].querySelectorAll('i').length,
                    nodes.map(n => n.type), nodes[0].text, nodes[1].text, nodes[1].toElement(),
                    nodes[2].toElement().text, first.nextElementSibling.previousElementSibling.localName,
                    first.parent.id, first.attributes.class, first.classNames, root.children.length,
                    root.querySelectorAll('b').length, root.innerHTML.includes('<!--c-->')];
                last.dispose();
                result.push(last.querySelector('div'), root.nodes.length);
                return result;
            })()
            """.trimIndent(),
        )
        assertEquals(listOf("0", 0L, listOf("text", "comment", "element", "element"), "A", "c", null,
            "x", "b", "r", "red big", listOf("red", "big"), 2L, 2L, true, null, 0L), result)
    }

    @Test
    fun synchronousRoomCookiesAndNetworkShareASession() = runBlocking {
        val url = server.url("/session").toString()
        val result = runtime.eval(
            """
            Network.setCookies('$url', [new Cookie({name:'sid',value:'abc'})]);
            Array.isArray(Network.getCookies('$url')) && Network.getCookies('$url')[0].value
            """.trimIndent(),
        )
        assertEquals("abc", result)
        assertEquals(1, database.cookieDao().count())
        server.enqueue(MockResponse.Builder().code(201).addHeader("Set-Cookie", "answer=42; Path=/")
            .addHeader("X-Reply", "ok").body("中文").build())
        val reply = runtime.eval(
            "Network.post('$url', {'X-Test':'bridge'}, 'hello').then(r=>[r.status,r.headers['x-reply'],r.body])",
        )
        assertEquals(listOf(201L, "ok", "中文"), reply)
        val post = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("POST", post.method)
        assertEquals("bridge", post.headers["X-Test"])
        assertEquals("sid=abc", post.headers["Cookie"])
        assertEquals("hello", post.body!!.utf8())
        assertEquals("42", runtime.eval("Network.getCookies('$url').find(c=>c.name==='answer').value"))
        runtime.eval("Network.deleteCookies('$url')")
        assertEquals(0, database.cookieDao().count())
    }

    @Test
    fun desktopSourceSelectorsAndScalarHeadersSurviveTheJsBridge() = runBlocking {
        val url = server.url("/site/manga")
        server.enqueue(MockResponse.Builder().body(
            """<div class="recommend-list"><h2 class="module-title">精选</h2></div><h3 class="col-md-12">详情</h3>""",
        ).build())
        val result = runtime.eval("""
            Network.get('$url', {headers:{nested:1}, list:[1], missing:null, 'X-Text':'{literal}', 'X-Page':2})
                .then(r => {
                    const doc = new HtmlDocument(r.body);
                    return [doc.querySelector('.recommend-list h2.module-title').text,
                        doc.querySelector('h3.col-md-12').text.trim()];
                })
        """.trimIndent())
        assertEquals(listOf("精选", "详情"), result)
        val sent = server.takeRequest(2, TimeUnit.SECONDS)!!.headers
        assertNull(sent["headers"])
        assertNull(sent["list"])
        assertNull(sent["missing"])
        assertEquals("{literal}", sent["X-Text"])
        assertEquals("2", sent["X-Page"])
        assertTrue(sent["User-Agent"]!!.contains("Chrome/119.0.0.0"))
    }

    @Test
    fun networkGetHonoursExtraOptionsAndCloudflareString() = runBlocking {
        val url = server.url("/redirect").toString()
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/next").build())
        assertEquals(302L, runtime.eval("Network.get('$url', {}, {followRedirects:false}).then(r=>r.status)"))
        server.enqueue(MockResponse.Builder().code(403).addHeader("cf-mitigated", "challenge").build())
        val challenge = server.url("/challenge").toString()
        assertEquals("CloudflareException: $challenge", runtime.eval("fetch('$challenge').catch(String)"))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun asynchronousCallbacksRetainClosureRejectAndReleaseOnOwner() = runBlocking {
        val cb = runtime.eval(
            """
            (() => {
                let calls = 0;
                return async value => {
                    await new Promise(resolve => setTimeout(resolve, 1));
                    if (value < 0) throw 'bad value';
                    return ++calls + value;
                };
            })()
            """.trimIndent(),
        ) as JsCallbackRef
        assertEquals(8L, cb.invoke(7))
        assertEquals("bad value", runCatching { cb.invoke(-1) }.exceptionOrNull()?.message)
        QuickJsRuntime(context, bridge).use { other ->
            assertTrue(runCatching { other.invokeCallback(cb) }.isFailure)
            assertTrue(runCatching { other.releaseCallback(cb) }.isFailure)
        }
        assertEquals(9L, cb.invoke(7))
        cb.release()
        cb.release()
        assertTrue(runCatching { cb.invoke(7) }.isFailure)
        repeat(60) {
            val next = runtime.eval("() => 1") as JsCallbackRef
            assertEquals(1L, next.invoke())
            next.release()
        }
    }

    @Test
    fun sharedPromiseResumesEachCallerAndCancelsOnlyItsSocket() = runBlocking {
        runtime.eval("globalThis.gate = new Promise(r => globalThis.wake = r); void 0")
        ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { listener ->
            listener.soTimeout = 5_000
            fun request(path: String) = async(start = CoroutineStart.UNDISPATCHED) {
                runtime.eval("""
                    (async () => {
                        await gate;
                        await Promise.resolve();
                        return (await Network.get('http://127.0.0.1:${listener.localPort}/$path', {})).body;
                    })()
                """.trimIndent())
            }
            val old = request("old")
            val live = request("live")
            // A third evaluation wakes both awaiters on the same VM.
            runtime.eval("wake(); void 0")
            listener.accept().use { first ->
                listener.accept().use { second ->
                    val sockets = listOf(first, second).associateBy { socket ->
                        socket.soTimeout = 3_000
                        val headers = socket.getInputStream().bufferedReader()
                        val path = headers.readLine().split(' ')[1]
                        while (!headers.readLine().isNullOrEmpty()) { /* consume headers */ }
                        path
                    }
                    old.cancelAndJoin()
                    assertEquals(-1, sockets.getValue("/old").getInputStream().read())
                    sockets.getValue("/live").getOutputStream().write(
                        "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".toByteArray(),
                    )
                    assertEquals("ok", withTimeout(3_000) { live.await() })
                }
            }
        }
        assertEquals(0, runtime.callbackCount())
    }

    @Test
    fun cancelledHitomiIndexClearsVersionPromise() = checkSharedHttpCancellation("""
        let version;
        async function load() {
            if (version) return version;
            version = request().then(r => r.body);
            try { return await version; } finally { version = undefined; }
        }
        const busy = () => !!version;
    """)

    @Test
    fun cancelledCccBatchClearsPendingPages() = checkSharedHttpCancellation("""
        const pending = new Map();
        async function load() {
            if (!pending.has(1)) pending.set(1, request().then(r => r.body).finally(() => pending.delete(1)));
            return await pending.get(1);
        }
        const busy = () => pending.size !== 0;
    """)

    // One transport, two independent evaluations. Only the live caller can retry.
    private fun checkSharedHttpCancellation(source: String) = runBlocking {
        val events = mutableListOf<String>()
        bridge.uiBridge = object : JsUiBridge {
            override fun showLoading(owner: QuickJsRuntime, onCancel: JsCallbackRef?): Long {
                events += "show"
                return 19
            }
            override fun cancelLoading(id: Long) { events += "close $id" }
            override fun showMessage(message: String?) { events += "message" }
        }
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.Stall).build())
        server.enqueue(MockResponse.Builder().body("fresh").build())
        runtime.eval("""
            const request = () => Network.get('${server.url("/shared")}', {});
            $source
            let lateId;
        """.trimIndent())
        val owner = async(start = CoroutineStart.UNDISPATCHED) {
            runtime.eval("""
                const id = UI.showLoading();
                load().catch(() => {
                    lateId = UI.showLoading(() => {});
                    sendMessage({method:'UI', function:'showMessage', message:'old'});
                    return Network.get('${server.url("/stale")}', {});
                }).finally(() => UI.cancelLoading(id))
            """.trimIndent())
        }
        assertEquals("/shared", server.takeRequest(3, TimeUnit.SECONDS)?.url?.encodedPath)
        val waiter = async(start = CoroutineStart.UNDISPATCHED) {
            runtime.eval("load().catch(async () => [busy(), await load()])")
        }
        assertEquals(true, runtime.eval("busy()"))
        owner.cancelAndJoin()
        assertEquals(listOf(false, "fresh"), withTimeout(3_000) { waiter.await() })
        assertEquals("/shared", server.takeRequest(3, TimeUnit.SECONDS)?.url?.encodedPath)
        assertEquals(2, server.requestCount)
        assertEquals(listOf(false, 0L), runtime.eval("[busy(), lateId]"))
        assertEquals(listOf("show", "close 19"), events)
        assertEquals(0, runtime.callbackCount())
    }

    @Test
    fun cancelledChallengeInvalidatesScriptBeforeItsHttpCatchRuns() = runBlocking {
        challengeHandler = CloudflareChallengeHandler { throw CancellationException("left page") }
        bridge.uiBridge = object : JsUiBridge {
            override fun showLoading(owner: QuickJsRuntime, onCancel: JsCallbackRef?) = 23L
        }
        server.enqueue(MockResponse.Builder().code(403).addHeader("cf-mitigated", "challenge").build())
        val request = async {
            runtime.eval("""
                let lateId;
                Network.get('${server.url("/challenge")}', {}).catch(() => lateId = UI.showLoading(() => {}))
            """.trimIndent())
        }
        withTimeout(3_000) { request.join() }
        assertTrue(request.isCancelled)
        assertEquals(0L, runtime.eval("lateId"))
        assertEquals(0, runtime.callbackCount())
        assertEquals(1, server.requestCount)
    }

    @Test
    fun cancellationBeforeDispatchReclaimsHandlesAndKeepsIndependentTimer() = runBlocking {
        runtime.eval("globalThis.timer = new Promise(r => setTimeout(() => setTimeout(() => r(42), 10), 30)); void 0")
        lateinit var pending: Job
        bridge.uiBridge = object : JsUiBridge {
            override fun showLoading(owner: QuickJsRuntime, onCancel: JsCallbackRef?): Long {
                pending.cancel()
                return 0
            }
        }
        pending = async(start = CoroutineStart.LAZY) {
            runtime.eval("""
                UI.showLoading();
                sendMessage({method:'delay', time:60000, nested:[{callback:()=>1}]})
            """.trimIndent())
        }
        withTimeout(3_000) { pending.join() }
        assertTrue(pending.isCancelled)
        assertEquals(0, runtime.callbackCount())
        assertEquals(42L, withTimeout(3_000) { runtime.eval("timer") })
    }

    @Test
    fun cancellationAfterAcceptanceReleasesQueuedHandlesWithoutRunningUi() = runBlocking {
        val resume = CountDownLatch(1)
        var shown = false
        bridge.uiBridge = object : JsUiBridge {
            override suspend fun showDialog(title: String?, content: String?, actions: List<*>?) {
                shown = true
            }
        }
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { io ->
            QuickJsRuntime(context, bridge, ioDispatcher = io).use { vm ->
                val live = vm.eval("() => 42") as JsCallbackRef
                io.executor.execute { resume.await() }
                val queued = async(start = CoroutineStart.UNDISPATCHED) {
                    vm.eval("sendMessage({method:'UI', function:'showDialog', actions:[{tap:()=>1}, ()=>2]})")
                }
                try {
                    // The count runs on the VM after start() accepted both handles, before IO runs.
                    assertEquals(3, vm.callbackCount())
                    queued.cancel()
                } finally {
                    resume.countDown()
                }
                withTimeout(3_000) { queued.join() }
                assertTrue(queued.isCancelled)
                assertFalse(shown)
                assertEquals(1, vm.callbackCount())
                assertEquals(42L, live.invoke())
                live.release()
                assertEquals(0, vm.callbackCount())
            }
        }
    }

    @Test
    fun bridgeCancellationBypassesScriptRetryButOrdinaryFailureCanRetry() = runBlocking {
        var attempts = 0
        bridge.uiBridge = object : JsUiBridge {
            override suspend fun showSelectDialog(title: String?, options: List<*>?, initialIndex: Int?) =
                when (++attempts) {
                    1 -> throw CancellationException("left page")
                    2 -> error("retry")
                    else -> 42
                }
        }
        val script = "const ask=()=>sendMessage({method:'UI',function:'showSelectDialog'}); ask().catch(ask)"
        val cancelled = async { runtime.eval(script) }
        withTimeout(3_000) { cancelled.join() }
        assertTrue(cancelled.isCancelled)
        assertEquals(1, attempts)
        assertEquals(42L, runtime.eval("ask().catch(ask)"))
        assertEquals(3, attempts)
    }

    @Test
    fun cancellingCallbackWaitsForWorkerToReleaseNestedHandles() = runBlocking {
        val entered = CompletableDeferred<JsCallbackRef>()
        bridge.uiBridge = object : JsUiBridge {
            override suspend fun showDialog(title: String?, content: String?, actions: List<*>?): Nothing {
                entered.complete(actions!!.single() as JsCallbackRef)
                awaitCancellation()
            }
        }
        val callback = runtime.eval("""
            async () => {
                await Promise.resolve();
                return compute("() => sendMessage({method:'UI', function:'showDialog', actions:[()=>42]})");
            }
        """.trimIndent()) as JsCallbackRef
        val request = async { callback.invoke() }
        val worker = withTimeout(3_000) { entered.await() }.owner
        assertEquals(1, worker.callbackCount())
        withTimeout(3_000) { request.cancelAndJoin() }
        assertEquals(0, worker.callbackCount())
        assertEquals(1, runtime.callbackCount())
        callback.release()
        assertEquals(0, runtime.callbackCount())
    }

    @Test
    fun concurrentPromisesCanBeCancelledAndTheVmCanBeClosedWithPendingCalls() = runBlocking {
        val values = (1..20).map { i -> async {
            runtime.eval("new Promise(resolve=>setTimeout(()=>resolve($i), ${21-i})).then(n=>n*2)")
        } }.awaitAll()
        assertEquals((1L..20L).map { it * 2 }, values)
        assertNull(withTimeoutOrNull(25) { runtime.eval("new Promise(r=>{globalThis.finishLater=r})") })
        assertEquals(9L, runtime.eval("finishLater(()=>42); 9"))
        val started = CompletableDeferred<Unit>()
        bridge.uiBridge = object : JsUiBridge {
            override fun showLoading(owner: QuickJsRuntime, onCancel: JsCallbackRef?): Long {
                started.complete(Unit)
                return 1
            }
        }
        val pending = async { runtime.eval("UI.showLoading(); new Promise(()=>{})") }
        withTimeout(5_000) { started.await() }
        runtime.close()
        withTimeout(5_000) { pending.join() }
        assertTrue(pending.isCancelled)
        assertTrue(runCatching { runtime.eval("0") }.isFailure)
    }

    @Test
    fun processImageSupportsOriginalSignaturePromisesAndByteWindows() = runBlocking {
        QuickJsWorkerPool(context, bridge, 1).use { pool ->
            val original = byteArrayOf(1, 2, 3)
            suspend fun process(body: String) = pool.processImage(
                "function processImage(image, cid, eid, page, key) { $body }",
                original, "id'中文", "chapter/2", 7, null,
            )
            assertArrayEquals(original, process("""
                if (cid !== "id'中文" || eid !== "chapter/2" || page !== 7 || key !== null) throw "args";
                return image;
            """))
            assertArrayEquals(byteArrayOf(2, 3), process("return Promise.resolve(new Uint8Array(image, 1));"))
            assertArrayEquals(byteArrayOf(4), process("""
                return { image: Promise.resolve(new Uint8Array([4])), onCancel() { globalThis.bad = 1; } };
            """))
            assertNull(pool.compute("() => globalThis.bad"))
        }
    }

    @Test
    fun processImageRejectsInvalidBytesBeforeSerializationAndKeepsOriginal() = runBlocking {
        val max = QuickJsWorkerPool.MAX_PROCESS_IMAGE_BYTES
        QuickJsWorkerPool(context, bridge, 1).use { pool ->
            suspend fun process(input: ByteArray, result: String) = pool.processImage(
                "function processImage(b) { globalThis.entered = true; return $result; }", input, "c", "e", 1, "s",
            )
            assertTrue(runCatching { process(ByteArray(max + 1), "b") }.exceptionOrNull() is IllegalArgumentException)
            assertNull(pool.compute("() => globalThis.entered"))
            val original = byteArrayOf(5)
            val invalid = listOf(
                "new Uint8Array($max + 1)", "new Uint8Array(0)", "Promise.reject('bad')", "() => {}",
                // A tiny return value still has to respect the VM's 128 MiB working memory limit.
                "(new ArrayBuffer(129 * 1024 * 1024), b)",
            )
            for (value in invalid) {
                val failure = runCatching { process(original, value) }.exceptionOrNull()
                assertTrue(failure.toString(), failure is JavaScriptRuntimeException)
            }
            assertArrayEquals(byteArrayOf(7), process(original, "new Uint8Array(b).fill(7)"))
            assertEquals(5, original.single().toInt())
            val large = ByteArray(max).apply { this[lastIndex] = 23 }
            assertArrayEquals(large, process(large, "b"))
        }
    }

    @Test
    fun processImageCancelsOnceBeforeNextPageAndKeepsOtherCallsAlive() = runBlocking {
        QuickJsWorkerPool(context, bridge, 1).use { pool ->
            suspend fun process(body: String) = pool.processImage(
                "function processImage(b) { $body }", byteArrayOf(9), "c", "e", 1, "s",
            )
            val blocked = async(start = CoroutineStart.UNDISPATCHED) {
                process("""
                    globalThis.cancelled = 0;
                    return {image: new Promise(() => {}), onCancel() { ++cancelled; throw "cleanup"; }};
                """)
            }
            assertEquals(0L, pool.compute("() => globalThis.cancelled"))
            val waiting = async(start = CoroutineStart.UNDISPATCHED) {
                process("globalThis.ran = true; return b;")
            }
            assertNull(pool.compute("() => globalThis.ran"))
            val other = async(start = CoroutineStart.UNDISPATCHED) {
                pool.compute("async () => { await sendMessage({method:'delay', time:50}); return 42; }")
            }
            withTimeout(3_000) { blocked.cancelAndJoin() }
            assertArrayEquals(byteArrayOf(9), waiting.await())
            assertEquals(1L, pool.compute("() => cancelled"))
            assertEquals(42L, other.await())
        }
    }

    @Test
    fun processImageCancelsAfterAwaitAndNeverExportsCallbackHandles() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        bridge.uiBridge = object : JsUiBridge {
            override fun showLoading(owner: QuickJsRuntime, onCancel: JsCallbackRef?): Long {
                entered.complete(Unit)
                return 3L
            }
        }
        val pending = async {
            runtime.processImage("""
                b => ({ image: (async () => {
                    await sendMessage({method:'delay',time:10});
                    UI.showLoading();
                    for (;;) {}
                })(), onCancel() { globalThis.stopped = true; } })
            """.trimIndent(), byteArrayOf(1))
        }
        withTimeout(3_000) { entered.await(); pending.cancelAndJoin() }
        assertEquals(true, runtime.eval("globalThis.stopped"))
        assertEquals(0, runtime.callbackCount())
        assertArrayEquals(byteArrayOf(2), runtime.processImage("b => b", byteArrayOf(2)))
    }

    @Test
    fun workersUseFourIndependentGlobalsAndImageProtocol() = runBlocking {
        assertEquals(7L, runtime.eval("compute('(a,b)=>a+b', 3, 4)"))
        val input = MemoryImageCanvasBridge.empty(4, 3)
        QuickJsWorkerPool(context, bridge).use { pool ->
            val observations = (0 until 4).map { async {
                pool.compute("() => globalThis.seen = (globalThis.seen || 0) + 1")
            } }.awaitAll()
            assertEquals(listOf(1L, 1L, 1L, 1L), observations)
            assertNull(runtime.eval("globalThis.seen"))
            val output = pool.modifyImage(
                """
                function modifyImage(image) {
                    const part = image.copyRange(0, 0, image.width, image.height);
                    const rotated = part.copyAndRotate90();
                    const result = Image.empty(rotated.width, rotated.height);
                    result.fillImageAt(0, 0, rotated);
                    result.fillImageRangeAt(0, 0, rotated, 0, 0, 1, 2);
                    return result;
                }
                """.trimIndent(), input,
            )
            assertEquals(3, MemoryImageCanvasBridge.width(output))
            assertEquals(4, MemoryImageCanvasBridge.height(output))
            MemoryImageCanvasBridge.release(input)
            MemoryImageCanvasBridge.release(output)
        }
    }

    @Test
    fun uiAcceptsAsyncValidatorsAndNumericLoadingIds() = runBlocking {
        assertNull(runtime.eval("UI.showInputDialog('input', null, null)"))
        var validatorHandle: JsCallbackRef? = null
        var cancelled = 0L
        bridge.uiBridge = object : JsUiBridge {
            override fun showLoading(owner: QuickJsRuntime, onCancel: JsCallbackRef?) = 19L
            override fun cancelLoading(id: Long) { cancelled = id }
            override suspend fun showInputDialog(title: String?, validator: JsCallbackRef?, image: Any?): Any? {
                validatorHandle = validator
                assertArrayEquals(byteArrayOf(1), image as ByteArray)
                return validator!!.invoke("abc")
            }
        }
        assertEquals(19L, runtime.eval("const id = UI.showLoading(()=>{}); UI.cancelLoading(id); id"))
        assertEquals(19L, cancelled)
        assertEquals("abc!", runtime.eval("UI.showInputDialog('test', async x=>x+'!', new Uint8Array([1]))"))
        assertNotNull(validatorHandle)
        assertTrue(runCatching { validatorHandle!!.invoke("x") }.isFailure)
        assertEquals("android", runtime.eval("APP.platform"))
        assertEquals("1.6.5", runtime.eval("APP.version"))
        assertTrue(runtime.eval("typeof APP.locale === 'string' && createUuid() !== createUuid()") == true)
    }

    @Test
    fun failedWriteLeavesDataIntactAndANewVmCanReadTheSameFile() = runBlocking {
        val source = "Object.assign(new ComicSource(), {key:'atomic_test'})"
        runtime.eval("const src = $source; src.saveData('token', 'prior')")
        assertTrue(runCatching { runtime.eval("src.saveData('token', ()=>1)") }.isFailure)
        assertEquals("prior", runtime.eval("src.loadData('token')"))
        runtime.eval("src.saveData('account', ['user','fixture']); src.saveData('settings',{auto:true})")
        runtime.eval("src.saveData('custom',{__reveneraCallback:7}); src.saveData('note', '漫画')")
        val reloaded = JsMessageDispatcher(context, httpClient, RoomCookieJar(database.cookieDao()))
        reloaded.use {
            QuickJsRuntime(context, reloaded).use { fresh ->
                assertEquals("prior", fresh.eval("const src = $source; src.loadData('token')"))
                assertEquals(true, fresh.eval("src.isLogged && src.loadSetting('auto')"))
                assertEquals("漫画", fresh.eval("src.loadData('note')"))
                assertEquals(mapOf("__reveneraCallback" to 7L), fresh.eval("src.loadData('custom')"))
                assertNull(fresh.eval("src.deleteData('note'); src.loadData('note')"))
            }
        }
        assertTrue(context.filesDir.resolve("comic_source").listFiles()!!.none { it.extension == "tmp" })
    }

    @Test
    fun userJsonCannotMasqueradeAsCallbackOrBinaryHandles() = runBlocking {
        val cb = runtime.eval("x=>x+1") as JsCallbackRef
        val marker = mapOf("__reveneraCallback" to cb.id)
        val json = listOf(marker, mapOf("__reveneraBytes" to "text"), mapOf("__reveneraObject" to marker))
        val copy = runtime.call("value => value", listOf(json))
        assertEquals(json, copy)
        runtime.releaseCallbacks(copy)
        assertEquals(2L, cb.invoke(1))
        cb.release()
    }

    @Test
    fun cancellationInterruptsOnlyRunningImageAndReleasesItsFrame() = runBlocking {
        val allocated = CompletableDeferred<Long>()
        val memory = MemoryImageCanvasBridge
        bridge.imageBridge = object : JsImageCanvasBridge by memory {
            override fun empty(width: Int, height: Int): Long =
                memory.empty(width, height).also { allocated.complete(it) }
        }
        val input = memory.empty(2, 3)
        try {
            val pending = async {
                runtime.modifyImage("""
                    (() => {
                        const frame = Image.empty(2, 2);
                        const end = Date.now() + 5000;
                        while (Date.now() < end) {}
                        return frame.key;
                    })()
                """.trimIndent(), input)
            }
            val copy = withTimeout(5_000) { allocated.await() }
            withTimeout(2_000) { pending.cancelAndJoin() }
            assertEquals(0, memory.width(copy))
            assertEquals(input, runtime.modifyImage("new Image($input).key", input))
            assertEquals(42L, runtime.eval("6 * 7"))
            assertEquals(0, runtime.callbackCount())
        } finally {
            memory.release(input)
        }
    }

    @Test
    fun imageFramesReleaseOwnedCopiesWhenCompletedOrThrown() = runBlocking {
        val memory = MemoryImageCanvasBridge
        val released = mutableListOf<Long>()
        bridge.imageBridge = object : JsImageCanvasBridge by memory {
            override fun release(key: Long) {
                released += key
                memory.release(key)
            }
        }
        val input = memory.empty(3, 2)
        try {
            QuickJsWorkerPool(context, bridge, workerCount = 1).use { pool ->
                val output = pool.modifyImage(
                    "function modifyImage(i){const tmp=i.copyAndRotate90();return tmp.copyRange(0,0,1,1)}", input,
                )
                assertEquals(1, released.size)
                assertEquals(0, memory.width(released.single()))
                assertEquals(1, memory.width(output))
                memory.release(output)
                assertTrue(runCatching {
                    pool.modifyImage("function modifyImage(i){ Image.empty(2,2); throw 'stop' }", input)
                }.isFailure)
                assertEquals(2, released.size)
                assertEquals(0, memory.width(released.last()))
                assertEquals(3, memory.width(input))
            }
        } finally {
            memory.release(input)
        }
    }

    @Test
    fun clipboardPromisesAndV1UuidMatchTheReferenceApi() = runBlocking {
        assertEquals("剪贴板", runtime.eval("setClipboard('剪贴板').then(()=>getClipboard())"))
        val uuid = java.util.UUID.fromString(runtime.eval("createUuid()") as String)
        assertEquals(1, uuid.version())
        assertEquals(2, uuid.variant())
    }

    @Test
    fun networkPreservesExplicitMediaTypeAndObjectBody() = runBlocking {
        val url = server.url("/json").toString()
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        runtime.eval("Network.post('$url', {'Content-Type':'application/json'}, {page:2})")
        val request = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("""{"page":2}""", request.body!!.utf8())
        assertEquals("application/json", request.headers["Content-Type"])
    }
}
