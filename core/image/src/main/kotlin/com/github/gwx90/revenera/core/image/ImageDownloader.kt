package com.github.gwx90.revenera.core.image

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import coil3.disk.DiskCache
import com.github.gwx90.revenera.core.common.io.DetectedFormat
import com.github.gwx90.revenera.core.common.io.FileMagicDetector
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.jsengine.JsCallbackRef
import com.github.gwx90.revenera.core.jsengine.JsValues
import com.github.gwx90.revenera.core.jsengine.QuickJsWorkerPool
import com.github.gwx90.revenera.core.jsengine.sourceHeaders
import com.github.gwx90.revenera.core.network.ReVeneraHttpClient
import com.github.gwx90.revenera.core.rustbridge.mediaCacheKey
import com.github.gwx90.revenera.core.rustbridge.mediaRequest
import com.github.gwx90.revenera.core.rustbridge.mediaRetry
import com.github.gwx90.revenera.core.rustbridge.mediaScopeKey
import dagger.Lazy
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.CRC32
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val MAX_METADATA_BYTES = 1024L * 1024

private const val IMAGE_PREFIX_BYTES = 256

// Generic HEIF brands (mif1/msf1) can identify AVIF in the compatible brands of ftyp.
// Inspect the same bounded prefix for network and disk, never the minor version or next box.
private fun imageFormat(bytes: ByteArray): DetectedFormat {
    val format = FileMagicDetector.detect(bytes)
    if (format != DetectedFormat.HEIF || bytes.size < 20) return format
    val header = ByteBuffer.wrap(bytes)
    val end = minOf(header.getInt(0), bytes.size, IMAGE_PREFIX_BYTES)
    if (end < 20) return format
    for (offset in 16..end - 4 step 4) {
        when (header.getInt(offset)) {
            0x61766966, 0x61766973 -> return DetectedFormat.AVIF // avif, avis
        }
    }
    return format
}

data class ComicImage(
    val url: String,
    val sourceKey: String? = null,
    val comicId: String? = null,
    val episodeId: String? = null,
    val thumbnail: Boolean = false,
) {
    internal val imageKey = SpriteCropTransformation.strip(url)

    // One original per comic/episode and sprite sheet. Scope metadata binds
    // disk hits to the installed source and the current account generation.
    val cacheKey = mediaCacheKey(sourceKey, comicId, episodeId, thumbnail, imageKey)
}

sealed interface ReaderImageHandle : AutoCloseable {
    /** Keep this lease open until the region decoder is finished with the file. */
    class DiskFile internal constructor(
        private val snapshot: DiskCache.Snapshot,
        val mimeType: String,
    ) : ReaderImageHandle {
        val file: File = snapshot.data.toFile()
        override fun close() = snapshot.close()
    }

    /** May be shared between requests and Coil's memory cache. Consumers must not recycle it. */
    class DecodedBitmap(val bitmap: Bitmap) : ReaderImageHandle {
        override fun close() = Unit
    }
}

