package com.github.gwx90.revenera.core.storage

import java.io.*
import java.util.Base64
import java.util.zip.*
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ComicPagesTest {
    @get:Rule val temp = TemporaryFolder()
    private val png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=")
    private val meta = """{"title":"A&B","author":"作者","tags":["龍","a\"b"],"extra":42,"chapters":[{"title":"一","start":1,"end":2},{"title":"二","start":2,"end":2}]}""".toByteArray()

    private fun archive(vararg parts: Pair<String,ByteArray>): File = temp.newFile().apply {
        ZipOutputStream(outputStream()).use { zip ->
            for ((name, bytes) in parts) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    @Test fun sharedReadingFixtureHasTheSameOrderAndPixelsAsTheNativeClients() {
        val archive = File(requireNotNull(System.getProperty("reading.fixture")))
        ComicPages.open(archive).use { book ->
            book.verify()
            assertEquals("cover.png", book.cover.path)
            assertEquals(listOf("卷一/第2话/1.png", "卷一/第2话/2.png", "卷二/第10话/2.png", "卷二/第10话/10.png"),
                book.pages.map { it.path })
            assertEquals(listOf(BookChapter("卷一/第2话", 1, 2), BookChapter("卷二/第10话", 3, 4)), book.chapters)
            val third = book.openPage(2, 1).use { javax.imageio.ImageIO.read(it) }
            assertEquals(0x18826b, third.getRGB(0, 0) and 0xffffff)
            assertEquals(0xf8faf4, third.getRGB(0, 96) and 0xffffff)
        }
    }

    @Test fun archiveLayoutSkipsAppleDoubleAndHandlesLongNumbersAndRepeatedTitles() {
        val metadata = """{"chapters":[{"title":"序","start":1,"end":1},{"title":"序","start":2,"end":3}]}"""
        val bookFile = archive(
            "v/cover.png" to png, "v/100000000000000000000.png" to png,
            "v/99999999999999999999.png" to png, "v/9.png" to png,
            "v/._1.png" to byteArrayOf(), "__MACOSX/v/1.png" to byteArrayOf(),
            "metadata.json" to metadata.toByteArray(),
        )
        ComicPages.open(bookFile).use { book ->
            book.verify()
            assertEquals("v/cover.png", book.cover.path)
            assertEquals(listOf("v/9.png", "v/99999999999999999999.png", "v/100000000000000000000.png"),
                book.pages.map(Part::path))
            assertEquals(listOf(BookChapter("序", 1, 1), BookChapter("序", 2, 3)), book.chapters)
        }
    }

    @Test fun materializedArchivePageOutlivesBookUntilReleased() = runBlocking {
        val cache = temp.newFolder()
        val input = archive("1/1.png" to png, "2/1.png" to (png + 2))
        val lease = ComicPages.open(input).use { book ->
            assertEquals(listOf("1", "2"), book.diskChapterIds(listOf("1", "2")))
            book.materializePage(cache, 2, 1)
        }
        lease.use { assertArrayEquals(png + 2, it.file.readBytes()) }
        assertFalse(lease.file.exists())
    }

    @Test fun cancelledOrTruncatedCopyLeavesNoTemporaryFile() = runBlocking {
        val cache = temp.newFolder()
        val entered = CompletableDeferred<Unit>()
        val blocked = Part("1.png") {
            object : InputStream() {
                override fun read(): Int {
                    entered.complete(Unit)
                    Thread.sleep(5000)
                    return -1
                }
            }
        }
        val job = launch { ComicPages.fromParts(listOf(blocked), "book").use { it.materializePage(cache, 1, 1) } }
        withTimeout(3000) { entered.await(); job.cancelAndJoin() }
        assertTrue(job.isCancelled && cache.list()!!.isEmpty())
        val truncated = Part("1.png", png.size + 1L) { png.inputStream() }
        ComicPages.fromParts(listOf(truncated), "book").use {
            assertTrue(runCatching { it.materializePage(cache, 1, 1) }.exceptionOrNull() is IOException)
        }
        assertTrue(cache.list()!!.isEmpty())
    }

    @Test fun randomAccessLegacyRangesAndLosslessCbz() {
        val input = archive("10.png" to (png + 10), "2.png" to (png + 2), "1.png" to (png + 1),
            "cover.png" to png, "metadata.json" to meta)
        val cbz = temp.newFile()
        ComicPages.open(input).use { book ->
            book.verify()
            assertEquals(3, book.count)
            assertEquals(3, book.chapters.last().start)
            assertArrayEquals(png + 10, book.openPage(2,1).use { it.readBytes() })
            repeat(50) { assertArrayEquals(png + 2, book.openPage(2).use { it.readBytes() }) }
            assertThrows(IllegalArgumentException::class.java) { book.openPage(1,3) }
            book.writeBook(cbz, BookFormat.CBZ)
            val epub = temp.newFile()
            book.writeBook(epub, BookFormat.EPUB)
            ZipFile(epub).use { zip ->
                assertEquals("mimetype", zip.entries().nextElement().name)
                assertEquals(ZipEntry.STORED, zip.getEntry("mimetype").method)
                for (path in listOf("META-INF/container.xml","content.opf","toc.ncx","nav.xhtml","OEBPS/1.html","OEBPS/2.html")) {
                    zip.getInputStream(zip.getEntry(path)).use { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it) }
                }
                assertArrayEquals(png + 10, zip.getInputStream(zip.getEntry("OEBPS/images/img3.png")).readBytes())
            }
        }
        ComicPages.open(cbz).use {
            assertEquals(listOf(BookChapter("一",1,2),BookChapter("二",3,3)),it.chapters)
            assertArrayEquals(meta.decodeToString().replace("\"start\":2,\"end\":2","\"start\":3,\"end\":3").toByteArray(), it.original)
            assertArrayEquals(png, it.openCover().use { stream -> stream.readBytes() })
            assertArrayEquals(png + 10, it.openPage(3).use { stream -> stream.readBytes() })
            ZipFile(cbz).use { file ->
                val xml = file.getInputStream(file.getEntry("ComicInfo.xml")).bufferedReader().readText()
                assertTrue("<Notes>Chapters: 一: 1-2; 二: 3-3</Notes>" in xml)
                assertTrue("<PageCount>3</PageCount>" in xml)
            }
        }
    }

    @Test fun rejectsUnsafeDuplicateIncompleteAndCorruptInputs() {
        for (name in listOf(
            "../a.png", "/x.png", "C:/x.png", "vol/d:/x.png", "vol/C:/", "a\\b.png",
            "foo/./a.png", "a//b.png", "vol/../x.png", "vol/a\u007f.png", "a\nb.png",
        )) {
            val input = archive(name to png)
            assertThrows(IllegalArgumentException::class.java) { ComicPages.open(input) }
        }
        val duplicate = archive("A.png" to png,"a.png" to png)
        assertThrows(IllegalArgumentException::class.java) { ComicPages.open(duplicate) }
        val short = archive("a.png" to png,"metadata.json" to meta)
        assertThrows(IllegalArgumentException::class.java) { ComicPages.open(short) }
        val corrupt = archive("a.png" to png, "b.jpg" to "<html>bad".toByteArray())
        assertThrows(IllegalArgumentException::class.java) { ComicPages.open(corrupt).use { it.verify() } }
        val badCrc = Part("a.png", png.size.toLong(), 0) { png.inputStream() }
        assertThrows(IOException::class.java) { badCrc.copy(OutputStream.nullOutputStream()) }
    }

    @Test fun stagedSevenZipIncludingLargePage() {
        val cache = temp.newFolder()
        for (name in listOf("pages.cb7","tall.7z")) {
            val folder = temp.newFolder()
            checkNotNull(javaClass.getResourceAsStream("/$name")).use { stageArchive(it, folder, cache) }
            assertEquals(0, cache.listFiles()!!.size)
            ComicPages.open(folder.resolve("images")).use { comic ->
                comic.verify()
                assertEquals(1, comic.count)
                val size = comic.openPage(1).use { it.copyTo(OutputStream.nullOutputStream()) }
                assertEquals(if (name == "tall.7z") 68424288L else 327L, size)
            }
        }
    }

    @Test fun interruptionAndFailedStageLeaveNoMappedFile() {
        val cache = temp.newFolder()
        val target = temp.newFolder()
        val failing = object : InputStream() {
            override fun read(): Int = throw IOException("provider failed")
        }
        assertThrows(IOException::class.java) { stageArchive(failing, target, cache) }
        try {
            Thread.currentThread().interrupt()
            assertThrows(InterruptedIOException::class.java) { stageArchive(png.inputStream(), target, cache) }
        } finally { Thread.interrupted() }
        assertEquals(0, cache.listFiles()!!.size)
        assertEquals(0, target.listFiles()!!.size)
    }

    @Test fun equalNaturalKeysNeverMixDirectories() {
        val entries = listOf("1", "01").flatMapIndexed { i, dir ->
            (1..2).map { "$dir/$it.png" to (png + (i * 2 + it).toByte()) }
        }.toMap()
        val out = temp.newFile()
        ComicPages.open(archive(*entries.toList().toTypedArray(), "metadata.json" to """{"extra":42}""".toByteArray())).use {
            assertEquals(listOf("01","1"), it.chapters.map(BookChapter::title))
            it.chapters.forEachIndexed { i,ch ->
                for (page in 1..2) assertArrayEquals(entries["${ch.title}/$page.png"],it.openPage(i+1,page).use(InputStream::readBytes))
            }
            it.writeBook(out, BookFormat.CBZ)
        }
        ComicPages.open(out).use {
            assertEquals(listOf(BookChapter("01",1,2),BookChapter("1",3,4)),it.chapters)
            assertTrue(it.original!!.decodeToString().contains("\"extra\":42"))
        }
    }

    @Test fun brokenOptionalMetadataFallsBackButPartialRangesFail() {
        val bad = archive("1.png" to png, "metadata.json" to "{".toByteArray())
        ComicPages.open(bad,"Fallback").use { assertEquals("Fallback",it.title) }
        val incomplete = """{"chapters":[{"title":"one","start":1,"end":1}]}"""
        val gap = archive("1.png" to png,"2.png" to png,"metadata.json" to incomplete.toByteArray())
        assertThrows(IllegalArgumentException::class.java) { ComicPages.open(gap) }
    }

    @Test fun regenerateXml() {
        val parts = listOf(
            Part("1.png") { png.inputStream() },
            Part("ComicInfo.xml") { error("Old ComicInfo.xml should not be opened") },
            Part("metadata.json") { """{"title":"New","tags":["MANGA"]}""".byteInputStream() },
        )
        val out = temp.newFile()
        ComicPages.fromParts(parts, "Fallback").use { it.writeBook(out, BookFormat.CBZ) }
        ZipFile(out).use {
            val xml = it.getInputStream(it.getEntry("ComicInfo.xml")).bufferedReader().readText()
            assertTrue("<Genre>MANGA</Genre>" in xml && "<Title>New</Title>" in xml)
        }
    }

    @Test fun titlesAndChapterPathsRoundTrip() {
        val title = "星海: A & B 📚"
        val chapter = "Vol 1: <序章>"
        val json = """{"title":"$title","author":"李 & Lin","tags":["奇幻","A&B"]}"""
        val input = archive("$chapter/第1话: 初遇.png" to png, "metadata.json" to json.toByteArray())
        val cbz = temp.newFile()
        val epub = temp.newFile()
        ComicPages.open(input).use { it.writeBook(cbz, BookFormat.CBZ) }
        ComicPages.open(cbz).use {
            assertEquals(title, it.title)
            assertEquals("李 & Lin", it.author)
            assertEquals(listOf("奇幻", "A&B"), it.tags)
            assertEquals(listOf(BookChapter(chapter, 1, 1)), it.chapters)
            assertArrayEquals(png, it.openPage(1).use(InputStream::readBytes))
            it.writeBook(epub, BookFormat.EPUB)
        }
        fun ZipFile.text(path: String, tag: String) = getInputStream(getEntry(path)).use {
            DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it).getElementsByTagName(tag).item(0).textContent
        }
        ZipFile(cbz).use {
            assertEquals(title, it.text("ComicInfo.xml", "Title"))
            assertEquals("Chapters: $chapter: 1-1", it.text("ComicInfo.xml", "Notes"))
        }
        ZipFile(epub).use {
            assertEquals(title, it.text("content.opf", "dc:title"))
            assertEquals("李 & Lin", it.text("content.opf", "dc:creator"))
            assertEquals(chapter, it.text("nav.xhtml", "a"))
            assertEquals(chapter, it.text("OEBPS/1.html", "title"))
        }
    }
}
