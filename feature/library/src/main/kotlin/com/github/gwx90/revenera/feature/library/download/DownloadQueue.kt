package com.github.gwx90.revenera.feature.library.download

import android.content.Context
import android.os.SystemClock
import androidx.room.withTransaction
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.database.entity.LocalComicEntity
import com.github.gwx90.revenera.core.database.mapper.toEntity
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.model.*
import com.github.gwx90.revenera.core.rustbridge.DownloadRow
import com.github.gwx90.revenera.core.rustbridge.downloadKeepFile
import com.github.gwx90.revenera.core.rustbridge.downloadOrder
import com.github.gwx90.revenera.core.rustbridge.downloadTransition
import com.github.gwx90.revenera.feature.library.ui.shelfMutations
import com.github.gwx90.revenera.feature.library.ui.purge
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Singleton
class DownloadQueue @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val db: ReVeneraDatabase,
    private val transfer: Lazy<DownloadTransfer>,
) {
    private val dao = db.downloadTaskDao()
    private val local = db.localComicDao()
    private val workRoot = context.filesDir.resolve("downloads")
    private val shelf = context.filesDir.resolve("local")
    private val commands = Mutex()
    private val runner = Mutex()
    private var active: Pair<String, Job>? = null
    private enum class Runner { IDLE, DRAINING, RETIRING }
    private var runnerState = Runner.IDLE
    private var scheduledId: Int? = null
    private val speed = MutableStateFlow(0L)
    val bytesPerSecond = speed.asStateFlow()
    val tasks = dao.observeProgress()

    suspend fun enqueueImages(
        sourceKey: String, comicId: String, title: String, cover: String? = null, chapters: List<String> = emptyList(),
    ) = enqueue(listOf(DownloadTask(UUID.randomUUID().toString(), comicId, title, sourceKey = sourceKey,
        cover = cover, requestedChapters = chapters.takeIf { it.isNotEmpty() })))

    suspend fun enqueueArchive(sourceKey: String, comicId: String, title: String, url: String, cover: String? = null) {
        require(url.startsWith("https://") || url.startsWith("http://")) { "无效的归档地址" }
        enqueue(listOf(DownloadTask(UUID.randomUUID().toString(), comicId, title, DownloadTaskType.ARCHIVE,
            sourceKey, cover, archiveUrl = url)))
    }

    suspend fun enqueueFavorites(books: List<FavoriteComic>) = enqueue(books.filterNot { it.isLocal }.map {
        DownloadTask(UUID.randomUUID().toString(), it.comicId, it.name, sourceKey = it.sourceKey, cover = it.coverPath)
    })

    private suspend fun enqueue(batch: List<DownloadTask>) = commands.withLock {
        db.withTransaction {
            var order = dao.maxQueueOrder()
            if (order > Int.MAX_VALUE - batch.size) {
                order = compact(checkNotNull(queueOrder(null)).ordered)
            }
            for (task in batch) {
                require(task.sourceKey.isNotBlank() && task.sourceKey != SourceKeys.LOCAL && task.comicId.isNotBlank())
                if (dao.contains(task.sourceKey, task.comicId)) continue
                dao.upsert(task.copy(queueOrder = ++order, targetDirectory = target(key(task.taskId)).path).toEntity())
            }
        }
        requestRun()
    }

    // Only the small scheduling projection crosses the binding. Chapter
    // URLs, large source snapshots and credentials stay in platform storage.
    private suspend fun queueOrder(promote: String?) =
        downloadOrder(dao.slots().map { DownloadRow(it.taskId, it.status) }, promote)

    private suspend fun compact(ids: List<String>): Int {
        ids.forEachIndexed { index, id -> dao.rank(id, index + 1) }
        return ids.size
    }

    suspend fun prioritize(id: String) = commands.withLock {
        db.withTransaction {
            queueOrder(id)?.let { compact(it.ordered) }
            Unit
        }
    }

    private suspend fun recover() = dao.recover(checkNotNull(downloadTransition("RUNNING", "recover")))

    suspend fun pause(id: String) = commands.withLock {
        val current = dao.find(id)?.status ?: return@withLock
        dao.updateStatus(id, downloadTransition(current, "pause") ?: return@withLock)
        active?.takeIf { it.first == id }?.second?.cancel()
    }

    suspend fun resume(id: String) = commands.withLock {
        val current = dao.find(id) ?: return@withLock
        val next = downloadTransition(current.status, "resume") ?: return@withLock
        if (current.status == "ERROR" && current.taskType == DownloadTaskType.IMAGES.key) {
            // An explicit retry must resolve expired image links again. Keep
            // downloaded pages until the new plan can be compared with them.
            val dir = workRoot.resolve(key(id))
            withContext(Dispatchers.IO) {
                check(!Files.isSymbolicLink(workRoot.toPath()) && !Files.isSymbolicLink(dir.toPath()))
                Files.deleteIfExists(dir.resolve("images.json").toPath())
            }
            dao.upsert(current.copy(status = next, errorMessage = null, imagesMapJson = null, totalCount = 0))
        } else {
            dao.updateStatus(id, next)
        }
        requestRun()
    }

    suspend fun cancel(id: String) {
        val job = commands.withLock {
            val current = dao.find(id)?.status ?: return
            if (downloadTransition(current, "cancelDownload") == null || dao.delete(id) == 0) return
            active?.takeIf { it.first == id }?.second?.also { it.cancel() }
        }
        withContext(NonCancellable + Dispatchers.IO) {
            job?.join()
            cleanup(workRoot.resolve(key(id)))
        }
    }

    private suspend fun requestRun() {
        if (dao.countByStatus("QUEUED") == 0) return
        try {
            if (runnerState != Runner.DRAINING) {
                scheduledId = scheduleDownloads(context, scheduledId, runnerState == Runner.RETIRING)
                runnerState = Runner.IDLE
            }
        } catch (e: RuntimeException) {
            if (e is CancellationException) throw e
            dao.scheduleFailed(checkNotNull(downloadTransition("QUEUED", "scheduleFailed")), "请在前台重试下载")
            throw e
        }
        dao.scheduled(scheduledId, System.currentTimeMillis())
    }

    // Never interpret a database URL, source key, or remote chapter ID as a filesystem path.
    private fun key(id: String) = UUID.nameUUIDFromBytes(id.toByteArray()).toString()
    private fun target(key: String) = shelf.resolve("dl-$key")

    /** First visible activity after process death. ERROR and PAUSED are never promoted. */
    internal suspend fun restore() = withContext(Dispatchers.IO) {
        commands.withLock {
            if (runnerState == Runner.DRAINING) return@withLock
            reconcile()
            requestRun()
        }
    }

    // A stopped job can be delivered again before the first activity resumes.
    private suspend fun reconcile() {
        val pending = dao.ids().mapTo(hashSetOf(), ::key)
        check(!Files.isSymbolicLink(workRoot.toPath()))
        for (work in workRoot.listFiles().orEmpty()) {
            if (runCatching { UUID.fromString(work.name).toString() }.getOrNull() != work.name) continue
            if (work.name !in pending) cleanup(work)
            else shelfMutations.withLock {
                discardStaging(work)
                // Death after move, before the Room commit. Keep only resumable checkpoints.
                val dir = target(work.name)
                if (dir.exists() && !local.references(dir.path) && !Files.isSymbolicLink(shelf.toPath())) dir.purge()
            }
        }
        recover()
    }

    // Only renamed pages, the image plan and archive checkpoints survive a stopped transfer.
    private fun discardStaging(work: File) {
        if (!Files.isDirectory(work.toPath(), NOFOLLOW_LINKS)) return
        val complete = Files.isRegularFile(work.resolve("archive.zip").toPath(), NOFOLLOW_LINKS) &&
            Files.isRegularFile(work.resolve("archive.complete").toPath(), NOFOLLOW_LINKS)
        for (file in checkNotNull(work.listFiles())) {
            when {
                Files.isSymbolicLink(file.toPath()) -> file.purge()
                file.isFile && downloadKeepFile(file.name, complete) -> continue
                file.isDirectory && downloadKeepFile("${file.name}/", complete) -> {
                    for (page in checkNotNull(file.listFiles())) {
                        if (!Files.isRegularFile(page.toPath(), NOFOLLOW_LINKS) ||
                            !downloadKeepFile("${file.name}/${page.name}", complete)
                        ) page.purge()
                    }
                }
                else -> file.purge()
            }
        }
    }

    private suspend fun cleanup(work: File) = shelfMutations.withLock {
        if (!work.isDirectory || Files.isSymbolicLink(work.toPath()) ||
            Files.isSymbolicLink(workRoot.toPath()) || Files.isSymbolicLink(shelf.toPath())) return@withLock
        val previous = work.resolve("previous").takeIf {
            it.isFile && !Files.isSymbolicLink(it.toPath()) && it.length() == 36L &&
                local.references(target(work.name).path)
        }?.readText()
        // The work directory doubles as a journal across rename / Room commit / process death.
        val candidates = listOfNotNull(work.name, previous).filter {
            runCatching { UUID.fromString(it).toString() }.getOrNull() == it
        }
        for (id in candidates) {
            val dir = target(id)
            if (dir.isDirectory && !local.references(dir.path) && !Files.isSymbolicLink(dir.toPath())) {
                dir.purge()
            }
        }
        work.purge()
    }

    /** The OS may redeliver a job while its previous coroutine is still unwinding. */
    internal suspend fun drain(
        finish: () -> Unit,
        jobId: Int? = null,
        prepare: suspend (DownloadTask, LocalComicEntity?, File, suspend (Progress) -> Unit) -> LocalComicEntity =
            { task, old, work, report -> transfer.get().prepare(task, old, work, report) },
    ) = withContext(Dispatchers.IO) {
        runner.withLock {
            commands.withLock {
                reconcile()
                if (jobId != null) scheduledId = jobId
                runnerState = Runner.DRAINING
            }
            try {
                supervisorScope {
                    while (isActive) {
                        val next = commands.withLock {
                            val id = checkNotNull(queueOrder(null)).queuedJobs.firstOrNull()
                            val row = id?.let { dao.find(it) }
                            if (row == null) {
                                runnerState = Runner.RETIRING
                                withContext(Dispatchers.Main.immediate) { finish() }
                                requestRun()
                                return@supervisorScope
                            }
                            val status = checkNotNull(downloadTransition(row.status, "start"))
                            dao.updateStatus(row.taskId, status)
                            val task = row.copy(status = status).toModel()
                            val job = async(start = CoroutineStart.LAZY) {
                                val work = workRoot.resolve(key(task.taskId)).apply { mkdirs() }
                                check(!Files.isSymbolicLink(workRoot.toPath()) && !Files.isSymbolicLink(work.toPath()))
                                val old = local.find(task.comicId, task.sourceKey)
                                var last = SystemClock.elapsedRealtime()
                                var bytes = task.downloadedBytes
                                try {
                                    val result = prepare(task, old, work) { state ->
                                        val now = SystemClock.elapsedRealtime()
                                        if (now - last >= 500 || state.bytes < bytes) {
                                            speed.value = (state.bytes - bytes).coerceAtLeast(0) * 1000 / maxOf(1, now - last)
                                            last = now
                                            bytes = state.bytes
                                        }
                                        dao.checkpoint(task.taskId, state.bytes, state.total, state.done, state.chapter, state.page)
                                    }
                                    publish(task, old, work, result)
                                } finally {
                                    // A failed copy may have left a truncated file. Keep only the checkpoints.
                                    work.resolve("book").purge()
                                }
                            }
                            active = task.taskId to job
                            job
                        }
                        try {
                            next.await()
                        } catch (e: Exception) {
                            currentCoroutineContext().ensureActive()
                            commands.withLock {
                                val id = checkNotNull(active).first
                                dao.find(id)?.status?.let { downloadTransition(it, "fail") }?.let { failed ->
                                    dao.updateStatus(id, failed, e.message?.take(256) ?: "下载失败")
                                }
                            }
                        } finally {
                            speed.value = 0
                        }
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    commands.withLock {
                        active = null
                        if (runnerState == Runner.DRAINING) runnerState = Runner.IDLE
                        recover()
                    }
                }
            }
        }
    }

    private suspend fun publish(task: DownloadTask, old: LocalComicEntity?, work: File, row: LocalComicEntity) {
        commands.withLock {
            currentCoroutineContext().ensureActive()
            val current = dao.find(task.taskId)?.status ?: return
            if (downloadTransition(current, "publish") == null) return
            withContext(NonCancellable) {
                shelfMutations.withLock {
                    val dest = target(work.name)
                    check(!Files.isSymbolicLink(shelf.toPath()))
                    shelf.mkdirs()
                    shelf.resolve(".nomedia").createNewFile()
                    if (old != null) {
                        val original = File(old.directory)
                        require(original.parentFile == shelf && original.name.startsWith("dl-")) { "不能替换外部漫画" }
                        work.resolve("previous").writeText(original.name.removePrefix("dl-"))
                    }
                    if (dest.exists()) {
                        check(!local.references(dest.path))
                        dest.purge()
                    }
                    Files.move(work.resolve("book").toPath(), dest.toPath(), ATOMIC_MOVE)
                    try {
                        db.withTransaction {
                            check(local.find(task.comicId, task.sourceKey) == old) { "下载期间书架已变化" }
                            local.upsert(row.copy(directory = dest.path))
                            check(dao.delete(task.taskId) == 1)
                        }
                    } catch (failure: Exception) {
                        if (!local.references(dest.path)) dest.purge()
                        throw failure
                    }
                }
                cleanup(work)
            }
        }
    }
}
