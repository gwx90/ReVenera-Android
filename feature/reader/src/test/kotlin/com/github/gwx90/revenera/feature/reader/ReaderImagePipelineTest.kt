package com.github.gwx90.revenera.feature.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.net.Uri
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import com.davemorrissey.labs.subscaleview.decoder.SkiaImageDecoder
import com.davemorrissey.labs.subscaleview.decoder.SkiaImageRegionDecoder
import com.github.gwx90.revenera.core.image.ComicImage
import com.github.gwx90.revenera.core.image.ReaderImageHandle
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import me.saket.telephoto.subsamplingimage.ImageBitmapOptions
import me.saket.telephoto.subsamplingimage.SubSamplingImageSource
import me.saket.telephoto.subsamplingimage.internal.ImageRegionDecoder
import okhttp3.Call
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@Implements(BitmapFactory::class)
class BlockedBounds {
    companion object {
        val entered = CompletableDeferred<String>()
        val finish = CountDownLatch(1)

        @JvmStatic
        @Implementation
        fun decodeFile(path: String, options: BitmapFactory.Options): Bitmap? {
            check(options.inJustDecodeBounds)
            entered.complete(path)
            check(finish.await(10, TimeUnit.SECONDS))
            options.outWidth = 1
            options.outHeight = 1
            return null
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
internal class ReaderImagePipelineTest : ReaderFixture() {
    @Test
    fun workerReceivesRealChapterAndOnlyLastTileReleasesProcessedFile() = runBlocking {
        settings.update { it.localProcessing(true, """
            function processImage(bytes, cid, eid, page, key) {
                if (cid !== 'id' || eid !== 'b' || page !== 1 || key !== 'reader_test') throw Error('wrong page')
                return bytes
            }
        """.trimIndent()) }
        val (binding, image) = open().pages.bindFirst()
        val file = checkNotNull(image.file)
        assertTrue(file.name.startsWith("reader-"))
        assertTrue(file.inputStream().use { it.readNBytes(png.size + 1) }.contentEquals(png))
        val tile = checkNotNull(image.lease.acquire())
        binding.close()
        assertTrue(file.exists())
        tile.close()
        assertFalse(file.exists())
    }

    @Test
    fun invalidWorkerOutputPreservesReadablePageAndWarns() = runBlocking {
        settings.update { it.localProcessing(true, "function processImage() { return new Uint8Array([1,2,3]) }") }
        val (binding, image) = open().pages.bindFirst()
        binding.use {
            assertTrue(checkNotNull(image.file).inputStream().use { it.readNBytes(png.size + 1) }.contentEquals(png))
            assertTrue(withTimeout(5000) { vm.messages.first() }.contains("已显示原图"))
        }
    }

    @Test
    fun chapterSwitchAndCloseCancelEveryInFlightPreloadAtOkHttp() = runBlocking {
        val started = Channel<Call>(Channel.UNLIMITED)
        val finish = CountDownLatch(1)
        val exited = CountDownLatch(4)
        onRequest = { call ->
            started.trySend(call)
            try {
                check(finish.await(15, TimeUnit.SECONDS))
            } finally {
                exited.countDown()
            }
        }
        suspend fun pair(channel: Channel<Call>) = withTimeout(5000) { setOf(channel.receive(), channel.receive()) }
        try {
            val first = open()
            val old = pair(started)
            assertEquals(setOf("/b/2", "/b/3"), old.map { it.request().url.encodedPath }.toSet())
            vm.select(ReaderStateMachine.Target(first.book.resolve(2, 2)))
            assertEquals(old, pair(cancelled))
            val second = awaitChapter()
            val next = pair(started)
            assertEquals(setOf("/c/2", "/c/3"), next.map { it.request().url.encodedPath }.toSet())
            assertTrue(next.none { it.isCanceled() })
            second.pages.close()
            assertEquals(next, pair(cancelled))
            assertTrue((old + next).all { it.isCanceled() })
        } finally {
            finish.countDown()
        }
        assertTrue(exited.await(5, TimeUnit.SECONDS))
    }

    @Test
    @Config(shadows = [BlockedBounds::class])
    fun chapterCloseCannotEvictAFileWhileReadingItsDimensions() = runBlocking {
        val image = ComicImage("https://reader.invalid/bounds")
        val pages = ChapterPages(this, listOf(image), downloader::load)
        try {
            pages.bind(1) { error("No display after close") }
            val file = File(withTimeout(5000) { BlockedBounds.entered.await() })
            pages.close()
            cache.remove(image.cacheKey)
            assertTrue(file.exists())
        } finally {
            pages.close()
            BlockedBounds.finish.countDown()
        }
        val file = File(BlockedBounds.entered.await())
        withTimeout(5000) { while (file.exists()) yield() }
    }

    @Test
    fun nativeBitmapAndRegionReadersSurviveUnbindAndDiskEviction() = runBlocking {
        val request = ComicImage("https://reader.invalid/tiles")
        val pages = ChapterPages(this, listOf(request), downloader::load)
        lateinit var region: LeasedRegionDecoder
        val (binding, page) = pages.bindFirst { region.recycle() }
        val file = checkNotNull(page.file)
        val uri = Uri.fromFile(file)
        val entered = CountDownLatch(2)
        val finishBitmap = CountDownLatch(1)
        val finishTile = CountDownLatch(1)
        var recycled = false
        region = LeasedRegionDecoder(page.lease, object : SkiaImageRegionDecoder() {
            override fun decodeRegion(rect: Rect, sampleSize: Int): Bitmap {
                entered.countDown()
                check(finishTile.await(10, TimeUnit.SECONDS))
                return super.decodeRegion(rect, sampleSize)
            }
            override fun recycle() {
                super.recycle()
                check(file.exists())
                recycled = true
            }
        })
        val bitmap = leasedBitmapDecoder(page.lease) { ctx, source ->
            entered.countDown()
            check(finishBitmap.await(10, TimeUnit.SECONDS))
            SkiaImageDecoder().decode(ctx, source)
        }
        try {
            region.init(context, uri)
            val full = async(Dispatchers.IO) { bitmap.decode(context, uri) }
            val tile = async(Dispatchers.IO) { region.decodeRegion(Rect(0, 0, 1, 1), 1) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            binding.close()
            cache.remove(request.cacheKey)
            assertTrue(file.exists())
            finishBitmap.countDown()
            assertEquals(1, full.await().width)
            assertTrue(file.exists())
            assertFalse(recycled)
            finishTile.countDown()
            assertEquals(1, tile.await().height)
            assertTrue(recycled)
            assertFalse(file.exists())
            assertNull(page.lease.acquire())
        } finally {
            finishBitmap.countDown()
            finishTile.countDown()
            pages.close()
        }
    }

    @Test
    fun telephotoDisposalAndChapterChangeDrainCancelledTilesBeforeEviction() = runBlocking {
        val first = open()
        val (_, page) = first.pages.bindFirst()
        val file = checkNotNull(page.file)
        val events = mutableListOf<String>()
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val original = SubSamplingImageSource.file(file.toOkioPath(), onClose = { events += "source" })
        val source = LeasedTileSource(page.lease, object : SubSamplingImageSource by original {
            override suspend fun decoder() = ImageRegionDecoder.Factory {
                object : ImageRegionDecoder {
                    override val imageSize = IntSize(1, 1)
                    override suspend fun decodeRegion(region: IntRect, sampleSize: Int): Nothing {
                        entered.complete(Unit)
                        try {
                            awaitCancellation()
                        } finally {
                            withContext(NonCancellable) { finish.await() }
                            check(file.readBytes().contentEquals(png))
                            events += "tile"
                        }
                    }
                    override fun close() { events += "decoder" }
                }
            }
        })
        val decoder = source.decoder().create(object : ImageRegionDecoder.FactoryParams {
            override val imageOptions = ImageBitmapOptions.Default
        })
        val tile = launch { decoder.decodeRegion(IntRect(0, 0, 1, 1), 1) }
        try {
            withTimeout(5000) { entered.await() }
            vm.select(ReaderStateMachine.Target(first.book.resolve(2, 2)))
            source.close()
            tile.cancel()
            decoder.close()
            cache.remove(ComicImage("https://reader.invalid/b/1", "reader_test", "id", "b").cacheKey)
            assertTrue(file.exists())
            assertTrue(events.isEmpty())
        } finally {
            finish.complete(Unit)
            tile.cancel()
        }
        tile.join()
        assertEquals(listOf("tile", "decoder", "source"), events)
        assertFalse(file.exists())
        assertNull(page.lease.acquire())
        assertEquals("c", awaitChapter().chapter.id)
    }

    @Test
    fun diskLeaseStaysOpenUntilUnbindChapterChangeOrExit() = runBlocking {
        val first = open()
        suspend fun bind(pages: ChapterPages): AutoCloseable {
            val (binding, page) = pages.bindFirst()
            val file = checkNotNull(page.file)
            assertTrue(file.readBytes().contentEquals(png))
            assertEquals(1, page.width)
            return binding
        }
        val key = ComicImage("https://reader.invalid/b/1", "reader_test", "id", "b").cacheKey
        val binding = bind(first.pages)
        assertNull(cache.openEditor(key))
        binding.close()
        checkNotNull(cache.openEditor(key)).abort()
        bind(first.pages)
        vm.turn(-1)
        assertEquals("b", awaitChapter().chapter.id)
        vm.select(ReaderStateMachine.Target(first.book.resolve(2, 2)))
        checkNotNull(cache.openEditor(key)).abort()
        val second = awaitChapter()
        bind(second.pages)
        val secondKey = ComicImage("https://reader.invalid/c/1", "reader_test", "id", "c").cacheKey
        assertNull(cache.openEditor(secondKey))
        store.clear()
        checkNotNull(cache.openEditor(secondKey)).abort()
    }

    @Test
    fun closingSharedDecodedImageDoesNotRecycleIt() = runBlocking {
        val bitmap = Bitmap.createBitmap(2, 3, Bitmap.Config.ARGB_8888)
        val pages = ChapterPages(this, listOf(ComicImage("bitmap"))) { ReaderImageHandle.DecodedBitmap(bitmap) }
        val (_, page) = pages.bindFirst()
        assertSame(bitmap, page.bitmap)
        pages.close()
        assertFalse(bitmap.isRecycled)
    }
}
