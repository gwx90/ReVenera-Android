package com.github.gwx90.revenera.feature.favorites.ui

import android.content.Context
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.ImageRequest
import com.github.gwx90.revenera.core.common.io.FileMagicDetector
import com.github.gwx90.revenera.core.database.dao.LocalComicDao
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.image.ComicImage
import com.github.gwx90.revenera.core.image.ImageDownloader
import com.github.gwx90.revenera.core.image.ReaderImageHandle
import com.github.gwx90.revenera.core.image.request
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.model.ImageFavoriteItem
import com.github.gwx90.revenera.core.model.SourceKeys
import com.github.gwx90.revenera.core.storage.ShelfFiles
import com.github.gwx90.revenera.core.storage.publish
import com.github.gwx90.revenera.core.storage.transfer
import com.github.gwx90.revenera.feature.details.data.call
import com.github.gwx90.revenera.feature.details.data.loadDetails
import com.github.gwx90.revenera.feature.library.download.writeOfflinePage
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.buffer
import okio.source

internal class ImageFavoriteMedia @Inject constructor(
    @ApplicationContext private val context: Context,
    private val local: LocalComicDao,
    private val sources: ComicSourceManager,
    private val downloader: ImageDownloader,
    val loader: ImageLoader,
) {
    private suspend fun remote(item: ImageFavoriteItem, refresh: Boolean): ComicImage {
        sources.initialize()
        if (!refresh && item.imageKey.isNotBlank()) {
            return ComicImage(item.imageKey, item.sourceKey, item.comicId, item.sourceEpisode)
        }
        val source = checkNotNull(sources.find(item.sourceKey))
        // Some older bookmarks have only a flat position. Sending null for a
        // later chapter can silently fetch the first volume instead.
        val episode = item.sourceEpisode ?: if (item.ep > 1) {
            val directory = source.loadDetails(item.comicId).chapters
            checkNotNull(item.positionIn(directory)?.eid) { "找不到收藏的章节" }
        } else null
        val key = source.call("comic.loadEp", listOf(item.comicId, episode)) { result ->
            val images = (result as? Map<*, *>)?.get("images") as? List<*>
            requireNotNull(images?.getOrNull(item.page - 1) as? String)
        }
        return ComicImage(key, item.sourceKey, item.comicId, episode)
    }

    /** Defer opening the archive until Coil actually fetches the page. */
    private suspend fun offline(item: ImageFavoriteItem): (() -> InputStream)? {
        val row = local.find(item.comicId, item.sourceKey)?.toModel()
        val position = row?.let { item.positionIn(it.chapters) }
        if (row == null || position == null ||
            (position.eid != null && position.eid !in row.downloadedChapters)) {
            check(item.sourceKey != SourceKeys.LOCAL) { "收藏的章节已删除" }
            return null
        }
        return {
            val book = ShelfFiles(context).open(File(row.directory))
            try {
                val ids = book.diskChapterIds(row.downloadedChapters)
                val episode = position.eid?.let { ids.indexOf(it) + 1 } ?: 1
                object : FilterInputStream(book.openPage(episode, item.page)) {
                    override fun close() {
                        try { super.close() } finally { book.close() }
                    }
                }
            } catch (failure: Throwable) {
                book.close()
                throw failure
            }
        }
    }

    suspend fun model(item: ImageFavoriteItem, refresh: Boolean): ImageRequest = withContext(Dispatchers.IO) {
        val open = offline(item) ?: return@withContext remote(item, refresh).request(context)
        ImageRequest.Builder(context).data(item).fetcherFactory(Fetcher.Factory<ImageFavoriteItem> { _, options, _ ->
            Fetcher {
                SourceFetchResult(ImageSource(open().source().buffer(), options.fileSystem), null, DataSource.DISK)
            }
        }).build()
    }

    suspend fun save(title: String, item: ImageFavoriteItem) = withContext(Dispatchers.IO) {
        fun copy(input: InputStream) {
            val stream = input.buffered()
            stream.mark(64)
            val format = FileMagicDetector.detect(stream.readNBytes(64))
            require(format.isImage)
            stream.reset()
            val name = imageFileName(title, item, format.extension)
            val checkActive = { ensureActive() }
            publish(context.contentResolver, name, format.mimeType, true, checkActive) { output ->
                stream.transfer(output, Long.MAX_VALUE, checkActive = checkActive)
            }
        }
        offline(item)?.let { return@withContext it().use(::copy) }
        val lease = try {
            downloader.load(remote(item, false))
        } catch (error: Exception) {
            if (error is CancellationException || item.imageKey.isBlank()) throw error
            downloader.load(remote(item, true))
        }
        lease.use {
            when (lease) {
                is ReaderImageHandle.DiskFile -> lease.file.inputStream().use(::copy)
                is ReaderImageHandle.DecodedBitmap -> {
                    val name = imageFileName(title, item, "webp")
                    publish(context.contentResolver, name, "image/webp", true, { ensureActive() }) { out ->
                        writeOfflinePage(lease, out)
                    }
                }
            }
        }
    }
}

internal fun imageFileName(title: String, item: ImageFavoriteItem, extension: String): String {
    val safe = title.take(48).replace(Regex("""[\p{Cntrl}\\/:*?"<>|]"""), "_").trim(' ', '.').ifBlank { "Comic" }
    return "${safe}_EP${item.ep}_P${item.page}.$extension"
}
