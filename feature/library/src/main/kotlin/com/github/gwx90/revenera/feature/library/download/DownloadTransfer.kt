package com.github.gwx90.revenera.feature.library.download

import android.content.Context
import android.graphics.Bitmap
import coil3.disk.DiskCache
import com.github.gwx90.revenera.core.common.io.FileMagicDetector
import com.github.gwx90.revenera.core.database.dao.DownloadTaskDao
import com.github.gwx90.revenera.core.database.entity.LocalComicEntity
import com.github.gwx90.revenera.core.database.mapper.toEntity
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.image.ComicImage
import com.github.gwx90.revenera.core.image.ImageDownloader
import com.github.gwx90.revenera.core.image.ReaderImageHandle
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.model.DownloadTask
import com.github.gwx90.revenera.core.model.LocalComic
import com.github.gwx90.revenera.core.model.ComicChapters
import com.github.gwx90.revenera.core.rustbridge.downloadCheckpoint
import com.github.gwx90.revenera.core.rustbridge.downloadComplete
import com.github.gwx90.revenera.core.storage.ShelfFiles
import com.github.gwx90.revenera.core.storage.prepareDownloadedBook
import com.github.gwx90.revenera.core.storage.transfer
import com.github.gwx90.revenera.core.storage.verifyPageImage
import com.github.gwx90.revenera.feature.details.data.call
import com.github.gwx90.revenera.feature.details.data.loadDetails
import com.github.gwx90.revenera.feature.library.ui.purge
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.*

internal data class Progress(
    val bytes: Long, val total: Long? = null, val done: Int = 0, val chapter: Int = 0, val page: Int = 0,
)

internal suspend fun parallelPages(count: Int, threads: Int, save: suspend (Int) -> Unit) = coroutineScope {
    val next = AtomicInteger()
    List(minOf(count, threads.coerceIn(1, 16))) {
        async {
            while (true) {
                ensureActive()
                val i = next.getAndIncrement()
                if (i >= count) break
                save(i)
            }
        }
    }.awaitAll()
    Unit
}

// A checkpoint must be bound to the ordered list before replacing the saved
// URLs. Only a legacy download with its original snapshot can lack a marker.
internal fun preparePageCheckpoint(dir: File, pages: List<String>, legacySnapshot: Boolean = false) {
    check(!Files.isSymbolicLink(dir.toPath()))
    val marker = dir.resolve("plan")
    val saved = if (Files.isRegularFile(marker.toPath(), NOFOLLOW_LINKS) && marker.length() == 43L) {
        marker.readText()
    } else null
    val plan = checkNotNull(downloadCheckpoint(pages, saved)) { "无效的章节图片列表" }
    if (plan.reuse) return
    if (!legacySnapshot || Files.exists(marker.toPath(), NOFOLLOW_LINKS)) dir.purge()
    check(dir.isDirectory || dir.mkdirs())
    val tmp = dir.resolve("plan.tmp")
    Files.deleteIfExists(tmp.toPath())
    tmp.outputStream().use { it.write(plan.signature.toByteArray()); it.fd.sync() }
    Files.move(tmp.toPath(), marker.toPath(), ATOMIC_MOVE)
}

// A long series can exceed a CursorWindow. Keep large URL snapshots with their resumable pages.
@OptIn(ExperimentalSerializationApi::class)
internal suspend fun DownloadTaskDao.saveImagePlan(task: DownloadTask, work: File) {
    val urls = task.images
    val large = urls.values.sumOf { pages -> pages.sumOf { it.length.toLong() + 3 } } > 256 * 1024
    if (large) {
        val tmp = work.resolve("images.tmp")
        tmp.outputStream().use { Json.encodeToStream(urls, it); it.fd.sync() }
        Files.move(tmp.toPath(), work.resolve("images.json").toPath(), ATOMIC_MOVE)
    }
    val row = (if (large) task.copy(images = emptyMap()) else task).toEntity()
    plan(task.taskId, row.comicDetailsJson, row.imagesMapJson, urls.values.sumOf { it.size })
}

@OptIn(ExperimentalSerializationApi::class)
internal fun DownloadTask.imagePlan(work: File): Map<String, List<String>> {
    val file = work.resolve("images.json")
    return if (images.isEmpty() && file.isFile) file.inputStream().use { Json.decodeFromStream(it) } else images
}

