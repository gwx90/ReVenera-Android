package com.github.gwx90.revenera.feature.library.download

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.model.ComicDetails
import com.github.gwx90.revenera.core.model.DownloadTask
import com.github.gwx90.revenera.core.storage.verifyPageImage
import java.io.IOException
import java.nio.file.Files
import java.util.Base64
import kotlinx.coroutines.*
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DownloadPageTest {
    private val png = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAIAAAADCAIAAAA2iEnWAAAAFUlEQVR4nGP4z8DAAMIM////h5L/AU7GCPiowcu0AAAAAElFTkSuQmCC",
    )
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val work = app.filesDir.resolve("work").apply { mkdirs() }
    private val page = work.resolve("pages-0/0")
    private val staged = work.resolve("book/images/1.png")

    @Test fun invalidMagicThrowsIOException() {
        val file = work.resolve("invalid").apply { writeText("invalid") }
        assertThrows(IOException::class.java) { verifyPageImage(file) }
    }

    @Test fun childCancellationFailsBatch() = runBlocking {
        val failure = runCatching {
            parallelPages(3, 2) { if (it == 1) throw CancellationException("page") }
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
    }

    @Test fun stagingIsIndependent() = transfer { prepare ->
        page.parentFile!!.mkdirs()
        page.writeBytes(png)
        prepare()
        assertFalse(Files.isSameFile(page.toPath(), staged.toPath()))
        staged.writeBytes(byteArrayOf(0))
        assertArrayEquals(png, page.readBytes())
    }

    @Test fun corruptResumeIsReplaced() = transfer { prepare ->
        page.parentFile!!.mkdirs()
        page.writeBytes(png.copyOf(36))
        prepare()
        assertArrayEquals(png, page.readBytes())
        assertArrayEquals(png, staged.readBytes())
    }

    @Test fun truncatedResponseIsNotResumedAndRetryRefetches() = transfer(badFirst = true) { prepare ->
        assertTrue(runCatching { prepare() }.exceptionOrNull() is IOException)
        assertFalse(page.resolveSibling("0.part").exists())
        assertFalse(page.exists())
        assertFalse(staged.exists())
        prepare()
        assertArrayEquals(png, staged.readBytes())
    }

    @Test fun missingFlatPageBlocksAdmission() = transfer(
        count = 2,
        progress = { if (it.done == 2) check(staged.delete()) },
    ) { prepare ->
        page.parentFile!!.mkdirs()
        page.writeBytes(png)
        page.resolveSibling("1").writeBytes(png)
        val failure = runCatching { prepare() }.exceptionOrNull()
        assertFalse(staged.exists())
        assertTrue(staged.resolveSibling("2.png").isFile)
        assertTrue(failure is IllegalStateException)
        assertFalse(work.resolve("book/record.json").exists())
    }

    private fun transfer(
        badFirst: Boolean = false,
        count: Int = 1,
        progress: suspend (Progress) -> Unit = {},
        test: suspend (suspend () -> Unit) -> Unit,
    ) = runBlocking {
        MockWebServer().use { server ->
            server.start()
            if (badFirst) server.enqueue(MockResponse.Builder().body(Buffer().write(png.copyOf(36))).build())
            server.enqueue(MockResponse.Builder().body(Buffer().write(png)).build())
            val db = DatabaseModule.provideDatabase(app)
            try {
                withTransfer(app, db) { transfer, sources ->
                    sources.install("""
                        class PageSource extends ComicSource {
                            name = "Pages"
                            key = "pages"
                            version = "1.0.0"
                            comic = { loadInfo: () => ({}), loadEp: () => ({images: []}) }
                        }
                    """.trimIndent(), "pages.js")
                    val task = DownloadTask("job", "id", "book", sourceKey = "pages",
                        comicDetails = ComicDetails("id", "pages", "book", ""),
                        images = mapOf("" to List(count) { server.url("/page").toString() }), totalCount = count)
                    withTimeout(15000) { test { transfer.prepare(task, null, work, progress) } }
                    if (badFirst) assertEquals(2, server.requestCount)
                }
            } finally {
                db.close()
            }
        }
    }
}
