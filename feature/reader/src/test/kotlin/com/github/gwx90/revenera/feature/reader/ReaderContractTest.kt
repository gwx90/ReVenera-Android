package com.github.gwx90.revenera.feature.reader

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Insets
import android.graphics.Point
import android.graphics.Rect
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.inspector.WindowInspector
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.allViews
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import coil3.disk.DiskCache
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.davemorrissey.labs.subscaleview.decoder.SkiaImageDecoder
import com.davemorrissey.labs.subscaleview.decoder.SkiaImageRegionDecoder
import com.github.gwx90.revenera.core.database.dao.ImageFavoriteDao
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.database.entity.LocalComicEntity
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.database.repository.LocalFavoritesRepository
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.ReaderConfigResolver
import com.github.gwx90.revenera.core.designsystem.ContinueReadingBook
import com.github.gwx90.revenera.core.designsystem.FloatingNavigation
import com.github.gwx90.revenera.core.designsystem.FlowerSearchTransition
import com.github.gwx90.revenera.core.designsystem.LibraryStrip
import com.github.gwx90.revenera.core.designsystem.LocalAnimatedVisibilityScope
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.LocalReduceMotion
import com.github.gwx90.revenera.core.designsystem.LocalSharedTransitionScope
import com.github.gwx90.revenera.core.designsystem.ReVeneraFavoriteIcon
import com.github.gwx90.revenera.core.designsystem.ReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraLikeIcon
import com.github.gwx90.revenera.core.designsystem.rememberSharedCoverState
import com.github.gwx90.revenera.core.designsystem.sharedComicCover
import com.github.gwx90.revenera.core.designsystem.sharedContainer
import com.github.gwx90.revenera.core.image.BitmapImageCanvasBridge
import com.github.gwx90.revenera.core.image.ComicImage
import com.github.gwx90.revenera.core.image.ImageDownloader
import com.github.gwx90.revenera.core.image.ReaderImageHandle
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.jsengine.ComicSourceParser
import com.github.gwx90.revenera.core.jsengine.JsMessageDispatcher
import com.github.gwx90.revenera.core.jsengine.QuickJsRuntime
import com.github.gwx90.revenera.core.jsengine.QuickJsWorkerPool
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.model.ComicChapters
import com.github.gwx90.revenera.core.model.ComicDetails
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.core.model.MoveFavoriteAfterRead
import com.github.gwx90.revenera.core.model.ReadEpisodesCodec
import com.github.gwx90.revenera.core.model.QuickCollectImageMode
import com.github.gwx90.revenera.core.model.ReaderMode
import com.github.gwx90.revenera.core.network.CloudflareChallengeCoordinator
import com.github.gwx90.revenera.core.network.MemoryResponseCache
import com.github.gwx90.revenera.core.network.OkHttpClientProvider
import com.github.gwx90.revenera.core.network.ReVeneraHttpClient
import com.github.gwx90.revenera.core.network.RoomCookieJar
import com.github.gwx90.revenera.feature.details.data.chapterItems
import com.github.gwx90.revenera.feature.details.data.isCurrent
import com.github.gwx90.revenera.feature.details.data.isRead
import com.github.gwx90.revenera.feature.details.data.loadDetails
import com.github.gwx90.revenera.feature.details.data.searchPage
import com.github.gwx90.revenera.feature.details.ui.ComicDetailsUiState
import com.github.gwx90.revenera.feature.details.ui.toComic
import java.io.File
import java.time.Duration
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import me.saket.telephoto.subsamplingimage.ImageBitmapOptions
import me.saket.telephoto.subsamplingimage.SubSamplingImageSource
import me.saket.telephoto.subsamplingimage.internal.ImageRegionDecoder
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@Implements(BitmapFactory::class)
class BlockedBounds {
    companion object {
        val entered = CompletableDeferred<String>()
        val finish = CountDownLatch(1)

        @JvmStatic
        @Implementation
        fun decodeFile(path: String, options: BitmapFactory.Options): Bitmap? {
            check(options.inJustDecodeBounds)
            entered.complete(path)
            check(finish.await(10, TimeUnit.SECONDS))
            options.outWidth = 1
            options.outHeight = 1
            return null
        }
    }
}

@Implements(SkiaImageRegionDecoder::class, isInAndroidSdk = false)
class BlockedRegionInit {
    companion object {
        val entered = CompletableDeferred<File>()
        val finish = CountDownLatch(1)
        val recycledWhilePinned = CompletableDeferred<Boolean>()
    }

    private var pending: File? = null

    @Implementation
    fun init(context: Context, uri: Uri): Point {
        val file = File(checkNotNull(uri.path))
        if (entered.complete(file)) {
            pending = file
            check(finish.await(10, TimeUnit.SECONDS))
        }
        return Point(1, 1)
    }

