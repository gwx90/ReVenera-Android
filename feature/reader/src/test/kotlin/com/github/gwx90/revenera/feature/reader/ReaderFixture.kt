package com.github.gwx90.revenera.feature.reader

import android.content.Context
import android.os.Looper
import androidx.compose.runtime.snapshots.Snapshot
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import coil3.disk.DiskCache
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.ReaderConfigResolver
import com.github.gwx90.revenera.core.image.BitmapImageCanvasBridge
import com.github.gwx90.revenera.core.image.ImageDownloader
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.jsengine.ComicSourceParser
import com.github.gwx90.revenera.core.jsengine.JsMessageDispatcher
import com.github.gwx90.revenera.core.jsengine.QuickJsRuntime
import com.github.gwx90.revenera.core.jsengine.QuickJsWorkerPool
import com.github.gwx90.revenera.core.model.ReadEpisodesCodec
import com.github.gwx90.revenera.core.network.CloudflareChallengeCoordinator
import com.github.gwx90.revenera.core.network.MemoryResponseCache
import com.github.gwx90.revenera.core.network.OkHttpClientProvider
import com.github.gwx90.revenera.core.network.ReVeneraHttpClient
import com.github.gwx90.revenera.core.network.RoomCookieJar
import java.time.Duration
import java.util.Base64
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
internal abstract class ReaderFixture {
    protected fun marks(vararg ids: String) = ids.map { checkNotNull(ReadEpisodesCodec.idKey(it)) }.toSet()

    protected val context = ApplicationProvider.getApplicationContext<Context>()
    protected val main = UnconfinedTestDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    protected val db = DatabaseModule.provideDatabase(context)
    protected var favoriteDao = db.imageFavoriteDao()
    protected val history = HistoryRepository(db.historyDao())
    protected val preferences = context.cacheDir.resolve("reader.preferences_pb")
    protected val settings = AppSettingsStore(PreferenceDataStoreFactory.create(scope = scope) { preferences })
    protected val png = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=",
    )
    protected val cancelled = Channel<Call>(Channel.UNLIMITED)
    protected var onRequest: (Call) -> Unit = {}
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
    protected val cache = DiskCache.Builder().directory(context.cacheDir.resolve("originals").toOkioPath())
        .maxSizeBytes(1024 * 1024).build()
    protected val downloader = ImageDownloader(http, sources, pool, canvas) { cache }
    protected val volume = ReaderVolumeKeyBus()
    protected val store = ViewModelStore()
    protected var entryState = SavedStateHandle()
        private set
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
    protected val vm get() = provider[ReaderViewModel::class]

    protected fun newEntry() {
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

    protected suspend fun install(chapters: String = "{A: {a:'A'}, B: {b:'B', c:'C'}}"): ComicSource {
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

    protected suspend fun open(): ReaderState.Reading {
        install()
        vm.start("reader_test", "id", 1, 1, 2)
        return awaitChapter()
    }

    protected suspend fun awaitChapter(): ReaderState.Reading = withTimeout(10000) {
        val state = vm.state.first { it !is ReaderState.Loading }
        check(state is ReaderState.Reading) { state.toString() }
        state
    }

    protected suspend fun awaitProgress(ep: Int, page: Int) = withTimeout(5000) {
        history.observeAll().first { it.singleOrNull()?.let { row -> row.ep == ep && row.page == page } == true }.single()
    }

    protected suspend fun assertFavorite(author: String, tags: List<String>) {
        vm.favorite(1)
        assertEquals("已收藏图片", withTimeout(5000) { vm.messages.first() })
        val comic = db.imageFavoriteDao().observeComics().first().single().toModel()
        assertEquals(author, comic.author)
        assertEquals(tags, comic.tags)
    }

    protected suspend fun ChapterPages.bindFirst(releaseView: () -> Unit = {}): Pair<AutoCloseable, PageImage> {
        val ready = CompletableDeferred<PageImage?>()
        val binding = bind(1, releaseView) { ready.complete(it) }
        return binding to checkNotNull(withTimeout(5000) { ready.await() })
    }
}
