package com.github.gwx90.revenera.core.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ImageDecoder
import android.security.NetworkSecurityPolicy
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import coil3.decode.DataSource
import coil3.disk.DiskCache
import coil3.request.SuccessResult
import coil3.toBitmap
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.image.di.ImageModule
import com.github.gwx90.revenera.core.image.di.readerMemoryCacheBytes
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.jsengine.ComicSourceParser
import com.github.gwx90.revenera.core.jsengine.JsImageCanvasBridge
import com.github.gwx90.revenera.core.jsengine.JsMessageDispatcher
import com.github.gwx90.revenera.core.jsengine.QuickJsRuntime
import com.github.gwx90.revenera.core.jsengine.QuickJsWorkerPool
import com.github.gwx90.revenera.core.network.CloudflareChallengeCoordinator
import com.github.gwx90.revenera.core.network.MemoryResponseCache
import com.github.gwx90.revenera.core.network.OkHttpClientProvider
import com.github.gwx90.revenera.core.network.ReVeneraHttpClient
import com.github.gwx90.revenera.core.network.RoomCookieJar
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowNativeBitmap
import org.robolectric.shadows.ShadowNativeImageDecoder
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ImageDownloaderTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val server = MockWebServer()
    private val db = Room.inMemoryDatabaseBuilder(context, ReVeneraDatabase::class.java).build()
    private val cookies = RoomCookieJar(db.cookieDao())
    private val cancelled = CompletableDeferred<Call>()
    private val http = ReVeneraHttpClient(object : OkHttpClientProvider {
        private val client = OkHttpClient.Builder().cookieJar(cookies).eventListener(object : EventListener() {
            override fun canceled(call: Call) { cancelled.complete(call) }
        }).build()
        override suspend fun currentClient() = client
    }, MemoryResponseCache(), CloudflareChallengeCoordinator())
    private val canvas = BitmapImageCanvasBridge()
    private val dispatcher = JsMessageDispatcher(context, http, cookies, imageBridge = canvas)
    private val runtime = QuickJsRuntime(context, dispatcher)
    private val pool = QuickJsWorkerPool(context, dispatcher)
    private val sources = ComicSourceManager(context, ComicSourceParser(context, runtime), runtime)
    private val cache = DiskCache.Builder().directory(context.cacheDir.resolve("test_images").toOkioPath())
        .maxSizeBytes(1024 * 1024).build()
    private fun newDownloader() = ImageDownloader(http, sources, pool, canvas) { cache }
    private val downloader = newDownloader()
    // Original 2x3 RGB sheet, rows red/green, blue/yellow, cyan/magenta.
    private val png = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAIAAAADCAIAAAA2iEnWAAAAFUlEQVR4nGP4z8DAAMIM////h5L/AU7GCPiowcu0AAAAAElFTkSuQmCC",
    )

    @Before
    fun start() = server.start()

    @After
    fun close() {
        pool.close()
        runtime.close()
        dispatcher.close()
        db.close()
        cache.shutdown()
        server.close()
    }

    private fun respond(bytes: ByteArray = png, delayMs: Long = 0) {
        server.enqueue(MockResponse.Builder().body(Buffer().write(bytes))
            .bodyDelay(delayMs, TimeUnit.MILLISECONDS).build())
    }

    private fun sourceScript(comic: String, version: String = "1.0.0") = """
        class ImageSource extends ComicSource {
            name = "Pictures"
            key = "pictures"
            version = "$version"
            comic = { $comic }
        }
    """.trimIndent()

    private suspend fun install(comic: String) {
        sources.install(sourceScript(comic), "pictures.js")
    }

    @Implements(NetworkSecurityPolicy::class)
    class BlockedCleartext {
        companion object {
            // Do not reuse the framework singleton initialized under a different test's shadows.
            @JvmStatic @Implementation
            fun getInstance(): NetworkSecurityPolicy = Shadow.newInstanceOf(NetworkSecurityPolicy::class.java)
        }

        @Implementation
        fun isCleartextTrafficPermitted(host: String) = host != "images.example"
    }

    @Test
    @Config(shadows = [BlockedCleartext::class])
    fun blockedChapterImageLoadsAndDecodesJpegOnFirstHttpsRequest() = runBlocking {
        assertFalse(NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted("images.example"))
        val page = "images.example/chapter/1.jpg?size=full"
        install("""onImageLoad: () => ({url: "http://$page"})""")
        val jpeg = ByteArrayOutputStream().apply {
            ImageIO.write(BufferedImage(2, 3, BufferedImage.TYPE_INT_RGB), "jpg", this)
        }.toByteArray()
        val requests = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request.url.toString()
            if (!request.url.isHttps) throw IOException("Cleartext rejected")
            Response.Builder().request(request).code(200).protocol(Protocol.HTTP_2)
                .message("OK").body(jpeg.toResponseBody()).build()
        }.build()
        val api = ReVeneraHttpClient(object : OkHttpClientProvider {
            override suspend fun currentClient() = client
        }, MemoryResponseCache(), CloudflareChallengeCoordinator())
        val source = ImageDownloader(api, sources, pool, canvas) { cache }
        val image = ComicImage("page-1", "pictures", "book", "chapter")
        (source.load(image) as ReaderImageHandle.DiskFile).use {
            assertEquals("image/jpeg", it.mimeType)
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(it.file))
            assertEquals(2, bitmap.width)
            assertEquals(3, bitmap.height)
        }
        assertEquals(listOf("https://$page"), requests)
    }

    @Test
    fun diskHitHasIndependentLeasesAndNoSecondRequest() = runBlocking {
        respond()
        val model = ComicImage(server.url("/original").toString())
        val first = downloader.load(model) as ReaderImageHandle.DiskFile
        (downloader.load(model) as ReaderImageHandle.DiskFile).use { second ->
            assertEquals(first.file, second.file)
            cache.openSnapshot(model.cacheKey)!!.use { assertEquals(it.data.toFile(), second.file) }
            first.close()
            assertEquals("image/png", second.mimeType)
            assertArrayEquals(png, second.file.readBytes())
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun avifKeepsMimeTypeAndOriginalBytesAcrossDiskHits() = runBlocking {
        val avif = requireNotNull(javaClass.getResourceAsStream("/solid-red.avif")).use { it.readBytes() }
        respond(avif)
        val image = ComicImage(server.url("/opaque").toString())
        repeat(2) {
            (downloader.load(image) as ReaderImageHandle.DiskFile).use {
                assertEquals("image/avif", it.mimeType)
                assertArrayEquals(avif, it.file.readBytes())
            }
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun compatibleAvifBrandSurvivesColdCacheAndDoesNotMatchOutsideFtyp() = runBlocking {
        val original = requireNotNull(javaClass.getResourceAsStream("/solid-red.avif")).use { it.readBytes() }
        val bytes = original.clone().also { "mif1".encodeToByteArray().copyInto(it, 8) }
        for (brand in listOf("avif", "avis")) {
            brand.encodeToByteArray().copyInto(bytes, 16)
            respond(bytes)
            val image = ComicImage(server.url("/$brand").toString())
            repeat(2) {
                (newDownloader().load(image) as ReaderImageHandle.DiskFile).use {
                    assertEquals("image/avif", it.mimeType)
                    assertArrayEquals(bytes, it.file.readBytes())
                }
            }
        }
        // An AVIF-looking minor version and the next box must not override HEIF.
        bytes[3] = 16
        "avif".encodeToByteArray().copyInto(bytes, 12)
        respond(bytes)
        (downloader.load(ComicImage(server.url("/heif").toString())) as ReaderImageHandle.DiskFile).use {
            assertEquals("image/heif", it.mimeType)
        }
        assertEquals(3, server.requestCount)
    }

    // Host Skia produces software pixels even when Android's hardware allocator is requested.
    @Implements(ImageDecoder::class, callNativeMethodsByDefault = true)
    class RecordingDecoder : ShadowNativeImageDecoder() {
        @RealObject private lateinit var decoder: ImageDecoder

        @Implementation
        fun setAllocator(value: Int) {
            Shadow.directlyOn<Unit, ImageDecoder>(
                decoder, ImageDecoder::class.java, "setAllocator", ClassParameter.from(Int::class.javaPrimitiveType, value),
            )
            requested = decoder.allocator
            afterAllocator?.invoke()
        }

        companion object {
            var requested = ImageDecoder.ALLOCATOR_DEFAULT
            var afterAllocator: (() -> Unit)? = null
        }
    }

    @Test
    @Config(shadows = [RecordingDecoder::class])
    fun coilRequestsHardwareForOriginalsAndWorkerUsesMutableSoftware() = runBlocking {
        respond()
        val image = ComicImage(server.url("/hardware").toString())
        val loader = ImageModule.imageLoader(context, downloader) { cache }
        try {
            val hit = loader.execute(image.request(context))
            if (hit is coil3.request.ErrorResult) throw hit.throwable
            assertEquals(2, (hit as SuccessResult).image.width)
            assertEquals(ImageDecoder.ALLOCATOR_HARDWARE, RecordingDecoder.requested)
        } finally {
            loader.shutdown()
        }
        install("""onImageLoad: url => ({url, modifyImage: "function modifyImage(i) { return i }"})""")
        respond()
        val modified = downloader.load(image.copy(sourceKey = "pictures")) as ReaderImageHandle.DecodedBitmap
        assertEquals(ImageDecoder.ALLOCATOR_SOFTWARE, RecordingDecoder.requested)
        assertTrue(modified.bitmap.isMutable)
        assertEquals(Color.RED, modified.bitmap.getPixel(0, 0))
    }

    @Test
    @Config(shadows = [RecordingDecoder::class])
    fun fullBudgetRejectsCachedImageBeforePixelAllocationWithoutEvictingIt() = runBlocking {
        install("""onImageLoad: url => ({url, modifyImage: "function modifyImage(i) { return i }"})""")
        val image = ComicImage(server.url("/budget").toString(), "pictures")
        respond()
        downloader.load(image).close()
        RecordingDecoder.requested = ImageDecoder.ALLOCATOR_DEFAULT
        withFullBudget {
            val failure = runCatching { downloader.load(image) }.exceptionOrNull()
            assertTrue(failure is ImageBudgetExceeded)
            assertEquals(ImageDecoder.ALLOCATOR_DEFAULT, RecordingDecoder.requested)
        }
        assertEquals(2, (downloader.load(image) as ReaderImageHandle.DecodedBitmap).bitmap.width)
        assertEquals(1, server.requestCount)
    }

    private inline fun withFullBudget(check: () -> Unit) {
        canvas.DecodeReservation(4096, 4096).use {
            canvas.DecodeReservation(4096, 4096).use { check() }
        }
    }

    @Test
    @Config(shadows = [RecordingDecoder::class])
    fun decoderFailureAndCancellationAfterHeaderReleaseReservation() = runBlocking {
        install("""onImageLoad: url => ({url, modifyImage: "function modifyImage(i) { return i }"})""")
        val image = ComicImage(server.url("/broken").toString(), "pictures")
        for (failure in listOf(IOException("decoder failed"), CancellationException("cancel decode"))) {
            respond()
            RecordingDecoder.afterAllocator = { throw failure }
            try {
                val error = runCatching { downloader.load(image) }.exceptionOrNull()
                assertEquals(failure.javaClass, error?.javaClass)
                assertEquals(failure.message, error?.message)
            } finally {
                RecordingDecoder.afterAllocator = null
            }
            withFullBudget { assertNull(cache.openSnapshot(image.cacheKey)) }
        }
        respond()
        downloader.load(image).close()
    }

    @Test
    fun highDepthImageKeepsPrecisionThroughWorkerRotation() = runBlocking {
        val rgb = requireNotNull(javaClass.getResourceAsStream("/solid-16.png")).use { it.readBytes() }
        install("""onImageLoad: url => ({url, modifyImage: "function modifyImage(i) { return i.copyAndRotate90() }"})""")
        respond(rgb)
        val image = ComicImage(server.url("/high-depth").toString(), "pictures")
        val hit = downloader.load(image) as ReaderImageHandle.DecodedBitmap
        assertEquals(Bitmap.Config.RGBA_F16, hit.bitmap.config)
        assertTrue(hit.bitmap.isMutable)
        assertTrue(Color.red(hit.bitmap.getPixel(0, 0)) > 240)
    }

    @Test
    fun htmlNeverReachesDiskAndFailedFlightCanBeRetried() = runBlocking {
        val model = ComicImage(server.url("/bad").toString(), thumbnail = true)
        respond(" \n<!DOCTYPE html><html>not an image</html>".encodeToByteArray())
        val failure = runCatching { downloader.load(model) }.exceptionOrNull()
        assertTrue(failure is IOException && failure.message.orEmpty().contains("HTML"))
        assertNull(cache.openSnapshot(model.cacheKey))
        respond()
        downloader.load(model).close()
        assertEquals(2, server.requestCount)
    }

    @Test
    fun discardsStaleHtmlBeforeOpeningAReaderLease() = runBlocking {
        val image = ComicImage(server.url("/stale").toString())
        cache.openEditor(image.cacheKey)!!.apply {
            data.toFile().writeText("<html>blocked</html>")
            commit()
        }
        respond()
        (downloader.load(image) as ReaderImageHandle.DiskFile).use { assertArrayEquals(png, it.file.readBytes()) }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun remainingReadersShareOneRequestEvenWhenFirstCancels() = runBlocking {
        for (count in listOf(2, 5)) {
            respond(delayMs = 150)
            val model = ComicImage(server.url("/shared/$count").toString())
            val waiters = List(count) {
                async(start = CoroutineStart.UNDISPATCHED) { downloader.load(model) }
            }
            waiters.first().cancelAndJoin()
            waiters.drop(1).awaitAll().forEach { handle ->
                handle.use { assertArrayEquals(png, (it as ReaderImageHandle.DiskFile).file.readBytes()) }
            }
        }
        assertEquals(2, server.requestCount)
        assertFalse(cancelled.isCompleted)
    }

    @Test
    fun lastReaderCancelsInFlightCallAndNextReaderStartsFresh() = runBlocking {
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.Stall).build())
        val model = ComicImage(server.url("/stalled").toString())
        val first = async(start = CoroutineStart.UNDISPATCHED) { downloader.load(model) }
        val second = async(start = CoroutineStart.UNDISPATCHED) { downloader.load(model) }
        assertEquals("/stalled", server.takeRequest(3, TimeUnit.SECONDS)!!.url.encodedPath)
        first.cancelAndJoin()
        assertFalse(cancelled.isCompleted)
        second.cancelAndJoin()
        val call = withTimeout(2_000) { cancelled.await() }
        assertTrue(call.isCanceled())
        assertNull(cache.openSnapshot(model.cacheKey))

        respond()
        (withTimeout(3_000) { downloader.load(model) } as ReaderImageHandle.DiskFile).use {
            assertArrayEquals(png, it.file.readBytes())
        }
        assertEquals(2, server.requestCount)
    }

    @Test
    fun cancellingLastReaderStopsRunningWorkerAndReturnsFullBudget() = runBlocking {
        val started = CompletableDeferred<Pair<Long, Long>>()
        dispatcher.imageBridge = object : JsImageCanvasBridge by canvas {
            override fun copyAndRotate90(key: Long): Long =
                canvas.copyAndRotate90(key).also { started.complete(key to it) }
        }
        install("""
            onImageLoad: url => ({ url, modifyImage:
                "function modifyImage(i) { const b = i.copyAndRotate90(); " +
                "const end = Date.now() + 5000; while (Date.now() < end) {} return b }" })
        """)
        respond()
        val image = ComicImage(server.url("/cancel-script").toString(), "pictures")
        val reader = async { downloader.load(image) }
        val (input, copy) = withTimeout(5_000) { started.await() }
        reader.cancelAndJoin()
        withTimeout(2_000) { while (canvas.width(input) != 0) yield() }
        assertEquals(0, canvas.width(copy))
        withFullBudget { assertNull(cache.openSnapshot(image.cacheKey)) }
    }

    @Test
    fun inlineImageUsesNoTransportAndNeverNamesTheCacheEntryAfterTheUrl() = runBlocking {
        val model = ComicImage("data:image/png;base64," + Base64.getEncoder().encodeToString(png))
        assertTrue(model.cacheKey.matches(Regex("[0-9a-f]{64}")))
        (downloader.load(model) as ReaderImageHandle.DiskFile).use { assertArrayEquals(png, it.file.readBytes()) }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun accountChangesSeparateCoilMemoryDiskAndActiveRequests() = runBlocking {
        install("onImageLoad: url => ({url})")
        val source = requireNotNull(sources.find("pictures"))
        val image = ComicImage(server.url("/image").toString(), "pictures", "007", "01")
        val anonymous = downloader.memoryKey(image)
        respond()
        downloader.load(image).close()
        source.saveData("account", listOf("reader", "fixture"))
        val signedIn = downloader.memoryKey(image)
        assertFalse(anonymous == signedIn)
        respond()
        downloader.load(image).close()
        newDownloader().load(image).close()
        assertEquals(2, server.requestCount)
        cache.openSnapshot(image.cacheKey)!!.use {
            val metadata = it.metadata.toFile().readText()
            assertFalse(metadata.contains("reader") || metadata.contains("fixture"))
        }
        server.takeRequest()
        server.takeRequest()
        val other = image.copy(episodeId = "02")
        val release = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                check(release.await(10, TimeUnit.SECONDS))
                return MockResponse.Builder().body(Buffer().write(png)).build()
            }
        }
        val pending = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching { downloader.load(other).use {} }.exceptionOrNull()
        }
        try {
            checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            source.deleteData("account")
        } finally {
            release.countDown()
        }
        assertFalse(signedIn == downloader.memoryKey(image))
        assertTrue(pending.await() is IOException)
        assertNull(cache.openSnapshot(other.cacheKey))
        downloader.load(image).close()
        assertEquals(4, server.requestCount)
    }

    @Test
    fun sourceControlsPostAndRetriesWithFreshSliceCallback() = runBlocking {
        install("""
            onImageLoad: (key, cid, eid) => ({
                url: "${server.url("/fail")}", method: "POST",
                data: {key, cid, eid}, headers: {"X-Source": "custom"},
                onResponse: () => { throw Error("stale callback") },
                onLoadFailed: async () => ({
                    url: "${server.url("/retry")}",
                    onResponse: async bytes => new Uint8Array(bytes).subarray(1)
                })
            })
        """)
        server.enqueue(MockResponse.Builder().code(503).build())
        respond(byteArrayOf(42) + png)
        val model = ComicImage("opaque", "pictures", "book", "chapter")
        (downloader.load(model) as ReaderImageHandle.DiskFile).use { assertArrayEquals(png, it.file.readBytes()) }
        val post = server.takeRequest()
        assertEquals("POST", post.method)
        assertEquals("custom", post.headers["X-Source"])
        assertEquals("application/json", post.headers["Content-Type"])
        assertEquals("chapter", org.json.JSONObject(post.body!!.utf8()).getString("eid"))
        assertEquals("/retry", server.takeRequest().url.encodedPath)
        assertEquals(2, server.requestCount)
    }

    @Implements(Bitmap::class, callNativeMethodsByDefault = true)
    class NoReencodingBitmap : ShadowNativeBitmap() {
        @Implementation
        fun compress(format: Bitmap.CompressFormat, quality: Int, stream: OutputStream): Boolean =
            error("modifyImage must pass the bitmap directly to Coil")
    }

    @Test
    @Config(shadows = [NoReencodingBitmap::class])
    fun workerOutputsOneSharedRotatedBitmapAndKeepsOriginalEncoding() = runBlocking {
        install("""
            onImageLoad: url => {
                if (globalThis.alreadyLoaded) throw Error("cache hit re-entered source")
                globalThis.alreadyLoaded = true
                return {url, modifyImage: "function modifyImage(i) { return i.copyRange(0,0,2,3).copyAndRotate90() }"}
            }
        """)
        respond(delayMs = 150)
        val image = ComicImage(server.url("/tiles").toString(), "pictures")
        val results = List(5) {
            async(start = CoroutineStart.UNDISPATCHED) {
                (downloader.load(image) as ReaderImageHandle.DecodedBitmap).bitmap
            }
        }.awaitAll()
        val bitmap = results.first()
        results.forEach { assertSame(bitmap, it) }
        assertEquals(3, bitmap.width)
        assertEquals(2, bitmap.height)
        assertEquals(Color.CYAN, bitmap.getPixel(0, 0))
        assertEquals(Color.RED, bitmap.getPixel(2, 0))
        assertFalse(bitmap.isRecycled)
        cache.openSnapshot(image.cacheKey)!!.use { assertArrayEquals(png, it.data.toFile().readBytes()) }
        val loader = ImageModule.imageLoader(context, downloader) { cache }
        try {
            val hit = loader.execute(image.request(context))
            if (hit is coil3.request.ErrorResult) throw hit.throwable
            assertEquals(DataSource.MEMORY, (hit as SuccessResult).dataSource)
            assertEquals(Color.MAGENTA, hit.image.toBitmap().getPixel(0, 1))
        } finally {
            loader.shutdown()
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    @Config(shadows = [NoReencodingBitmap::class])
    fun rebuiltDownloaderUsesSuccessfulRetryScriptWithoutReenteringSource() = runBlocking {
        install("""
            onImageLoad: url => {
                if (globalThis.requested) throw Error("unexpected source call")
                globalThis.requested = true
                return {
                    url, modifyImage: "function modifyImage(i) { return i }",
                    onLoadFailed: () => ({
                        url, headers: {"X-Private": "private-header"},
                        modifyImage: "function modifyImage(i) { return i.copyAndRotate90() }"
                    })
                }
            }
        """)
        server.enqueue(MockResponse.Builder().code(503).build())
        respond()
        val image = ComicImage(server.url("/retry-script").toString(), "pictures")
        downloader.load(image).close()
        cache.openSnapshot(image.cacheKey)!!.use {
            assertArrayEquals(png, it.data.toFile().readBytes())
            val metadata = it.metadata.toFile().readText()
            assertFalse(metadata.contains("private-header"))
            assertFalse(metadata.contains("retry-script"))
            val json = org.json.JSONObject(metadata)
            assertEquals(1, json.getInt("version"))
            assertEquals("pictures", json.getString("sourceKey"))
            assertEquals("1.0.0", json.getString("sourceVersion"))
            assertTrue(json.getString("modifyImage").contains("copyAndRotate90"))
        }
        // Close the old VM as a real restart does. Keep the same disk cache.
        runtime.close()
        QuickJsRuntime(context, dispatcher).use { restarted ->
            val installed = ComicSourceManager(context, ComicSourceParser(context, restarted), restarted)
            restarted.eval("globalThis.requested = true")
            val cold = ImageDownloader(http, installed, pool, canvas) { cache }
            val hit = cold.load(image) as ReaderImageHandle.DecodedBitmap
            assertEquals(3, hit.bitmap.width)
            assertEquals(Color.CYAN, hit.bitmap.getPixel(0, 0))
        }
        assertEquals(2, server.requestCount)
    }

    @Test
    fun reinstallWithSameVersionDoesNotRunRemovedSourceScript() = runBlocking {
        install("""onImageLoad: url => ({url, modifyImage: "function modifyImage(i) { return i.copyAndRotate90() }"})""")
        val image = ComicImage(server.url("/reinstalled").toString(), "pictures")
        respond()
        assertTrue(downloader.load(image) is ReaderImageHandle.DecodedBitmap)
        val oldKey = downloader.memoryKey(image)
        sources.remove("pictures")
        install("onImageLoad: url => ({url})")
        respond()
        downloader.load(image).use { assertTrue(it is ReaderImageHandle.DiskFile) }
        assertFalse(oldKey == downloader.memoryKey(image))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun upgradeRefetchesAndRemovalEvictsSourceImages() = runBlocking {
        install("""onImageLoad: url => ({url, modifyImage: "function modifyImage(i) { return i.copyAndRotate90() }"})""")
        val image = ComicImage(server.url("/version").toString(), "pictures")
        respond()
        assertTrue(downloader.load(image) is ReaderImageHandle.DecodedBitmap)
        val old = sources.find("pictures")!!
        sources.replace(old, sourceScript("onImageLoad: url => ({url})", "2.0.0"))
        respond()
        (downloader.load(image) as ReaderImageHandle.DiskFile).use { assertArrayEquals(png, it.file.readBytes()) }
        newDownloader().load(image).close()
        assertEquals(2, server.requestCount)

        assertTrue(sources.remove("pictures"))
        assertTrue(runCatching { downloader.load(image) }.exceptionOrNull() is IOException)
        assertNull(cache.openSnapshot(image.cacheKey))
        assertEquals(2, server.requestCount)
    }

    @Test
    fun coilDoesNotReuseOldPixelsAfterUpgradeOrRemoval() = runBlocking {
        install("""onImageLoad: url => ({url, modifyImage: "function modifyImage(i) { return i.copyAndRotate90() }"})""")
        val image = ComicImage(server.url("/upgraded").toString(), "pictures")
        val loader = ImageModule.imageLoader(context, downloader) { cache }
        try {
            suspend fun width() = (loader.execute(image.request(context)) as SuccessResult).image.width
            respond()
            assertEquals(3, width())
            assertEquals(3, width())
            sources.replace(sources.find("pictures")!!, sourceScript(
                """onImageLoad: url => ({url, modifyImage: "function modifyImage(i) { return i }"})""", "2.0.0",
            ))
            respond()
            assertEquals(2, width())
            sources.remove("pictures")
            assertTrue(loader.execute(image.request(context)) is coil3.request.ErrorResult)
            assertEquals(2, server.requestCount)
        } finally {
            loader.shutdown()
        }
    }

    @Test
    fun corruptModifierIsDiscardedBeforeExecution() = runBlocking {
        install("""onImageLoad: url => ({url, modifyImage: "function modifyImage(i) { return i.copyAndRotate90() }"})""")
        val image = ComicImage(server.url("/corrupt").toString(), "pictures")
        respond()
        downloader.load(image).close()
        val corrupted = cache.openSnapshot(image.cacheKey)!!.use {
            it.metadata.toFile().readText().replace("i.copyAndRotate90()", "i")
        }
        cache.openEditor(image.cacheKey)!!.apply {
            data.toFile().writeBytes(png)
            metadata.toFile().writeText(corrupted)
            commit()
        }
        respond()
        val hit = newDownloader().load(image) as ReaderImageHandle.DecodedBitmap
        assertEquals(3, hit.bitmap.width)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun coilCropsTwoThumbnailsFromOneSourceResponse() = runBlocking {
        install("""
            onThumbnailLoad: key => ({
                url: "${server.url("/sprite")}", headers: {"X-Key": key},
                onResponse: bytes => new Uint8Array(bytes).subarray(1)
            })
        """)
        respond(byteArrayOf(0) + png)
        val loader = ImageModule.imageLoader(context, downloader) { cache }
        try {
            suspend fun pixel(x: Int): Int {
                val data = ComicImage("sheet@x=$x-${x + 1}&y=1-2", "pictures", thumbnail = true)
                val result = loader.execute(data.request(context))
                if (result is coil3.request.ErrorResult) throw result.throwable
                val bitmap = (result as SuccessResult).image.toBitmap()
                assertEquals(1, bitmap.width)
                assertEquals(1, bitmap.height)
                return bitmap.getPixel(0, 0)
            }
            assertEquals(Color.BLUE, pixel(0))
            assertEquals(Color.YELLOW, pixel(1))
            assertEquals("sheet", server.takeRequest().headers["X-Key"])
            assertEquals(1, server.requestCount)
        } finally {
            loader.shutdown()
        }
    }

    @Test
    fun limitsReaderMemoryByHeapAndFreeMemory() {
        val mib = 1024L * 1024L
        assertEquals(100 * mib, readerMemoryCacheBytes(mib, mib))
        assertEquals(200 * mib, readerMemoryCacheBytes(1600 * mib, 1024 * mib))
        assertEquals(500 * mib, readerMemoryCacheBytes(8192 * mib, 4096 * mib))
    }
}
