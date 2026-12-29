package com.github.gwx90.revenera.core.storage

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SevenZipArchiveTest {
    @get:Rule val temp = TemporaryFolder()

    private fun fixture(name: String): File = temp.newFile("书📚-$name").apply {
        requireNotNull(SevenZipArchiveTest::class.java.getResourceAsStream("/$name")).use { input ->
            outputStream().use { input.copyTo(it) }
        }
    }

    @Test
    fun solidLzma2UnicodeNamesAndIndependentResults() {
        SevenZipArchive(fixture("pages.cb7")).use { archive ->
            val entries = archive.entries
            assertEquals(listOf("章节", "empty", "metadata.json", "章节/01和😀.avif"), entries.map { it.name })
            assertTrue(entries.first().isDirectory)
            assertEquals(327L, entries.last().size)
            repeat(3) {
                val page = archive.read(entries.last().index)
                assertEquals(0x22342672L, CRC32().apply { update(page) }.value)
                page.fill(0)
                assertEquals("""{"title":"test"}""", archive.read(2).decodeToString())
                assertArrayEquals(byteArrayOf(), archive.read(1))
            }
        }
    }

    @Test
    fun boundsAndIdempotentClose() {
        val archive = SevenZipArchive(fixture("pages.cb7"))
        archive.use {
            assertThrows(IndexOutOfBoundsException::class.java) { it.read(-1) }
            assertThrows(IndexOutOfBoundsException::class.java) { it.read(it.entries.size) }
            val error = assertThrows(IllegalArgumentException::class.java) { it.read(0) }
            assertTrue(error.message!!.contains("目录"))
        }
        archive.close()
        val error = assertThrows(IllegalStateException::class.java) { archive.read(2) }
        assertTrue(error.message!!.contains("已关闭"))
    }

    @Test
    fun corruptHeadersAndInvalidPathsFailOnOpen() {
        val file = fixture("copy.7z")
        val original = file.readBytes()
        for (length in listOf(0, 31, 32, original.size - 1)) {
            file.writeBytes(original.copyOf(length))
            assertThrows(IOException::class.java) { SevenZipArchive(file).close() }
        }
        for (position in listOf(0, 8, original.lastIndex)) {
            file.writeBytes(original.clone().also { it[position]++ })
            assertThrows(IOException::class.java) { SevenZipArchive(file).close() }
        }
        file.writeBytes(original)
        assertThrows(IOException::class.java) { SevenZipArchive(temp.root).close() }
        assertThrows(IOException::class.java) { SevenZipArchive(File(file.path + "\u0000extra")).close() }
        assertTrue(file.delete())
        val error = assertThrows(IOException::class.java) { SevenZipArchive(file).close() }
        assertTrue(error.message!!.contains("无法读取"))
        assertTrue(error.cause is IOException)
    }

    @Test
    fun failedImportShowsTheLocalizedReasonAndRetainsTheNativeCause() {
        val cache = temp.newFolder()
        val bytes = fixture("copy.7z").readBytes().copyOf(16)
        val error = assertThrows(IOException::class.java) {
            stageArchive(bytes.inputStream(), temp.newFolder(), cache)
        }
        assertTrue(error.message!!.contains("无法读取 7z 归档"))
        assertTrue(error.cause!!.cause!!.message!!.contains("start header"))
        assertTrue(cache.listFiles()!!.isEmpty())
    }

    @Test
    fun validHeaderCrcDoesNotAllowUnsafePaths() {
        val file = fixture("copy.7z")
        val bytes = file.readBytes()
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val start = 32 + header.getLong(12).toInt()
        val name = "00.txt".toByteArray(Charsets.UTF_16LE)
        val pos = (start..bytes.size - name.size).first { bytes.copyOfRange(it, it + name.size).contentEquals(name) }
        for (path in listOf("../abc", "..\\abc", "/abcde", "C:/abc")) {
            path.toByteArray(Charsets.UTF_16LE).copyInto(bytes, pos)
            header.putInt(28, CRC32().apply { update(bytes, start, bytes.size - start) }.value.toInt())
            header.putInt(8, CRC32().apply { update(bytes, 12, 20) }.value.toInt())
            file.writeBytes(bytes)
            val error = assertThrows(IOException::class.java) { SevenZipArchive(file).close() }
            assertTrue(error.message!!.contains("路径不安全"))
        }
    }

    @Test
    fun damagedSolidBlockIsNeverReusedAfterFailure() {
        val file = fixture("pages.cb7")
        file.writeBytes(file.readBytes().also { it[32] = 0 })
        SevenZipArchive(file).use { archive ->
            repeat(4) { assertThrows(IOException::class.java) { archive.read(2 + it % 2) } }
        }
    }

    @Test
    fun rejectsLargeEntryAndOversizedSolidBlockBeforeAllocation() {
        // One solid block containing 7 bytes followed by 256 MiB + 1 of zeros.
        SevenZipArchive(fixture("limits.7z")).use { archive ->
            assertEquals(7L, archive.entries.first().size)
            val memory = assertThrows(IOException::class.java) { archive.read(0) }
            assertTrue(memory.message!!.contains("内存"))
            assertTrue(memory.cause!!.message!!.contains("memory limit"))
            val size = assertThrows(IOException::class.java) { archive.read(1) }
            assertTrue(size.message!!.contains("超过 64 MiB"))
        }
    }

    @Test
    fun mapsNextHeaderBeyondFourGiBWithoutMaterializingInput() {
        val file = fixture("copy.7z")
        val bytes = file.readBytes()
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val oldOffset = header.getLong(12)
        val newOffset = oldOffset + (1L shl 32)
        header.putLong(12, newOffset)
        header.putInt(8, CRC32().apply { update(bytes, 12, 20) }.value.toInt())
        RandomAccessFile(file, "rw").use {
            it.write(bytes, 0, 32)
            it.seek(32 + newOffset)
            val start = 32 + oldOffset.toInt()
            it.write(bytes, start, bytes.size - start)
        }
        SevenZipArchive(file).use { assertEquals("page zero", it.read(0).decodeToString()) }
    }

    @Test
    fun concurrentReadersAndCloseShareOneLifetime() {
        val archive = SevenZipArchive(fixture("pages.cb7"))
        val executor = Executors.newFixedThreadPool(5)
        val ready = CountDownLatch(4)
        try {
            val readers = List(4) {
                executor.submit {
                    assertEquals(327, archive.read(3).size)
                    ready.countDown()
                    repeat(1000) {
                        try {
                            assertEquals(16, archive.read(2).size)
                        } catch (_: IllegalStateException) {
                            return@submit
                        }
                    }
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            archive.close()
            readers.forEach { it.get(5, TimeUnit.SECONDS) }
            assertThrows(IllegalStateException::class.java) { archive.read(3) }
        } finally {
            executor.shutdownNow()
            archive.close()
        }
    }

    // One 272,547,613-byte LZMA2 block holds 44 synthetic PNGs and their metadata.
    @Test
    fun defaultSolidPagesAndMetadataAreReadableInAnyOrder() = verifySolid("solid-pages.7z")

    // These variants keep the same 44 PNGs and metadata and change only the preset or filter.
    @Test
    fun ultraDictionaryReadsAndExportsEveryMember() = verifySolid("solid-mx9.7z")

    @Test
    fun deltaStateSpansChunksAndMembers() = verifySolid("solid-delta.7z")

    private fun verifySolid(name: String) {
        val file = fixture(name)
        val out = File(temp.newFolder(), "out")
        val dir = temp.newFolder()
        SevenZipArchive(file, dir).use { archive ->
            assertEquals(45, archive.entries.size)
            val metadata = """{"title":"QA","author":"local","tags":[]}"""
            assertEquals(metadata, archive.read(44).decodeToString())
            assertTrue(dir.delete()) // scratch file unlinked, subsequent reads must reuse the verified block
            val digest = MessageDigest.getInstance("SHA-256")
            val page = MessageDigest.getInstance("SHA-256")
            for (entry in archive.entries) {
                val bytes = archive.read(entry.index)
                if (entry.index < 44) digest.update(page.digest(bytes))
                assertEquals(entry.size, archive.export(entry.index, out, entry.size))
                assertArrayEquals(bytes, out.readBytes())
            }
            // SHA-256 of the 44 binary page digests concatenated in archive order.
            assertEquals("8a9f08e5fa8e7aba9289035bad406a4ea5335247e4f5e40ebad978a16238bd61", digest.digest().toHexString())
            assertEquals(metadata, archive.read(44).decodeToString())
            assertEquals(0x2D109858L, CRC32().apply { update(archive.read(0)) }.value)
        }
        assertEquals(listOf(out), out.parentFile!!.listFiles()!!.toList())
    }

    @Test
    fun largePageUsesBoundedAtomicExportOnly() {
        val dir = temp.newFolder()
        val target = File(dir, "page.png").apply { writeText("old") }
        SevenZipArchive(fixture("tall.7z")).use { archive ->
            val page = archive.entries.single { it.name == "tall.png" }
            assertEquals(68_424_288L, page.size)
            assertThrows(IOException::class.java) { archive.read(page.index) }
            val error = assertThrows(IOException::class.java) { archive.export(page.index, target, page.size - 1) }
            assertTrue(error.message!!.contains("导出上限"))
            assertEquals("old", target.readText())
            assertEquals(page.size, archive.export(page.index, target, page.size))
            val digest = MessageDigest.getInstance("SHA-256")
            DigestInputStream(target.inputStream(), digest).use { it.copyTo(java.io.OutputStream.nullOutputStream()) }
            assertEquals("5b293595c36a14b85301d4e86d13a6fa4c00531b8362f3f641847cff38329933", digest.digest().toHexString())
            assertEquals(listOf(target), dir.listFiles()!!.toList())
        }
    }

    @Test
    fun failedScratchCreationOrAtomicPublishLeavesNoPartialOutput() {
        val dir = temp.newFolder()
        val target = File(dir, "out").apply { writeText("prior") }
        val scratch = File(dir, "missing")
        SevenZipArchive(fixture("solid-pages.7z"), scratch).use { archive ->
            assertThrows(IOException::class.java) { archive.export(0, target, Long.MAX_VALUE) }
            assertEquals("prior", target.readText())
            assertTrue(scratch.mkdir())
            assertThrows(IOException::class.java) { archive.export(0, scratch, Long.MAX_VALUE) }
            assertTrue(scratch.delete())
            assertEquals(41, archive.read(44).size)
        }
        assertEquals(listOf(target), dir.listFiles()!!.toList())
    }

    @Test
    fun crcAndLateSolidCorruptionNeverPublishOrPoisonRetries() {
        val dir = temp.newFolder()
        val target = File(dir, "out").apply { writeText("original") }
        for ((name, offset) in listOf("copy.7z" to 32, "solid-pages.7z" to 64_100)) {
            val file = fixture(name)
            file.writeBytes(file.readBytes().also { it[offset]++ })
            SevenZipArchive(file, dir).use { archive ->
                val error = assertThrows(IOException::class.java) { archive.export(0, target, Long.MAX_VALUE) }
                if (name == "copy.7z") assertTrue(error.message!!.contains("CRC 校验失败"))
                assertThrows(IOException::class.java) { archive.read(0) }
                assertEquals("original", target.readText())
                assertEquals(listOf(target), dir.listFiles()!!.toList())
            }
        }
    }

    @Test
    fun interruptDuringDecodeReleasesScratchAndAllowsRetry() {
        val dir = temp.newFolder()
        SevenZipArchive(fixture("solid-pages.7z"), dir).use { archive ->
            interruptExport(InterruptedIOException::class.java, { Thread.currentThread().interrupt() }) {
                archive.export(0, File(dir, "out"), Long.MAX_VALUE)
            }
            assertTrue(dir.listFiles()!!.isEmpty())
            assertEquals(41, archive.read(44).size)
        }
    }

    @Test
    fun closeDuringChunkedWriteDoesNotPublishOrFreeTheActiveCursor() {
        val dir = temp.newFolder()
        val target = File(dir, "out").apply { writeText("prior") }
        SevenZipArchive(fixture("tall.7z"), dir).use { archive ->
            interruptExport(IllegalStateException::class.java, archive::close) {
                archive.export(1, target, Long.MAX_VALUE)
            }
            assertEquals(listOf(target), dir.listFiles()!!.toList())
            assertEquals("prior", target.readText())
            assertThrows(IllegalStateException::class.java) { archive.read(0) }
        }
    }

    // Trigger the action inside a native checkpoint, without racing a timer.
    private fun interruptExport(expected: Class<out Exception>, action: () -> Unit, export: () -> Unit) {
        val result = FutureTask { assertThrows(expected) { export() } }
        val worker = object : Thread(result) {
            var checks = 0
            override fun isInterrupted(): Boolean {
                if (++checks == 12) action()
                return super.isInterrupted()
            }
        }
        worker.start()
        result.get(10, TimeUnit.SECONDS)
    }
}
