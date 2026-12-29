package com.github.gwx90.revenera.feature.settings

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.database.entity.FavoriteItemEntity
import com.github.gwx90.revenera.core.database.entity.HistoryEntity
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.storage.SyncAction
import dagger.Lazy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import mockwebserver3.*
import okio.Buffer
import okio.ByteString
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WebDavStartupTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val db = DatabaseModule.provideDatabase(app)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private fun prefs(name: String) = PreferenceDataStoreFactory.create(scope = scope) {
        app.filesDir.resolve("$name.preferences_pb")
    }
    private val settings = AppSettingsStore(prefs("settings"))
    private val implicit = ImplicitDataStore(prefs("implicit"))
    private val book = FavoriteItemEntity("在读", "id", "jm", "书", coverPath = "", addedTime = "2026-12-27 01:30:00")
    @Volatile private var version = 7
    @Volatile private var file: ByteString? = null
    @Volatile private var unavailable = false
    @Volatile private var responseGate: CountDownLatch? = null
    private val server = MockWebServer().apply {
        dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = when (request.method) {
                "PROPFIND" -> if (unavailable) MockResponse.Builder().code(503).build() else MockResponse.Builder().code(207).body("""
                    <D:multistatus xmlns:D="DAV:"><D:response><D:href>/dav/1-$version.venera</D:href></D:response></D:multistatus>
                """.trimIndent()).build()
                "PUT" -> {
                    responseGate?.await(5, TimeUnit.SECONDS)
                    file = request.body
                    MockResponse.Builder().code(201).build()
                }
                "GET" -> {
                    responseGate?.await(5, TimeUnit.SECONDS)
                    MockResponse.Builder().body(Buffer().write(checkNotNull(file))).build()
                }
                else -> MockResponse.Builder().code(405).build()
            }
        }
        start()
    }
    private var watcher: Job? = null
    private fun startup() = WebDavStartup(app, settings, implicit, Lazy { db },
        Lazy { error("不应初始化漫画源") }, Lazy { error("不应加载脚本") })

    @After fun close() = runBlocking {
        responseGate?.countDown()
        scope.coroutineContext.job.cancelAndJoin()
        db.close()
        server.close()
    }

    private suspend fun configure(local: Int = version) {
        settings.update { it.copy(webdav = listOf(server.url("/dav/").toString(), "reader", "sample"),
            dataVersion = local, proxy = "direct") }
    }

    private suspend fun restart(): WebDavStartup {
        watcher?.cancelAndJoin()
        val startup = startup()
        watcher = scope.launch { startup.watch() }
        withTimeout(5000) { startup.state.first { it.isNotEmpty() } }
        assertEquals("PROPFIND", server.takeRequest(2, TimeUnit.SECONDS)?.method)
        return startup
    }

    private suspend fun pendingChange(previous: String? = null) = withTimeout(3000) {
        implicit.webdavPendingUpload.first { it != null && it != previous }
    }

    private suspend fun assertNoEcho() {
        assertNull(server.takeRequest(5500, TimeUnit.MILLISECONDS))
        assertNull(implicit.webdavPendingUpload.first())
    }

    private suspend fun prepareRemote() {
        version = 104
        configure()
        val startup = startup()
        startup.sync(startup.client(settings.current()), SyncAction.UPLOAD)
        assertEquals("PROPFIND", server.takeRequest(2, TimeUnit.SECONDS)?.method)
        assertEquals("PUT", server.takeRequest(2, TimeUnit.SECONDS)?.method)
        configure(104)
    }

    @Test fun startupChecksOnceAndCoalescesLibraryAndSearchChanges() = runBlocking {
        configure()
        assertEquals("云端没有更新的备份", restart().state.value)
        val row = HistoryEntity("1", "jm", "book", cover = "", updatedAt = 37, eid = "b")
        db.historyDao().upsert(row)
        settings.addSearchHistory("book")
        db.historyDao().upsert(row.copy(page = 3))
        assertEquals("PROPFIND", server.takeRequest(10, TimeUnit.SECONDS)?.method)
        val upload = checkNotNull(server.takeRequest(3, TimeUnit.SECONDS))
        assertEquals("PUT", upload.method)
        assertTrue(upload.target.endsWith("-8.venera"))
        withTimeout(3000) { settings.settings.first { it.dataVersion == 8 } }
        assertEquals(3, server.requestCount)
    }

    @Test fun newerRemoteAfterAutoUploadConflictMustNotEraseFavoriteOnRestart() = runBlocking {
        prepareRemote()
        val first = restart()
        version = 105
        db.favoriteDao().addItemAtomic(book)
        assertEquals("PROPFIND", server.takeRequest(10, TimeUnit.SECONDS)?.method)
        withTimeout(3000) { first.state.first { it.contains("云端版本较新") } }
        val change = pendingChange()
        val again = restart()
        assertEquals(change, implicit.webdavPendingUpload.first())
        assertEquals(1, db.favoriteDao().countItems(book.folderName))
        assertEquals(104, settings.current().dataVersion)
        assertTrue(again.state.value.contains("云端版本较新"))
        assertNull(server.takeRequest(200, TimeUnit.MILLISECONDS))

        again.sync(again.client(settings.current()), SyncAction.DOWNLOAD)
        assertEquals("PROPFIND", server.takeRequest(1, TimeUnit.SECONDS)?.method)
        assertEquals("GET", server.takeRequest(1, TimeUnit.SECONDS)?.method)
        assertEquals(0, db.favoriteDao().countItems(book.folderName))
        assertEquals(105, settings.current().dataVersion)
        assertNoEcho()
    }

    @Test fun restartBeforeDebounceRetriesLocalChangesAtEqualVersion() = runBlocking {
        configure()
        restart()
        settings.addSearchHistory("新书")
        pendingChange()
        restart()
        assertEquals("PUT", server.takeRequest(1, TimeUnit.SECONDS)?.method)
        assertEquals(8, settings.current().dataVersion)
        assertNull(implicit.webdavPendingUpload.first())
    }

    @Test fun unavailableServerKeepsFavoriteThroughRetryAgainstNewerRemote() = runBlocking {
        prepareRemote()
        restart()
        unavailable = true
        db.favoriteDao().addItemAtomic(book)
        val revision = pendingChange()
        restart()
        assertEquals(revision, implicit.webdavPendingUpload.first())
        unavailable = false
        version = 105
        assertTrue(restart().state.value.contains("云端版本较新"))
        assertEquals(1, db.favoriteDao().countItems(book.folderName))
        assertEquals(revision, implicit.webdavPendingUpload.first())
        assertNull(server.takeRequest(200, TimeUnit.MILLISECONDS))
    }

    @Test fun cleanStartupAppliesNewerRemoteWithoutEcho() = runBlocking {
        prepareRemote()
        version = 105
        assertEquals("已恢复云端新版备份", restart().state.value)
        assertEquals("GET", server.takeRequest(1, TimeUnit.SECONDS)?.method)
        assertEquals(105, settings.current().dataVersion)
        assertNoEcho()
    }

    @Test fun changeDuringStartupDownloadVetoesAutomaticReplacement() = runBlocking {
        prepareRemote()
        version = 105
        val gate = CountDownLatch(1)
        responseGate = gate
        val startup = startup()
        watcher = scope.launch { startup.watch() }
        assertEquals("PROPFIND", server.takeRequest(3, TimeUnit.SECONDS)?.method)
        assertEquals("GET", server.takeRequest(3, TimeUnit.SECONDS)?.method)
        db.favoriteDao().addItemAtomic(book)
        val revision = pendingChange()
        gate.countDown()
        withTimeout(3000) { startup.state.first { it.contains("云端版本较新") } }
        assertEquals(104, settings.current().dataVersion)
        assertEquals(1, db.favoriteDao().countItems(book.folderName))
        assertEquals(revision, implicit.webdavPendingUpload.first())
    }

    @Test fun editDuringPutIsNotClearedByPreviousAcknowledgement() = runBlocking {
        configure()
        val startup = restart()
        settings.update { it.copy(downloadThreads = it.downloadThreads + 1) }
        val before = pendingChange()
        val gate = CountDownLatch(1)
        responseGate = gate
        val upload = async(Dispatchers.IO) { startup.sync(startup.client(settings.current()), SyncAction.UPLOAD) }
        assertEquals("PROPFIND", server.takeRequest(3, TimeUnit.SECONDS)?.method)
        assertEquals("PUT", server.takeRequest(3, TimeUnit.SECONDS)?.method)
        db.favoriteDao().addItemAtomic(book)
        val after = pendingChange(before)
        gate.countDown()
        upload.await()
        assertEquals(after, implicit.webdavPendingUpload.first())
        version = 8
        startup.sync(startup.client(settings.current()), SyncAction.UPLOAD)
        assertEquals("PROPFIND", server.takeRequest(1, TimeUnit.SECONDS)?.method)
        assertEquals("PUT", server.takeRequest(1, TimeUnit.SECONDS)?.method)
        assertEquals(9, settings.current().dataVersion)
        assertNoEcho()
    }

    @Test fun successfulImportResetsTrackingAndClearingWebdavDropsPendingUpload() = runBlocking {
        prepareRemote()
        val startup = restart()
        settings.addSearchHistory("本机搜索")
        db.favoriteDao().addItemAtomic(book)
        pendingChange()
        checkNotNull(file).toByteArray().inputStream().use { startup.backup.import(it, false) }
        assertEquals(0, db.favoriteDao().countItems(book.folderName))
        assertTrue(settings.searchHistory.first().isEmpty())
        assertNoEcho()
        db.favoriteDao().addItemAtomic(book)
        pendingChange()
        settings.update { it.copy(webdav = emptyList()) }
        withTimeout(3000) { implicit.webdavPendingUpload.first { it == null } }
        assertNull(implicit.webdavPendingUpload.first())
    }
}