    @Implementation
    fun recycle() {
        pending?.let { recycledWhilePinned.complete(it.exists()) }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReaderContractTest {
    private fun marks(vararg ids: String) = ids.map { checkNotNull(ReadEpisodesCodec.idKey(it)) }.toSet()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val main = UnconfinedTestDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val db = DatabaseModule.provideDatabase(context)
    private var favoriteDao = db.imageFavoriteDao()
    private val history = HistoryRepository(db.historyDao())
    private val preferences = context.cacheDir.resolve("reader.preferences_pb")
    private val settings = AppSettingsStore(PreferenceDataStoreFactory.create(scope = scope) { preferences })
    private val png = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=",
    )
    private val cancelled = Channel<Call>(Channel.UNLIMITED)
    private var onRequest: (Call) -> Unit = {}
    private val http = ReVeneraHttpClient(object : OkHttpClientProvider {
        private val client = OkHttpClient.Builder().eventListener(object : EventListener() {
            override fun canceled(call: Call) { cancelled.trySend(call) }
        }).addInterceptor {
            onRequest(it.call())
            Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(png.toResponseBody()).build()
        }.build()
        override suspend fun currentClient() = client
    }, MemoryResponseCache(), CloudflareChallengeCoordinator())
    private val canvas = BitmapImageCanvasBridge()
    private val dispatcher = JsMessageDispatcher(context, http, RoomCookieJar(db.cookieDao()), imageBridge = canvas)
    private val runtime = QuickJsRuntime(context, dispatcher)
    private val pool = QuickJsWorkerPool(context, dispatcher)
    private val sources = ComicSourceManager(context, ComicSourceParser(context, runtime), runtime)
    private val cache = DiskCache.Builder().directory(context.cacheDir.resolve("originals").toOkioPath())
        .maxSizeBytes(1024 * 1024).build()
    private val downloader = ImageDownloader(http, sources, pool, canvas) { cache }
    private val volume = ReaderVolumeKeyBus()
    private val store = ViewModelStore()
    private var entryState = SavedStateHandle()
    private val provider by lazy {
        ViewModelProvider.create(store, viewModelFactory {
            initializer {
                val actions = ReaderPageActions(context,
                    com.github.gwx90.revenera.feature.favorites.ui.ImageFavoriteStore(favoriteDao),
                    favoriteDao, db.localComicDao(), { sources }, { downloader })
                ReaderViewModel(sources, downloader, settings, ReaderConfigResolver(), history, volume,
                    context, db.localComicDao(), { pool }, actions, entryState)
            }
        })
    }
    private val vm get() = provider[ReaderViewModel::class]

    private fun newEntry() {
        store.clear()
        entryState = SavedStateHandle()
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(main)
    }

    @After
    fun tearDown() {
        store.clear()
        scope.cancel()
        pool.close()
        runtime.close()
        dispatcher.close()
        db.close()
        cache.shutdown()
        Dispatchers.resetMain()
        // Drain UI dispatcher callbacks before Robolectric resets the looper for the next canvas.
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
    }

    private suspend fun install(chapters: String = "{A: {a:'A'}, B: {b:'B', c:'C'}}"): ComicSource {
        return sources.install("""
            class ReaderTest extends ComicSource {
                key = 'reader_test'
                name = 'Reader Test'
                version = '1.0.0'
                search = { load() { return {comics: [{id: 'id', title: 'Book'}]} } }
                comic = {
                    loadInfo(id) {
                        return {title: 'Book', cover: '', uploader: 'Publisher', tags: {Artist: ['Ink']},
                                chapters: $chapters}
                    },
                    loadChapterComments(id, eid, page) {
                        return {comments:[{id:eid,userName:'User',content:eid}],maxPage:1}
                    },
                    async loadEp(id, ep) {
                        if (id !== 'id' || !['b','c'].includes(ep)) throw Error('Unexpected chapter')
                        return {images: [1,2,3].map(p => 'https://reader.invalid/' + ep + '/' + p)}
                    }
                }
            }
        """.trimIndent(), "reader_test.js")
    }

    private suspend fun open(): ReaderState.Reading {
        install()
        vm.start("reader_test", "id", 1, 1, 2)
        return awaitChapter()
    }

    private suspend fun awaitChapter(): ReaderState.Reading = withTimeout(10000) {
        val state = vm.state.first { it !is ReaderState.Loading }
        check(state is ReaderState.Reading) { state.toString() }
        state
    }

    private suspend fun awaitProgress(ep: Int, page: Int) = withTimeout(5000) {
        history.observeAll().first { it.singleOrNull()?.let { row -> row.ep == ep && row.page == page } == true }.single()
    }

    private suspend fun ChapterPages.bindFirst(releaseView: () -> Unit = {}): Pair<AutoCloseable, PageImage> {
        val ready = CompletableDeferred<PageImage?>()
        val binding = bind(1, releaseView) { ready.complete(it) }
        return binding to checkNotNull(withTimeout(5000) { ready.await() })
    }

    @Test
    fun directReadingResolvesImportedChapterBeforeRecordingTheFirstPage() = runBlocking {
        install()
        val book = "a9bd6fc8ae28815cfcc6f9b545342802ebd7b9e6a97ee28e68194ad903841e43"
        val chapter = "6fbd32a573adc72e365e25d98f88cce2ab586fe3ec0544d5c1748d6fda85ffef"
        val mark = """[{"book":"$book","chapter":"$chapter","page":2,"total":3,"importedAt":1}]"""
        settings.applyPortable(mark) { it }
        vm.start("reader_test", "id", 1, 1, null)
        val restored = awaitChapter()
        assertEquals("c", restored.chapter.id)
        assertEquals(2, restored.page)
        assertEquals("https://reader.invalid/c/2", restored.pages.key(restored.page))
        assertEquals(2, awaitProgress(2, 2).chapterGroup)
        assertEquals("", settings.pendingBookmarks())
    }

    @Test
    fun imageFavoriteRestoresOriginalPageAcrossRotationModeCanvasAndDiscussion() = runBlocking {
        install()
        settings.update { it.copy(
            readerMode = ReaderMode.GALLERY_RIGHT_TO_LEFT,
            readerScreenPicNumberForLandscape = 2, readerScreenPicNumberForPortrait = 1,
            showSingleImageOnFirstPage = true, showChapterCommentsAtEnd = true,
        ) }
        vm.start("reader_test", "id", 2, 3, null, favoriteEid = "b")
        val portrait = awaitChapter()
        assertEquals("b", portrait.chapter.id)
        assertEquals(2, portrait.item(3).ep)
        assertEquals(2, awaitProgress(1, 3).chapterGroup)
        vm.rotate(true)
        vm.visible(portrait, 1)
        val wide = awaitChapter()
        assertEquals(2..3, wide.layout.images(wide.screen))
        assertEquals(3, wide.layout.at(wide.screen, .1f))
        vm.mode(ReaderMode.CONTINUOUS_TOP_TO_BOTTOM)
        assertEquals(3, awaitChapter().screen)
        vm.mode(ReaderMode.GALLERY_RIGHT_TO_LEFT)
        vm.canvas(ReaderCanvas.NATIVE_RECYCLER_SUBSAMPLING)
        assertEquals(wide.layout, awaitChapter().layout)
        vm.turn(1)
        val footer = awaitChapter()
        assertTrue(footer.footer)
        assertSame(wide.thread, footer.thread)
        assertEquals(3, history.find("id", "reader_test")?.page)
        vm.turn(-1)
        vm.rotate(false)
        assertEquals(3, awaitChapter().screen)
        assertFalse(awaitChapter().footer)
    }

    @Test
    fun workerReceivesRealChapterAndOnlyLastTileReleasesProcessedFile() = runBlocking {
        settings.update { it.localProcessing(true, """
            function processImage(bytes, cid, eid, page, key) {
                if (cid !== 'id' || eid !== 'b' || page !== 1 || key !== 'reader_test') throw Error('wrong page')
                return bytes
            }
        """.trimIndent()) }
        val (binding, image) = open().pages.bindFirst()
        val file = checkNotNull(image.file)
        assertTrue(file.name.startsWith("reader-"))
        assertTrue(file.inputStream().use { it.readNBytes(png.size + 1) }.contentEquals(png))
        val tile = checkNotNull(image.lease.acquire())
        binding.close()
        assertTrue(file.exists())
        tile.close()
        assertFalse(file.exists())
    }

    @Test
    fun invalidWorkerOutputPreservesReadablePageAndWarns() = runBlocking {
        settings.update { it.localProcessing(true, "function processImage() { return new Uint8Array([1,2,3]) }") }
        val (binding, image) = open().pages.bindFirst()
        binding.use {
            assertTrue(checkNotNull(image.file).inputStream().use { it.readNBytes(png.size + 1) }.contentEquals(png))
            assertTrue(withTimeout(5000) { vm.messages.first() }.contains("已显示原图"))
        }
    }

    private suspend fun downloadB(flatPair: Boolean = false) {
        val dir = context.filesDir.resolve("local/partial")
        val ids = if (flatPair) """["a","b"]""" else """["b"]"""
        for (ep in 1..(if (flatPair) 2 else 1)) {
            val folder = dir.resolve("images/$ep").apply { mkdirs() }
            for (n in 1..2) folder.resolve("$n.png").writeBytes(png)
        }
        dir.resolve("record.json").writeText("""{"title":"Book","chapterIds":$ids}""")
        db.localComicDao().upsert(LocalComicEntity(
            "id", "reader_test", "Book", subtitle = "Pen", tagsJson = """["Ink"]""",
            directory = dir.path, cover = "cover", createdAt = 1,
            chaptersJson = if (flatPair) """{"a":"A","b":"B"}""" else """{"A":{"a":"A"},"B":{"b":"B"}}""",
            downloadedChaptersJson = ids,
        ))
    }

    @Test
    fun selectedOnlineChapterMissingFromOldIndexUsesItsActualEid() = runBlocking {
        downloadB()
        val details = install().loadDetails("id")
        val selected = chapterItems(checkNotNull(details.chapters), groupIndex = 1).last()
        assertEquals("c", selected.id)
        vm.start("reader_test", "id", 2, 1, 2, detailEid = selected.id, initialDetails = details)
        val state = awaitChapter()
        assertEquals("c", state.chapter.id)
        assertEquals("https://reader.invalid/c/1", state.pages.key(1))
        assertEquals(2, awaitProgress(2, 1).chapterGroup)
        assertEquals(3, state.item(1).ep)
    }

    @Test
    fun restoredSelectionResolvesEidAgainstFreshIndexAndKeepsPage() = runBlocking {
        downloadB()
        install()
        vm.start("reader_test", "id", 1, 2, 2, detailEid = "c")
        val state = awaitChapter()
        assertEquals("https://reader.invalid/c/2", state.pages.key(state.page))
        assertEquals(2, awaitProgress(2, 2).chapterGroup)
    }

    @Test
    fun removedEidNeverSubstitutesNeighbourOrWritesProgress() = runBlocking {
        downloadB()
        install()
        vm.start("reader_test", "id", 1, 1, 2, detailEid = "gone")
        assertTrue(withTimeout(5000) { vm.state.first { it !is ReaderState.Loading } } is ReaderState.Error)
        assertNull(history.find("id", "reader_test"))
        assertTrue(entryState.keys().isEmpty())
    }

    @Test
    fun changingChapterPreservesOnlyTheKnownLegacyIdAcrossInsertions() = runBlocking {
        val details = install("{a:'A', x:'X', b:'B', c:'C'}").loadDetails("id")
        history.recordVisit(HistoryRecord("id", "Book", "", 1, "reader_test", ep = 2,
            eid = "b", readEpisodes = setOf("2")))
        vm.start("reader_test", "id", 4, 1, null, detailEid = "c", initialDetails = details)
        val state = awaitChapter()
        val saved = history.find("id", "reader_test")!!
        assertEquals(listOf("b", "c"), state.book.chapters.filter { it.isRead(saved) }.map { it.id })
        val latest = ComicChapters.Flat(linkedMapOf("a" to "A", "x" to "X", "y" to "Y", "b" to "B", "c" to "C"))
        assertEquals(listOf("b", "c"), chapterItems(latest, null).filter { it.isRead(saved) }.map { it.id })
    }

    @Test
    fun repeatedIdsMarkOnlyTheSelectedGroup() = runBlocking {
        val details = install("{A:{b:'First'}, B:{b:'Second'}}").loadDetails("id")
        vm.start("reader_test", "id", 1, 1, 2, detailEid = "b", initialDetails = details)
        val state = awaitChapter()
        val saved = history.find("id", "reader_test")!!
        assertEquals(2, saved.chapterGroup)
        assertEquals(listOf(2), state.book.chapters.filter { it.isRead(saved) }.map { it.group })
        val chapters = checkNotNull(details.chapters)
        assertFalse(chapterItems(chapters, 0).single().isRead(saved))
        assertTrue(chapterItems(chapters, 1).single().isRead(saved))
    }

    @Test
    fun reorderedOnlineSelectionUsesDownloadedBytesButOnlinePosition() = runBlocking {
        downloadB()
        val details = ComicDetails("id", "reader_test", "Book", "",
            chapters = ComicChapters.Flat(linkedMapOf("a" to "A", "c" to "C", "b" to "B")))
        vm.start("reader_test", "id", 3, 2, null, detailEid = "b", initialDetails = details)
        val state = awaitChapter()
        assertEquals("b", state.chapter.id)
        assertEquals("", state.pages.key(2))
        assertNull(awaitProgress(3, 2).chapterGroup)
        assertEquals(3, state.item(2).ep)
        newEntry()
        vm.start("reader_test", "id", 3, 2, null)
        val resumed = awaitChapter()
        assertEquals("b", resumed.chapter.id)
        assertNull(resumed.history.chapterGroup)
        assertEquals(marks("b"), resumed.history.readEpisodes)
    }

    @Test
    fun resumeFromHomeAndHistoryReopensCWithoutMarkingBRead() = runBlocking {
        downloadB(flatPair = true)
        val details = install("{a:'A', b:'B', c:'C'}").loadDetails("id")
        vm.start("reader_test", "id", 3, 1, null, detailEid = "c", initialDetails = details)
        assertEquals("c", awaitChapter().chapter.id)
        for (records in listOf(history.observeRecent(1), history.observeAll())) {
            newEntry()
            val saved = records.first().single()
            vm.start(saved.sourceKey, saved.comicId, saved.ep, saved.page, saved.chapterGroup)
            val restored = awaitChapter()
            assertEquals("c", restored.chapter.id)
            assertEquals("https://reader.invalid/c/1", restored.pages.key(restored.page))
            val row = history.find("id", "reader_test")!!
            assertEquals("c", row.eid)
            assertEquals(3, row.ep)
            assertEquals(1, row.page)
            assertEquals(marks("c"), row.readEpisodes)
        }
    }

    @Test
    fun resumeMissingOnlineChapterPreservesTheLastGoodRow() = runBlocking {
        downloadB(flatPair = true)
        install("{a:'A', b:'B'}")
        val saved = HistoryRecord("id", "Book", "", 1, "reader_test", ep = 3, page = 2,
            readEpisodes = setOf("3"), eid = "c")
        history.recordVisit(saved)
        vm.start(saved.sourceKey, saved.comicId, saved.ep, saved.page, saved.chapterGroup)
        assertTrue(withTimeout(5000) { vm.state.first { it !is ReaderState.Loading } } is ReaderState.Error)
        assertEquals(saved, history.find("id", "reader_test"))
    }

    private suspend fun readReorderedB() {
        downloadB(flatPair = true)
        val details = ComicDetails("id", "reader_test", "Book", "",
            chapters = ComicChapters.Flat(linkedMapOf("a" to "A", "c" to "C", "b" to "B")))
        vm.start("reader_test", "id", 3, 1, null, detailEid = "b", initialDetails = details)
        assertEquals("b", awaitChapter().chapter.id)
        vm.turn(1)
        assertEquals("b", awaitProgress(3, 2).eid)
    }

    @Test
    fun resumeShelfAfterInsertionKeepsDownloadedBPageAndOnlineOrdinal() = runBlocking {
        readReorderedB()
        newEntry()
        vm.start("reader_test", "id", 1, 1, null, resume = true)
        val restored = awaitChapter()
        assertEquals("b", restored.chapter.id)
        assertEquals(2, restored.page)
        assertEquals("", restored.pages.key(2))
        val row = history.find("id", "reader_test")!!
        assertEquals("b", row.eid)
        assertEquals(3, row.ep)
        assertEquals(2, row.page)
        assertEquals(marks("b"), row.readEpisodes)
    }

    @Test
    fun resumeDetailsAfterProcessDeathKeepsOnlinePositionOnOlderDisk() = runBlocking {
        readReorderedB()
        store.clear()
        vm.start("reader_test", "id", 3, 1, null, detailEid = "b")
        val restored = awaitChapter()
        assertEquals("b", restored.chapter.id)
        val row = history.find("id", "reader_test")!!
        assertEquals(3, row.ep)
        assertEquals(2, row.page)
        assertEquals(marks("b"), row.readEpisodes)
    }

    @Test
    fun restoredDetailEntryDoesNotReplayInitialChapter() = runBlocking {
        checkChapterRestore(fromFavorite = false)
    }

    @Test
    fun restoredImageFavoriteEntryDoesNotReplayInitialChapter() = runBlocking {
        checkChapterRestore(fromFavorite = true)
    }

    private suspend fun checkChapterRestore(fromFavorite: Boolean) {
        downloadB(flatPair = true)
        val details = ComicDetails("id", "reader_test", "Book", "",
            chapters = ComicChapters.Flat(linkedMapOf("a" to "A", "b" to "B")))
        fun openA(snapshot: ComicDetails? = null) {
            if (fromFavorite) vm.start("reader_test", "id", 1, 1, null, favoriteEid = "a")
            else vm.start("reader_test", "id", 1, 1, null, detailEid = "a", initialDetails = snapshot)
        }

        openA(details)
        val first = awaitChapter()
        assertEquals("a", first.chapter.id)
        vm.select(ReaderStateMachine.Target(first.book.resolve(2, null)))
        assertEquals("b", awaitChapter().chapter.id)
        vm.seek(2)
        val saved = awaitProgress(2, 2)
        assertEquals("b", saved.eid)
        assertEquals(marks("a", "b"), saved.readEpisodes)

        store.clear()
        openA()
        val restored = awaitChapter()
        assertEquals("b", restored.chapter.id)
        assertEquals(2, restored.page)
        assertEquals(saved, history.find("id", "reader_test"))

        newEntry()
        openA(details)
        val selected = awaitChapter()
        assertEquals("a", selected.chapter.id)
        assertEquals(1, selected.page)
        assertEquals("a", awaitProgress(1, 1).eid)
    }

    @Test
    fun restoredEntryWithoutEidUsesSavedGroupAndPage() = runBlocking {
        install("{A: {b:'B'}, B: {c:'C'}}")
        vm.start("reader_test", "id", 1, 1, 1)
        val first = awaitChapter()
        vm.select(ReaderStateMachine.Target(first.book.resolve(1, 2), 2))
        val legacy = awaitChapter().history.copy(eid = null)
        history.recordVisit(legacy)
        store.clear()
        vm.start("reader_test", "id", 1, 1, 1)
        val restored = awaitChapter()
        assertEquals("c", restored.chapter.id)
        assertEquals(2, restored.page)
        assertEquals(legacy, history.find("id", "reader_test"))
    }

    @Test
    fun firstShelfOpenReadsOnlyDownloadedChapterWithoutSource() = runBlocking {
        downloadB()
        vm.start("reader_test", "id", 1, 1, null, resume = true)
        val state = awaitChapter()
        assertEquals("b", state.chapter.id)
        assertEquals(2, awaitProgress(1, 1).chapterGroup)
        assertEquals(2, state.pages.count)
        state.pages.bindFirst().first.close()
        assertFavorite("Pen", listOf("Ink"))
    }

    @Test
    fun shelfAfterDetailsVisitSkipsUndownloadedChapter() = runBlocking {
        downloadB()
        history.recordMetadataVisit("id", "reader_test", "Book", "", "", 1, 1)
        vm.start("reader_test", "id", 1, 1, null, resume = true)
        assertEquals("b", awaitChapter().chapter.id)
        assertEquals(marks("b"), awaitProgress(1, 1).readEpisodes)
    }

    @Test
    fun missingResumeChapterCannotTransferItsPageToFallback() = runBlocking {
        downloadB()
        history.recordVisit(HistoryRecord("id", "Book", "", 1, "reader_test", ep = 2, page = 2, chapterGroup = 2))
        vm.start("reader_test", "id", 1, 1, null, resume = true)
        val state = awaitChapter()
        assertEquals("b", state.chapter.id)
        assertEquals(1, state.page)
        assertEquals(2, awaitProgress(1, 1).chapterGroup)
    }

    @Test
    fun validShelfResumePreservesDownloadedPage() = runBlocking {
        downloadB()
        history.recordVisit(HistoryRecord("id", "Book", "", 1, "reader_test", page = 2, chapterGroup = 2))
        vm.start("reader_test", "id", 1, 1, null, resume = true)
        val state = awaitChapter()
        assertEquals("b", state.chapter.id)
        assertEquals(2, state.page)
    }

    @Test
    fun pageFavoriteOnlyEmitsCompletedChangesAndDoesNotReplay() = runBlocking {
        open()
        val events = async(start = CoroutineStart.UNDISPATCHED) { vm.favoriteEvents.take(2).toList() }
        vm.favorite(0)
        vm.favorite(1)
        assertEquals("已收藏图片", withTimeout(5000) { vm.messages.first() })
        vm.favorite(1)
        assertEquals("已取消图片收藏", withTimeout(5000) { vm.messages.first() })
        assertEquals(listOf(PageFavoriteEvent(1, true), PageFavoriteEvent(2, false)),
            withTimeout(5000) { events.await() })
        vm.rotate(true)
        assertTrue(vm.favoriteEvents.replayCache.isEmpty())
        val next = async(start = CoroutineStart.UNDISPATCHED) { vm.favoriteEvents.first() }
        vm.favorite(1)
        assertEquals(PageFavoriteEvent(3, true), withTimeout(5000) { next.await() })
    }

    @Test
    fun pageFavoriteSkipsErrorsAndCancelledChapterReads() = runBlocking {
        val dao = favoriteDao
        val started = CompletableDeferred<Unit>()
        favoriteDao = object : ImageFavoriteDao by dao {
            var attempt = 0
            override fun observeItems(comicId: String, sourceKey: String) = when (++attempt) {
                1 -> error("读取失败")
                2 -> flow<Nothing> { started.complete(Unit); awaitCancellation() }
                else -> dao.observeItems(comicId, sourceKey)
            }
        }
        val first = open()
        val result = async(start = CoroutineStart.UNDISPATCHED) { vm.favoriteEvents.first() }
        vm.favorite(1)
        assertEquals("读取失败", withTimeout(5000) { vm.messages.first() })
        vm.favorite(1)
        withTimeout(5000) { started.await() }
        vm.select(ReaderStateMachine.Target(first.book.resolve(2, 2)))
        assertEquals("c", awaitChapter().chapter.id)
        vm.favorite(1)
        assertEquals(PageFavoriteEvent(1, true), withTimeout(5000) { result.await() })
        assertEquals("已收藏图片", withTimeout(5000) { vm.messages.first() })
    }

    @Test
    fun firstFavoriteKeepsSourceArtistAndNamespacedTags() = runBlocking {
        open()
        assertFavorite("Ink", listOf("Artist:Ink"))
    }

    private suspend fun assertFavorite(author: String, tags: List<String>) {
        vm.favorite(1)
        assertEquals("已收藏图片", withTimeout(5000) { vm.messages.first() })
        val comic = db.imageFavoriteDao().observeComics().first().single().toModel()
        assertEquals(author, comic.author)
        assertEquals(tags, comic.tags)
    }

    @Test
    fun offlineFavoriteUsesPhysicalOrderAndExtractionOutlivesChapterWhenTiled() = runBlocking {
        val dir = context.filesDir.resolve("local/book")
        for (ep in 1..2) {
            val folder = dir.resolve("images/$ep").apply { mkdirs() }
            folder.resolve("1.png").writeBytes(if (ep == 1) png else png + 1.toByte())
        }
        dir.resolve("record.json").writeText("""{"title":"Book","chapterIds":["b","a"]}""")
        db.localComicDao().upsert(LocalComicEntity(
            "book", "offline", "Book", directory = dir.path, cover = "cover", createdAt = 1,
            chaptersJson = """{"a":"One","b":"Two"}""", downloadedChaptersJson = """["a","b"]""",
        ))
        vm.start("offline", "book", 2, 1, null, favoriteEid = "b")
        val state = awaitChapter()
        assertEquals(2, state.chapter.ep)
        val (_, image) = state.pages.bindFirst()
        val temp = checkNotNull(image.file)
        val tile = checkNotNull(image.lease.acquire())
        store.clear()
        assertTrue(temp.inputStream().use { it.readNBytes(png.size + 1) }.contentEquals(png))
        tile.close()
        assertFalse(temp.exists())
    }

    @Test
    fun readingMovesOnlyMatchingFavoritesOncePerEntry() = runBlocking {
        val favorites = LocalFavoritesRepository(db.favoriteDao())
        val book = Comic("id", "Book", "reader_test")
        val other = book.copy(sourceKey = "other")
        val last = book.copy(id = "last")
        for (folder in listOf("A", "B")) {
            for (comic in listOf(other, book, last)) favorites.addToFolder(folder, comic)
        }
        suspend fun order(folder: String) = favorites.folderItems(folder).map { it.sourceKey to it.comicId }
        val original = order("A")
        settings.update { it.copy(moveFavoriteAfterRead = MoveFavoriteAfterRead.START) }
        install()
        vm.start("reader_test", "id", 1, 1, 1) // The test source cannot load chapter A.
        assertTrue(withTimeout(5000) { vm.state.first { it !is ReaderState.Loading } } is ReaderState.Error)
        assertEquals(original, order("A"))

        newEntry()
        vm.start("reader_test", "id", 1, 1, 2)
        val first = awaitChapter()
        for (folder in listOf("A", "B")) assertEquals(listOf(original[1], original[0], original[2]), order(folder))

        settings.update { it.copy(moveFavoriteAfterRead = MoveFavoriteAfterRead.END) }
        vm.seek(2)
        awaitProgress(1, 2)
        vm.select(ReaderStateMachine.Target(first.book.resolve(2, 2)))
        assertEquals("c", awaitChapter().chapter.id)
        store.clear()
        vm.start("reader_test", "id", 1, 1, 2)
        assertEquals("c", awaitChapter().chapter.id)
        assertEquals(original[1], order("A").first())

        newEntry()
        vm.start("reader_test", "id", 2, 1, 2)
        awaitChapter()
        for (folder in listOf("A", "B")) assertEquals(listOf(original[0], original[2], original[1]), order(folder))

        settings.update { it.copy(moveFavoriteAfterRead = MoveFavoriteAfterRead.NONE) }
        val before = favorites.folderItems("A")
        newEntry()
        vm.start("reader_test", "id", 2, 1, 2)
        awaitChapter()
        assertEquals(before, favorites.folderItems("A"))
    }

    @Test
    fun favoriteResumesTheGroupedChapterSelectedFromSearchDetails() = runBlocking {
        val source = install()
        val hit = source.searchPage("Book", emptyList(), 1).comics.single()
        val details = source.loadDetails(hit.id)
        val favorites = LocalFavoritesRepository(db.favoriteDao())
        val folder = favorites.quickFavorite(details.toComic())
        val chapters = checkNotNull(details.chapters)
        val selected = chapterItems(chapters, groupIndex = 1).first()
        val firstReader = vm
        firstReader.start(hit.sourceKey, hit.id, selected.ep, 1, selected.group)
        assertEquals(selected.id, awaitChapter().chapter.id)
        firstReader.turn(1)
        awaitProgress(1, 2)
        newEntry()

        val favorite = favorites.observeItems(folder).first().single()
        val saved = checkNotNull(history.find(favorite.comicId, favorite.sourceKey))
        assertEquals(marks("b"), saved.readEpisodes)
        assertTrue(selected.isRead(saved))
        assertTrue(selected.isCurrent(saved))
        assertFalse(chapterItems(chapters, groupIndex = 0).first().isRead(saved))
        val point = ComicDetailsUiState(history = saved).readingPoint
        assertNotSame(firstReader, vm)
        vm.start(favorite.sourceKey, favorite.comicId, point.ep, point.page, point.chapterGroup)
        val resumed = awaitChapter()
        assertEquals("b", resumed.chapter.id)
        assertEquals(2, resumed.page)
    }

    @Test
    fun volumeTurnsPagesAndChaptersAndProgressIsAOneRowWalUpdate() = runBlocking {
        assertFalse(volume.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN)))
        val first = open()
        assertEquals("b", first.chapter.id)
        db.openHelper.readableDatabase.query("PRAGMA journal_mode").use {
            assertTrue(it.moveToFirst())
            assertEquals("wal", it.getString(0))
        }
        val saved = preferences.readBytes()
        volume.listener = vm::turn
        fun press(code: Int) {
            assertTrue(volume.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, code)))
            assertTrue(volume.dispatch(KeyEvent(KeyEvent.ACTION_UP, code)))
        }
        assertFalse(volume.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)))
        press(KeyEvent.KEYCODE_VOLUME_DOWN)
        val record = awaitProgress(1, 2)
        assertEquals("Book", record.title)
        assertEquals(2, record.chapterGroup)
        assertEquals(3, record.maxPage)
        assertEquals(marks("b"), record.readEpisodes)
        press(KeyEvent.KEYCODE_VOLUME_DOWN)
        press(KeyEvent.KEYCODE_VOLUME_DOWN)
        assertEquals("c", awaitChapter().chapter.id)
        vm.visible(first, 3)
        assertEquals(1, awaitChapter().page)
        assertEquals(marks("b", "c"), awaitProgress(2, 1).readEpisodes)
        press(KeyEvent.KEYCODE_VOLUME_UP)
        assertEquals(3, awaitChapter().page)
        awaitProgress(1, 3)
        assertTrue(saved.contentEquals(preferences.readBytes()))
    }

    @Test
    fun autoHonorsDelayAndStopsAtTheLastPage() = runBlocking {
        open()
        vm.auto(0)
        main.scheduler.advanceTimeBy(999)
        assertEquals(1, awaitChapter().page)
        main.scheduler.advanceTimeBy(1002)
        assertEquals(3, awaitChapter().page)
        assertFalse(awaitChapter().auto)
        main.scheduler.advanceTimeBy(60000)
        assertEquals("b", awaitChapter().chapter.id)
        awaitProgress(1, 3)
        Unit
    }

    @Test
    fun chapterSwitchAndCloseCancelEveryInFlightPreloadAtOkHttp() = runBlocking {
        val started = Channel<Call>(Channel.UNLIMITED)
        val finish = CountDownLatch(1)
        val exited = CountDownLatch(4)
        onRequest = { call ->
            started.trySend(call)
            try {
                check(finish.await(15, TimeUnit.SECONDS))
            } finally {
                exited.countDown()
            }
        }
        suspend fun pair(channel: Channel<Call>) = withTimeout(5000) { setOf(channel.receive(), channel.receive()) }
        try {
            val first = open()
            val old = pair(started)
            assertEquals(setOf("/b/2", "/b/3"), old.map { it.request().url.encodedPath }.toSet())
            vm.select(ReaderStateMachine.Target(first.book.resolve(2, 2)))
            assertEquals(old, pair(cancelled))
            val second = awaitChapter()
            val next = pair(started)
            assertEquals(setOf("/c/2", "/c/3"), next.map { it.request().url.encodedPath }.toSet())
            assertTrue(next.none { it.isCanceled() })
            second.pages.close()
            assertEquals(next, pair(cancelled))
            assertTrue((old + next).all { it.isCanceled() })
        } finally {
            finish.countDown()
        }
        assertTrue(exited.await(5, TimeUnit.SECONDS))
    }

    @Test
    @Config(shadows = [BlockedBounds::class])
    fun chapterCloseCannotEvictAFileWhileReadingItsDimensions() = runBlocking {
        val image = ComicImage("https://reader.invalid/bounds")
        val pages = ChapterPages(this, listOf(image), downloader::load)
        try {
            pages.bind(1) { error("No display after close") }
            val file = File(withTimeout(5000) { BlockedBounds.entered.await() })
            pages.close()
            cache.remove(image.cacheKey)
            assertTrue(file.exists())
        } finally {
            pages.close()
            BlockedBounds.finish.countDown()
        }
        val file = File(BlockedBounds.entered.await())
        withTimeout(5000) { while (file.exists()) yield() }
    }

    @Test
    fun nativeBitmapAndRegionReadersSurviveUnbindAndDiskEviction() = runBlocking {
        val request = ComicImage("https://reader.invalid/tiles")
        val pages = ChapterPages(this, listOf(request), downloader::load)
        lateinit var region: LeasedRegionDecoder
        val (binding, page) = pages.bindFirst { region.recycle() }
        val file = checkNotNull(page.file)
        val uri = Uri.fromFile(file)
        val entered = CountDownLatch(2)
        val finishBitmap = CountDownLatch(1)
        val finishTile = CountDownLatch(1)
        var recycled = false
        region = LeasedRegionDecoder(page.lease, object : SkiaImageRegionDecoder() {
            override fun decodeRegion(rect: Rect, sampleSize: Int): Bitmap {
                entered.countDown()
                check(finishTile.await(10, TimeUnit.SECONDS))
                return super.decodeRegion(rect, sampleSize)
            }
            override fun recycle() {
                super.recycle()
                check(file.exists())
                recycled = true
            }
        })
        val bitmap = leasedBitmapDecoder(page.lease) { ctx, source ->
            entered.countDown()
            check(finishBitmap.await(10, TimeUnit.SECONDS))
            SkiaImageDecoder().decode(ctx, source)
        }
        try {
            region.init(context, uri)
            val full = async(Dispatchers.IO) { bitmap.decode(context, uri) }
            val tile = async(Dispatchers.IO) { region.decodeRegion(Rect(0, 0, 1, 1), 1) }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            binding.close()
            cache.remove(request.cacheKey)
            assertTrue(file.exists())
            finishBitmap.countDown()
            assertEquals(1, full.await().width)
            assertTrue(file.exists())
            assertFalse(recycled)
            finishTile.countDown()
            assertEquals(1, tile.await().height)
            assertTrue(recycled)
            assertFalse(file.exists())
            assertNull(page.lease.acquire())
        } finally {
            finishBitmap.countDown()
            finishTile.countDown()
            pages.close()
        }
    }

    @Test
    fun telephotoDisposalAndChapterChangeDrainCancelledTilesBeforeEviction() = runBlocking {
        val first = open()
        val (_, page) = first.pages.bindFirst()
        val file = checkNotNull(page.file)
        val events = mutableListOf<String>()
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val original = SubSamplingImageSource.file(file.toOkioPath(), onClose = { events += "source" })
        val source = LeasedTileSource(page.lease, object : SubSamplingImageSource by original {
            override suspend fun decoder() = ImageRegionDecoder.Factory {
                object : ImageRegionDecoder {
                    override val imageSize = IntSize(1, 1)
                    override suspend fun decodeRegion(region: IntRect, sampleSize: Int): Nothing {
                        entered.complete(Unit)
                        try {
                            awaitCancellation()
                        } finally {
                            withContext(NonCancellable) { finish.await() }
                            check(file.readBytes().contentEquals(png))
                            events += "tile"
                        }
                    }
                    override fun close() { events += "decoder" }
                }
            }
        })
        val decoder = source.decoder().create(object : ImageRegionDecoder.FactoryParams {
            override val imageOptions = ImageBitmapOptions.Default
        })
        val tile = launch { decoder.decodeRegion(IntRect(0, 0, 1, 1), 1) }
        try {
            withTimeout(5000) { entered.await() }
            vm.select(ReaderStateMachine.Target(first.book.resolve(2, 2)))
            source.close()
            tile.cancel()
            decoder.close()
            cache.remove(ComicImage("https://reader.invalid/b/1", "reader_test", "id", "b").cacheKey)
            assertTrue(file.exists())
            assertTrue(events.isEmpty())
        } finally {
            finish.complete(Unit)
            tile.cancel()
        }
        tile.join()
        assertEquals(listOf("tile", "decoder", "source"), events)
        assertFalse(file.exists())
        assertNull(page.lease.acquire())
        assertEquals("c", awaitChapter().chapter.id)
    }

    @Test
    fun diskLeaseStaysOpenUntilUnbindChapterChangeOrExit() = runBlocking {
        val first = open()
        suspend fun bind(pages: ChapterPages): AutoCloseable {
            val (binding, page) = pages.bindFirst()
            val file = checkNotNull(page.file)
            assertTrue(file.readBytes().contentEquals(png))
            assertEquals(1, page.width)
            return binding
        }
        val key = ComicImage("https://reader.invalid/b/1", "reader_test", "id", "b").cacheKey
        val binding = bind(first.pages)
        assertNull(cache.openEditor(key))
        binding.close()
        checkNotNull(cache.openEditor(key)).abort()
        bind(first.pages)
        vm.turn(-1)
        assertEquals("b", awaitChapter().chapter.id)
        vm.select(ReaderStateMachine.Target(first.book.resolve(2, 2)))
        checkNotNull(cache.openEditor(key)).abort()
        val second = awaitChapter()
        bind(second.pages)
        val secondKey = ComicImage("https://reader.invalid/c/1", "reader_test", "id", "c").cacheKey
        assertNull(cache.openEditor(secondKey))
        store.clear()
        checkNotNull(cache.openEditor(secondKey)).abort()
    }

    @Test
    fun readerRequestsWideGamutAndRestoresThePreviousWindowMode() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val reader = ComposeView(activity)
        try {
            activity.window.colorMode = ActivityInfo.COLOR_MODE_HDR
            activity.setContentView(reader)
            reader.setContent { ReaderRoute("reader_test", "id", 1, 1, null, {}, vm) }
            assertEquals(ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT, activity.window.colorMode)
            reader.disposeComposition()
            assertEquals(ActivityInfo.COLOR_MODE_HDR, activity.window.colorMode)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun switchingLiveCanvasesKeepsPageAndTheVolumeListenerFollowsResume() {
        withLiveReader { activity, awaitUi ->
            val root = activity.window.decorView
            assertTrue(volume.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN)))
            assertTrue(volume.dispatch(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_DOWN)))
            assertEquals(2, (vm.state.value as ReaderState.Reading).page)
            vm.canvas(ReaderCanvas.NATIVE_RECYCLER_SUBSAMPLING)
            awaitUi { root.allViews.any { it is SubsamplingScaleImageView } }
            assertEquals(2, (vm.state.value as ReaderState.Reading).page)
            vm.canvas(ReaderCanvas.COMPOSE_TELEPHOTO)
            awaitUi { root.allViews.none { it is RecyclerView } }
            assertEquals(2, (vm.state.value as ReaderState.Reading).page)
        }
    }

    @Test
    @Config(
        shadows = [BlockedRegionInit::class],
        instrumentedPackages = ["com.davemorrissey.labs.subscaleview.decoder"],
    )
    fun nativeHolderRecycledDuringTilesInitReleasesThePendingDecoder() {
        val request = ComicImage("https://reader.invalid/native-init")
        runBlocking { downloader.load(request).close() }
        val pages = ChapterPages(CoroutineScope(Dispatchers.Main), listOf(request), downloader::load)
        try {
            withUi(content = {
                NativeReaderCanvas(pages, 1, ReaderMode.CONTINUOUS_TOP_TO_BOTTOM, Modifier.fillMaxSize()) {}
            }) { activity, awaitUi, _ ->
                val root = activity.window.decorView
                awaitUi { root.allViews.any { it is SubsamplingScaleImageView } }
                val file = runBlocking { withTimeout(5000) { BlockedRegionInit.entered.await() } }
                val list = root.allViews.filterIsInstance<RecyclerView>().single()
                cache.remove(request.cacheKey)
                list.adapter = null
                assertEquals(0, list.childCount)
                assertTrue(file.exists())
                assertFalse(BlockedRegionInit.recycledWhilePinned.isCompleted)
                BlockedRegionInit.finish.countDown()
                awaitUi { BlockedRegionInit.recycledWhilePinned.isCompleted && !file.exists() }
                assertTrue(BlockedRegionInit.recycledWhilePinned.getCompleted())
            }
        } finally {
            BlockedRegionInit.finish.countDown()
            pages.close()
        }
    }

    @Test
    fun reactionIconsDrawInFlightFramesWithoutRecomposition() {
        val active = mutableStateOf(false)
        withUi(content = {
            ReVeneraFavoriteIcon(active.value)
            ReVeneraLikeIcon(active.value, Modifier.offset(x = 64.dp))
        }) { activity, frame, recomposer ->
            frame { true }
            val view = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single() as View
            fun draw() = Bitmap.createBitmap(120, 48, Bitmap.Config.ARGB_8888).also {
                view.draw(android.graphics.Canvas(it))
            }
            active.value = true
            repeat(3) { frame { true } }
            val before = recomposer.changeCount
            val first = draw()
            repeat(6) { frame { true } }
            assertFalse(first.sameAs(draw()))
            assertEquals(before, recomposer.changeCount)
        }
    }

    @Test
    fun zoomPanAndPullMoveTheLayerWithoutRecomposition() {
        val config = ReaderConfigResolver().readerConfig(runBlocking { settings.current() }, "id", "reader_test")
        val motion = ReaderMotion(config.mode)
        lateinit var layer: LayoutCoordinates
        withUi(content = {
            Box(
                Modifier.fillMaxSize().readerGestures(config, false, motion, {}, {}, { _, _ -> }, {})
                    .onGloballyPositioned { layer = it },
            )
            PullIndicator(motion, config.mode)
        }) { _, frame, recomposer ->
            frame { true }
            val before = recomposer.changeCount
            val start = layer.localToRoot(Offset.Zero)
            repeat(8) {
                motion.transform(Size(360f, 800f), Offset(180f, 400f), 1.05f, Offset(1f, 2f))
                frame { true }
            }
            assertTrue(layer.localToRoot(Offset.Zero).x < start.x)
            motion.reset()
            repeat(8) {
                motion.onPostScroll(Offset.Zero, Offset(-8f, -8f), NestedScrollSource.UserInput)
                frame { true }
            }
            assertTrue(motion.pull != 0f)
            assertEquals(start, layer.localToRoot(Offset.Zero))
            assertEquals(before, recomposer.changeCount)
        }
    }

    @Test
    fun rtlSliderAnnouncesStopsAndSeeksOncePerAccessibilityChange() {
        val seeks = mutableListOf<Int>()
        var ticks = 0
        val feedback = object : ReVeneraHaptics {
            override fun tap() = error("Unexpected tap")
            override fun longPress() = error("Unexpected long press")
            override fun select() { ticks++ }
        }
        withUi(content = {
            CompositionLocalProvider(LocalReVeneraHaptics provides feedback) {
                ReaderPageSlider(page = 2, count = 5, rtl = true, seek = { seeks.add(it) })
            }
        }) { activity, frame, _ ->
            frame { true }
            val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
            fun slider() = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).single {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("阅读页码") == true
            }
            val info = slider().config[SemanticsProperties.ProgressBarRangeInfo]
            assertEquals(1f..5f, info.range)
            assertEquals(3, info.steps)
            assertEquals(2f, info.current, 0f)
            assertTrue(slider().config[SemanticsActions.SetProgress].action!!.invoke(3.8f))
            frame { slider().config[SemanticsProperties.ProgressBarRangeInfo].current == 4f }
            assertFalse(slider().config[SemanticsActions.SetProgress].action!!.invoke(4f))
            assertEquals(listOf(4), seeks)
            assertEquals(1, ticks)
        }
    }

    @Test
    fun rtlSliderMapsTheRightEdgeToPageOneAndCommitsOnlyOnRelease() {
        val seeks = mutableListOf<Int>()
        withUi(content = {
            ReaderPageSlider(page = 3, count = 5, rtl = true, seek = { seeks.add(it) })
        }) { activity, frame, _ ->
            frame { true }
            val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
            val bounds = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).single {
                SemanticsProperties.ProgressBarRangeInfo in it.config
            }.boundsInRoot
            val bitmap = Bitmap.createBitmap(360, 800, Bitmap.Config.ARGB_8888)
            fun thumbWidth(): Int {
                bitmap.eraseColor(Color.Transparent.toArgb())
                (root as View).draw(android.graphics.Canvas(bitmap))
                // Sample the thumb above the 16 dp track, away from tick marks and the page label.
                return (0 until bounds.right.toInt()).count { x ->
                    bitmap.getPixel(x, bounds.center.y.toInt() - 14) ushr 24 > 128
                }
            }
            val resting = thumbWidth()
            assertTrue("Missing slider thumb", resting > 0)
            // Material extends the semantics bounds beyond both ends of the touchable track.
            val inset = bounds.width * 0.1f
            for ((x, page) in listOf(bounds.right - inset to 1, bounds.left + inset to 5)) {
                val time = SystemClock.uptimeMillis()
                fun touch(action: Int) {
                    val event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, x, bounds.center.y, 0)
                    val handled = (root as View).dispatchTouchEvent(event)
                    event.recycle()
                    assertTrue(handled)
                    frame { true }
                }
                val before = seeks.size
                touch(MotionEvent.ACTION_DOWN)
                repeat(12) { frame { true } }
                val held = thumbWidth()
                assertTrue("Thumb width $resting -> $held", held in 1 until resting)
                assertEquals(before, seeks.size)
                touch(MotionEvent.ACTION_UP)
                frame { seeks.size > before }
                assertEquals(page, seeks.last())
            }
            assertEquals(listOf(1, 5), seeks)
        }
    }

    @Test
    fun singlePageSliderCannotSeekPastTheEnd() {
        withUi(content = {
            ReaderPageSlider(page = 1, count = 1, rtl = false) { error("Single page seek") }
        }) { activity, frame, _ ->
            frame { true }
            val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
            val slider = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).single {
                SemanticsProperties.ProgressBarRangeInfo in it.config
            }.config
            assertTrue(SemanticsProperties.Disabled in slider)
            assertEquals(1f..1f, slider[SemanticsProperties.ProgressBarRangeInfo].range)
            slider.getOrNull(SemanticsActions.SetProgress)?.action?.invoke(2f)
        }
    }

    private fun RootForTest.control(label: String) = semanticsOwner.getAllSemanticsNodes(true).firstOrNull {
        SemanticsActions.OnClick in it.config &&
            (label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() ||
                it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == label })
    }

    private fun RootForTest.label(text: String) = semanticsOwner.getAllSemanticsNodes(false).firstOrNull {
        it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { value -> value.text == text }
    }

    private fun ComponentActivity.showHud(frame: (() -> Boolean) -> Unit): RootForTest {
        val root = window.decorView.allViews.filterIsInstance<RootForTest>().single()
        val view = root as View
        val time = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(time, time, action, view.width / 2f, view.height / 2f, 0)
            view.dispatchTouchEvent(event)
            event.recycle()
        }
        frame { root.control("章节目录") != null }
        return root
    }

    @Test
    fun cachedShortcutPathsSurviveWidthChangesAndRemounts() {
        val width = mutableStateOf(340.dp)
        withUi(content = {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.fillMaxSize().background(Color.White)) {
                    LibraryStrip(listOf(1, 2, 3, 4), {}, Modifier.width(width.value))
                }
            }
        }) { activity, frame, _ ->
            frame { true }
            val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
            val labels = listOf("历史", "本地", "追更", "图收")
            fun render(widthDp: Int, columns: Int): Bitmap {
                width.value = widthDp.dp
                frame { labels.map { root.control(it)!!.boundsInRoot.left }.distinct().size == columns }
                return Bitmap.createBitmap(360, 800, Bitmap.Config.ARGB_8888).also {
                    (root as View).draw(android.graphics.Canvas(it))
                }
            }
            val first = render(340, 4)
            assertEquals("no panel behind stamps", Color.White.toArgb(), first.getPixel(7, 50))
            assertTrue(root.control("历史")!!.boundsInRoot.height >= 88f)
            render(220, 2)
            render(130, 1)
            assertTrue("Drawing a stamp must not mutate its cached path", first.sameAs(render(340, 4)))
        }
    }

    @Test
    fun predictiveSearchClosesToDockButtonAndCancellationRestoresThePage() {
        val back = mutableStateOf(0f)
        val origin = androidx.compose.ui.geometry.Rect(28f, 44f, 92f, 108f)
        withUi(content = {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.fillMaxSize().background(Color.White)) {
                    Box(Modifier.offset(128.dp, 44.dp).size(64.dp).background(Color.Black, RoundedCornerShape(22.dp)))
                    FlowerSearchTransition(origin, { back.value }, Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxSize().background(Color.Red))
                    }
                }
            }
        }) { activity, frame, _ ->
            frame { true }
            val view = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single() as View
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            fun draw() {
                frame { true }
                view.draw(android.graphics.Canvas(bitmap))
            }
            repeat(60) { frame { true } }
            draw()
            assertEquals(Color.Red.toArgb(), bitmap.getPixel(350, 780))
            back.value = 1f
            draw()
            // Compare the anchor silhouette to the dock's rounded square, excluding the central search icon.
            var mismatched = 0
            for (y in 44 until 108) for (x in 28 until 92) {
                if (x in 47..73 && y in 63..89) continue
                val anchor = bitmap.getPixel(x, y) != Color.White.toArgb()
                val square = bitmap.getPixel(x + 100, y) != Color.White.toArgb()
                if (anchor != square) mismatched++
            }
            assertTrue("square mask differs by $mismatched pixels", mismatched < 64)
            back.value = .75f
            draw()
            assertTrue(bitmap.getPixel(180, 100) != Color.White.toArgb())
            assertEquals(Color.White.toArgb(), bitmap.getPixel(350, 780))
            // At the end of the morph, the diagonal and vertical radii match.
            back.value = .58f
            draw()
            val radius = (76 until bitmap.height).first { bitmap.getPixel(60, it) == Color.White.toArgb() } - 76
            val diagonal = (0 until 300).first { bitmap.getPixel(60 + it, 76 + it) == Color.White.toArgb() }
            assertEquals(radius.toFloat(), diagonal * 1.414214f, 2f)
            back.value = 0f
            draw()
            assertEquals(Color.Red.toArgb(), bitmap.getPixel(350, 780))
        }
    }

    @Test
    fun resumeButtonPointsRightAndTurnsOnceUnlessMotionIsReduced() {
        for (reduce in listOf(false, true)) {
            val palette = lightColorScheme()
            withUi(content = {
                CompositionLocalProvider(LocalDensity provides Density(1f), LocalReduceMotion provides reduce) {
                    MaterialTheme(colorScheme = palette) {
                        ContinueReadingBook("标题", "", null, {}, {}) {}
                    }
                }
            }) { activity, frame, _ ->
                frame { true }
                val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
                val button = root.control("继续阅读")!!.boundsInRoot
                fun render(): Bitmap {
                    val output = Bitmap.createBitmap(360, 200, Bitmap.Config.ARGB_8888)
                    (root as View).draw(android.graphics.Canvas(output))
                    return Bitmap.createBitmap(output, button.left.toInt(), button.top.toInt(),
                        button.width.toInt(), button.height.toInt())
                }
                val initial = render()
                val ink = palette.primary.toArgb()
                val y = initial.height / 6
                val left = (0 until initial.width).first { initial.getPixel(it, y) == ink }
                val right = (0 until initial.width).last { initial.getPixel(it, y) == ink }
                assertTrue("Flat left edge, rounded right edge: $left..$right", left + 2 < initial.width - 1 - right)
                repeat(5) { frame { true } }
                assertEquals(reduce, initial.sameAs(render()))
                repeat(50) { frame { true } }
                val still = render()
                repeat(10) { frame { true } }
                assertTrue(still.sameAs(render()))
            }
        }
    }

    @Test
    fun resumeCardKeepsTheParentGuttersAndInsetsArtworkEvenAbove480dp() {
        var coverLeft = -1f
        withUi(widthPx = 560, content = {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                ContinueReadingBook("续读标题", "进度", null, {}, {}, Modifier.padding(horizontal = 12.dp)) {
                    Box(Modifier.fillMaxSize().onGloballyPositioned { coverLeft = it.localToRoot(Offset.Zero).x })
                }
            }
        }) { activity, frame, _ ->
            frame { coverLeft >= 0 }
            val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
            assertEquals(12f, root.control("续读标题")!!.boundsInRoot.left, 0f)
            assertEquals(28f, coverLeft, 0f)
            assertEquals(536f, root.control("继续阅读")!!.boundsInRoot.right, 0f)
        }
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    private fun dockShape(tab: String) = when (tab) {
        "首页" -> MaterialShapes.Cookie12Sided
        "收藏" -> MaterialShapes.Square
        "发现" -> MaterialShapes.Sunny
        "分类" -> MaterialShapes.Clover4Leaf
        else -> MaterialShapes.Circle // Extra target in the five-tab width test.
    }

    @Test
    fun dockEndsFollowTheOuterCircleEvenOnNarrowTabs() {
        val names = listOf("首页", "收藏", "发现", "分类", "追更")
        val referenceArcs = mutableMapOf<Pair<Int, Boolean>, List<Int>>()
        for ((width, count) in listOf(320 to 5, 320 to 4, 412 to 4, 360 to 4)) {
            val density = if (count == 5) 2.625f else 2f
            val palette = if (count == 5) darkColorScheme() else lightColorScheme()
            val pixels = (width * density).toInt()
            val tabs = names.take(count)
            val direction = mutableStateOf(LayoutDirection.Ltr)
            withUi(widthPx = pixels, content = {
                CompositionLocalProvider(
                    LocalDensity provides Density(density, 2f),
                    LocalLayoutDirection provides direction.value,
                ) {
                    MaterialTheme(colorScheme = palette) {
                        Box(Modifier.fillMaxSize().background(palette.surfaceContainerLow)) {
                            FloatingNavigation(tabs, tabs[1], {}, { it }, shape = ::dockShape, onSearch = {}) { _, _ -> }
                        }
                    }
                }
            }) { activity, frame, _ ->
                frame { true }
                val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
                for (layout in LayoutDirection.entries) {
                    direction.value = layout
                    frame { (root.control("搜索")!!.boundsInRoot.center.x > pixels / 2) == (layout == LayoutDirection.Ltr) }
                    val cells = tabs.map { root.control(it)!!.boundsInRoot }.sortedBy { it.left }
                    val search = root.control("搜索")!!.boundsInRoot
                    assertEquals(layout == LayoutDirection.Ltr, search.left > cells.last().right)
                    assertTrue("$width $cells $search", (cells + search).all { it.width >= 48 * density && it.height >= 48 * density })
                    val margin = when { count == 5 -> 0; width == 320 -> 4; else -> 12 } * density
                    val pad = with(Density(density)) { 4.dp.roundToPx() }
                    assertEquals(margin, minOf(cells.first().left - pad, search.left), 1f)
                    assertEquals(pixels - margin, maxOf(cells.last().right + pad, search.right), 1f)
                    val expected = when (width) { 320 -> 48; 360 -> 54; else -> 67 }
                    assertEquals(expected * density, cells.first().width, 1f)
                    val bitmap = Bitmap.createBitmap(pixels, 800, Bitmap.Config.ARGB_8888)
                    (root as View).draw(android.graphics.Canvas(bitmap))
                    fun sample(x: Float, y: Float) = bitmap.getPixel(x.toInt(), y.toInt())
                    val y = cells.first().center.y
                    assertEquals(palette.surfaceContainerHigh.toArgb(), sample(cells.first().left - pad / 2f, y))
                    assertEquals(palette.surfaceContainerHigh.toArgb(), sample(cells.first().center.x, y))
                    val selected = root.control(tabs[1])!!.boundsInRoot
                    if (count == 4) {
                        val layouts = mutableListOf<TextLayoutResult>()
                        root.label(tabs[1])!!.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
                        assertFalse("$width $layout", layouts.single().hasVisualOverflow)
                    }
                    val half = cells.first().width / 2
                    val iconX = if (layout == LayoutDirection.Ltr) selected.left + half else selected.right - half
                    assertEquals(palette.tertiary.toArgb(), sample(iconX, selected.top + 6 * density))
                    assertEquals(palette.surfaceContainerLow.toArgb(), sample(pixels / 2f, 750f))
                    // Measure the single outer capsule, including its 4dp padding.
                    for (left in listOf(true, false)) {
                        val cell = if (left) cells.first() else cells.last()
                        val radius = cell.height.toInt() / 2 + pad
                        val fill = bitmap.getPixel(cell.center.x.toInt(), cell.center.y.toInt())
                        val arc = List(radius) { y ->
                            (0 until radius).count { x ->
                                val px = if (left) cell.left.toInt() - pad + x else cell.right.toInt() + pad - 1 - x
                                bitmap.getPixel(px, cell.top.toInt() - pad + y) != fill
                            }
                        }
                        val ideal = radius * radius * (1 - Math.PI / 4)
                        assertEquals("$width $layout left=$left", ideal, arc.sum().toDouble(), radius * 1.5)
                        // At equal density the 48dp, 54dp and 67dp ends must match scanline by scanline.
                        val reference = referenceArcs.getOrPut(radius to left) { arc }
                        assertEquals("$width $layout left=$left", reference, arc)
                    }
                }
            }
        }
    }

    @Test
    fun connectedTabsKeepLargeLabelsInReachAndSelectOnlyTheTappedButton() {
        val tabs = listOf("首页", "收藏", "发现", "分类")
        val selected = mutableStateOf(tabs.first())
        val changes = mutableListOf<String>()
        withUi(content = {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                FloatingNavigation(tabs, selected.value, { changes += it; selected.value = it }, { it },
                    shape = ::dockShape, onSearch = { error("Tab selected search") }) { _, _ -> }
            }
        }) { activity, frame, _ ->
            frame { true }
            val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
            frame { root.control("分类") != null }
            val cells = tabs.map { root.control(it)!!.boundsInRoot }
            assertEquals(16f, cells.first().left, 0f)
            assertEquals(94f, cells.first().width, 0f)
            assertTrue(cells.drop(1).all { it.width == 54f })
            assertTrue(cells.all { it.width >= 48 && it.height >= 48 })
            val search = root.control("搜索")!!.boundsInRoot
            assertTrue(search.left - cells.last().right >= 8 && search.width >= 48)
            assertTrue("selected pill must expand: $cells", cells.first().width > cells[1].width)
            fun assertLabel(selected: String) {
                assertEquals(listOf(selected), tabs.filter { root.label(it) != null })
                val layouts = mutableListOf<TextLayoutResult>()
                root.label(selected)!!.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
                assertFalse(selected, layouts.single().hasVisualOverflow)
            }
            assertLabel("首页")
            for (tab in tabs.drop(1)) {
                val target = root.control(tab)!!
                assertTrue(target.config[SemanticsActions.OnClick].action!!.invoke())
                repeat(32) { frame { true } }
                assertTrue(root.control(tab)!!.config[SemanticsProperties.Selected])
                assertTrue(tabs.all { root.control(it)!!.boundsInRoot.width >= 48 })
                assertLabel(tab)
            }
            assertEquals(tabs.drop(1), changes)
        }
    }

    @Test
    fun fiveTabsFitANarrowDockWithSearchAndAccessibleNames() {
        val tabs = listOf("首页", "收藏", "发现", "分类", "追更")
        withUi(content = {
            CompositionLocalProvider(LocalDensity provides Density(1f, 2f)) {
                FloatingNavigation(tabs, tabs.last(), {}, { it }, shape = ::dockShape,
                    modifier = Modifier.width(320.dp), onSearch = {}) { _, _ -> }
            }
        }) { activity, frame, _ ->
            frame { true }
            val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
            val cells = (tabs + "搜索").map { root.control(it)!!.boundsInRoot }
            assertTrue(cells.all { it.width >= 48 && it.height >= 48 && it.right <= 320 })
            assertTrue(cells.dropLast(1).zipWithNext().all { (left, right) -> right.left == left.right })
            assertEquals(12f, cells.last().left - cells[tabs.lastIndex].right, 0f) // Tray padding + gap
            assertEquals(64f, cells.last().width, 0f)
            assertTrue(root.control("追更")!!.config[SemanticsProperties.Selected])
            assertTrue(tabs.none { root.label(it) != null })
        }
    }

    @Test
    fun sharedCoverKeepsItsRoundCornersWhileFlyingInBothDirections() {
        val detail = mutableStateOf(false)
        lateinit var shared: SharedTransitionScope
        withUi(content = {
            SharedTransitionLayout(Modifier.fillMaxSize().background(Color.White)) {
                shared = this
                AnimatedContent(detail.value, Modifier.fillMaxSize(), contentAlignment = Alignment.TopStart) { large ->
                    CompositionLocalProvider(
                        LocalDensity provides Density(1f),
                        LocalSharedTransitionScope provides shared,
                        LocalAnimatedVisibilityScope provides this,
                    ) {
                        Box(Modifier.fillMaxSize()) {
                            val side = if (large) 164.dp else 80.dp
                            Box(Modifier.size(side)) {
                                Box(Modifier.sharedComicCover("same").fillMaxSize().background(Color.Red))
                            }
                            Box(Modifier.offset(y = 200.dp).sharedContainer("section", RoundedCornerShape(24.dp))
                                .size(side).background(Color.Blue))
                        }
                    }
                }
            }
        }) { activity, frame, _ ->
            frame { true }
            val view = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single() as View
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            for (large in listOf(true, false)) {
                detail.value = large
                frame { shared.isTransitionActive }
                repeat(5) {
                    frame { true }
                    view.draw(canvas)
                    assertEquals("cover absent", Color.Red.toArgb(), bitmap.getPixel(32, 32))
                    assertEquals("square corner during flight", Color.White.toArgb(), bitmap.getPixel(1, 1))
                    val container = bitmap.getPixel(32, 232)
                    assertTrue("container absent $container", android.graphics.Color.blue(container) > android.graphics.Color.red(container))
                    assertEquals("container clip", Color.White.toArgb(), bitmap.getPixel(3, 203))
                }
                frame { !shared.isTransitionActive }
            }
        }
    }

    @Test
    fun sharedCoverKeepsAllFourCornersAcrossPortraitAndWideBounds() = checkCoverFlight(displaced = false)

    @Test
    fun favoriteCoverMovesDownAndWidensWithoutASecondOverlayClip() = checkCoverFlight(displaced = true)

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    private fun checkCoverFlight(displaced: Boolean) {
        fun origin(portrait: Boolean) = when {
            !displaced -> DpOffset.Zero
            portrait -> DpOffset(16.dp, 168.dp)
            else -> DpOffset(12.dp, 324.dp)
        }
        val detail = mutableStateOf(true)
        val covers = mutableMapOf<Boolean, SharedTransitionScope.SharedContentState>()
        lateinit var shared: SharedTransitionScope
        withUi(content = {
            MaterialExpressiveTheme {
                SharedTransitionLayout(Modifier.fillMaxSize().background(Color.White)) {
                    shared = this
                    AnimatedContent(detail.value, Modifier.fillMaxSize(), contentAlignment = Alignment.TopStart) { portrait ->
                        CompositionLocalProvider(
                            LocalDensity provides Density(1f),
                            LocalSharedTransitionScope provides shared,
                            LocalAnimatedVisibilityScope provides this,
                        ) {
                            Box(Modifier.fillMaxSize()) {
                                val bounds = if (portrait) Modifier.size(112.dp, 158.dp) else Modifier.size(336.dp, 210.dp)
                                val position = origin(portrait)
                                Box(Modifier.offset(position.x, position.y).then(bounds)) {
                                    val state = checkNotNull(rememberSharedCoverState("book"))
                                    SideEffect { covers[portrait] = state }
                                    Box(Modifier.sharedComicCover(state).fillMaxSize().background(Color.Red))
                                }
                            }
                        }
                    }
                }
            }
        }) { activity, frame, _ ->
            frame { true }
            val view = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single() as View
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            for (portrait in listOf(false, true)) {
                detail.value = portrait
                frame { shared.isTransitionActive }
                var middle = 0
                val startedAt = main.scheduler.currentTime
                frame {
                    view.draw(canvas)
                    val red = Color.Red.toArgb()
                    val top = if (displaced) (0 until view.height).first { bitmap.getPixel(64, it) == red } else 0
                    val bottom = (view.height - 1 downTo 0).first { bitmap.getPixel(64, it) == red }
                    val left = if (displaced) (0 until view.width).first { bitmap.getPixel(it, top + 64) == red } else 0
                    val right = (view.width - 1 downTo 0).first { bitmap.getPixel(it, top + 64) == red }
                    assertEquals(red, bitmap.getPixel(left + 1, top + 64))
                    assertEquals(red, bitmap.getPixel(left + 64, top + 1))
                    val width = right - left + 1
                    if (width in 130..315 && (!displaced || top in 180..312)) {
                        val target = covers.getValue(portrait)
                        assertTrue(target.isMatchFound)
                        assertNull("Redundant overlay clip at ($left,$top), width=$width", target.clipPathInOverlay)
                        middle++
                    }
                    for (x in listOf(left + 2, right - 2)) for (y in listOf(top + 2, bottom - 2)) {
                        assertEquals("portrait=$portrait right=$right bottom=$bottom corner=($x,$y)",
                            Color.White.toArgb(), bitmap.getPixel(x, y))
                    }
                    if (!shared.isTransitionActive) {
                        assertEquals(if (portrait) 112 else 336, width)
                        assertEquals(if (portrait) 158 else 210, bottom - top + 1)
                        assertEquals(origin(portrait), DpOffset(left.dp, top.dp))
                    }
                    !shared.isTransitionActive
                }
                assertTrue("缺少飞行中段帧", middle >= 3)
                val elapsed = main.scheduler.currentTime - startedAt
                assertTrue("224px cover transition took ${elapsed}ms", elapsed < 500)
            }
        }
    }

    @Test
    fun modeMenuExposesOneSelectionAndUpdatesTheToolbar() {
        val haptics = RecordingHaptics()
        withLiveReader(haptics = haptics) { activity, frame ->
            val root = activity.showHud(frame)
            assertEquals(listOf("tap"), haptics.events)
            assertTrue(root.control("向右分页")!!.config[SemanticsActions.OnClick].action!!.invoke())
            fun popup() = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
                .filterIsInstance<RootForTest>().firstOrNull { it.control("向下连续") != null }
            frame { popup() != null }
            val menu = checkNotNull(popup())
            val modes = menu.semanticsOwner.getAllSemanticsNodes(true).filter { SemanticsProperties.Selected in it.config }
            assertEquals(ReaderMode.entries.size, modes.size)
            assertEquals(menu.control("向右分页")!!.id, modes.single { it.config[SemanticsProperties.Selected] }.id)
            assertTrue(menu.control("向左分页")!!.config[SemanticsActions.OnClick].action!!.invoke())
            frame { popup() == null && root.control("向左分页") != null }
            assertEquals(listOf("tap", "tap", "select"), haptics.events)
        }
    }

    @Test
    fun retryingAnImageDoesNotAlsoToggleTheHud() {
        onRequest = { throw java.io.IOException("断网") }
        val haptics = RecordingHaptics()
        withLiveReader(haptics = haptics) { activity, frame ->
            val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
            val view = root as View
            frame { root.control("重试第 1 页") != null }
            val at = root.control("重试第 1 页")!!.boundsInRoot.center
            onRequest = {}
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, at.x, at.y, 0)
                view.dispatchTouchEvent(event)
                event.recycle()
                frame { true }
            }
            repeat(32) { frame { true } } // Let any pending double-tap timeout expire.
            assertNull(root.control("重试第 1 页"))
            assertEquals(listOf("tap"), haptics.events)
            assertNull(root.control("章节目录"))
            frame {
                root.semanticsOwner.getAllSemanticsNodes(false).any {
                    "第 1 页" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                }
            }
            activity.showHud(frame)
            assertEquals(listOf("tap", "tap"), haptics.events)
        }
    }

    @Test
    fun zoomAndQuickCollectSignalOnceAndCancelledSwipeDoesNotCollect() {
        runBlocking {
            settings.update { it.copy(enableLongPressToZoom = true, quickCollectImage = QuickCollectImageMode.SWIPE) }
        }
        val haptics = RecordingHaptics()
        withLiveReader(haptics = haptics) { activity, frame ->
            val view = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single() as View
            fun gesture(hold: Int, end: Int) {
                val down = SystemClock.uptimeMillis()
                fun send(action: Int, y: Float) {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, view.width / 2f, y, 0)
                    view.dispatchTouchEvent(event)
                    event.recycle()
                    frame { true }
                }
                send(MotionEvent.ACTION_DOWN, 200f)
                repeat(hold) { frame { true } }
                send(MotionEvent.ACTION_MOVE, 440f)
                send(end, 440f)
            }
            gesture(1, MotionEvent.ACTION_CANCEL)
            assertTrue(haptics.events.isEmpty())
            gesture(30, MotionEvent.ACTION_UP)
            assertEquals(listOf("long"), haptics.events)
            gesture(1, MotionEvent.ACTION_UP)
            assertEquals(listOf("long", "select"), haptics.events)
            frame { runBlocking { db.imageFavoriteDao().observeComics().first().isNotEmpty() } }
        }
    }

    @Test
    fun toolbarSeparatesCanvasAndTimedPageTurnLabelsOnOneLine() {
        val haptics = RecordingHaptics()
        withLiveReader(haptics = haptics) { activity, frame ->
            val root = activity.showHud(frame)
            fun singleLine(label: String) {
                val node = checkNotNull(root.label(label)) { label }
                val layouts = mutableListOf<TextLayoutResult>()
                assertTrue(node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
                val layout = layouts.single()
                assertEquals(label, 1, layout.lineCount)
                assertFalse(label, layout.layoutInput.softWrap)
                assertEquals(label, 1, layout.layoutInput.maxLines)
                assertFalse(label, layout.isLineEllipsized(0))
                assertEquals(label, label.length, layout.getLineEnd(0, visibleEnd = true))
                assertEquals(label, layout.size.width.toFloat(), node.boundsInRoot.width, 1f)
                assertEquals(label, layout.size.height.toFloat(), node.boundsInRoot.height, 1f)
            }
            listOf("单页操作", "向右分页", "标准画布", "自动翻页", "自动旋转").forEach(::singleLine)
            assertTrue(root.control("标准画布")!!.config[SemanticsActions.OnClick].action!!.invoke())
            frame { root.control("原生画布") != null }
            singleLine("原生画布")
            haptics.events.clear()
            vm.auto(1)
            frame { root.control("暂停翻页") != null }
            singleLine("暂停翻页")
            frame { (vm.state.value as? ReaderState.Reading)?.page == 2 }
            assertTrue(haptics.events.isEmpty())
            assertTrue(root.control("暂停翻页")!!.config[SemanticsActions.OnClick].action!!.invoke())
            frame { root.control("自动翻页") != null }
            assertEquals(listOf("tap"), haptics.events)
            // A second row must not push the page slider under the floating undo button.
            assertTrue(vm.actions.removal.stage(setOf("reader-page"), 15_000) { error("undo expected") })
            frame { root.control("撤销") != null }
            val undo = root.control("撤销")!!
            val slider = root.semanticsOwner.getAllSemanticsNodes(true).single {
                "阅读页码" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            }
            val buttonBounds = undo.boundsInRoot
            assertTrue(undo.config[SemanticsActions.OnClick].action!!.invoke())
            assertTrue("$buttonBounds vs ${slider.boundsInRoot}", buttonBounds.bottom <= slider.boundsInRoot.top)
        }
    }

    @Test
    fun panelCloseButtonsChangeShapeAndRecoverAfterCancelledPress() {
        val haptics = RecordingHaptics()
        withLiveReader(haptics = haptics) { activity, frame ->
            val root = activity.showHud(frame)
            val view = root as View
            fun frames(count: Int) = repeat(count) { frame { true } }
            for (title in listOf("阅读设置", "章节目录", "章节评论")) {
                haptics.events.clear()
                assertTrue(root.control(title)!!.config[SemanticsActions.OnClick].action!!.invoke())
                frames(40)
                // A cancelled press should morph the text button, then leave the same panel open.
                val close = checkNotNull(root.control("关闭"))
                val initial = close.cornerRadius()
                val down = SystemClock.uptimeMillis()
                val at = close.boundsInRoot.center
                fun touch(action: Int) {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, at.x, at.y, 0)
                    view.dispatchTouchEvent(event)
                    event.recycle()
                    frames(24)
                }
                touch(MotionEvent.ACTION_DOWN)
                assertTrue("$title close button did not morph", root.control("关闭")!!.cornerRadius() < initial)
                touch(MotionEvent.ACTION_CANCEL)
                assertEquals(initial, root.control("关闭")!!.cornerRadius(), .5f)
                assertEquals(listOf("tap"), haptics.events)
                assertTrue(root.control("关闭")!!.config[SemanticsActions.OnClick].action!!.invoke())
                frame { root.control("关闭") == null }
                assertEquals(listOf("tap", "tap"), haptics.events)
            }
        }
    }

    @Test
    fun panelsSlideInsideSafeInsetsAndRetainContentUntilExit() {
        withLiveReader { activity, frame ->
            val root = activity.showHud(frame)
            val view = root as View
            val top = 56
            val bottom = 36
            val margin = 12f * view.resources.displayMetrics.density
            view.dispatchApplyWindowInsets(WindowInsets.Builder()
                .setInsets(WindowInsets.Type.statusBars(), Insets.of(0, top, 0, 0))
                .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, bottom))
                .setVisible(WindowInsets.Type.systemBars(), true).build())
            fun frames(count: Int) = repeat(count) { frame { true } }
            frames(3)
            for (title in listOf("阅读设置", "章节目录", "章节评论")) {
                fun panel() = root.semanticsOwner.getAllSemanticsNodes(false).singleOrNull {
                    it.config.getOrNull(SemanticsProperties.PaneTitle) == title
                }
                assertTrue(root.control(title)!!.config[SemanticsActions.OnClick].action!!.invoke())
                frames(7)
                val entering = checkNotNull(panel()).positionInRoot.x
                frames(16)
                val bounds = checkNotNull(panel()).boundsInRoot
                assertTrue("$title entering $entering -> $bounds", entering > bounds.left)
                assertEquals(top + margin, bounds.top, 1f)
                assertEquals(view.height - bottom - margin, bounds.bottom, 1f)
                assertTrue(root.control("关闭")!!.config[SemanticsActions.OnClick].action!!.invoke())
                frames(6)
                assertTrue("$title leaving", checkNotNull(panel()).positionInRoot.x > bounds.left)
                assertNotNull(root.control("关闭"))
                frames(14)
                assertNull(panel())
            }
        }
    }

    @Test
    fun reducedMotionShowsAndHidesPanelWithoutSliding() {
        withLiveReader(reduce = true) { activity, frame ->
            val root = activity.showHud(frame)
            assertTrue(root.control("阅读设置")!!.config[SemanticsActions.OnClick].action!!.invoke())
            repeat(3) { frame { true } }
            val button = checkNotNull(root.control("关闭"))
            assertFalse(button.boundsInRoot.isEmpty)
            assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
            repeat(3) { frame { true } }
            assertNull(root.control("关闭"))
        }
    }

    @Test
    fun predictiveBackCancelsWithoutClosingThenDismissesDrawerBeforeHud() {
        withLiveReader { activity, awaitUi ->
            val root = activity.showHud(awaitUi)
            fun menu() = root.control("章节目录")
            assertTrue(checkNotNull(menu()).config[SemanticsActions.OnClick].action?.invoke() == true)
            awaitUi { volume.listener == null }
            repeat(22) { awaitUi { true } }
            fun panelX() = checkNotNull(root.label("章节目录")).positionInRoot.x
            val start = panelX()
            val back = activity.onBackPressedDispatcher
            back.dispatchOnBackStarted(BackEventCompat(0f, 80f, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(100f, 80f, .7f, BackEventCompat.EDGE_LEFT))
            awaitUi { volume.listener == null }
            awaitUi { panelX() > start }
            back.dispatchOnBackCancelled()
            awaitUi { menu() != null && panelX() == start }
            assertNull(volume.listener)
            back.dispatchOnBackStarted(BackEventCompat(0f, 80f, 0f, BackEventCompat.EDGE_LEFT))
            back.dispatchOnBackProgressed(BackEventCompat(90f, 80f, .6f, BackEventCompat.EDGE_LEFT))
            awaitUi { panelX() > start }
            val release = panelX()
            back.onBackPressed()
            awaitUi { volume.listener != null }
            assertTrue("No jump back on commit", panelX() >= release)
            assertTrue(menu() != null)
            back.onBackPressed()
            awaitUi { menu() == null }
            assertFalse(activity.isFinishing)
        }
    }

    @Test
    fun imageScriptEditorKeepsMonospaceLinesAndDiscardsCancelledDraft() {
        val original = runBlocking { settings.current().customImageProcessing }
        withUi(content = { ReaderSettings(settings, "id", "reader_test", {}) }) { activity, frame, _ ->
            frame { true }
            val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
            frame { root.control("编辑图片处理脚本") != null }
            assertTrue(root.control("编辑图片处理脚本")!!.config[SemanticsActions.OnClick].action!!.invoke())
            fun dialog() = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
                .filterIsInstance<RootForTest>().firstOrNull { it.control("恢复默认") != null }
            frame { dialog() != null }
            val editor = checkNotNull(dialog())
            fun field() = editor.semanticsOwner.getAllSemanticsNodes(true).single { SemanticsActions.SetText in it.config }
            val draft = AnnotatedString("function processImage(image) {\n  return image\n}")
            assertTrue(field().config[SemanticsActions.SetText].action!!.invoke(draft))
            frame { field().config[SemanticsProperties.EditableText].text == draft.text }
            editor.measureAndLayoutForTest()
            val layouts = mutableListOf<TextLayoutResult>()
            field().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts)
            assertEquals(FontFamily.Monospace, layouts.single().layoutInput.style.fontFamily)
            assertTrue(layouts.single().lineCount >= 3)
            assertTrue(editor.control("取消")!!.config[SemanticsActions.OnClick].action!!.invoke())
            frame { dialog() == null }
            assertEquals(original, runBlocking { settings.current().customImageProcessing })
        }
    }

    @Test
    fun groupedReaderChoicesWriteOnlyTheSelectedScope() {
        withLiveReader { activity, frame ->
            val root = activity.showHud(frame)
            assertTrue(root.control("阅读设置")!!.config[SemanticsActions.OnClick].action!!.invoke())
            frame { root.control("滑动") != null }
            assertNotNull(root.label("正在修改 · 全局"))
            assertNotNull(root.label("手势与缩放"))
            assertTrue(root.control("滑动")!!.config[SemanticsActions.OnClick].action!!.invoke())
            frame { (vm.state.value as? ReaderState.Reading)?.config?.quickCollect == QuickCollectImageMode.SWIPE }
            runBlocking {
                val stored = settings.settings.first()
                assertEquals(QuickCollectImageMode.SWIPE, stored.quickCollectImage)
                assertTrue(stored.comicSpecificSettings.isEmpty())
                assertTrue(stored.deviceSpecificSettings.isEmpty())
            }
        }
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    private fun withLiveReader(
        reduce: Boolean = false,
        haptics: ReVeneraHaptics = RecordingHaptics(),
        test: (ComponentActivity, (() -> Boolean) -> Unit) -> Unit,
    ) {
        // Real Room and QuickJS I/O must finish before the virtual UI frame clock starts.
        runBlocking { open() }
        withUi(content = {
            CompositionLocalProvider(LocalReduceMotion provides reduce, LocalReVeneraHaptics provides haptics) {
                MaterialExpressiveTheme {
                    ReaderRoute("reader_test", "id", 1, 1, 2, {}, vm)
                }
            }
        }) { activity, awaitUi, _ ->
            awaitUi { volume.listener != null }
            test(activity, awaitUi)
        }
    }

    private fun withUi(
        widthPx: Int = 360,
        content: @Composable () -> Unit,
        test: (ComponentActivity, (() -> Boolean) -> Unit, Recomposer) -> Unit,
    ) {
        Dispatchers.setMain(StandardTestDispatcher(main.scheduler))
        val clock = BroadcastFrameClock()
        val ui = StandardTestDispatcher(main.scheduler) + clock
        val recomposer = Recomposer(ui)
        val runner = CoroutineScope(ui).launch { recomposer.runRecomposeAndApplyChanges() }
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val root = activity.window.decorView
        fun awaitUi(ready: () -> Boolean) {
            repeat(240) {
                main.scheduler.advanceTimeBy(16)
                Snapshot.sendApplyNotifications()
                clock.sendFrame(main.scheduler.currentTime * 1_000_000L)
                main.scheduler.runCurrent()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                root.measure(
                    View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
                )
                root.layout(0, 0, widthPx, 800)
                root.allViews.filterIsInstance<RootForTest>().forEach { it.measureAndLayoutForTest() }
                if (ready()) return
                Thread.yield()
            }
            error("UI did not settle in " + vm.state.value)
        }
        try {
            activity.setContent(recomposer, content)
            test(activity, ::awaitUi, recomposer)
            controller.pause()
            awaitUi { volume.listener == null }
            assertFalse(volume.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN)))
        } finally {
            controller.stop().destroy()
            recomposer.cancel()
            runner.cancel()
            main.scheduler.runCurrent()
        }
    }

    @Test
    fun closingSharedDecodedImageDoesNotRecycleIt() = runBlocking {
        val bitmap = Bitmap.createBitmap(2, 3, Bitmap.Config.ARGB_8888)
        val pages = ChapterPages(this, listOf(ComicImage("bitmap"))) { ReaderImageHandle.DecodedBitmap(bitmap) }
        val (_, page) = pages.bindFirst()
        assertSame(bitmap, page.bitmap)
        pages.close()
        assertFalse(bitmap.isRecycled)
    }
}