@Singleton
class ImageDownloader @Inject constructor(
    private val http: ReVeneraHttpClient,
    private val sources: ComicSourceManager,
    private val workers: QuickJsWorkerPool,
    private val canvas: BitmapImageCanvasBridge,
    private val disk: Lazy<DiskCache>,
) {
    private data class Prepared(val format: DetectedFormat, val bitmap: Bitmap? = null)
    private class Flight(val job: Deferred<Prepared>, var waiters: Int = 0)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val flights = mutableMapOf<String, Flight>()

    // A Coil memory hit skips the disk metadata check entirely.
    internal fun memoryKey(image: ComicImage): String? {
        val sourceKey = image.sourceKey ?: return image.cacheKey
        val source = sources.find(sourceKey) ?: return null
        return mediaScopeKey(image.cacheKey, source.scriptDigest, source.mediaSession)
    }

    private fun checkCurrent(image: ComicImage, scopeKey: String) {
        if (memoryKey(image) != scopeKey) throw IOException("漫画源或登录状态已变更，请重试")
    }

    suspend fun load(image: ComicImage): ReaderImageHandle {
        currentCoroutineContext().ensureActive()
        val key = image.cacheKey
        if (image.sourceKey != null && sources.find(image.sourceKey) == null) {
            withContext(Dispatchers.IO) { sources.initialize() }
        }
        val flightKey = memoryKey(image) ?: key
        val flight = synchronized(flights) {
            flights.getOrPut(flightKey) {
                val task = Flight(scope.async(start = CoroutineStart.LAZY) { prepare(image, flightKey) })
                task.job.invokeOnCompletion { synchronized(flights) { flights.remove(flightKey, task) } }
                task
            }.also { it.waiters++ }
        }
        val (format, bitmap) = try {
            flight.job.await()
        } finally {
            // Detach before cancelling. A new reader must never join a dying job.
            val cancel = synchronized(flights) {
                --flight.waiters == 0 && !flight.job.isCompleted && flights.remove(flightKey, flight)
            }
            if (cancel) flight.job.cancel()
        }
        checkCurrent(image, flightKey)
        if (bitmap != null) return ReaderImageHandle.DecodedBitmap(bitmap)
        // Each reader needs its own lease, including waiters of the same download.
        var snapshot: DiskCache.Snapshot? = null
        try {
            return withContext(Dispatchers.IO) {
                val entry = disk.get().openSnapshot(key) ?: throw IOException("图片缓存已失效，请重试")
                snapshot = entry
                // A replacement may have been published between the shared
                // download and acquisition of this reader's own disk lease.
                checkCurrent(image, flightKey)
                image.sourceKey?.let { sourceKey ->
                    val current = sources.find(sourceKey) ?: throw IOException("找不到对应的漫画源")
                    val metadata = entry.metadata.toFile()
                    if (metadata.length() !in 1L..MAX_METADATA_BYTES ||
                        metadata.readText() != metadataFor(key, current, flightKey, null)
                    ) throw IOException("图片缓存已失效，请重试")
                }
                ReaderImageHandle.DiskFile(entry, format.mimeType)
            }
        } catch (failure: Throwable) {
            snapshot?.close()
            throw failure
        }
    }

    private suspend fun prepare(image: ComicImage, scopeKey: String): Prepared {
        val cache = disk.get()
        val key = image.cacheKey
        val source = image.sourceKey?.let { sourceKey ->
            sources.find(sourceKey) ?: run {
                cache.remove(key)
                throw IOException("找不到对应的漫画源")
            }
        }
        checkCurrent(image, scopeKey)
        val snapshot = cache.openSnapshot(key)
        snapshot?.use { entry ->
            val file = entry.data.toFile()
            // An original only needs a signature check. Never read the entire file into the JVM.
            val format = file.inputStream().use { stream ->
                imageFormat(stream.readNBytes(IMAGE_PREFIX_BYTES))
            }
            if (format.isImage) {
                val metadata = entry.metadata.toFile()
                if (source == null && metadata.length() == 0L) return Prepared(format)
                if (source != null) {
                    cachedImage(key, source, scopeKey, metadata, file, format)?.let { return it }
                }
            }
        }
        if (snapshot != null) cache.remove(key)

        var next = config(image, source)
        var attempt = 0
        while (true) {
            val current = next
            try {
                currentCoroutineContext().ensureActive()
                checkCurrent(image, scopeKey)
                val bytes = download(image, scopeKey, current)
                val format = imageFormat(bytes)
                if (!format.isImage) {
                    throw IOException(if (format == DetectedFormat.HTML) "服务器返回了 HTML 网页，无法加载图片" else "服务器未返回有效图片")
                }
                val script = (current["modifyImage"] as? String)?.takeIf { it.isNotBlank() }
                val bitmap = script?.let { modify(ImageDecoder.createSource(bytes), it) }
                checkCurrent(image, scopeKey)
                val metadata = source?.let { metadataFor(key, it, scopeKey, script) }.orEmpty().encodeToByteArray()
                if (metadata.size <= MAX_METADATA_BYTES) {
                    store(cache, key, bytes, metadata)
                } else if (bitmap == null) {
                    throw IOException("图片附加信息过大")
                }
                return Prepared(format, bitmap)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (full: ImageBudgetExceeded) {
                throw full
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                val retry = current["onLoadFailed"] as? JsCallbackRef ?: throw failure
                if (!mediaRetry(attempt++)) throw failure
                checkCurrent(image, scopeKey)
                next = asConfig(retry.invoke() ?: throw failure)
            } finally {
                JsValues.releaseAll(current)
            }
        }
    }

    private suspend fun cachedImage(
        key: String,
        source: ComicSource,
        scopeKey: String,
        metadata: File,
        file: File,
        format: DetectedFormat,
    ): Prepared? {
        if (metadata.length() !in 1L..MAX_METADATA_BYTES) return null
        return try {
            val json = metadata.readText()
            val value = JSONObject(json).get("modifyImage")
            val script = if (value === JSONObject.NULL) null else (value as? String)?.takeIf { it.isNotBlank() }
            // Rebuild from the installed source to check schema, identity and checksum before execution.
            if (json != metadataFor(key, source, scopeKey, script)) return null
            Prepared(format, script?.let { modify(ImageDecoder.createSource(file), it) })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (full: ImageBudgetExceeded) {
            throw full
        } catch (_: Exception) {
            // Corrupt metadata or a failing worker script. Retry through the installed source.
            null
        }
    }

    // Only the app-private Coil cache may supply executable code. CRC detects accidental
    // corruption or misplaced entries, without persisting the request URL or headers.
    private fun metadataFor(key: String, source: ComicSource, scopeKey: String, script: String?): String {
        val json = JSONObject()
            .put("version", 1)
            .put("sourceKey", source.key)
            .put("sourceVersion", source.version)
            .put("sourceDigest", source.scriptDigest)
            .put("scope", scopeKey)
            .put("modifyImage", script ?: JSONObject.NULL)
        val checksum = CRC32().apply {
            update(key.encodeToByteArray())
            update(json.toString().encodeToByteArray())
        }
        return json.put("crc32", checksum.value).toString()
    }

    private suspend fun store(cache: DiskCache, key: String, bytes: ByteArray, metadata: ByteArray) {
        currentCoroutineContext().ensureActive()
        val editor = cache.openEditor(key) ?: throw IOException("图片缓存不可用")
        try {
            editor.data.toFile().writeBytes(bytes)
            editor.metadata.toFile().writeBytes(metadata)
            currentCoroutineContext().ensureActive()
            editor.commit()
        } catch (failure: Throwable) {
            runCatching { editor.abort() }
            throw failure
        }
    }

    private suspend fun config(image: ComicImage, source: ComicSource?): Map<*, *> {
        if (source == null) return emptyMap<String, Any>()
        if (!image.thumbnail) {
            return asConfig(source.invoke("comic.onImageLoad", listOf(image.imageKey, image.comicId, image.episodeId)))
        }
        val config = asConfig(source.invoke("comic.onThumbnailLoad", listOf(image.imageKey)))
        if (!(config["url"] as? String ?: image.imageKey).startsWith("cover.")) return config
        JsValues.releaseAll(config)
        val info = source.invoke("comic.loadInfo", listOf(image.comicId))
        val cover = try {
            (info as? Map<*, *>)?.get("cover") as? String ?: throw IOException("找不到封面缩略图")
        } finally {
            JsValues.releaseAll(info)
        }
        val resolved = asConfig(source.invoke("comic.onThumbnailLoad", listOf(cover)))
        return mapOf<String, Any>("url" to cover) + resolved.entries.associate { it.key.toString() to it.value }
    }

    private suspend fun asConfig(value: Any?): Map<*, *> = when (value) {
        null -> emptyMap<String, Any>()
        is Map<*, *> -> value
        else -> {
            JsValues.releaseAll(value)
            throw IOException("图片加载配置无效")
        }
    }

    private suspend fun download(image: ComicImage, scopeKey: String, config: Map<*, *>): ByteArray {
        val url = config["url"] as? String ?: image.imageKey
        val headers = sourceHeaders(config["headers"])
        val data = config["data"]
        val body = when (data) {
            null -> null
            is ByteArray -> data
            is Map<*, *>, is List<*> -> {
                val json = if (data is Map<*, *>) JSONObject(data) else JSONArray(data as List<*>)
                json.toString().encodeToByteArray()
            }
            else -> data.toString().encodeToByteArray()
        }
        val plan = mediaRequest(
            url, config["method"] as? String ?: "GET", headers,
            body != null, data is Map<*, *> || data is List<*>,
        ) ?: throw IOException("图片加载配置无效")
        val bytes = plan.inlineBytes ?: run {
            val response = http.request(
                method = plan.method, url = plan.url, headers = plan.headers, body = body, cacheTimeSeconds = 0,
            )
            if (response.statusCode !in 200..299) throw IOException("图片请求失败，状态码 ${response.statusCode}")
            response.bodyBytes
        }
        checkCurrent(image, scopeKey)
        val transform = config["onResponse"] as? JsCallbackRef ?: return bytes
        val transformed = transform.invoke(bytes)
        try {
            if (transformed is ByteArray) return transformed
            if (transformed is List<*>) return ByteArray(transformed.size) { (transformed[it] as Number).toByte() }
            throw IOException("图片响应处理结果无效")
        } finally {
            JsValues.releaseAll(transformed)
        }
    }

    private suspend fun modify(source: ImageDecoder.Source, script: String): Bitmap {
        val context = currentCoroutineContext()
        context.ensureActive()
        var reservation: BitmapImageCanvasBridge.DecodeReservation? = null
        var input: Bitmap? = null
        var output: Bitmap? = null
        try {
            input = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                context.ensureActive()
                reservation = canvas.DecodeReservation(info.size.width, info.size.height)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = true
            }
            output = canvas.withInput(input, reservation) { workers.modifyImage(script, it) }
            return output
        } finally {
            reservation?.close()
            if (output !== input) input?.recycle()
        }
    }
}
