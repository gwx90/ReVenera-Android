package com.github.gwx90.revenera.feature.reader

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.database.entity.LocalComicEntity
import com.github.gwx90.revenera.core.model.ImageFavoriteComic
import com.github.gwx90.revenera.core.model.ImageFavoriteItem
import com.github.gwx90.revenera.core.model.SourceKeys
import com.github.gwx90.revenera.feature.favorites.ui.ImageFavoriteStore
import com.github.gwx90.revenera.feature.favorites.ui.key
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReaderPageActionsTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val db = DatabaseModule.provideDatabase(app)
    private val dao = db.imageFavoriteDao()
    private val store = ImageFavoriteStore(dao)
    private val actions = ReaderPageActions(
        app, store, dao, db.localComicDao(),
        { error("Unexpected source lookup") }, { error("Unexpected download") },
    )
    private val comic = ImageFavoriteComic("book", "Book", "source")
    private val item = ImageFavoriteItem("book", "source", "b", 2, "Two", 2, "signed")

    @After fun close() = db.close()

    @Test fun reorderedChapterTogglesTheStoredPageAndReaddsOnlyOnce() = runBlocking {
        val moved = item.copy(ep = 3, imageKey = "renewed")
        assertTrue(actions.toggle(comic, item, "cover"))
        assertFalse(actions.toggle(comic, moved, null))
        assertEquals(setOf(item.key), actions.removal.hidden.value)
        assertTrue(actions.toggle(comic, moved, null))
        assertTrue(actions.removal.hidden.value.isEmpty())
        assertEquals(2, dao.allItems().size)
        assertEquals("renewed", dao.allItems().single { it.page == 2 }.imageKey)
        assertEquals("cover", dao.allItems().single { it.page == 1 }.imageKey)
    }

    @Test fun toggleUsesStoredIdentityAndReaddingCancelsPendingRemoval() = runBlocking {
        assertSame(store.removal, actions.removal)
        assertTrue(actions.toggle(comic, item, "cover"))
        val cover = dao.allItems().single { it.page == 1 }
        assertTrue(cover.isAutoFavorite)
        assertEquals("cover", cover.imageKey)
        val refreshed = item.copy(imageKey = "renewed")
        assertFalse(actions.toggle(comic, refreshed, null))
        assertTrue(item.key in ImageFavoriteStore(dao).removal.hidden.value)
        assertEquals(2, dao.allItems().size)
        assertTrue(actions.toggle(comic, refreshed, null))
        assertFalse(item.key in actions.removal.hidden.value)
        assertEquals("renewed", dao.allItems().single { it.page == 2 }.imageKey)
        assertEquals(cover, dao.allItems().single { it.page == 1 })
    }

    private suspend fun installPages(): ByteArray {
        val dir = app.filesDir.resolve("local/book")
        val header = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
        val expected = header + ByteArray(200_000) { it.toByte() }
        for (i in 1..2) {
            val folder = dir.resolve("images/$i").apply { mkdirs() }
            folder.resolve("1.png").writeBytes(header)
            folder.resolve("2.png").writeBytes(if (i == 1) expected else header)
        }
        dir.resolve("record.json").writeText("""{"title":"Book","chapterIds":["b","a"]}""")
        db.localComicDao().upsert(LocalComicEntity(
            "book", "source", "Book", directory = dir.path, cover = "thumbnail", createdAt = 1,
            chaptersJson = """{"a":"One","b":"Two"}""", downloadedChaptersJson = """["a","b"]""",
        ))
        return expected
    }

    @Test fun sharePrefersPhysicalChapterAndPreservesEveryByte() = runBlocking {
        val expected = installPages()
        val output = ByteArrayOutputStream()
        actions.export("A/B", item) { mime, write ->
            assertEquals("image/png", mime)
            write(output)
        }
        assertArrayEquals(expected, output.toByteArray())
    }

    @Test fun cancellationStopsCopyAndSinkFailureDoesNotRetryOnline() = runBlocking {
        val bytes = installPages()
        var copied = 0
        val operation = async {
            actions.export("Book", item) { _, write ->
                val job = currentCoroutineContext()
                write(object : ByteArrayOutputStream() {
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        super.write(b, off, len)
                        copied += len
                        job.cancel()
                    }
                })
            }
        }
        operation.join()
        assertTrue(operation.isCancelled)
        assertTrue(copied in 1 until bytes.size)
        val failure = IOException("full")
        try {
            actions.export("Book", item) { _, write ->
                write(object : ByteArrayOutputStream() {
                    override fun write(b: ByteArray, off: Int, len: Int) = throw failure
                })
            }
            fail("Expected write failure")
        } catch (e: IOException) {
            assertEquals(failure.message, e.message)
        }
        val retry = ByteArrayOutputStream()
        actions.export("Book", item) { _, write -> write(retry) }
        assertArrayEquals(bytes, retry.toByteArray())
    }

    @Test fun missingLocalPageNeverContactsASource() = runBlocking {
        try {
            actions.export("Book", item.copy(sourceKey = SourceKeys.LOCAL, imageKey = "")) { _, _ ->
                fail("Missing page was shared")
            }
            fail("Expected missing page")
        } catch (e: IllegalStateException) {
            assertEquals("本地页面不存在", e.message)
        }
    }
}
