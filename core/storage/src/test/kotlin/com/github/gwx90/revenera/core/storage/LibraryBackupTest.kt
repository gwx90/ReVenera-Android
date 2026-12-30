package com.github.gwx90.revenera.core.storage

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.common.io.DartStringHash
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.database.entity.CookieEntity
import com.github.gwx90.revenera.core.database.entity.HistoryEntity
import com.github.gwx90.revenera.core.datastore.*
import com.github.gwx90.revenera.core.model.ReadEpisodesCodec
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import okio.ByteString.Companion.encodeUtf8
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LibraryBackupTest {
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val db = DatabaseModule.provideDatabase(app)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val implicit = ImplicitDataStore(PreferenceDataStoreFactory.create(scope = scope) {
        app.filesDir.resolve("implicit.preferences_pb")
    })
    private val settings = AppSettingsStore(PreferenceDataStoreFactory.create(scope = scope) {
        app.filesDir.resolve("test.preferences_pb")
    })
    private val source = app.filesDir.resolve(SOURCES).apply { mkdirs() }
    private val tmp = app.cacheDir
    private val target = tmp.resolve("test.venera")
    private val item = HistoryEntity("same", "jm", "书", cover = "cover", updatedAt = 17, ep = 3, page = 2, eid = "b")
    private val backup = LibraryBackup(app, db, settings, implicit, { listOf("my_local_123") }) {
        source.sourceFiles().filter { it.extension == "js" }.associate { it.name to it.backupText().encodeUtf8().sha256().hex() }
    }

    @After fun finish() {
        scope.cancel()
        db.close()
    }

    private fun legacy(name: String, vararg sql: String) {
        stageRows(tmp.resolve(name)) { sql.forEach { execSQL(it) } }
    }

    @Test fun ehViewerUsesChineseDefaultOnlyForMissingLabels() {
        legacy("eh.db",
            "CREATE TABLE DOWNLOAD_DIRNAME(GID,DIRNAME)",
            "CREATE TABLE DOWNLOADS(GID,TITLE_JPN,TITLE,CATEGORY,TIME,LABEL,STATE)",
            "INSERT INTO DOWNLOAD_DIRNAME VALUES (1,'a'),(2,'b'),(3,'c'),(4,'d')",
            "INSERT INTO DOWNLOADS VALUES (1,NULL,'A',1,4,NULL,3),(2,NULL,'B',1,3,'  ',3)," +
                "(3,NULL,'C',1,2,'Default',3),(4,NULL,'D',1,1,'未完成',2)",
        )
        assertEquals(
            listOf("(EhViewer)默认", "(EhViewer)默认", "(EhViewer)Default"),
            galleries(tmp.resolve("eh.db")).map { it.folder },
        )
    }

    private fun zip(vararg names: String) {
        ZipOutputStream(target.outputStream()).use { zip ->
            for (name in names) {
                zip.putNextEntry(ZipEntry(name))
                val file = tmp.resolve(name)
                if (file.isFile && !name.contains("..")) file.inputStream().use { it.transfer(zip, MEMBER_LIMIT) }
                zip.closeEntry()
            }
        }
    }

    private suspend fun restore(pica: Boolean = false) = target.inputStream().use { backup.import(it, pica) }

    private suspend fun assertFlutterLibrary() {
        assertEquals(2, db.historyDao().count())
        assertEquals(4, db.historyDao().find("123", "jm")?.page)
        assertEquals(1, db.favoriteDao().observeFolderCount("Shelf").first())
        assertEquals("third", db.imageFavoriteDao().allItems().single().eid)
        assertEquals("en-US", settings.current().language)
        assertEquals(4, source.sourceFiles().count { it.extension == "js" })
    }

    @Test fun flutterZip64LocalImportRestoresSessionsAndLeavesOriginalIntact() = runBlocking {
        val original = flutterBackup()
        target.writeBytes(original)
        restore()
        assertFlutterLibrary()
        assertEquals(1, db.cookieDao().count())
        assertTrue(source.resolve("jm.data").isFile)
        assertArrayEquals(original, target.inputStream().use { it.readNBytes(original.size + 1) })
    }

    @Test fun flutterZip64WebDavRestoresTheLibraryWithoutSessions() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val url = server.url("/dav/").toString()
            val client = WebDavClient(AppSettings(webdav = listOf(url, "test", "test"), proxy = "direct"), false) { true }
            server.enqueue(MockResponse.Builder().code(207).body("""
                <d:multistatus xmlns:d="DAV:"><d:response><d:href>/dav/1-103.venera</d:href></d:response></d:multistatus>
            """.trimIndent()).build())
            server.enqueue(MockResponse.Builder().body(Buffer().write(flutterBackup())).build())
            assertEquals(SyncResult.DOWNLOADED, backup.sync(client, SyncAction.DOWNLOAD))
            assertEquals(103, settings.current().dataVersion)
            assertFlutterLibrary()
            assertEquals(0, db.cookieDao().count())
            assertFalse(source.resolve("jm.data").exists())
        }
    }

    @Test fun dartReferencesCoverBothCatalogsInstalledAndEmbeddedKeys() {
        val samples = requireNotNull(javaClass.getResourceAsStream("/dart-3.14.5-hashes.txt")).bufferedReader()
            .useLines { it.associate { line -> line.substringBefore(' ') to line.substringAfter(' ').toInt() } }
        assertEquals(59, samples.size)
        source.resolve("file.js").writeText("class Source { key = 'local_archive'; }")
        val map = LegacySourceKeys(samples.keys - "local_archive", source)
        for ((key, hash) in samples) {
            assertEquals(key, hash, DartStringHash.maskedHash(key))
            assertEquals(key, map.resolve(hash, false, true))
        }
        val ambiguous = LegacySourceKeys(listOf("sample_49648", "sample_86400"), source)
        assertTrue(assertThrows(SourceMappingProblem::class.java) { ambiguous.resolve(237771243, false, false) }
            .message!!.contains("237771243"))
    }

    @Test fun nativeRoundTripKeepsCrossSourceIdentityAndProtectsLocalProperties() = runBlocking {
        val marks = setOf("1", checkNotNull(ReadEpisodesCodec.idKey(item.eid)))
        val mixed = item.copy(readEpisodes = ReadEpisodesCodec.encode(marks))
        db.historyDao().upsertAll(listOf(mixed, item.copy(sourceKey = "hitomi", eid = "x")))
        db.cookieDao().upsert(CookieEntity("session", "abc", "test.example"))
        settings.update { it.copy(webdav = listOf("https://test", "user", "private"), deviceId = "old",
            proxy = "private", authorizationRequired = true, language = "zh-CN", blockedWords = listOf("过滤"),
            disableSyncFields = "language", customImageProcessing = "private", dataVersion = 21) }
        settings.addSearchHistory("海")
        source.resolve("demo.data").writeText("""{"k":12}""")
        source.resolve("demo.js").writeText("class Demo { key='demo'; }")
        source.resolve("revenera_push.json").writeText("do not copy")
        backup.exportTo { it.copyTo(target) }
        ZipFile(target).use { file ->
            val names = file.entries().asSequence().map { it.name }.toSet()
            assertEquals(setOf(NATIVE_DB, APP_DATA, "$SOURCES/demo.js", "$SOURCES/demo.data"), names)
            val text = file.getInputStream(file.getEntry(APP_DATA)).use { it.readNBytes(65536).decodeToString() }
            val fields = Json.parseToJsonElement(text).jsonObject.getValue("settings").jsonObject
            assertTrue(fields.keys.intersect(AppSettingsStore.NON_SYNCABLE_KEYS + "language").isEmpty())
            assertFalse(text.contains("private"))
        }
        db.historyDao().clear()
        db.cookieDao().deleteAll()
        source.resolve("demo.data").delete()
        settings.update { it.copy(language = "en-US", deviceId = "new", blockedWords = emptyList(), proxy = "direct") }
        settings.clearSearchHistory()
        restore()
        assertEquals(mixed, db.historyDao().find("same", "jm"))
        assertEquals("x", db.historyDao().find("same", "hitomi")?.eid)
        assertEquals("abc", db.cookieDao().all().single().value)
        assertEquals("12", source.resolve("demo.data").backupObject()["k"].toString())
        assertEquals("en-US", settings.current().language)
        assertEquals("new", settings.current().deviceId)
        assertEquals("direct", settings.current().proxy)
        assertEquals(listOf("过滤"), settings.current().blockedWords)
        assertEquals(listOf("海"), settings.searchHistory.first())
    }

    @Test fun flutterTablesPreserveAssociationPictureGroupFlagsAndDisabledFields() = runBlocking {
        legacy("history.db", "CREATE TABLE history(id,title,type,ep,page,time,chapter_group,readEpisode)",
            "INSERT INTO history VALUES('id','书',138793478,2,4,123,1,'1-2')",
            "CREATE TABLE image_favorites(id,title,source_key,tags,image_favorites_ep)",
            """INSERT INTO image_favorites VALUES('id','书','my_local_123','a,b','[{"ep":3,"epName":"冬","eid":"third","images":[{"page":4,"imageKey":"url","isAutoFavorite":true}]}]')""")
        legacy("local_favorite.db", "CREATE TABLE folder_order(folder_name,order_value)",
            "INSERT INTO folder_order VALUES('四 季',2)",
            "CREATE TABLE folder_sync(folder_name, source_key, source_folder)",
            "INSERT INTO folder_sync VALUES('四 季','jm','r')",
            "CREATE TABLE \"四 季\"(id,type,name,tags,display_order,has_new_update,time)",
            "INSERT INTO \"四 季\" VALUES('id',769844263,'书','短,长',1,1,'2026-01-01 08:00:00')")
        legacy("cookie.db", "CREATE TABLE cookies(name,value,domain,path,expires,secure,httpOnly)",
            "INSERT INTO cookies VALUES('s','v','domain',null,123,1,1)")
        tmp.resolve(APP_DATA).writeText("""{"settings":{"proxy":"unsafe","theme_mode":"dark","language":"en-US"},"searchHistory":["x"]}""")
        settings.update { it.copy(disableSyncFields = "language") }
        zip("history.db", "local_favorite.db", "cookie.db", APP_DATA, "implicitData.json", "local.db", "favorite_cover/test")
        restore()
        assertEquals("1-2", db.historyDao().find("id", "my_local_123")?.readEpisodes)
        assertEquals("third", db.imageFavoriteDao().allItems().single().eid)
        assertTrue(db.imageFavoriteDao().allItems().single().isAutoFavorite)
        assertEquals("r", db.favoriteDao().findFolder("四 季")?.syncSourceFolder)
        assertEquals("/", db.cookieDao().all().single().path)
        assertTrue(db.cookieDao().all().single().httpOnly)
        assertEquals("dark", settings.current().themeMode.key)
        assertEquals("system", settings.current().language)
        assertEquals("system", settings.current().proxy)
        backup.exportTo { it.copyTo(target, overwrite = true) }
        restore()
        assertEquals("url", db.imageFavoriteDao().allItems().single().imageKey)
        assertEquals(1, db.favoriteDao().observeFolderCount("四 季").first())
    }

    @Test fun picaUsesSeparateHistoryAndFavoriteEnumsAndRenamedSource() = runBlocking {
        legacy("history.db", "CREATE TABLE history(target,type,ep,page)",
            "INSERT INTO history VALUES('11',5,1,2)", "CREATE TABLE image_favorites(id,title,ep,page)",
            "INSERT INTO image_favorites VALUES('htmanga-a-b','书',0,2)")
        legacy("local_favorite.db", "CREATE TABLE folder_sync(folder_name,key,sync_data)",
            """INSERT INTO folder_sync VALUES('夹','htmanga','{"folderId":"abc"}')""",
            "CREATE TABLE 夹(target,type)", "INSERT INTO 夹 VALUES('11',6)")
        zip("history.db", "local_favorite.db")
        restore(true)
        assertEquals(2, db.historyDao().find("11", "nhentai")?.page)
        assertEquals("wnacg", db.imageFavoriteDao().allItems().single().sourceKey)
        assertEquals("a-b", db.imageFavoriteDao().allItems().single().comicId)
        assertEquals("wnacg", db.favoriteDao().findFolder("夹")?.syncSourceKey)
        assertEquals(1, db.favoriteDao().observeFolderCount("夹").first())
    }

    @Test fun failureAndCancellationAfterPublicationUndoEveryStore() = runBlocking {
        db.historyDao().upsert(item)
        val script = source.resolve("user.js").apply { writeText("old") }
        val packed = tmp.resolve("$SOURCES/user.js").also { it.parentFile!!.mkdirs(); it.writeText("new") }
        tmp.resolve(APP_DATA).writeText("""{"settings":{"preloadImageCount":7,"dataVersion":44}}""")
        legacy("history.db", "CREATE TABLE history(id,type)", "INSERT INTO history VALUES('incoming',769844263)")
        zip(APP_DATA, "history.db", "$SOURCES/${packed.name}")
        for (exception in listOf(IOException("reload"), CancellationException())) {
            var calls = 0
            val failing = LibraryBackup(app, db, settings, implicit, { emptyList() }) { if (++calls == 1) throw exception else emptyMap() }
            try {
                target.inputStream().use { failing.import(it, false) }
                fail()
            } catch (failure: Exception) {
                assertEquals(exception.javaClass, failure.javaClass)
            }
            assertEquals(2, calls)
            assertEquals(item, db.historyDao().find(item.comicId, item.sourceKey))
            assertEquals(1, db.historyDao().count())
            assertEquals(0, settings.current().dataVersion)
            assertEquals(4, settings.current().preloadImageCount)
            assertEquals("old", script.backupText())
        }
    }

    @Test fun loaderKeepingOldScriptMustNotReportSuccess() = runBlocking {
        val installed = source.resolve("demo.js").apply { writeText("old") }
        tmp.resolve("$SOURCES/demo.js").apply { parentFile!!.mkdirs(); writeText("new") }
        zip("$SOURCES/demo.js")
        val ignored = LibraryBackup(app, db, settings, implicit, { emptyList() }) {
            // ComicSourceManager keeps a previous script when parsing an update fails.
            mapOf("demo.js" to "old-digest")
        }
        try {
            target.inputStream().use { ignored.import(it, false) }
            fail("unmounted script was reported as restored")
        } catch (error: BackupProblem) {
            assertTrue(error.message!!.contains("漫画源"))
        }
        assertEquals("old", installed.backupText())
    }

    @Test fun restartReplaysPendingRollbackWithoutHoldingRoomDuringReload() = runBlocking {
        val old = source.resolve("demo.data").apply { writeText("""{"key":"old"}""") }
        tmp.resolve("$SOURCES/demo.data").apply { parentFile!!.mkdirs(); writeText("""{"key":"new"}""") }
        tmp.resolve("$SOURCES/added.data").writeText("{}")
        tmp.resolve(APP_DATA).writeText("""{"settings":{"language":"en-US"}}""")
        zip(APP_DATA, "$SOURCES/demo.data", "$SOURCES/added.data")
        val failing = LibraryBackup(app, db, settings, implicit, { emptyList() }) { throw IOException("reload") }
        try {
            target.inputStream().use { failing.import(it, false) }
            fail()
        } catch (_: IOException) { }
        val pending = app.noBackupFilesDir.resolve("library-restore/pending")
        assertTrue(pending.exists())
        var restored: Map<String, JsonObject?>? = null
        val restarted = LibraryBackup(app, db, settings, implicit, { emptyList() }) {
            assertFalse(db.inTransaction())
            restored = it.toMap()
            source.resolve("added.data").writeText("{}")
            emptyMap()
        }
        restarted.recover()
        assertEquals(mapOf("demo" to old.backupObject(), "added" to null), restored)
        assertEquals("system", settings.current().language)
        assertFalse(source.resolve("added.data").exists())
        assertFalse(pending.exists())
    }

    @Test fun pathsQuotaAndAmbiguousSourceAreRejectedBeforeChanges() = runBlocking {
        db.historyDao().upsert(item)
        legacy("history.db", "CREATE TABLE history(id,type)", "INSERT INTO history VALUES('bad',12345)")
        for (entry in listOf("../escape", "history.db", "/outside", "comic_source/../bad", "local.db")) {
            zip(entry)
            try { restore(); fail() } catch (_: IllegalArgumentException) { }
            assertEquals(item, db.historyDao().find(item.comicId, item.sourceKey))
        }
        tmp.resolve(APP_DATA).outputStream().use { out -> repeat(257) { out.write(ByteArray(65536)) } }
        zip(APP_DATA)
        try { restore(); fail() } catch (_: IllegalArgumentException) { }
        assertEquals(1, db.historyDao().count())
    }
}