/** Explicit save/download only. The pre-transform disk cache may contain a scrambled image. */
fun writeOfflinePage(handle: ReaderImageHandle, out: OutputStream) {
    when (handle) {
        is ReaderImageHandle.DiskFile -> handle.file.inputStream().use { it.transfer(out, Long.MAX_VALUE) }
        is ReaderImageHandle.DecodedBitmap -> check(
            handle.bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 100, out)
        ) { "无法保存处理后的图片" }
    }
}

class DownloadTransfer @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val sources: ComicSourceManager,
    private val images: ImageDownloader,
    private val settings: AppSettingsStore,
    private val archives: ArchiveTransfer,
    private val tasks: DownloadTaskDao,
    private val disk: dagger.Lazy<DiskCache>,
) {
    internal suspend fun prepare(
        task: DownloadTask, previous: LocalComicEntity?, work: File, progress: suspend (Progress) -> Unit,
    ): LocalComicEntity {
        val stage = work.resolve("book")
        stage.purge()
        check(stage.mkdirs())
        val archive = if (task.isArchive) {
            check(previous == null) { "书架已存在此漫画，请确认后再替换" }
            archives.fetch(requireNotNull(task.archiveUrl), work) { bytes, total ->
                progress(Progress(bytes, total))
            }
        } else null
        val (chapters, ids) = if (archive == null) {
            downloadImages(task, previous, work, stage.resolve("images"), progress)
        } else null to emptyList<String>()
        val book = try {
            runInterruptible { prepareDownloadedBook(stage, task.title, ids, archive) }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            // Do not retry a corrupt completed archive from the same receipt forever.
            if (archive != null) work.resolve("archive.complete").delete()
            throw e
        }
        // An archive only knows its own flat, numbered index.
        val index = chapters ?: book.chapters.takeIf { it.isNotEmpty() }?.let { ranges ->
            ComicChapters.Flat(ranges.indices.associateTo(linkedMapOf()) { (it + 1).toString() to ranges[it].title })
        }
        return LocalComic(
            task.comicId, book.title, stage.path, book.cover, previous?.createdAt ?: book.created,
            task.sourceKey, book.author, book.tags,
            index, book.chapterIds.orEmpty().toSet(),
        ).toEntity()
    }

    private suspend fun downloadImages(
        task: DownloadTask, previous: LocalComicEntity?, work: File, output: File,
        progress: suspend (Progress) -> Unit,
    ): Pair<ComicChapters?, List<String>> {
        sources.initialize()
        val source = checkNotNull(sources.find(task.sourceKey)) { "漫画源未安装" }
        val details = task.comicDetails ?: source.loadDetails(task.comicId)
        val chapters = details.chapters?.takeUnless { it.isEmpty }
        val all = chapters?.chapterIds ?: listOf("")
        val ordinals = all.withIndex().associate { it.value to it.index }
        val requested = task.requestedChapters?.takeIf { it.isNotEmpty() }?.toSet() ?: ordinals.keys
        val kept = previous?.toModel()?.downloadedChapters.orEmpty()
        require(ordinals.size == all.size && ordinals.keys.containsAll(requested)) { "章节已变化或编号重复" }
        require(previous == null || kept.isNotEmpty() && ordinals.keys.containsAll(kept)) { "已有章节无法自动合并" }
        val cached = task.imagePlan(work)
        val urls = linkedMapOf<String, List<String>>()
        for (id in all) {
            if (id !in requested) continue
            val pages = cached[id] ?: source.call("comic.loadEp", listOf(task.comicId, id.takeIf { chapters != null })) {
                val values = (it as? Map<*, *>)?.get("images") as? List<*> ?: error("未返回图片列表")
                values.map { url -> require(url is String && url.isNotBlank()) { "无效图片地址" }; url }
            }
            require(pages.isNotEmpty()) { "章节暂无图片" }
            val cache = work.resolve("pages-${ordinals.getValue(id)}")
            runInterruptible { preparePageCheckpoint(cache, pages, legacySnapshot = cached[id] == pages) }
            urls[id] = pages
        }
        if (task.comicDetails == null || task.totalCount == 0 || cached != urls) {
            tasks.saveImagePlan(task.copy(comicDetails = details, images = urls), work)
        }
        val threads = settings.current().downloadThreads
        check(output.mkdir())
        val cover = details.cover.ifBlank { task.cover.orEmpty() }
        if (cover.isNotBlank()) {
            save(ComicImage(cover, task.sourceKey, thumbnail = true), work.resolve("cover"), output, "cover")
        }
        val ids = all.filter { it in requested || it in kept }
        val ranges = mutableListOf<JsonObject>()
        var start = 1
        var done = 0
        var bytes = 0L
        val counter = Mutex()
        val prior = if (kept.any { it !in requested }) {
            ShelfFiles(context).open(File(requireNotNull(previous).directory))
        } else null
        prior.use { book ->
            val diskIndices = book?.diskChapterIds(kept)?.withIndex()?.associate { it.value to it.index }.orEmpty()
            for ((ordinal, id) in ids.withIndex()) {
                currentCoroutineContext().ensureActive()
                val folder = if (chapters == null) output else output.resolve((ordinal + 1).toString()).also { check(it.mkdir()) }
                val pages = urls[id]
                val count: Int
                if (pages == null) {
                    val chapter = requireNotNull(book).chapters[diskIndices.getValue(id)]
                    count = chapter.end - chapter.start + 1
                    for (i in 1..count) {
                        runInterruptible {
                            book.openPage(chapter.start + i - 1).use { input ->
                                val stream = input.buffered()
                                stream.mark(64)
                                val format = FileMagicDetector.detect(stream.readNBytes(64))
                                stream.reset()
                                folder.resolve("$i.${format.extension}").outputStream().use { stream.copyTo(it) }
                            }
                        }
                    }
                } else {
                    count = pages.size
                    val cache = work.resolve("pages-${ordinals.getValue(id)}")
                    parallelPages(count, threads) { i ->
                        val image = ComicImage(pages[i], task.sourceKey, task.comicId, id.takeIf { chapters != null })
                        val size = save(image, cache.resolve("$i"), folder, (i + 1).toString())
                        counter.withLock {
                            bytes += size
                            progress(Progress(bytes, done = ++done, chapter = ordinal, page = i))
                        }
                    }
                }
                // A flat book has no chapter ranges to detect missing staged pages.
                val expected = count + if (chapters == null && cover.isNotBlank()) 1 else 0
                check(downloadComplete(folder.list()?.size?.toLong() ?: 0, expected.toLong())) { "暂存页数不完整" }
                if (chapters != null) ranges.add(buildJsonObject {
                    put("title", chapters.chapterName(id) ?: id)
                    put("start", start)
                    put("end", start + count - 1)
                })
                start += count
            }
        }
        currentCoroutineContext().ensureActive()
        check(downloadComplete(done.toLong(), urls.values.sumOf { it.size.toLong() })) { "下载页数不完整" }
        val meta = buildJsonObject {
            put("title", details.title)
            put("author", details.subtitle.orEmpty())
            put("tags", JsonArray(details.tags.flatMap { (key, values) -> values.map { JsonPrimitive("$key:$it") } }))
            put("chapters", JsonArray(ranges))
        }
        output.resolve("metadata.json").writeText(meta.toString())
        return chapters to if (chapters == null) emptyList() else ids
    }

    private suspend fun save(image: ComicImage, file: File, folder: File, name: String): Long {
        val resumed = if (file.exists()) {
            try {
                runInterruptible { verifyPageImage(file) }
            } catch (_: IOException) {
                currentCoroutineContext().ensureActive()
                Files.delete(file.toPath())
                disk.get().remove(image.cacheKey)
                null
            }
        } else null
        val extension = resumed ?: fetch(image, file)
        return runInterruptible {
            Files.copy(file.toPath(), folder.resolve("$name.$extension").toPath())
            file.length()
        }
    }

    private suspend fun fetch(image: ComicImage, file: File): String {
        val tmp = file.resolveSibling(file.name + ".part")
        try {
            images.load(image).use { handle ->
                runInterruptible {
                    tmp.outputStream().use { out ->
                        writeOfflinePage(handle, out)
                        out.fd.sync()
                    }
                }
            }
            // Release the snapshot before evicting a signature-only cache hit.
            val extension = try {
                runInterruptible { verifyPageImage(tmp) }
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                disk.get().remove(image.cacheKey)
                throw e
            }
            Files.move(tmp.toPath(), file.toPath(), ATOMIC_MOVE)
            return extension
        } finally {
            tmp.delete()
        }
    }
}
