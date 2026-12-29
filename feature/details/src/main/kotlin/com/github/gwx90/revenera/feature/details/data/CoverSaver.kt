package com.github.gwx90.revenera.feature.details.data

import android.content.ContentResolver
import android.content.Context
import coil3.ImageLoader
import com.github.gwx90.revenera.core.common.io.FileMagicDetector
import com.github.gwx90.revenera.core.image.ComicImage
import com.github.gwx90.revenera.core.image.ImageDownloader
import com.github.gwx90.revenera.core.image.ReaderImageHandle
import com.github.gwx90.revenera.core.storage.publish
import com.github.gwx90.revenera.core.storage.transfer
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.InputStream
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class CoverSaver @Inject constructor(
    @ApplicationContext private val context: Context,
    private val downloader: ImageDownloader,
    private val loader: ImageLoader,
) {
    suspend fun save(image: ComicImage, title: String) = withContext(Dispatchers.IO) {
        fun copy(input: InputStream) = input.use {
            publishCover(context.contentResolver, title, it) { ensureActive() }
        }
        downloader.load(image).use { lease ->
            when (lease) {
                is ReaderImageHandle.DiskFile -> copy(lease.file.inputStream())
                is ReaderImageHandle.DecodedBitmap -> checkNotNull(loader.diskCache?.openSnapshot(image.cacheKey)) {
                    "原图已移出缓存"
                }.use { copy(it.data.toFile().inputStream()) }
            }
        }
    }
}

internal fun publishCover(resolver: ContentResolver, title: String, input: InputStream, checkActive: () -> Unit) {
    val stream = input.buffered()
    stream.mark(64)
    val format = FileMagicDetector.detect(stream.readNBytes(64))
    require(format.isImage) { "封面不是有效的图片" }
    stream.reset()
    publish(resolver, "${title.take(60)}.${format.extension}", format.mimeType, true, checkActive) { output ->
        stream.transfer(output, 256L * 1024 * 1024, checkActive = checkActive)
    }
}
