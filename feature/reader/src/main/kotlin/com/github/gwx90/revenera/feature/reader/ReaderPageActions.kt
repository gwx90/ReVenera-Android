package com.github.gwx90.revenera.feature.reader

import android.content.Context
import android.view.accessibility.AccessibilityManager
import com.github.gwx90.revenera.core.common.io.DetectedFormat
import com.github.gwx90.revenera.core.common.io.FileMagicDetector
import com.github.gwx90.revenera.core.database.dao.ImageFavoriteDao
import com.github.gwx90.revenera.core.database.dao.LocalComicDao
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.image.ComicImage
import com.github.gwx90.revenera.core.image.ImageDownloader
import com.github.gwx90.revenera.core.image.ReaderImageHandle
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.model.ImageFavoriteComic
import com.github.gwx90.revenera.core.model.ImageFavoriteItem
import com.github.gwx90.revenera.core.model.SourceKeys
import com.github.gwx90.revenera.core.storage.ShelfFiles
import com.github.gwx90.revenera.core.storage.publish
import com.github.gwx90.revenera.core.storage.transfer
import com.github.gwx90.revenera.feature.favorites.ui.ImageFavoriteStore
import com.github.gwx90.revenera.feature.favorites.ui.key
import com.github.gwx90.revenera.feature.library.download.writeOfflinePage
import com.github.gwx90.revenera.feature.library.ui.RemovalController
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class ReaderPageActions @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val favorites: ImageFavoriteStore,
    private val dao: ImageFavoriteDao,
    private val local: LocalComicDao,
    private val sources: Lazy<ComicSourceManager>,
    private val downloader: Lazy<ImageDownloader>,
) {
    val removal: RemovalController = favorites.removal
    private val toggles = Mutex()

    suspend fun toggle(comic: ImageFavoriteComic, item: ImageFavoriteItem, firstPageKey: String?): Boolean =
        toggles.withLock {
            require(comic.comicId == item.comicId && comic.sourceKey == item.sourceKey)
            // Removal compares the full stored snapshot, including the old signed URL.
            val saved = dao.observeItems(item.comicId, item.sourceKey).first().firstOrNull {
                it.page == item.page && it.eid == item.eid && (item.eid.isNotBlank() || it.ep == item.ep)
            }
            if (saved == null || item.key in removal.hidden.value) {
                favorites.add(comic, item, firstPageKey)
                true
            } else {
                val accessible = context.getSystemService(AccessibilityManager::class.java)?.isEnabled == true
                favorites.stageRemoval(listOf(saved.toModel()), if (accessible) 30_000L else 15_000L)
                false
            }
        }

    suspend fun export(
        title: String,
        item: ImageFavoriteItem,
        share: (suspend (String, suspend (OutputStream) -> Unit) -> Unit)? = null,
    ): Unit = withContext(Dispatchers.IO) {
        require(item.ep > 0 && item.page > 0)
        val safe = title.take(48).replace(Regex("""[\p{Cntrl}\\/:*?"<>|]"""), "_").trim(' ', '.').ifBlank { "Comic" }
        val checkActive = { ensureActive() }

        suspend fun output(format: DetectedFormat, write: (OutputStream) -> Unit) {
            ensureActive()
            val name = "${safe}_EP${item.ep}_P${item.page}.${format.extension}"
            if (share == null) {
                publish(context.contentResolver, name, format.mimeType, true, checkActive, write)
            } else {
                share(format.mimeType) { out ->
                    withContext(Dispatchers.IO) {
                        ensureActive()
                        write(out)
                        ensureActive()
                    }
                }
            }
        }

        suspend fun copy(input: InputStream) = input.buffered().use { stream ->
            stream.mark(64)
            val format = FileMagicDetector.detect(stream.readNBytes(64))
            require(format.isImage) { "无法识别图片格式" }
            stream.reset()
            output(format) { stream.transfer(it, 256L * 1024 * 1024, checkActive = checkActive) }
        }

        if (offline(item, ::copy)) return@withContext
        check(item.sourceKey != SourceKeys.LOCAL) { "本地页面不存在" }
        val eid = item.eid.ifBlank { null }
        val image = if (item.imageKey.isNotBlank()) {
            ComicImage(item.imageKey, item.sourceKey, item.comicId, eid)
        } else {
            val manager = sources.get()
            manager.initialize()
            val source = checkNotNull(manager.find(item.sourceKey)) { "漫画源不存在" }
            source.loadPages(item.comicId, eid).getOrNull(item.page - 1) ?: error("章节中没有该页")
        }
        downloader.get().load(image).use { handle ->
            when (handle) {
                is ReaderImageHandle.DiskFile -> copy(handle.file.inputStream())
                is ReaderImageHandle.DecodedBitmap -> output(DetectedFormat.WEBP) { writeOfflinePage(handle, it) }
            }
        }
    }

    private suspend fun offline(item: ImageFavoriteItem, copy: suspend (InputStream) -> Unit): Boolean {
        val row = local.find(item.comicId, item.sourceKey)?.toModel() ?: return false
        val position = item.positionIn(row.chapters) ?: return false
        if (position.eid != null && position.eid !in row.downloadedChapters) return false
        val directory = File(row.directory)
        if (!directory.exists()) return false
        ShelfFiles(context).use { shelf ->
            shelf.open(directory).use { book ->
                val ids = book.diskChapterIds(row.downloadedChapters)
                val ep = position.eid?.let { ids.indexOf(it) + 1 } ?: 1
                val count = book.chapters.getOrNull(ep - 1)?.let { it.end - it.start + 1 } ?: book.count
                if (item.page > count) return false
                copy(book.openPage(ep, item.page))
                return true
            }
        }
    }
}
