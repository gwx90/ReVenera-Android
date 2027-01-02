package com.github.gwx90.revenera.feature.library.download

import com.github.gwx90.revenera.core.network.OkHttpClientProvider
import com.github.gwx90.revenera.core.network.UserAgentInterceptor
import com.github.gwx90.revenera.core.rustbridge.ArchiveCheckpoint
import com.github.gwx90.revenera.core.rustbridge.downloadArchivePlan
import com.github.gwx90.revenera.core.rustbridge.downloadBlockSize
import com.github.gwx90.revenera.core.rustbridge.downloadComplete
import com.github.gwx90.revenera.core.storage.ARCHIVE_LIMIT
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLongArray
import javax.inject.Inject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.ByteString.Companion.encodeUtf8

internal fun archiveBlockSize(size: Long): Long = downloadBlockSize(size)

class ArchiveTransfer @Inject constructor(private val clients: OkHttpClientProvider) {
    suspend fun fetch(
        url: String,
        directory: File,
        progress: suspend (downloaded: Long, total: Long?) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        Files.createDirectories(directory.toPath())
        val partial = File(directory, "archive.part")
        val state = File(directory, "archive.offsets")
        val result = File(directory, "archive.zip")
        val receipt = File(directory, "archive.complete")
        val key = url.encodeUtf8().sha256().hex()
        if (result.length() > 0 && receipt.isFile && receipt.readText() == "$key:${result.length()}") {
            progress(result.length(), result.length())
            return@withContext result
        }
        Files.deleteIfExists(result.toPath())
        // Core's Cronet interceptor buffers entire bodies and strips length/encoding headers.
        val client = clients.currentClient().newBuilder().apply {
            interceptors().removeAll { it !is UserAgentInterceptor }
        }.build()
        val request = Request.Builder().url(url).header("Accept-Encoding", "identity").build()
        val remote = client.read(request.newBuilder().head().build()) { response ->
            val size = response.header("Content-Length")?.toLongOrNull()
            if (response.code == 200 && size != null && size > ARCHIVE_LIMIT) throw IOException("归档超过 8 GiB")
            val tag = response.headers("ETag").singleOrNull() ?: return@read null
            val ranges = response.headers("Accept-Ranges")
            if (ranges.isNotEmpty() && !ranges.singleOrNull().equals("bytes", true)) return@read null
            if (response.code == 200 && size != null && size > 0 && response.identity()) {
                val target = response.request.url.toString()
                val saved = if (partial.length() == size && state.isFile && state.length() <= 65_536L) {
                    state.readLines()
                } else emptyList()
                val plan = downloadArchivePlan(size, request.url.toString(), target, tag, saved) ?: return@read null
                Remote(target, size, tag, ranges.isNotEmpty(), plan)
            } else null
        }
        val ranged = if (remote == null) false else try {
            remote.download(client, request, partial, state, progress)
            true
        } catch (_: RangeUnsupported) {
            false
        }
        if (!ranged) {
            Files.deleteIfExists(state.toPath())
            client.read(request) { response ->
                if (response.code != 200 || response.header("Content-Range") != null || !response.identity()) {
                    throw IOException("归档下载响应无效 (HTTP ${response.code})")
                }
                val size = response.body.contentLength().takeIf { it >= 0 }
                RandomAccessFile(partial, "rw").use { file ->
                    file.setLength(0)
                    progress(0, size)
                    var last = System.nanoTime()
                    response.copyTo(file, size) { bytes ->
                        val now = System.nanoTime()
                        if (bytes != size && now - last >= 500_000_000L) {
                            progress(bytes, size)
                            last = now
                        }
                    }
                    file.fd.sync()
                }
            }
        }
        currentCoroutineContext().ensureActive()
        receipt.writeText("$key:${partial.length()}")
        Files.move(partial.toPath(), result.toPath(), ATOMIC_MOVE)
        Files.deleteIfExists(state.toPath())
        progress(result.length(), result.length())
        result
    }
}

private class RangeUnsupported : IOException()

