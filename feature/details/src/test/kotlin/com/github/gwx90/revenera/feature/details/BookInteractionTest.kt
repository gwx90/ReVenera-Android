package com.github.gwx90.revenera.feature.details

import android.content.*
import android.content.pm.ProviderInfo
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import coil3.request.transformations
import com.github.gwx90.revenera.core.image.ComicImage
import com.github.gwx90.revenera.core.image.request
import com.github.gwx90.revenera.core.model.ComicChapters
import com.github.gwx90.revenera.feature.details.data.*
import com.github.gwx90.revenera.feature.details.ui.*
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import com.github.gwx90.revenera.core.database.entity.LocalComicEntity
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BookInteractionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val env = DetailsTestEnvironment(context)
    private suspend fun install() = env.manager.install("""
        class Discussion extends ComicSource {
            key = 'talk'; name = 'Talk'; version = '1.0.0';
            comic = {
                loadInfo(id) { return {id,title:'Title',cover:'cover',subId:'part',
                    chapters:{A:{c1:'One'},B:{c2:'Two',c3:'Three'}},
                    comments:[{id:1,userName:'Name',content:'<b>Bold</b>'}],
                    thumbnails:['sheet@x=0-10&y=0-20']}; },
                loadComments(id,sub,page,replyTo) { return {maxPage:2,comments:[
                    {id:page,userName:'N',content:[id,sub,page,replyTo].join('|'),score:3},
                    {id:'ad',userName:'N',content:'SPAM'}]}; },
                async loadChapterComments(id,eid,page,replyTo) {
                    if (eid === 'c1') {
                        globalThis.waiting = true;
                        await new Promise(resolve => setTimeout(resolve, 2000));
                    }
                    if (page === 1) return {comments:[{content:'SPAM'}]};
                    return {maxPage:2,comments:[{id:'child',content:[id,eid,page,replyTo].join('|')}]};
                },
                sendChapterComment(id,eid,text,replyTo) { globalThis.sent = [id,eid,text,replyTo].join('|'); },
                sendComment(id,sub,text,replyTo) { globalThis.sent = [id,sub,text,replyTo].join('|'); },
                likeComment(id,sub,cid,liked) { globalThis.liked = [id,sub,cid,liked].join('|'); return 8; },
                voteComment(id,sub,cid,up,cancel) { return cancel ? 3 : up ? 4 : 2; },
                loadThumbnails(id,next) { return {thumbnails:[next || 'sheet@x=10-20&y=0-20'],next:next?'':'last'}; },
                archive:{
                    getArchives(id) { return [{id:'zip',title:id,description:'HQ'}]; },
                    getDownloadUrl(id,aid) { return 'https://example.org/'+id+'/'+aid; }
                }
            };
        }
    """.trimIndent(), "talk.js")

    @After fun close() = env.close()

    @Test fun replyToAndReactionsUseBookAndThreadIdentity() = runBlocking {
        val source = install()
        val book = source.loadDetails("book")
        assertEquals("<b>Bold</b>", book.comments.single().content)
        val page = source.comments(book, 2, "parent", listOf("spam"))
        assertFalse(page.more)
        val row = page.rows.single()
        assertEquals("book|part|2|parent", row.content)
        assertEquals("2", row.id)
        source.post(book, "reply", row.id)
        assertEquals("book|part|reply|2", env.manager.evaluateDebugJs("sent"))
        val liked = source.react(book, row, null)
        assertEquals("book|part|2|true", env.manager.evaluateDebugJs("liked"))
        assertEquals(true, liked.isLiked)
        assertEquals(8, liked.score)
        val voted = source.react(book, row, 1)
        assertEquals(4, voted.score)
        assertEquals(0, source.react(book, voted, 1).voteStatus)
        assertEquals(2, source.react(book, row, -1).score)
    }

    @Test fun chapterCommentsUseEidAndContinuePastBlockedRows() = runBlocking {
        val source = install()
        val book = source.loadDetails("book")
        val chapters = requireNotNull(book.chapters)
        val eid = chapterItems(chapters, groupIndex = 1).first().id
        assertTrue(source.hasComicMethod("loadChapterComments"))
        assertTrue(source.hasComicMethod("sendChapterComment"))
        assertFalse(source.hasComicMethod("missing"))
        suspend fun load(id: String, page: Int) =
            source.call("comic.loadChapterComments", listOf(book.id, id, page, "root")) {
                parseCommentPage(it, page, listOf("spam"))
            }

        val old = async { load(chapterItems(chapters, groupIndex = 0).first().id, 1) }
        withTimeout(4000) {
            while (env.manager.evaluateDebugJs("globalThis.waiting === true") != true) delay(10)
        }
        old.cancelAndJoin()
        assertTrue(old.isCancelled)
        assertEquals(CommentPage(emptyList(), more = true), load(eid, 1))
        val page = load(eid, 2)
        assertFalse(page.more)
        val child = page.rows.single()
        assertEquals("book|c2|2|root", child.content)
        source.call("comic.sendChapterComment", listOf(book.id, eid, "reply", child.id)) { assertNotEquals(false, it) }
        assertEquals("book|c2|reply|child", env.manager.evaluateDebugJs("sent"))
        assertEquals("book|part|2|root", source.comments(book, 2, "root", listOf("spam")).rows.single().content)
    }

    @Test fun spriteTilesShareOriginalButNotCropAndOpenOneBasedPages() = runBlocking {
        val source = install()
        val book = source.loadDetails("book")
        val second = source.thumbnails(book.id, null)
        val last = source.thumbnails(book.id, second.next)
        assertNull(last.next)
        val urls = book.thumbnails.orEmpty() + second.urls + last.urls
        val images = urls.map { ComicImage(it, book.sourceKey, book.id, thumbnail = true) }
        assertEquals(images[0].cacheKey, images[1].cacheKey)
        assertNotEquals(images[0].request(context).transformations.single().cacheKey,
            images[1].request(context).transformations.single().cacheKey)
        assertEquals(ReadingPoint(2, 3, 1), ReadingPoint(2, 17, 1).atThumbnail(urls.lastIndex))
    }

    @Test fun downloadLabelsDisambiguateGroupsWithoutChangingEids() = runBlocking {
        val chapters = ComicChapters.Grouped(linkedMapOf(
            "Main" to linkedMapOf("a" to "First"),
            " " to linkedMapOf("b" to "First"),
        ))
        assertEquals(mapOf("a" to "Main · First", "b" to "第 2 组 · First"), chapters.downloadLabels())
        assertEquals(mapOf("a" to "First"), ComicChapters.Flat(linkedMapOf("a" to "First")).downloadLabels())
        val book = install().loadDetails("book").copy(chapters = chapters)
        assertEquals(listOf("b"), book.imageDownload(setOf("a", "b"), setOf("a"))!!.chapterIds)
        assertNull(book.imageDownload(setOf("a"), setOf("a")))
    }

    @Test fun chapterSelectionUsesSourceIdsAndCannotAccidentallyDownloadEverything() = runBlocking {
        val source = install()
        val book = source.loadDetails("book")
        val done = setOf("c1")
        assertNull(book.imageDownload(emptySet(), done))
        assertNull(book.imageDownload(setOf("c1", "unknown"), done))
        val request = book.imageDownload(setOf("c3", "c1", "c2"), done)!!
        assertEquals(listOf("c2", "c3"), request.chapterIds)
        assertEquals("talk", request.book.sourceKey)
        assertEquals("book", request.book.id)
        val archive = source.archives(book.id).single()
        assertEquals("HQ", archive.description)
        assertEquals("https://example.org/book/zip", source.archiveDownload(book, archive.id).url)
        assertNull(book.copy(chapters = null).imageDownload(emptySet(), emptySet())!!.chapterIds)
    }

    @Test fun replyNavigationRestoresDraftAndCancelsTheChildThread() = runBlocking {
        val source = install()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val actions = BookInteractions(scope, source.loadDetails("book"), source, env.local, listOf("spam"))
            suspend fun ready() = withTimeout(4000) {
                actions.thread.first { it.page > 0 && !it.loading && !it.sending }
            }
            actions.loadComments()
            val root = ready().rows.single()
            actions.thread.value = actions.thread.value.copy(draft = "unfinished")
            actions.openReplies(root)
            assertEquals("book|part|1|1", ready().rows.single().content)
            actions.loadComments()
            val child = ready().rows.last()
            assertEquals("2", child.id)
            actions.openReplies(child)
            assertEquals("book|part|1|2", ready().rows.single().content)
            actions.thread.value = actions.thread.value.copy(draft = "reply")
            actions.send()
            ready()
            assertEquals("book|part|reply|2", env.manager.evaluateDebugJs("sent"))
            assertTrue(actions.back())
            assertEquals(2, actions.thread.value.rows.size)
            assertTrue(actions.back())
            assertEquals("unfinished", actions.thread.value.draft)
            assertEquals(listOf(root), actions.thread.value.rows)
            assertFalse(actions.back())
        } finally {
            scope.cancel()
        }
    }

    @Test fun sheetRechecksCompletionAndRejectsAnAlreadySavedSingleVolume() = runBlocking {
        val source = install()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val book = source.loadDetails("one").copy(chapters = null)
            val actions = BookInteractions(scope, book, source, env.local, emptyList())
            assertNull((actions.download(emptySet(), null) as ComicDownload.Images).chapterIds)
            env.local.upsert(LocalComicEntity("one", "talk", "Title", directory = "book", cover = "", createdAt = 1))
            val choices = actions.choices()
            assertEquals(emptySet<String>(), choices.downloaded)
            assertTrue(choices.archives.isEmpty())
            try {
                actions.download(emptySet(), null)
                fail("An existing single volume must not be queued again")
            } catch (expected: IllegalStateException) {
                assertEquals("已下载", expected.message)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test fun coverPublishesOriginalBytesAndRollsBackCancellation() {
        val events = mutableListOf<String>()
        val output = ByteArrayOutputStream()
        val destination = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "9")
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "image/png"
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                               args: Array<out String>?, sort: String?) = null
            override fun insert(uri: Uri, values: ContentValues?): Uri {
                events += "insert:" + values!!.getAsInteger(MediaStore.MediaColumns.IS_PENDING)
                return destination
            }
            override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int {
                events += "publish:" + values!!.getAsInteger(MediaStore.MediaColumns.IS_PENDING)
                return 1
            }
            override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int {
                events += "delete"
                return 1
            }
        }
        provider.attachInfo(context, ProviderInfo().apply { authority = "media" })
        ShadowContentResolver.registerProviderInternal("media", provider)
        shadowOf(context.contentResolver).registerOutputStream(destination, output)
        val bytes = byteArrayOf(-119,80,78,71,13,10,26,10) + ByteArray(90000) { it.toByte() }
        publishCover(context.contentResolver, "cover", bytes.inputStream()) {}
        assertArrayEquals(bytes, output.toByteArray())
        output.reset()
        assertThrows(CancellationException::class.java) {
            publishCover(context.contentResolver, "cover", bytes.inputStream()) {
                if (output.size() > 0) throw CancellationException()
            }
        }
        assertEquals(listOf("insert:1", "publish:0", "insert:1", "delete"), events)
    }
}
