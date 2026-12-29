package com.github.gwx90.revenera.feature.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.github.gwx90.revenera.core.image.ComicImage
import com.github.gwx90.revenera.core.image.ReaderImageHandle
import com.github.gwx90.revenera.core.jsengine.QuickJsWorkerPool
import com.github.gwx90.revenera.core.storage.ComicPages
import com.github.gwx90.revenera.core.storage.verifyPageImage
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal class PageImage(
    val file: File?, val bitmap: Bitmap?, val lease: PageLease, val width: Int, val height: Int,
) {
    val aspect get() = width.toFloat() / height
}

/** A JS result is private to the binding. Never put it in the original disk cache. */
internal class PageProcessor(
    private val pool: QuickJsWorkerPool,
    private val cache: File,
    private val script: String,
    private val comicId: String,
    private val eid: String,
    private val key: String,
    private val warn: (String) -> Unit,
) {
    private companion object {
        // Bound the input and output allocation together, including callers waiting to enter JS.
        val gate = Mutex()
    }
    private var warned = false

    suspend fun process(file: File?, page: Int, own: (File) -> Unit): File? {
        try {
            requireNotNull(file) { "本页只有解混淆位图，已跳过图片脚本" }
            return gate.withLock {
                val limit = QuickJsWorkerPool.MAX_PROCESS_IMAGE_BYTES
                require(file.length() in 1..limit.toLong()) { "原图超过 8 MiB，已跳过图片脚本" }
                val bytes = file.inputStream().use { it.readNBytes(limit + 1) }
                currentCoroutineContext().ensureActive()
                val result = pool.processImage(script, bytes, comicId, eid, page, key)
                currentCoroutineContext().ensureActive()
                val target = File.createTempFile("reader-", ".img", cache)
                own(target)
                target.writeBytes(result)
                verifyPageImage(target)
                target
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            synchronized(this) {
                if (!warned) {
                    warned = true
                    warn(if (file == null) "本页只有解混淆位图，已跳过图片脚本" else "图片脚本失败或超出 8 MiB，已显示原图")
                }
            }
            return file
        }
    }
}

/** Disk snapshots, extracted archive pages and derived files all live until the last tile closes. */
private class PageSource(val file: File?, val bitmap: Bitmap?, resource: AutoCloseable) {
    private var derived: File? = null
    val lease = PageLease {
        try { resource.close() } finally { derived?.delete() }
    }

    suspend fun image(index: Int, processor: PageProcessor?): PageImage = withContext(Dispatchers.IO) {
        lease.read {
            val source = processor?.process(file, index) { derived = it } ?: file
            if (source == null) {
                val pixels = checkNotNull(bitmap)
                PageImage(null, pixels, lease, pixels.width, pixels.height)
            } else {
                val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(source.path, options)
                if (options.outWidth <= 0 || options.outHeight <= 0) throw IOException("无法读取图片尺寸")
                PageImage(source, null, lease, options.outWidth, options.outHeight)
            }
        }
    }
}

internal class ChapterPages private constructor(
    parent: CoroutineScope,
    val count: Int,
    private val remote: List<ComicImage>?,
    private val archive: PageLease?,
    private val load: suspend (Int) -> PageSource,
) : AutoCloseable {
    constructor(parent: CoroutineScope, images: List<ComicImage>, fetch: suspend (ComicImage) -> ReaderImageHandle) :
        this(parent, images.size, images, null, { page ->
            when (val handle = fetch(images[page - 1])) {
                is ReaderImageHandle.DiskFile -> PageSource(handle.file, null, handle)
                is ReaderImageHandle.DecodedBitmap -> PageSource(null, handle.bitmap, handle)
            }
        })

    companion object {
        fun offline(parent: CoroutineScope, book: ComicPages, ep: Int, cache: File): ChapterPages {
            val count = if (book.chapters.isEmpty()) book.count else book.chapters[ep - 1].run { end - start + 1 }
            val archive = PageLease(book::close)
            return ChapterPages(parent, count, null, archive) { page ->
                archive.read {
                    val temp = book.materializePage(cache, ep, page)
                    PageSource(temp.file, null, temp)
                }
            }
        }
    }

    fun key(page: Int) = remote?.get(page - 1)?.url.orEmpty()
    var processor: PageProcessor? = null
    // A volume key can arrive before the canvas starts collecting commands.
    private val pendingJump = Channel<Int>(Channel.CONFLATED)
    val jumps = pendingJump.receiveAsFlow()
    fun resetJump() { pendingJump.tryReceive() }
    fun jumpTo(page: Int) { pendingJump.trySend(page) }

    val scope = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    private val bindings = mutableSetOf<Binding>()
    private val preloads = mutableMapOf<Int, Job>()
    private val permits = Semaphore(3)
    private var closed = false

    // Called on the main thread, including RecyclerView detach and composition disposal.
    fun bind(
        page: Int,
        releaseView: () -> Unit = {},
        display: (PageImage?) -> Unit,
    ): AutoCloseable {
        val binding = Binding(releaseView)
        if (closed) return binding
        bindings += binding
        binding.job = scope.launch {
            val image = try {
                val source = load(page)
                if (binding !in bindings) {
                    source.lease.close()
                    return@launch
                }
                binding.lease = source.lease
                source.image(page, processor)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                binding.close()
                display(null)
                return@launch
            }
            currentCoroutineContext().ensureActive()
            display(image)
        }
        return binding
    }

    private inner class Binding(val releaseView: () -> Unit) : AutoCloseable {
        var job: Job? = null
        var lease: PageLease? = null

        override fun close() {
            if (!bindings.remove(this)) return
            job?.cancel()
            try {
                releaseView()
            } finally {
                lease?.close()
                lease = null
            }
        }
    }

    fun preload(page: Int, radius: Int) {
        if (closed || remote == null) return
        val window = ReaderStateMachine.preloadWindow(page, count, radius)
        (preloads.keys - window).forEach { preloads.remove(it)?.cancel() }
        window.forEach { next ->
            preloads.getOrPut(next) {
                scope.launch {
                    try {
                        permits.withPermit { load(next).lease.close() }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        // A visible page makes its own request and presents a retry on failure.
                    }
                }
            }
        }
    }

    override fun close() {
        closed = true
        pendingJump.close()
        scope.cancel()
        bindings.toList().forEach { it.close() }
        archive?.close()
        preloads.clear()
    }
}
