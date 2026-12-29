package com.github.gwx90.revenera.feature.library.download

import com.github.gwx90.revenera.core.network.OkHttpClientProvider
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ArchiveTransferTest {
    @get:Rule val folder = TemporaryFolder()
    private val server = MockWebServer().apply { start() }
    private val transfer = ArchiveTransfer(object : OkHttpClientProvider {
        override suspend fun currentClient() = OkHttpClient()
    })
    private val url get() = server.url("/book").toString()
    private val result get() = folder.root.resolve("archive.zip")

    @After fun close() = server.close()

    private fun head(size: Long = 6, tag: String? = "\"a\"", ranges: String? = null) {
        server.enqueue(MockResponse.Builder().setHeader("Content-Length", size)
            .apply { ranges?.let { addHeader("Accept-Ranges", it) } }
            .apply { tag?.let { addHeader("ETag", it) } }.build())
    }

    private fun part(range: String, body: String, tag: String = "\"a\"") {
        server.enqueue(MockResponse.Builder().code(206).addHeader("Content-Range", "bytes $range/6")
            .addHeader("ETag", tag).chunkedBody(body, 3).build())
    }

    private fun fetch() = runBlocking { transfer.fetch(url, folder.root) { _, _ -> } }

    @Test fun resumesOnlyWrittenBytesAndReusesPublishedArchive() {
        head()
        part("0-5", "abc")
        assertThrows(IOException::class.java) { fetch() }
        assertFalse(result.exists())
        head()
        part("3-5", "def")
        assertEquals(result, fetch())
        assertEquals("abcdef", result.readText())
        assertEquals(result, fetch())
        assertEquals(4, server.requestCount)
        assertEquals("HEAD", server.takeRequest().method)
        assertEquals("bytes=0-5", server.takeRequest().headers["Range"])
        server.takeRequest()
        val resumed = server.takeRequest()
        assertEquals("bytes=3-5", resumed.headers["Range"])
        assertEquals("\"a\"", resumed.headers["If-Range"])
        assertEquals("identity", resumed.headers["Accept-Encoding"])
    }

    @Test fun changedValidatorRestartsAndWrongRangeOrTagNeverPublishes() {
        head()
        part("0-5", "abc")
        assertThrows(IOException::class.java) { fetch() }
        head(tag = "\"b\"")
        part("3-5", "def", "\"b\"")
        assertThrows(IOException::class.java) { fetch() }
        repeat(3) { server.takeRequest() }
        assertEquals("bytes=0-5", server.takeRequest().headers["Range"])
        head()
        part("0-5", "abcdef", "\"b\"")
        assertThrows(IOException::class.java) { fetch() }
        assertFalse(result.exists())
    }

    @Test fun sameSecondReplacementNeverMixesBlocks() {
        val date = "Tue, 15 Nov 1994 12:45:26 GMT"
        val block = 16 * 1024 * 1024
        val size = block + 3
        val cases = listOf(
            listOf("W/\"a\""), emptyList(), listOf("unquoted"),
            listOf("\"a\"", "\"a\""), listOf("\"a\", \"b\""), listOf("\"a b\""),
        )
        for (tags in cases) {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val response = MockResponse.Builder().addHeader("Last-Modified", date)
                    if (request.method == "HEAD") {
                        tags.forEach { response.addHeader("ETag", it) }
                        return response.setHeader("Content-Length", size).addHeader("Accept-Ranges", "bytes").build()
                    }
                    val range = request.headers["Range"]?.removePrefix("bytes=")
                    if (range != null) response.code(206).addHeader("Content-Range", "bytes $range/$size")
                    val body = when (range) {
                        null -> ByteArray(size) { 2 }
                        "0-${block - 1}" -> ByteArray(block) { 1 }
                        else -> ByteArray(3) { 2 }
                    }
                    return response.body(Buffer().write(body)).build()
                }
            }
            val file = fetch()
            assertEquals(size.toLong(), file.length())
            file.inputStream().use { input ->
                assertEquals("first block with tags $tags", 2, input.read())
                assertEquals(block.toLong(), input.skip(block.toLong()))
                assertEquals(2, input.read())
            }
            assertEquals("HEAD", server.takeRequest().method)
            val full = server.takeRequest()
            assertNull(full.headers["Range"])
            assertNull(full.headers["If-Range"])
            file.delete()
        }
    }

    @Test fun fourConcurrentRangesResumeFromWrittenOffsets() {
        val block = 16L * 1024 * 1024
        val size = block * 3 + 32
        val tag = "\"a,b\""
        fun responses(interrupt: Boolean) = object : Dispatcher() {
            private val barrier = CountDownLatch(4)

            override fun dispatch(request: RecordedRequest): MockResponse {
                val response = MockResponse.Builder().addHeader("ETag", tag)
                if (request.method == "HEAD") {
                    return response.setHeader("Content-Length", size).addHeader("Accept-Ranges", "bytes").build()
                }
                val range = request.headers["Range"]!!.removePrefix("bytes=")
                val start = range.substringBefore('-').toLong()
                val end = range.substringAfter('-').toLong()
                response.code(206).addHeader("Content-Range", "bytes $range/$size")
                barrier.countDown()
                if (!barrier.await(5, TimeUnit.SECONDS)) return response.code(503).build()
                if (interrupt) return response.chunkedBody("***", 3).build()
                return response.body(Buffer().write(ByteArray((end - start + 1).toInt()) { 42 })).build()
            }
        }
        server.dispatcher = responses(interrupt = true)
        assertThrows(IOException::class.java) { fetch() }
        val offsets = folder.root.resolve("archive.offsets").readLines().drop(1).map(String::toLong)
        assertEquals(4, offsets.size)
        assertEquals(setOf(3L), offsets.filter { it != 0L }.toSet())
        repeat(5) { server.takeRequest() }
        server.dispatcher = responses(interrupt = false)
        assertEquals(size, fetch().length())
        result.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                check((0 until count).all { buffer[it] == '*'.code.toByte() })
            }
        }
        assertEquals("HEAD", server.takeRequest().method)
        val ranges = List(4) {
            val request = server.takeRequest()
            assertEquals(tag, request.headers["If-Range"])
            request.headers["Range"]
        }
        assertEquals(offsets.mapIndexed { i, offset ->
            "bytes=${i * block + offset}-${minOf(size, (i + 1) * block) - 1}"
        }.toSet(), ranges.toSet())
        assertFalse(folder.root.resolve("archive.offsets").exists())
    }

    @Test fun ignoredRangesRestartAsFullRequest() {
        head()
        server.enqueue(MockResponse.Builder().body("ignored").build())
        server.enqueue(MockResponse.Builder().body("fresh").build())
        assertEquals("fresh", fetch().readText())
        repeat(2) { server.takeRequest() }
        assertNull(server.takeRequest().headers["Range"])
    }

    @Test fun unsupportedHeadStreamsUnknownLength() {
        server.enqueue(MockResponse.Builder().code(405).build())
        server.enqueue(MockResponse.Builder().chunkedBody("abcdef", 2).build())
        val events = mutableListOf<Pair<Long, Long?>>()
        runBlocking { transfer.fetch(url, folder.root) { bytes, size -> events.add(bytes to size) } }
        assertEquals(listOf(0L to null, 6L to 6L), events)
        assertEquals("abcdef", result.readText())
    }

    @Test fun missingOrInvalidValidatorUsesOnlyFullStream() {
        for (tag in listOf(null, "W/\"a\"", "unquoted")) {
            head(tag = tag, ranges = "bytes")
            assertFullStream()
        }
    }

    @Test fun incompleteLastModifiedCannotValidateRanges() {
        server.enqueue(MockResponse.Builder().setHeader("Content-Length", 6)
            .addHeader("Accept-Ranges", "bytes")
            .addHeader("Last-Modified", "15 Nov 1994 12:45 GMT").build())
        assertFullStream()
    }

    @Test fun unsupportedRangeUnitDiscardsPartialAndCheckpoint() {
        head()
        part("0-5", "abc")
        assertThrows(IOException::class.java) { fetch() }
        repeat(2) { server.takeRequest() }
        for (unit in listOf("none", "items")) {
            head(ranges = unit)
            assertFullStream()
        }
    }

    private fun assertFullStream() {
        server.enqueue(MockResponse.Builder().body("new").build())
        assertEquals("new", fetch().readText())
        assertEquals("HEAD", server.takeRequest().method)
        val full = server.takeRequest()
        assertNull(full.headers["Range"])
        assertNull(full.headers["If-Range"])
        assertFalse(folder.root.resolve("archive.offsets").exists())
        result.delete()
    }

    @Test fun unadvertisedRangesProbeOnlyOneBlockBeforeFallback() {
        head(80L * 1024 * 1024)
        server.enqueue(MockResponse.Builder().body("ignored").build())
        server.enqueue(MockResponse.Builder().body("fresh").build())
        assertEquals("fresh", fetch().readText())
        server.takeRequest()
        assertEquals("bytes=0-16777215", server.takeRequest().headers["Range"])
        assertNull(server.takeRequest().headers["Range"])
        assertEquals(3, server.requestCount)
        assertFalse(folder.root.resolve("archive.offsets").exists())
    }

    @Test fun fourValidatedRangesCanBeCancelledWhileBlocked() = checkCancellation("bytes", 4)

    @Test fun blockedProbeCancelsWaitingWorkers() = checkCancellation(null, 1)

    private fun checkCancellation(advertised: String?, workers: Int) = runBlocking {
        val block = 16L * 1024 * 1024
        head(block * 5, ranges = advertised)
        repeat(4) { server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.Stall).build()) }
        val job = launch(kotlinx.coroutines.Dispatchers.IO) { transfer.fetch(url, folder.root) { _, _ -> } }
        try {
            assertEquals("HEAD", server.takeRequest(3, TimeUnit.SECONDS)!!.method)
            val ranges = List(workers) {
                val request = server.takeRequest(3, TimeUnit.SECONDS)!!
                assertEquals("\"a\"", request.headers["If-Range"])
                request.headers["Range"]
            }
            assertEquals(List(workers) { "bytes=${it * block}-${(it + 1) * block - 1}" }.toSet(), ranges.toSet())
            if (advertised == null) assertNull(server.takeRequest(250, TimeUnit.MILLISECONDS))
        } finally {
            withTimeout(2000) { job.cancelAndJoin() }
        }
        assertEquals(workers + 1, server.requestCount)
        assertEquals(List(5) { "0" }, folder.root.resolve("archive.offsets").readLines().drop(1))
        assertFalse(result.exists())
    }

    @Test fun oversizedHeadCannotAllocateOffsetsOrSparseFile() {
        head(Long.MAX_VALUE)
        assertThrows(IOException::class.java) { fetch() }
        assertEquals(1, server.requestCount)
        assertFalse(folder.root.resolve("archive.part").exists())
    }

    @Test fun blockBoundaries() {
        val mib = 1024L * 1024
        assertEquals(16 * mib, archiveBlockSize(512 * mib))
        assertEquals(32 * mib, archiveBlockSize(512 * mib + 1))
        assertEquals(32 * mib, archiveBlockSize(1024 * mib))
        assertEquals(64 * mib, archiveBlockSize(1024 * mib + 1))
    }
}
