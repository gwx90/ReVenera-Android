package com.github.gwx90.revenera.feature.library.download

import android.app.Application
import android.graphics.ImageDecoder
import coil3.disk.DiskCache
import com.github.gwx90.revenera.core.image.BitmapImageCanvasBridge
import com.github.gwx90.revenera.core.image.ImageDownloader
import com.github.gwx90.revenera.core.jsengine.*
import com.github.gwx90.revenera.core.network.*
import com.github.gwx90.revenera.feature.library.LibraryTestEnvironment
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import okio.Path.Companion.toOkioPath
import android.app.job.JobScheduler
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.database.entity.LocalComicEntity
import com.github.gwx90.revenera.core.database.mapper.toEntity
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.model.*
import com.github.gwx90.revenera.core.storage.ShelfFiles
import com.github.gwx90.revenera.core.storage.prepareDownloadedBook
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DownloadQueueTest {
    private val png = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAIAAAADCAIAAAA2iEnWAAAAFUlEQVR4nGP4z8DAAMIM////h5L/AU7GCPiowcu0AAAAAElFTkSuQmCC",
    )
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var db = DatabaseModule.provideDatabase(app)
    private val dao get() = db.downloadTaskDao()
    private val scheduler get() = app.getSystemService(JobScheduler::class.java)!!
    private fun queue() = DownloadQueue(app, db) { error("测试不发起外部请求") }

    @Before fun setup() { Dispatchers.setMain(Dispatchers.Unconfined) }
    @After fun teardown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test @Config(sdk = [33]) fun api33UsesOnlyForegroundService() {
        assertNull(scheduleDownloads(app))
        assertEquals(DownloadService::class.java.name, shadowOf(app).nextStartedService.component!!.className)
        assertTrue(scheduler.allPendingJobs.isEmpty())
    }

    @Test @Config(sdk = [34]) fun api34UsesUidtWithNetwork() {
        val id = requireNotNull(scheduleDownloads(app))
        val job = checkNotNull(scheduler.getPendingJob(id))
        assertEquals(DownloadJobService::class.java.name, job.service.className)
        assertTrue(job.isUserInitiated)
        assertNotNull(job.requiredNetwork)
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test fun priorityCompactsOldRanksWithoutStartingPausedOrFailedDownloads() = runBlocking {
        val queue = queue()
        queue.enqueueImages("s", "1", "start")
        queue.enqueueImages("s", "2", "paused")
        queue.enqueueImages("s", "3", "failed")
        val (one, paused, failed) = dao.observeAll().first()
        dao.upsert(one.copy(queueOrder = Int.MIN_VALUE))
        dao.upsert(failed.copy(queueOrder = Int.MAX_VALUE, status = "ERROR", errorMessage = "offline"))
        queue.pause(paused.taskId)
        // A click from an old UI snapshot cannot erase a more recent failure.
        queue.pause(failed.taskId)
        assertEquals("ERROR", dao.find(failed.taskId)?.status)
        assertEquals("offline", dao.find(failed.taskId)?.errorMessage)
        queue.enqueueImages("s", "4", "last")
        queue.prioritize(paused.taskId)
        assertEquals(listOf("2", "1", "3", "4"), dao.observeAll().first().map { it.comicId })
        val ran = mutableListOf<String>()
        queue.drain({}) { task, _, _, _ -> ran.add(task.comicId); throw IOException("offline") }
        assertEquals(listOf("1", "4"), ran)
        queue.resume(failed.taskId)
        queue.resume(paused.taskId)
        queue.drain({}) { task, _, _, _ -> ran.add(task.comicId); throw IOException("offline") }
        assertEquals(listOf("1", "4", "2", "3"), ran)
    }

    @Test fun pagePlanSurvivesRestartButNeverSplicesDifferentLists() {
        val dir = app.filesDir.resolve("downloads/plan").apply { mkdirs() }
        val first = listOf("private?t=one", "two")
        preparePageCheckpoint(dir, first)
        dir.resolve("0").writeBytes(png)
        preparePageCheckpoint(dir, first)
        assertTrue(dir.resolve("0").isFile)
        assertFalse(dir.resolve("plan").readText().contains("private"))
        preparePageCheckpoint(dir, first.reversed())
        assertFalse(dir.resolve("0").exists())
        dir.resolve("0").writeBytes(png)
        dir.resolve("plan").writeText("truncated")
        preparePageCheckpoint(dir, first.reversed())
        assertFalse(dir.resolve("0").exists())
    }

    @Test fun restartRestoresBothKindsAndSkipsPausedOrFailed() = runBlocking {
        val queue = queue()
        queue.enqueueImages("source", "i", "图片", chapters = listOf("c2"))
        queue.enqueueArchive("source", "a", "归档", "https://example.org/1.cbz")
        queue.enqueueImages("source", "p", "暂停")
        queue.enqueueImages("source", "f", "失败")
        queue.enqueueImages("source", "p", "重复入队")
        val (image, archive, paused, failed) = dao.observeAll().first()
        val detail = ComicDetails("i", "source", "图片", "", tags = mapOf("画师" to listOf("李")),
            chapters = ComicChapters.Flat(linkedMapOf("c2" to "第二章")))
        dao.upsert(image.toModel().copy(status = DownloadTaskStatus.RUNNING, images = mapOf("c2" to listOf("image")),
            comicDetails = detail, downloadedCount = 1, totalCount = 2).toEntity())
        dao.upsert(archive.copy(downloadedBytes = 5_000_000_123L, totalBytes = 6_000_000_000L))
        queue.pause(paused.taskId)
        dao.updateStatus(failed.taskId, "ERROR", "断网")
        queue.prioritize(archive.taskId)
        db.close()
        db = DatabaseModule.provideDatabase(app)
        val restored = queue()
        restored.restore()
        val rows = dao.observeAll().first()
        assertEquals(listOf("a", "i", "p", "f"), rows.map { it.comicId })
        assertEquals(listOf("QUEUED", "QUEUED", "PAUSED", "ERROR"), rows.map { it.status })
        assertEquals(5_000_000_123L, rows.first().downloadedBytes)
        assertEquals(6_000_000_000L, rows.first().totalBytes)
        assertEquals(archive.archiveUrl, rows.first().archiveUrl)
        assertTrue(rows.take(2).all { it.jobId != null && it.lastScheduledAt != null })
        assertEquals(detail, rows[1].toModel().comicDetails)
        assertEquals(listOf("c2"), rows[1].toModel().requestedChapters)
        assertEquals(listOf("image"), rows[1].toModel().images["c2"])
        assertEquals("断网", rows.last().errorMessage)
    }

    @Test fun longSeriesKeepsQueueRowsSmallAndRestoresEveryUrl() = runBlocking {
        val pages = (1..3000).map { "https://example.org/$it?token=" + "a".repeat(1024) }
        val queue = queue()
        queue.enqueueImages("s", "id", "Long")
        val id = queue.tasks.first().single().taskId
        val work = CompletableDeferred<File>()
        val run = launch {
            queue.drain({}) { task, _, dir, _ ->
                dao.saveImagePlan(task.copy(images = mapOf("one" to pages)), dir)
                work.complete(dir)
                awaitCancellation()
            }
        }
        val dir = withTimeout(5000) { work.await() }
        run.cancelAndJoin()
        db.close()
        db = DatabaseModule.provideDatabase(app)
        val restored = queue()
        restored.restore()
        val row = checkNotNull(dao.find(id))
        assertNull(row.imagesMapJson)
        assertEquals(3000, row.totalCount)
        assertEquals(pages, row.toModel().imagePlan(dir)["one"])
        restored.cancel(id)
        assertFalse(dir.exists())
    }

    @Test fun abortedReplacementDoesNotPurgeAUserRetainedDirectory() = runBlocking {
        val oldId = java.util.UUID.randomUUID().toString()
        val retained = app.filesDir.resolve("local/dl-$oldId").apply { mkdirs() }
        val work = app.filesDir.resolve("downloads/${java.util.UUID.randomUUID()}").apply { mkdirs() }
        work.resolve("previous").writeText(oldId)
        retained.resolve("record.json").writeText("retained")
        queue().restore()
        assertFalse(work.exists())
        assertEquals("retained", retained.resolve("record.json").readText())
    }

    @Test fun pauseCancelsAnInFlightChildAndRetryDoesNotLoseTheQueue() = runBlocking {
        val queue = queue()
        queue.enqueueImages("s", "1", "1")
        queue.enqueueImages("s", "2", "2")
        val (a, b) = queue.tasks.first()
        val first = CompletableDeferred<File>()
        val finished = CompletableDeferred<Unit>()
        val run = launch {
            queue.drain({ finished.complete(Unit) }) { task, _, work, progress ->
                if (task.comicId == "2") throw IOException("暂时失败")
                work.resolve("partial").writeText("data")
                progress(Progress(5000, done = 1))
                first.complete(work)
                awaitCancellation()
            }
        }
        val dir = withTimeout(5000) { first.await() }
        queue.pause(a.taskId)
        withTimeout(5000) { run.join() }
        assertTrue(finished.isCompleted)
        assertEquals("PAUSED", dao.find(a.taskId)?.status)
        assertEquals(5000L, dao.find(a.taskId)?.downloadedBytes)
        assertEquals("暂时失败", dao.find(b.taskId)?.errorMessage)
        assertTrue(dir.resolve("partial").isFile)
        queue.resume(b.taskId)
        assertEquals("QUEUED", dao.find(b.taskId)?.status)
        queue.cancel(a.taskId)
        assertFalse(dir.exists())
        assertNull(dao.find(a.taskId))
    }

    @Test fun cancelledProcessKeepsCheckpointsAndExplicitCancelRemovesOnlyTheTask() = runBlocking {
        val queue = queue()
        queue.enqueueArchive("s", "a", "a", "https://example.org/a.zip")
        val row = queue.tasks.first().single()
        val file = CompletableDeferred<File>()
        val running = launch {
            queue.drain({ fail("系统中止不应 jobFinished") }) { _, _, dir, progress ->
                val part = dir.resolve("archive.part").apply { writeText("123") }
                progress(Progress(3, 5000))
                file.complete(part)
                awaitCancellation()
            }
        }
        val partial = withTimeout(5000) { file.await() }
        running.cancelAndJoin()
        assertEquals("QUEUED", dao.find(row.taskId)?.status)
        assertEquals(3L, dao.find(row.taskId)?.downloadedBytes)
        val unpublished = File(requireNotNull(dao.find(row.taskId)?.targetDirectory))
        assertTrue(unpublished.mkdirs())
        unpublished.resolve("record.json").writeText("{}")
        val unrelated = partial.parentFile!!.parentFile!!.resolve("other/data").apply {
            parentFile!!.mkdirs()
            writeText("untouched")
        }
        val recovered = queue()
        recovered.restore()
        assertEquals("123", partial.readText())
        assertFalse(unpublished.exists())
        assertEquals("untouched", unrelated.readText())
        val gate = CompletableDeferred<Unit>()
        val resumed = launch {
            recovered.drain({}) { _, _, _, _ -> gate.complete(Unit); awaitCancellation() }
        }
        withTimeout(5000) { gate.await() }
        recovered.cancel(row.taskId)
        resumed.join()
        assertFalse(partial.exists())
        assertTrue(recovered.tasks.first().isEmpty())
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun publishedBookReopensAfterRebootAndInterruptedTransactionLeavesNoGhost() = runBlocking {
        val queue = queue()
        queue.enqueueArchive("s", "1", "book", "https://example.org/test.zip")
        queue.enqueueImages("s", "2", "fail")
        val (first, failed) = dao.observeAll().first()

        db.openHelper.writableDatabase.execSQL("""CREATE TRIGGER fail_second BEFORE INSERT ON local_comics
            WHEN NEW.comic_id='2' BEGIN SELECT RAISE(ABORT,'failed'); END""")
        queue.drain({}) { task, _, work, _ ->
            val stage = work.resolve("book").apply { mkdir() }
            val zip = work.resolve("test.zip")
            ZipOutputStream(zip.outputStream()).use { out ->
                out.putNextEntry(ZipEntry("1.png"))
                out.write(png)
            }
            val book = prepareDownloadedBook(stage, task.title, emptyList(), zip)
            LocalComicEntity(task.comicId, "s", book.title, directory = stage.path, cover = book.cover, createdAt = 10)
        }
        assertNull(dao.find(first.taskId))
        assertEquals("ERROR", dao.find(failed.taskId)?.status)
        assertNull(db.localComicDao().find("2", "s"))
        assertFalse(File(failed.targetDirectory!!).exists())
        assertEquals("ERROR", queue.tasks.first().single().status)
        db.close()
        db = DatabaseModule.provideDatabase(app)
        val restored = queue()
        restored.restore()
        restored.cancel(failed.taskId)
        assertFalse(File(failed.targetDirectory!!).exists())
        val row = checkNotNull(db.localComicDao().find("1", "s"))
        ShelfFiles(app).open(File(row.directory)).use { assertArrayEquals(png, it.openPage(1).use { input -> input.readBytes() }) }
        assertTrue(app.filesDir.resolve("downloads").listFiles().orEmpty().isEmpty())
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun interruptedArchiveResumesThroughRoomAndReopensOnShelf() = runBlocking {
        val data = Buffer()
        ZipOutputStream(data.outputStream()).use {
            for (chapter in listOf("Chapter 1", "Chapter 2")) {
                it.putNextEntry(ZipEntry("$chapter/1.png"))
                it.write(png)
            }
        }
        val size = data.size
        val cut = size / 2
        MockWebServer().use { server ->
            server.start()
            fun range(start: Long, length: Long) {
                server.enqueue(MockResponse.Builder().setHeader("Content-Length", size)
                    .addHeader("ETag", "\"book\"").build())
                server.enqueue(MockResponse.Builder().code(206).addHeader("ETag", "\"book\"")
                    .addHeader("Content-Range", "bytes $start-${size - 1}/$size")
                    .chunkedBody(Buffer().apply { write(data, length) }, 17).build())
            }
            range(0, cut)
            withTransfer(app, db) { transfer, _ ->
                val queue = DownloadQueue(app, db) { transfer }
                queue.enqueueArchive("s", "1", "book", server.url("/book.cbz").toString())
                queue.drain({})
                assertEquals("ERROR", queue.tasks.first().single().status)
                assertNull(db.localComicDao().find("1", "s"))
            }
            db.close()
            db = DatabaseModule.provideDatabase(app)
            range(cut, size - cut)
            withTransfer(app, db) { transfer, _ ->
                val queue = DownloadQueue(app, db) { transfer }
                queue.restore()
                queue.resume(queue.tasks.first().single().taskId)
                queue.drain({})
                assertTrue(queue.tasks.first().isEmpty())
            }
            assertEquals(4, server.requestCount)
            repeat(3) { server.takeRequest() }
            val last = server.takeRequest()
            assertEquals("bytes=$cut-${size - 1}", last.headers["Range"])
            assertEquals("\"book\"", last.headers["If-Range"])
            val row = checkNotNull(db.localComicDao().find("1", "s")).toModel()
            assertEquals(listOf("1", "2"), (row.chapters as ComicChapters.Flat).chapterIds)
            ShelfFiles(app).open(File(row.directory)).use { book ->
                assertEquals(listOf("1", "2"), book.diskChapterIds(row.downloadedChapters))
                assertArrayEquals(png, book.openPage(2, 1).use { it.readBytes() })
            }
            assertTrue(app.filesDir.resolve("downloads").listFiles().orEmpty().isEmpty())
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun realSourceRetryDecodeAndChapterMergePreservePageOrder() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            withTransfer(app, db) { transfer, sources ->
                val queue = DownloadQueue(app, db) { transfer }
                sources.install("""
                    class DownloadSource extends ComicSource {
                        name = "Download"
                        key = "download"
                        version = "1.0.0"
                        comic = {
                            loadInfo: () => ({title:"漫画",chapters:{main:{a:"甲"},extra:{b:"乙",c:"丙"}}, tags:{genre:["冒险"]}}),
                            loadEp: (cid,eid) => ({images: [eid]}),
                            onImageLoad: (key,cid,eid) => {
                                if (cid !== "id" || key !== eid) throw Error("incorrect source arguments")
                                return eid === "a" ? {
                                    url:"${server.url("/fail")}",
                                    onLoadFailed: () => ({
                                        url:"${server.url("/retry")}",
                                        onResponse: bytes => new Uint8Array(bytes).subarray(1)
                                    })
                                } : {url:"${server.url("/rotate")}", modifyImage:"function modifyImage(i){return i.copyAndRotate90()}"}
                            }
                        }
                    }
                """.trimIndent(), "download.js")
                server.enqueue(MockResponse.Builder().body(Buffer().write(png)).build())
                server.enqueue(MockResponse.Builder().code(503).build())
                server.enqueue(MockResponse.Builder().body(Buffer().writeByte(42).write(png)).build())
                for (id in listOf("b", "a")) {
                    queue.enqueueImages("download", "id", "漫画", chapters = listOf(id))
                    withTimeout(15_000) { queue.drain({}) }
                    assertNull(dao.observeAll().first().firstOrNull()?.errorMessage)
                    val model = checkNotNull(db.localComicDao().find("id", "download")).toModel()
                    val groups = model.chapters as ComicChapters.Grouped
                    assertEquals(listOf("main", "extra"), groups.groupNames)
                    assertEquals(listOf("a", "b", "c"), groups.chapterIds)
                    if (id == "b") {
                        assertEquals(setOf("b"), model.downloadedChapters)
                        ShelfFiles(app).open(File(model.directory)).use { book ->
                            assertEquals(listOf("b"), book.diskChapterIds(model.downloadedChapters))
                            book.materializePage(app.cacheDir, 1, 1).use { page ->
                                val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(page.file))
                                assertEquals(3, bitmap.width)
                                bitmap.recycle()
                            }
                        }
                    }
                }
                assertEquals(3, server.requestCount)
                val comic = checkNotNull(db.localComicDao().find("id", "download"))
                assertEquals(listOf("a", "b"), comic.toModel().downloadedChapters.toList())
                ShelfFiles(app).open(File(comic.directory)).use { book ->
                    assertEquals(listOf("甲", "乙"), book.chapters.map { it.title })
                    assertEquals(listOf("a", "b"), book.diskChapterIds(setOf("b", "a")))
                    assertArrayEquals(png, book.openPage(1, 1).use { it.readBytes() })
                    val page = book.openPage(2, 1).use { it.readBytes() }
                    val rotated = ImageDecoder.decodeBitmap(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(page)))
                    assertEquals(3, rotated.width)
                    assertEquals(2, rotated.height)
                    rotated.recycle()
                }
                assertEquals(1, app.filesDir.resolve("local").listFiles()!!.count { it.isDirectory })
                assertTrue(app.filesDir.resolve("downloads").listFiles().orEmpty().isEmpty())
            }
        }
    }

    @Test fun imageWorkersRespectUserLimitAndNeverSkipPages() = runBlocking {
        for ((configured, expected) in listOf(0 to 1, 5 to 5, 20 to 16)) {
            val active = AtomicInteger()
            val max = AtomicInteger()
            val pages = mutableListOf<Int>()
            parallelPages(35, configured) {
                max.updateAndGet { old -> maxOf(old, active.get() + 1) }
                active.incrementAndGet()
                yield()
                pages.add(it)
                active.decrementAndGet()
            }
            assertEquals(expected, max.get())
            assertEquals((0 until 35).toList(), pages.sorted())
        }
    }

    @Test @Config(sdk = [34]) fun enqueueWhileOldUidtIsRetiringSchedulesASuccessor() = runBlocking {
        val queue = queue()
        queue.enqueueImages("s", "one", "first")
        val retiring = scheduler.allPendingJobs.single().id
        val enqueue = CompletableDeferred<Job>()
        queue.drain({
            enqueue.complete(launch(start = CoroutineStart.UNDISPATCHED) {
                queue.enqueueImages("s", "two", "second")
            })
        }) { _, _, _, _ -> throw IOException("failed first") }
        enqueue.await().join()
        // jobFinished was dispatched, but the scheduler still exposed the old job during enqueue.
        scheduler.cancel(retiring)
        val row = dao.byStatus("QUEUED").single()
        assertEquals("two", row.comicId)
        assertTrue(scheduler.getPendingJob(requireNotNull(row.jobId))?.isUserInitiated == true)
        var ran = false
        queue.drain({}) { task, _, _, _ ->
            ran = task.comicId == "two"
            throw IOException("failed second")
        }
        assertTrue(ran)
    }

    @Test fun copyFailureRollsBackUnpublishedBookWithoutDroppingResumablePages() = runBlocking {
        val queue = queue()
        queue.enqueueImages("s", "one", "first")
        lateinit var dir: File
        queue.drain({}) { _, _, work, _ ->
            dir = work
            work.resolve("pages-0").mkdir()
            work.resolve("pages-0/0").writeBytes(png)
            work.resolve("book/images").mkdirs()
            work.resolve("book/images/1.png").writeBytes(png.copyOf(4))
            throw IOException("copy failed")
        }
        assertEquals("ERROR", dao.observeAll().first().single().status)
        assertNull(db.localComicDao().find("one", "s"))
        assertFalse(dir.resolve("book").exists())
        assertArrayEquals(png, dir.resolve("pages-0/0").readBytes())
    }

    @Test fun recoveryDiscardsStagingDebrisEvenForPausedAndFailedTasks() = runBlocking {
        val queue = queue()
        queue.enqueueArchive("s", "a", "a", "https://example.org/a.zip")
        queue.enqueueImages("s", "i", "i")
        val (a, i) = queue.tasks.first()
        queue.pause(a.taskId)
        dao.updateStatus(i.taskId, "ERROR")
        fun work(id: String) = app.filesDir.resolve("downloads/" + java.util.UUID.nameUUIDFromBytes(id.toByteArray()))
            .apply { mkdirs() }
        val archive = work(a.taskId)
        val images = work(i.taskId)
        val keep = listOf(archive.resolve("archive.part"), archive.resolve("archive.offsets"),
            images.resolve("images.json"), images.resolve("pages-0/1"), images.resolve("cover"))
        val debris = listOf(archive.resolve("archive-10782469.tmp"), archive.resolve("archive.offsets.tmp"),
            archive.resolve("book/verify.tmp"), images.resolve("book/images/1.png"), images.resolve("images.tmp"),
            images.resolve("pages-0/2.part"), images.resolve("cover.part"))
        (keep + debris).forEach { it.parentFile!!.mkdirs(); it.writeText("bytes") }
        val outside = app.cacheDir.resolve("keep").apply { writeText("outside") }
        java.nio.file.Files.createSymbolicLink(archive.resolve("book/link").toPath(), outside.toPath())
        queue().restore()
        assertTrue(debris.filter { it.exists() }.toString(), debris.none { it.exists() })
        assertTrue(keep.all { it.readText() == "bytes" })
        assertEquals("outside", outside.readText())
        assertEquals(listOf("PAUSED", "ERROR"), queue.tasks.first().map { it.status })
    }
}

