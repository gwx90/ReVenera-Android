package com.github.gwx90.revenera.core.storage

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.database.entity.CookieEntity
import com.github.gwx90.revenera.core.database.entity.HistoryEntity
import com.github.gwx90.revenera.core.datastore.*
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import mockwebserver3.*
import okhttp3.Credentials
import okio.Buffer
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WebDavTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val db = DatabaseModule.provideDatabase(app)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val implicit = ImplicitDataStore(PreferenceDataStoreFactory.create(scope = scope) {
        app.filesDir.resolve("implicit.preferences_pb")
    })
    private val settings = AppSettingsStore(PreferenceDataStoreFactory.create(scope = scope) {
        app.filesDir.resolve("prefs.preferences_pb")
    })
    private val server = MockWebServer().apply { start() }
    private val backup = LibraryBackup(app, db, settings, implicit, { emptyList() }) { emptyMap() }
    private val today = LocalDate.now(ZoneOffset.UTC).toEpochDay()

    private fun client(url: String = server.url("/books").toString(), debug: Boolean = false, permitted: Boolean = true) =
        WebDavClient(AppSettings(webdav = listOf(url, "reader", "secret"), proxy = "direct",
            ignoreBadCertificate = true), debug) { permitted }

    private fun list(vararg href: String) {
        val xml = href.joinToString("") { "<d:response><d:href>$it</d:href></d:response>" }
        server.enqueue(MockResponse.Builder().code(207).addHeader("Set-Cookie", "do-not-replay=1")
            .body("""<d:multistatus xmlns:d="DAV:">$xml</d:multistatus>""").build())
    }

    private fun request(method: String): RecordedRequest = checkNotNull(server.takeRequest(2, TimeUnit.SECONDS)).also {
        assertEquals(method, it.method)
        assertEquals(Credentials.basic("reader", "secret"), it.headers["Authorization"])
        assertNull(it.headers["Cookie"])
    }

    @After fun close() {
        server.close()
        scope.cancel()
        db.close()
    }

    @Test fun portableSyncGuardsTheSameFileAndRejectsWeakEtags() {
        val https = client("https://dav.example.org/books")
        val data = "{}".toByteArray()
        val first = https.libraryWrite(data, "").build()
        assertEquals("PUT", first.method)
        assertEquals("https://dav.example.org/books/ReVenera.json", first.url.toString())
        assertEquals("*", first.header("If-None-Match"))
        assertNull(first.header("If-Match"))
        val overwrite = https.libraryWrite(data, "\"v2\"").build()
        assertEquals("\"v2\"", overwrite.header("If-Match"))
        assertNull(overwrite.header("If-None-Match"))
        for (tag in listOf("*", "W/\"old\"", "\"a\",\"b\"", "\"a\nb\"")) {
            assertThrows(IllegalArgumentException::class.java) { https.libraryWrite(data, tag) }
        }
        assertThrows(BackupProblem::class.java) { client().libraryWrite(data, "") }
        assertEquals(0, server.requestCount)
    }

    @Test fun homeNasAndCleartextPolicy() {
        for (address in listOf("localhost", "127.0.0.1", "nas.local", "disk.lan", "nas.home.arpa", "192.168.1.2")) {
            assertTrue(client("http://$address").local)
        }
        assertTrue(client("http://10.0.2.2", true).local)
        assertTrue(client("https://192.168.1.2", permitted = false).local)
        assertFalse(client("https://dav.example.org").local)
        val message = assertThrows(BackupProblem::class.java) { client("http://192.168.1.2", permitted = false) }
        assertTrue(message.message!!.contains(".home.arpa"))
        for (address in listOf("http://10.0.2.2", "http://public.example.org", "http://8.8.8.8", "https://reader@nas.local")) {
            assertFalse(assertThrows(BackupProblem::class.java) { client(address) }.message!!.contains("secret"))
        }
    }

    @Test fun putBeforePruningNumericVersionsSameDayAndOnlyExactChildren() = runBlocking {
        settings.update { it.copy(dataVersion = 12) }
        val paths = (1..11).map { "/books/$it-$it.venera" } + listOf("/books/$today-12.venera", "/else/1-1.venera",
            "https://evil.example/books/900-900.venera", "/books/nested/1-40.venera", "/books/x", "/books/../1-30.venera")
        list(*paths.toTypedArray())
        repeat(4) { server.enqueue(MockResponse.Builder().code(201).build()) }
        assertEquals(SyncResult.UPLOADED, backup.sync(client(), SyncAction.UPLOAD))
        assertEquals("1", request("PROPFIND").headers["Depth"])
        assertEquals("/books/$today-13.venera", request("PUT").target)
        assertEquals(setOf("/books/$today-12.venera", "/books/2-2.venera", "/books/1-1.venera"),
            List(3) { request("DELETE").target }.toSet())
        assertEquals(13, settings.current().dataVersion)
        assertEquals(5, server.requestCount)
    }

    @Test fun failedPutLeavesVersionsIntactAndRedirectDoesNotReplayCredentials() = runBlocking {
        list("/books/$today-0.venera")
        server.enqueue(MockResponse.Builder().code(503).build())
        server.enqueue(MockResponse.Builder().code(302).addHeader("Location", server.url("/target")).build())
        implicit.markWebdavUpload()
        val pending = checkNotNull(implicit.webdavPendingUpload.first())
        for (op in listOf(SyncAction.UPLOAD, SyncAction.TEST)) {
            try { backup.sync(client(), op); fail() } catch (_: BackupProblem) { }
            assertEquals(pending, implicit.webdavPendingUpload.first())
        }
        request("PROPFIND")
        request("PUT")
        request("PROPFIND")
        assertEquals(3, server.requestCount)
        assertEquals(0, settings.current().dataVersion)
    }

    @Test fun numericLatestGetThenEqualStartupIsIdleAndDavCarriesNoSessions() = runBlocking {
        val sources = app.filesDir.resolve(SOURCES).apply { mkdirs() }
        sources.resolve("example.data").writeText("""{"account":"secret"}""")
        val row = HistoryEntity("1", "jm", "title", cover = "", updatedAt = 7, eid = "x")
        db.historyDao().upsert(row)
        db.cookieDao().upsert(CookieEntity("sid", "secret", "example.org"))
        settings.update { it.copy(dataVersion = 9, webdav = listOf("https://example.org", "reader", "secret")) }
        list("/books/20-9.venera")
        server.enqueue(MockResponse.Builder().code(201).build())
        implicit.markWebdavUpload()
        assertEquals(SyncResult.UPLOADED, backup.sync(client(), SyncAction.AUTO))
        assertNull(implicit.webdavPendingUpload.first())
        request("PROPFIND")
        val body = checkNotNull(request("PUT").body)
        val file = app.cacheDir.resolve("remote.venera")
        file.outputStream().use { body.write(it) }
        ZipFile(file).use {
            assertNull(it.getEntry("$SOURCES/example.data"))
            assertNull(it.getEntry("cookie.db"))
        }
        val dir = app.cacheDir.resolve("remote").apply { mkdirs() }
        BackupBudget {}.unpack(file, dir, false)
        assertFalse(dir.resolve(APP_DATA).backupText().contains("secret"))
        assertFalse(dir.resolve(NATIVE_DB).readOnlyDb().use { "cookies" in it.tables() })
        db.historyDao().clear()
        settings.update { it.copy(dataVersion = 8) }
        list("/books/20-9.venera", "/books/21-10.venera")
        server.enqueue(MockResponse.Builder().body(Buffer().write(body)).build())
        assertEquals(SyncResult.DOWNLOADED, backup.sync(client(), SyncAction.STARTUP))
        request("PROPFIND")
        assertEquals("/books/21-10.venera", request("GET").target)
        assertEquals(row, db.historyDao().find("1", "jm"))
        assertEquals(10, settings.current().dataVersion)
        assertEquals(1, db.cookieDao().count())
        list("/books/21-10.venera")
        assertEquals(SyncResult.CURRENT, backup.sync(client(), SyncAction.STARTUP))
        request("PROPFIND")
        assertEquals(5, server.requestCount)
    }

    @Test fun changedLibraryCannotBeOverwrittenByADebouncedUpload() = runBlocking {
        list("/books/1-9.venera")
        server.enqueue(MockResponse.Builder().code(404).build())
        implicit.markWebdavUpload()
        assertEquals(SyncResult.NEWER_REMOTE, backup.sync(client(), SyncAction.AUTO))
        assertNotNull(implicit.webdavPendingUpload.first())
        request("PROPFIND")
        assertEquals(1, server.requestCount)
        assertEquals(0, settings.current().dataVersion)
    }

    @Test fun pendingStartupUploadsToEmptyOrOlderRemoteAndIgnoresAnAlreadyConsumedDebounce() = runBlocking {
        settings.update { it.copy(dataVersion = 10) }
        for (remote in listOf(emptyList(), listOf("/books/1-9.venera"))) {
            implicit.markWebdavUpload()
            list(*remote.toTypedArray())
            server.enqueue(MockResponse.Builder().code(201).build())
            assertEquals(SyncResult.UPLOADED, backup.sync(client(), SyncAction.STARTUP))
            request("PROPFIND")
            request("PUT")
            assertNull(implicit.webdavPendingUpload.first())
            assertEquals(SyncResult.CURRENT, backup.sync(client(), SyncAction.AUTO))
        }
        assertEquals(12, settings.current().dataVersion)
        assertEquals(4, server.requestCount)
    }

    @Test fun cancellationInterruptsIoAndReleasesMutex() = runBlocking {
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.Stall).build())
        val stalled = launch(Dispatchers.IO) { backup.sync(client(), SyncAction.TEST) }
        request("PROPFIND")
        withTimeout(3000) { stalled.cancelAndJoin() }
        list()
        assertEquals(SyncResult.CONNECTED, backup.sync(client(), SyncAction.TEST))
    }
}
