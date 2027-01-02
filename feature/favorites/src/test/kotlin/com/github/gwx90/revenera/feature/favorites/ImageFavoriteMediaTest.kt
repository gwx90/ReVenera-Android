package com.github.gwx90.revenera.feature.favorites.ui

import android.content.*
import android.content.pm.ProviderInfo
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Looper
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import com.github.gwx90.revenera.core.common.di.CommonAssetsModule
import com.github.gwx90.revenera.core.common.text.EhTagAssetLoader
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.database.entity.LocalComicEntity
import com.github.gwx90.revenera.core.image.BitmapImageCanvasBridge
import com.github.gwx90.revenera.core.image.ComicImage
import com.github.gwx90.revenera.core.image.ImageDownloader
import com.github.gwx90.revenera.core.jsengine.*
import com.github.gwx90.revenera.core.model.ImageFavoriteComic
import com.github.gwx90.revenera.core.model.ImageFavoriteItem
import com.github.gwx90.revenera.core.model.SourceKeys
import com.github.gwx90.revenera.core.network.*
import com.github.gwx90.revenera.core.storage.ShelfFiles
import com.github.gwx90.revenera.core.storage.retainChapters
import com.github.gwx90.revenera.feature.favorites.FavoritesTestEnvironment
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.time.Duration
import java.util.Base64
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ImageFavoriteMediaTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val db = DatabaseModule.provideDatabase(app)
    private val cookies = RoomCookieJar(db.cookieDao())
    private var client: OkHttpClient? = null
    private val http = ReVeneraHttpClient(object : OkHttpClientProvider {
        override suspend fun currentClient() = checkNotNull(client) { "Local only" }
    }, MemoryResponseCache(), CloudflareChallengeCoordinator())
    private val canvas = BitmapImageCanvasBridge()
    private val dispatcher = JsMessageDispatcher(app, http, cookies, imageBridge = canvas)
    private val runtime = QuickJsRuntime(app, dispatcher)
    private val pool = QuickJsWorkerPool(app, dispatcher)
    private val sources = ComicSourceManager(app, ComicSourceParser(app, runtime), runtime)
    private val loader = ImageLoader.Builder(app).build()
    private val media = ImageFavoriteMedia(app, db.localComicDao(), sources,
        ImageDownloader(http, sources, pool, canvas) { checkNotNull(loader.diskCache) }, loader)
    private val dir = app.filesDir.resolve("local/book")
    private val stage = dir.resolveSibling("retained")
    private val item = ImageFavoriteItem("book", SourceKeys.LOCAL, "2", 2, "Two", 1, "")
    private val events = mutableListOf<String>()
    private var onWrite = {}
    private var onClose = {}
    private val output = object : ByteArrayOutputStream() {
        override fun write(b: ByteArray, off: Int, len: Int) {
            super.write(b, off, len)
            onWrite()
        }
        override fun close() = onClose()
    }

    @Before fun prepare() = runBlocking {
        val provider = object : ContentProvider() {
            override fun onCreate() = true
            override fun getType(uri: Uri) = "image/png"
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                               args: Array<out String>?, sort: String?) = null
            override fun insert(uri: Uri, values: ContentValues?): Uri {
                events += "insert:" + values!!.getAsInteger(MediaStore.MediaColumns.IS_PENDING)
                return Uri.withAppendedPath(uri, "123")
            }
            override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int {
                events += "update:" + values!!.getAsInteger(MediaStore.MediaColumns.IS_PENDING)
                return 1
            }
            override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int {
                events += "delete"
                return 1
            }
        }
        provider.attachInfo(app, ProviderInfo().apply { authority = "media" })
        ShadowContentResolver.registerProviderInternal("media", provider)
        shadowOf(app.contentResolver).registerOutputStream(
            Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "123"), output)
        for (i in 1..3) {
            val folder = dir.resolve("images/$i").apply { mkdirs() }
            folder.resolve("1.png").writeBytes(byteArrayOf(-119,80,78,71,13,10,26,10) + ByteArray(200000) { i.toByte() })
        }
        dir.resolve("record.json").writeText("""{"title":"book"}""")
        ShelfFiles(app).use { it.retainChapters(dir, stage, setOf("1", "2", "3"), setOf("2", "3")) }
        db.localComicDao().upsert(LocalComicEntity("book", SourceKeys.LOCAL, "book", directory = stage.path,
            chaptersJson = """{"2":"Two","3":"Three"}""", downloadedChaptersJson = """["2","3"]""",
            cover = "thumbnail", createdAt = 1))
        Unit
    }

    @After fun close() {
        loader.shutdown()
        pool.close()
        runtime.close()
        dispatcher.close()
        db.close()
    }

    @Test
    @Config(qualifiers = "w600dp-h1000dp")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun imageSearchSelectionAndCurrentFilters() = runBlocking {
        ShadowChoreographer.setPaused(true)
        FavoritesTestEnvironment(app).use { env ->
            val store = ImageFavoriteStore(db.imageFavoriteDao())
            for (title in listOf("Alpha", "Beta")) {
                store.add(ImageFavoriteComic(title, title, item.sourceKey), item.copy(comicId = title))
            }
            Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                val activity = host.get()
                val vm = ImageFavoriteViewModel(
                    store, env.implicit, { CommonAssetsModule.provideOpenCcConverter(app) }, media, EhTagAssetLoader(app),
                )
                try {
                    val colors = lightColorScheme(surfaceContainerHigh = Color(0xFFE3CCA0))
                    activity.setContent { MaterialTheme(colorScheme = colors) { ImageFavoritesRoute({}, {}, vm) } }
                    activity.window.decorView.checkFavoriteSearch("第 2 话 · 第 1 页", "取消")
                    activity.window.decorView.checkImageCardAndDrill(vm, colors.surfaceContainerHigh.toArgb())
                    env.implicit.update {
                        it.copy(imageFavoritesSort = ImageOrder.Newest.code, imageFavoritesNumberFilter = 3,
                            imageFavoritesTimeFilter = "1700000000000:86400000")
                    }
                    checkFavoriteMenu("最近收藏", "标题")
                    checkFavoriteMenu("> 3 张", "全部数量")
                    checkFavoriteMenu("自定义时间", "全部时间")
                } finally {
                    vm.viewModelScope.cancel()
                }
            }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
        }
    }

    @Test fun retainedPageIsIndependent() {
        assertFalse(Files.isSameFile(dir.resolve("images/2/1.png").toPath(), stage.resolve("images/1/1.png").toPath()))
        val record = Json.parseToJsonElement(stage.resolve("record.json").readText()).jsonObject
        assertEquals(listOf("2", "3"), record.getValue("chapterIds").jsonArray.map { it.jsonPrimitive.content })
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun refreshedPictureUsesTheOriginalSourceIdOrResolvesTheLegacyOrdinal() = runBlocking {
        sources.install("""
            class Volumes extends ComicSource {
                name = "Volumes"
                key = "volumes"
                version = "1.0.0"
                comic = {
                    loadInfo() { return {title:'Book', cover:'', chapters:{A:{x:'One'},B:{y:'Two'}}} },
                    loadEp(id,eid) {
                        if (eid !== 'y') throw Error('Wrong chapter')
                        return {images:['https://example.test/first','https://example.test/second']}
                    }
                }
            }
        """.trimIndent(), "volumes.js")
        val entry = item.copy(sourceKey = "volumes", eid = "y", page = 2, imageKey = "expired")
        val expected = ComicImage("https://example.test/second", "volumes", "book", "y")
        assertEquals(expected, media.model(entry.forGroup("B"), refresh = true).data)
        assertEquals(expected, media.model(entry.copy(eid = ""), refresh = true).data)
        assertTrue(runCatching { media.model(entry.copy(eid = "", ep = 3), refresh = true) }.isFailure)
    }

    @Test fun downloadedFavoriteUsesDiskIdsWithoutTheSource() = runBlocking {
        val local = db.localComicDao()
        val row = requireNotNull(local.find("book", SourceKeys.LOCAL))
        local.upsert(row.copy(sourceKey = "source", downloadedChaptersJson = """["3","2"]""",
            chaptersJson = """{"Main":{"1":"One"},"Extras":{"2":"Two","3":"Three"}}"""))
        val saved = item.copy(sourceKey = "source", imageKey = "expired")
        assertEquals(saved, media.model(saved, refresh = false).data)
        media.save("book", saved)
        assertEquals(2, output.toByteArray().last().toInt())
        assertEquals(listOf("insert:1", "update:0"), events)
    }

    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    @Test fun savePublishesTheTransformedImageInsteadOfTheCachedOriginal() = runBlocking {
        val png = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAIAAAADCAIAAAA2iEnWAAAAFUlEQVR4nGP4z8DAAMIM////h5L/AU7GCPiowcu0AAAAAElFTkSuQmCC",
        )
        client = OkHttpClient.Builder().addInterceptor {
            Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(png.toResponseBody()).build()
        }.build()
        sources.install("""
            class PageSource extends ComicSource {
                name = "Example"
                key = "example"
                version = "1.0.0"
                comic = {onImageLoad: url => ({
                    url, modifyImage:"function modifyImage(i){return i.copyAndRotate90()}"
                })}
            }
        """.trimIndent(), "example.js")
        media.save("book", item.copy(sourceKey = "example", imageKey = "https://example.test/1.png"))
        val bytes = output.toByteArray()
        assertEquals("WEBP", bytes.decodeToString(8, 12))
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes)))
        assertEquals(3, bitmap.width)
        assertEquals(2, bitmap.height)
        bitmap.recycle()
        assertEquals(listOf("insert:1", "update:0"), events)
    }

    @Test fun stableIdWinsOverOldOrdinal() = runBlocking {
        media.save("book", item.copy(ep = 3))
        assertEquals(2, output.toByteArray().last().toInt())
        assertEquals(listOf("insert:1", "update:0"), events)
    }

    @Test fun legacyOrdinalMeansOriginalChapter() = runBlocking {
        media.save("book", item.copy(eid = ""))
        assertEquals(2, output.toByteArray().last().toInt())
    }

    @Test fun deletedChapterCannotAliasItsSuccessor() = runBlocking {
        for (id in listOf("1", "")) {
            assertTrue(runCatching { media.save("book", item.copy(eid = id, ep = 1, epName = "One")) }.isFailure)
        }
        assertTrue(events.isEmpty())
    }

    @Test fun cancelDuringCopy() = runBlocking {
        launch {
            onWrite = { cancel() }
            media.save("book", item)
        }.join()
        assertEquals(listOf("insert:1", "delete"), events)
        assertTrue(output.size() in 1..199999)
    }

    @Test fun interruptDuringCopyStopsBeforeTheNextBlock() = runBlocking {
        onWrite = { Thread.currentThread().interrupt() }
        val error = runCatching { media.save("book", item) }.exceptionOrNull()
        assertTrue(error is java.io.InterruptedIOException)
        assertEquals(listOf("insert:1", "delete"), events)
        assertTrue(output.size() in 1..199999)
    }

    @Test fun cancelAtClose() = runBlocking {
        launch {
            onClose = { cancel() }
            media.save("book", item)
        }.join()
        assertEquals(listOf("insert:1", "delete"), events)
        assertEquals(200008, output.size())
    }
}