internal suspend fun withTransfer(
    app: Application, db: ReVeneraDatabase, block: suspend (DownloadTransfer, ComicSourceManager) -> Unit,
) {
    val cookies = RoomCookieJar(db.cookieDao())
    val clients = object : OkHttpClientProvider {
        private val client = OkHttpClient.Builder().cookieJar(cookies).build()
        override suspend fun currentClient() = client
    }
    val http = ReVeneraHttpClient(clients, MemoryResponseCache(), CloudflareChallengeCoordinator())
    val canvas = BitmapImageCanvasBridge()
    val dispatcher = JsMessageDispatcher(app, http, cookies, imageBridge = canvas)
    val runtime = QuickJsRuntime(app, dispatcher)
    val pool = QuickJsWorkerPool(app, dispatcher)
    val sources = ComicSourceManager(app, ComicSourceParser(app, runtime), runtime)
    val cache = DiskCache.Builder().directory(app.cacheDir.resolve("images").toOkioPath())
        .maxSizeBytes(1024 * 1024).build()
    val settings = LibraryTestEnvironment(app)
    try {
        val downloader = ImageDownloader(http, sources, pool, canvas) { cache }
        val transfer = DownloadTransfer(
            app, sources, downloader, settings.settings, ArchiveTransfer(clients), db.downloadTaskDao(),
        ) { cache }
        block(transfer, sources)
    } finally {
        pool.close()
        runtime.close()
        dispatcher.close()
        cache.shutdown()
        settings.close()
    }
}