private class Remote(
    val target: String,
    val size: Long,
    val etag: String,
    val advertised: Boolean,
    private val plan: ArchiveCheckpoint,
) {
    private val block = plan.block
    private val count = plan.offsets.size
    private fun length(index: Int) = minOf(block, size - index * block)

    suspend fun download(
        client: OkHttpClient,
        request: Request,
        partial: File,
        state: File,
        progress: suspend (Long, Long?) -> Unit,
    ) {
        val resume = plan.offsets.any { it > 0L }
        val offsets = AtomicLongArray(plan.offsets.toLongArray())
        fun downloaded() = (0 until count).sumOf { offsets.get(it) }
        fun checkpoint() {
            val temp = File(state.parentFile, "archive.offsets.tmp")
            // Capture first. New writes during sync belong to the next
            // checkpoint, never mark bytes durable before the payload.
            val saved = LongArray(count) { offsets.get(it) }
            RandomAccessFile(partial, "rw").use { it.fd.sync() }
            temp.outputStream().use { out ->
                val data = buildString {
                    appendLine(plan.signature)
                    saved.forEach { appendLine(it) }
                }
                out.write(data.toByteArray())
                out.fd.sync()
            }
            Files.move(temp.toPath(), state.toPath(), ATOMIC_MOVE)
        }
        if (!resume) {
            Files.deleteIfExists(state.toPath())
            RandomAccessFile(partial, "rw").use { it.setLength(size) }
        }
        var reported = downloaded()
        if (downloadComplete(reported, size)) return
        progress(reported, size)
        // Without Accept-Ranges, the first outstanding block doubles as the probe.
        val confirmed = if (advertised || count == 1) null else CompletableDeferred<Unit>()
        val next = AtomicInteger()
        try {
            coroutineScope {
                val workers = List(minOf(count, 4)) { worker ->
                    launch {
                        if (worker != 0) confirmed?.await()
                        RandomAccessFile(partial, "rw").use { file ->
                            while (true) {
                                val i = next.getAndIncrement()
                                if (i >= count) break
                                val offset = offsets.get(i)
                                if (offset == length(i)) continue
                                val start = i * block + offset
                                val end = i * block + length(i) - 1
                                val range = request.newBuilder().header("Range", "bytes=$start-$end")
                                    .header("If-Range", etag).build()
                                client.read(range) { response ->
                                    if (response.code == 200 || response.code == 416) throw RangeUnsupported()
                                    if (response.code != 206 || response.request.url.toString() != target ||
                                        response.headers("ETag").singleOrNull() != etag || !response.identity() ||
                                        response.headers("Content-Range") != listOf("bytes $start-$end/$size")
                                    ) throw IOException("归档分段响应无效 (HTTP ${response.code})")
                                    confirmed?.complete(Unit)
                                    file.seek(start)
                                    response.copyTo(file, end - start + 1) { offsets.set(i, offset + it) }
                                }
                                // Only mark a block complete after checking EOF.
                                offsets.set(i, length(i))
                            }
                        }
                    }
                }
                val reporter = launch {
                    while (true) {
                        delay(500)
                        val bytes = downloaded()
                        if (bytes != reported && bytes < size) {
                            checkpoint()
                            progress(bytes, size)
                            reported = bytes
                        }
                    }
                }
                workers.forEach { it.join() }
                reporter.cancel()
            }
        } finally {
            checkpoint()
        }
    }
}

private fun Response.identity() = headers("Content-Encoding").all { it.equals("identity", true) }

private suspend fun Response.copyTo(file: RandomAccessFile, expected: Long?, update: suspend (Long) -> Unit) {
    if (expected != null && body.contentLength() >= 0 && body.contentLength() != expected) {
        throw IOException("归档内容长度不符")
    }
    val input = body.byteStream()
    val buffer = ByteArray(64 * 1024)
    var bytes = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        val read = input.read(buffer)
        if (read == -1) break
        bytes += read
        if (bytes > ARCHIVE_LIMIT) throw IOException("归档超过 8 GiB")
        if (expected != null && bytes > expected) throw IOException("归档数据超出预期长度")
        file.write(buffer, 0, read)
        if (bytes != expected) update(bytes)
    }
    if (!downloadComplete(bytes, expected ?: bytes)) throw IOException("归档不完整")
}

private suspend fun <T> OkHttpClient.read(request: Request, consume: suspend (Response) -> T): T {
    val context = currentCoroutineContext()
    val call = newCall(request)
    val signal = Job(context.job)
    signal.invokeOnCompletion { if (it != null) call.cancel() }
    try {
        return call.execute().use { consume(it) }
    } finally {
        signal.complete()
        context.ensureActive()
    }
}
