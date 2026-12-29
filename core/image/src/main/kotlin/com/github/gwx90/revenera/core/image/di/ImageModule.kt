package com.github.gwx90.revenera.core.image.di

import android.app.ActivityManager
import android.content.Context
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.disk.DiskCache
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.fetch.SourceFetchResult
import coil3.imageDecoderEnabled
import coil3.key.Keyer
import coil3.memory.MemoryCache
import coil3.request.allowHardware
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.image.BitmapImageCanvasBridge
import com.github.gwx90.revenera.core.image.ComicImage
import com.github.gwx90.revenera.core.image.ImageDownloader
import com.github.gwx90.revenera.core.image.ReaderImageHandle
import com.github.gwx90.revenera.core.jsengine.JsImageCanvasBridge
import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toOkioPath

private const val MIB = 1024L * 1024L

fun readerMemoryCacheBytes(availableBytes: Long, heapBytes: Long = Runtime.getRuntime().maxMemory()): Long =
    minOf(availableBytes / 8, heapBytes / 3).coerceIn(100 * MIB, 500 * MIB)

@Module
@InstallIn(SingletonComponent::class)
object ImageModule {
    @Provides
    fun imageBridge(canvas: BitmapImageCanvasBridge): JsImageCanvasBridge = canvas

    @Provides
    @Singleton
    fun diskCache(@ApplicationContext context: Context, settings: AppSettingsStore): DiskCache {
        val limit = runBlocking(Dispatchers.IO) { settings.current().cacheSize }
        return DiskCache.Builder()
            .directory(context.cacheDir.resolve("image_cache").toOkioPath())
            .maxSizeBytes(limit.coerceAtLeast(1) * MIB)
            .build()
    }

    @Provides
    @Singleton
    fun imageLoader(
        @ApplicationContext context: Context,
        downloader: ImageDownloader,
        disk: Lazy<DiskCache>,
    ): ImageLoader = ImageLoader.Builder(context)
        .allowHardware(true)
        .imageDecoderEnabled(true)
        .diskCache { disk.get() }
        .memoryCache {
            val info = ActivityManager.MemoryInfo()
            context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
            MemoryCache.Builder().maxSizeBytes(readerMemoryCacheBytes(info.availMem)).build()
        }
        .components {
            add(Keyer<ComicImage> { image, _ -> downloader.memoryKey(image) })
            add(Fetcher.Factory<ComicImage> { model, _, _ ->
                Fetcher {
                    when (val handle = downloader.load(model)) {
                        is ReaderImageHandle.DiskFile -> SourceFetchResult(
                            ImageSource(handle.file.toOkioPath(), disk.get().fileSystem, model.cacheKey, handle),
                            handle.mimeType,
                            DataSource.DISK,
                        )
                        is ReaderImageHandle.DecodedBitmap ->
                            ImageFetchResult(handle.bitmap.asImage(), false, DataSource.MEMORY)
                    }
                }
            })
        }
        .build()
}
