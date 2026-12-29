package com.github.gwx90.revenera.core.database

import com.github.gwx90.revenera.core.database.mapper.toEntity
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.model.ComicDetails
import com.github.gwx90.revenera.core.model.DownloadTask
import com.github.gwx90.revenera.core.model.DownloadTaskStatus
import com.github.gwx90.revenera.core.model.DownloadTaskType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DownloadTaskDaoTest {

    private lateinit var db: ReVeneraDatabase

    @Before
    fun setUp() {
        db = TestDatabases.createInMemory()
    }

    @After
    fun tearDown() = db.close()

    private fun archiveTask(id: String, order: Int) = DownloadTask(
        taskId = id,
        comicId = "c-$id",
        title = "archive-$id",
        type = DownloadTaskType.ARCHIVE,
        sourceKey = "ehentai",
        queueOrder = order,
        status = DownloadTaskStatus.RUNNING,
        comicDetails = ComicDetails(
            id = "c-$id",
            sourceKey = "ehentai",
            title = "archive-$id",
            cover = "https://example.com/cover.jpg",
            subtitle = "sub",
            maxPage = 120,
        ),
        archiveUrl = "https://example.com/download/$id",
        currentChapterIndex = 2,
        currentImageIndex = 5,
        downloadedCount = 30,
        totalCount = 120,
    )

    private fun imageTask(id: String, order: Int, status: DownloadTaskStatus) = DownloadTask(
        taskId = id,
        comicId = "c-$id",
        title = "images-$id",
        type = DownloadTaskType.IMAGES,
        queueOrder = order,
        status = status,
        requestedChapters = listOf("e1", "e2"),
        images = mapOf("e1" to listOf("u1", "u2"), "e2" to listOf("u3")),
    )

    @Test
    fun bothTaskTypesRestoreWithProgress() = runBlocking {
        val dao = db.downloadTaskDao()
        dao.upsert(archiveTask("a", 0).toEntity())
        dao.upsert(imageTask("b", 1, DownloadTaskStatus.PAUSED).toEntity())

        val archive = dao.find("a")!!.toModel()
        assertEquals(DownloadTaskType.ARCHIVE, archive.type)
        assertEquals(DownloadTaskStatus.RUNNING, archive.status)
        assertEquals("https://example.com/download/a", archive.archiveUrl)
        assertEquals(2, archive.currentChapterIndex)
        assertEquals(5, archive.currentImageIndex)
        assertEquals(120, archive.comicDetails!!.maxPage)
        assertEquals("archive-a", archive.comicDetails!!.title)

        val images = dao.find("b")!!.toModel()
        assertEquals(DownloadTaskType.IMAGES, images.type)
        assertEquals(listOf("e1", "e2"), images.requestedChapters)
        assertEquals(listOf("u1", "u2"), images.images["e1"])

        val restorable = withTimeout(10_000) { dao.observeRestorable().first() }
        assertEquals(listOf("a", "b"), restorable.map { it.taskId })
    }

    @Test
    fun statusAndProgressUpdatesAreRowLevel() = runBlocking {
        val dao = db.downloadTaskDao()
        dao.upsert(archiveTask("a", 0).toEntity())
        dao.updateProgress("a", chapterIndex = 4, imageIndex = 9, downloadedCount = 99, totalCount = 120)
        dao.updateStatus("a", DownloadTaskStatus.ERROR.key, "boom")

        val stored = dao.find("a")!!.toModel()
        assertEquals(4, stored.currentChapterIndex)
        assertEquals(9, stored.currentImageIndex)
        assertEquals(99, stored.downloadedCount)
        assertEquals(DownloadTaskStatus.ERROR, stored.status)
        assertEquals("boom", stored.errorMessage)

        // ERROR tasks are no longer restorable, PAUSED ones are.
        dao.updateStatus("a", DownloadTaskStatus.PAUSED.key)
        assertEquals(1, dao.countByStatus(DownloadTaskStatus.PAUSED.key))
        assertEquals(0, withTimeout(10_000) { dao.observeRestorable().first() }.count { it.status == "ERROR" })
    }

    @Test
    fun queueOrderAndDeletion() = runBlocking {
        val dao = db.downloadTaskDao()
        dao.upsert(imageTask("b", 5, DownloadTaskStatus.QUEUED).toEntity())
        dao.upsert(imageTask("a", 2, DownloadTaskStatus.QUEUED).toEntity())
        assertEquals(5, dao.maxQueueOrder())
        val all = withTimeout(10_000) { dao.observeAll().first() }
        assertEquals(listOf("a", "b"), all.map { it.taskId })
        assertEquals(1, dao.delete("a"))
        assertNull(dao.find("a"))
        assertTrue(dao.byStatus(DownloadTaskStatus.QUEUED.key).size == 1)
    }
}
