package com.github.gwx90.revenera.core.storage

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.database.entity.*
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.datastore.*
import com.github.gwx90.revenera.core.model.*
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.*
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PortableBackupTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = DatabaseModule.provideDatabase(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val settings = AppSettingsStore(PreferenceDataStoreFactory.create(scope = scope) {
        context.filesDir.resolve("portable.preferences_pb")
    })
    private val implicit = ImplicitDataStore(PreferenceDataStoreFactory.create(scope = scope) {
        context.filesDir.resolve("implicit.preferences_pb")
    })
    private val backup = LibraryBackup(context, db, settings, implicit, { emptyList() }) { error("no script reload") }
    private val sample = File(requireNotNull(System.getProperty("library.fixture"))).readText()
    private val multi = File(requireNotNull(System.getProperty("library.multiChapter"))).readText()
    private fun String.online() = Json.parseToJsonElement(this).jsonObject.getValue("host").jsonObject.rows("online")
    private fun twoVolumes() = ComicDetails("007", "f5_a", "风眼", "url", chapters = ComicChapters.Grouped(
        linkedMapOf("上卷" to linkedMapOf("e/2" to "另一章"), "下卷" to linkedMapOf("e/2" to "归途"))))
    private suspend fun preview(text: String = sample) = text.byteInputStream().use { backup.inspectPortable(it) }

    private suspend fun remote(text: String = sample): PortablePreview {
        val work = context.cacheDir.resolve("preview").apply { mkdirs() }
        return text.byteInputStream().use { PortableBackup(context, db, settings).inspect(it, work, "\"v1\"") }
    }

    @After fun close() {
        scope.cancel()
        db.close()
    }

    @Test fun twoChaptersRemainIndependentAfterReopen() = runBlocking {
        val lower = identity("下卷", "e/2")
        val upper = identity("上卷", "e/2")
        val plan = remote(multi)
        assertEquals(2, plan.pendingChapters)
        assertEquals(2, plan.online)
        assertEquals(0, plan.skipped)
        val grant = requireNotNull(backup.applyPortable(plan))
        assertEquals(multi.online(), backup.portableContent().online())
        val repo = HistoryRepository(db.historyDao())
        val current = checkNotNull(resolvePortableProgress(settings, repo, twoVolumes()))
        assertEquals("下卷", current.groupName)
        assertEquals(2, current.page)
        assertEquals(1, repo.observeAll().first().size)
        assertEquals(2, current.readEpisodes.size)
        db.close()
        val reopened = DatabaseModule.provideDatabase(context)
        try {
            val output = PortableBackup(context, reopened, settings).content(grant)
            val rows = output.online()
            assertEquals(listOf(lower to 2, upper to 1), rows.map { it.str("chapter") to it.number("page") })
            assertEquals(listOf("下卷", "上卷"), rows.map { it.getValue("android").jsonObject.str("groupName") })
            val other = reopened.historyDao().chapters("007", "f5_a").single()
            assertEquals("上卷", other.groupName)
            reopened.historyDao().removeChapter("007", "f5_a", other.chapterKey)
            assertTrue(runCatching { PortableBackup(context, reopened, settings).content(grant) }
                .exceptionOrNull() is BackupProblem)
        } finally {
            reopened.close()
        }
    }

    @Test fun crossPlatformSampleRestoresRenamedArchiveAndDefersUnknownOnlineChapter() = runBlocking {
        val dir = context.filesDir.resolve("local/new-name").apply { mkdirs() }
        File(requireNotNull(System.getProperty("reading.fixture"))).copyTo(dir.resolve("book.cbz"))
        dir.resolve("record.json").writeText("""{"title":"改名"}""")
        db.localComicDao().upsert(LocalComicEntity("id", "local", "改名", directory = dir.path, cover = "", createdAt = 0))
        settings.update { it.copy(authorizationRequired = true, webdav = listOf("secret")) }
        // The optional relay imports the other client's actual bytes in a fresh Room store.
        val exchange = System.getenv("REVENERA_TEST_EXCHANGE")?.let { File(it) }
        val returned = exchange?.resolve("returned.json")?.takeIf { it.isFile }
        val content = returned?.readText() ?: run {
            val data = Json.parseToJsonElement(sample).jsonObject
            val host = data.getValue("host").jsonObject + ("online" to JsonArray(multi.online()))
            JsonObject(data + ("host" to JsonObject(host))).toString()
        }
        val plan = preview(content)
        assertEquals(2, plan.online)
        assertEquals(2, plan.favorites)
        assertNull(plan.replacement())
        assertEquals(1, plan.downloads)
        assertTrue(db.favoriteDao().observeAllItems().first().isEmpty())
        repeat(2) { backup.applyPortable(if (it == 0) plan else preview(content)) }
        assertEquals(2, db.favoriteDao().observeAllItems().first().size)
        assertNotNull(db.favoriteDao().findItem("默认收藏", "id", "local"))
        val local = requireNotNull(db.historyDao().find("id", "local"))
        assertEquals(2, local.ep)
        assertEquals(2, local.page)
        ShelfFiles(context).use { shelf ->
            shelf.open(dir).use { comic ->
                assertArrayEquals(comic.openPage(4).use { it.readBytes() }, comic.openPage(local.ep, local.page).use { it.readBytes() })
            }
        }
        val task = db.downloadTaskDao().observeAll().first().single()
        assertEquals("PAUSED", task.status)
        assertEquals("""["e/2"]""", task.requestedChaptersJson)
        assertNull(task.imagesMapJson)
        val exported = backup.portableContent()
        assertEquals(multi.online(), exported.online())
        if (exchange != null && returned == null) {
            val first = exchange.resolve("android.json")
            check(first.createNewFile())
            first.writeText(exported)
        }
        val planRow = Json.parseToJsonElement(exported).jsonObject.rows("downloads").single()
        assertEquals(1, planRow.number("position"))
        assertEquals("下卷", planRow.getValue("chapter").jsonObject.str("group"))
        assertEquals("归途", planRow.getValue("chapter").jsonObject.str("title"))
        db.downloadTaskDao().delete(task.taskId)
        assertTrue(Json.parseToJsonElement(backup.portableContent()).jsonObject.rows("downloads").isEmpty())
        assertTrue(settings.current().authorizationRequired)
        assertEquals(listOf("secret"), settings.current().webdav)
        assertEquals(ThemeMode.DARK, settings.current().themeMode)
        val details = twoVolumes()
        val history = HistoryRepository(db.historyDao())
        resolvePortableProgress(settings, history, details)
        val saved = ProgressDirectory(details.chapters).savedPages(history.positions("007", "f5_a"))
        assertEquals(mapOf((1 to 1) to 1, (2 to 1) to 2), saved)
        assertEquals(2, backup.portableContent().online().size)
        val point = requireNotNull(db.historyDao().find("007", "f5_a"))
        assertEquals(2, point.chapterGroup)
        assertEquals(1, point.ep)
        assertEquals("e/2", point.eid)
        assertEquals(2, point.page)
        assertEquals(MoveFavoriteAfterRead.START, settings.current().moveFavoriteAfterRead)
        Unit
    }

    @Test fun missingLatestVolumeBlocksResumeButAnOlderMatchCanStillBeSelected() = runBlocking {
        val raw = multi.replace("\"page\": 1", "\"page\": 2")
        backup.applyPortable(preview(raw))
        val partial = twoVolumes().copy(chapters = ComicChapters.Grouped(
            linkedMapOf("上卷" to linkedMapOf("e/2" to "另一章"))))
        val history = HistoryRepository(db.historyDao())
        assertNull(resolvePortableProgress(settings, history, partial))
        val row = history.find("007", "f5_a")
        assertNull(row?.eid)
        assertTrue(hasPendingPosition(settings, partial, row))
        val saved = ProgressDirectory(partial.chapters).savedPages(history.positions("007", "f5_a"))
        assertEquals(2, saved[1 to 1])
        assertTrue(runCatching { resolvePortableProgress(settings, history, partial, true) }.exceptionOrNull() is BackupProblem)
        val exported = backup.portableContent().online()
        assertEquals(raw.online().map { it.str("chapter") }, exported.map { it.str("chapter") })
        val restored = checkNotNull(resolvePortableProgress(settings, history, twoVolumes(), true))
        assertEquals("下卷", restored.groupName)
        assertEquals(2, history.positions("007", "f5_a").size)
    }

    @Test fun volumeSpecificPageWinsOverAnEarlierUnqualifiedId() = runBlocking {
        val raw = multi.replace(identity("下卷", "e/2"), identity("", "e/2"))
        val grant = checkNotNull(backup.applyPortable(remote(raw)))
        val details = twoVolumes().copy(chapters = ComicChapters.Grouped(
            linkedMapOf("上卷" to linkedMapOf("e/2" to "另一章"))))
        val history = HistoryRepository(db.historyDao())
        val restored = checkNotNull(resolvePortableProgress(settings, history, details, true))
        assertEquals("上卷", restored.groupName)
        assertEquals(1, restored.page)
        assertEquals(1, history.positions("007", "f5_a").size)
        assertTrue(runCatching { PortableBackup(context, db, settings).content(grant) }.exceptionOrNull() is BackupProblem)
    }

    @Test fun roomAndNativeBackupsKeepSameIdVolumesReadMarksAndAThirdChapter() = runBlocking {
        val history = HistoryRepository(db.historyDao())
        val row = HistoryRecord("007", "风眼", "", 1, "f5_a", page = 1, eid = "e/2",
            chapterGroup = 1, groupName = "上卷", readEpisodes = setOf("1-1"))
        history.recordVisit(row)
        history.recordVisit(row.copy(page = 2, chapterGroup = 2, groupName = "下卷",
            readEpisodes = setOf("1-1", "2-1"), updatedAtEpochMs = 2))
        val content = backup.portableContent()
        assertEquals(2, content.online().size)
        history.clear()
        history.recordVisit(row.copy(eid = "other", ep = 2, readEpisodes = setOf("1-2"),
            updatedAtEpochMs = Long.MAX_VALUE))
        repeat(2) {
            val plan = remote(content)
            assertEquals(0, plan.pendingChapters)
            assertEquals(2, plan.online)
            val grant = checkNotNull(backup.applyPortable(plan))
            val exported = PortableBackup(context, db, settings).content(grant).online()
            assertEquals(identity("下卷", "e/2"), exported.first().str("chapter"))
        }
        val positions = history.positions("007", "f5_a")
        assertEquals(3, positions.size)
        assertEquals("下卷", positions.first().groupName)
        assertEquals(setOf("1-1", "2-1", "1-2"), positions.first().readEpisodes)
        val native = backup.exportTo { it.readBytes() }
        history.clear()
        native.inputStream().use { backup.import(it, false) }
        assertEquals(positions, history.positions("007", "f5_a"))
        val plan = preview(content)
        db.historyDao().removeChapter("007", "f5_a", db.historyDao().onlineChapters().first().chapterKey)
        assertTrue(runCatching { backup.applyPortable(plan) }.exceptionOrNull() is BackupProblem)
    }

    @Test fun deletingHistoryAlsoRemovesPendingVolumesOnlyForThatBook() = runBlocking {
        val history = HistoryRepository(db.historyDao(), settings)
        history.recordVisit(HistoryRecord("007", "风眼", "", 2, "f5_a", eid = "first"))
        backup.applyPortable(preview(multi))
        history.delete("007", "f5_a")
        assertEquals("", settings.pendingBookmarks())
        assertTrue(backup.portableContent().online().isEmpty())
    }

    @Test fun onlineExportNeverTruncatesAFullSetWhenAChapterIsAdded() = runBlocking {
        val book = identity("remote", "book")
        val pending = (1..2048).joinToString(",", "[", "]") { n ->
            val chapter = n.toString(16).padStart(64, '0')
            """{"book":"$book","chapter":"$chapter","page":1,"total":2,"importedAt":$n}"""
        }
        settings.applyPortable(pending) { it }
        assertEquals(2048, backup.portableContent().online().size)
        db.historyDao().upsert(HistoryEntity("other", "remote", "Title", cover = "", updatedAt = 2100, eid = "more"))
        val failure = runCatching { backup.portableContent() }.exceptionOrNull()
        assertTrue(failure is BackupProblem && failure.message.orEmpty().contains("2048"))
        assertEquals(pending, settings.pendingBookmarks())
        assertEquals("more", db.historyDao().find("other", "remote")?.eid)
    }

    @Test fun ambiguousCopiesOrReplacedFilesCannotReceiveReviewedProgress() = runBlocking {
        suspend fun add(id: String): File {
            val dir = context.filesDir.resolve("local/$id").apply { mkdirs() }
            val archive = File(requireNotNull(System.getProperty("reading.fixture"))).copyTo(dir.resolve("book.cbz"))
            dir.resolve("record.json").writeText("""{"title":"$id"}""")
            db.localComicDao().upsert(LocalComicEntity(id, "local", id, directory = dir.path, cover = "", createdAt = 0))
            return archive
        }
        val one = add("first")
        val reviewed = preview()
        assertEquals(1, reviewed.local)
        val original = one.readBytes()
        one.writeBytes(original + 1.toByte())
        assertTrue(runCatching { backup.applyPortable(reviewed) }.exceptionOrNull() is BackupProblem)
        assertTrue(db.historyDao().observeAll().first().isEmpty())
        assertTrue(db.favoriteDao().observeAllItems().first().isEmpty())
        one.writeBytes(original)
        add("second")
        val ambiguous = preview()
        assertEquals(0, ambiguous.local)
        assertEquals(1, ambiguous.favorites)
        assertTrue(ambiguous.skipped > 0)
        assertNull(ambiguous.replacement())
        Unit
    }

    @Test fun portableRoundTripOmitsDeviceStateAndDetectsChangesBeforeCommit() = runBlocking {
        val row = HistoryEntity("same", "jm", "作品", cover = "https://secret/cover", updatedAt = 7, ep = 3,
            chapterGroup = 2, eid = "a/b", page = 4, readEpisodes = "2-1,2-3")
        db.historyDao().upsert(row)
        settings.update { it.copy(webdav = listOf("secret"), proxy = "secret") }
        val raw = backup.portableContent()
        assertFalse(raw.contains("secret"))
        val stale = preview(raw)
        db.historyDao().clear()
        assertTrue(runCatching { backup.applyPortable(stale) }.exceptionOrNull() is BackupProblem)
        assertTrue(db.historyDao().observeAll().first().isEmpty())
        backup.applyPortable(preview(raw))
        val saved = db.historyDao().find("same", "jm")!!
        assertEquals(row.copy(cover = "", updatedAt = saved.updatedAt), saved)
        for (invalid in listOf(sample.replace("\"version\": 1", "\"version\": 2"),
            sample.replace("\"page\": 4", "\"page\": 0"), sample.replace("chapters.cbz","../bad"),
            sample.replace("\"theme\": \"dark\"", "\"proxy\": \"secret\""))) {
            assertTrue(runCatching { preview(invalid) }.isFailure)
        }
        assertEquals(saved, db.historyDao().find("same", "jm"))
        Unit
    }

    @Test fun ungroupedRoundTripRequiresAUniqueIdAndIgnoresMetadataOnlyVisits() = runBlocking {
        val input = sample.replace(identity("下卷", "e/2"), identity("", "e/2"))
        val history = HistoryRepository(db.historyDao())
        backup.applyPortable(preview(input))
        val details = ComicDetails("007", "f5_a", "风眼", "url", chapters = ComicChapters.Grouped(
            linkedMapOf("上卷" to linkedMapOf("e/2" to "另一章"), "下卷" to linkedMapOf("e/2" to "归途"))))
        assertNull(resolvePortableProgress(settings, history, details))
        assertTrue(runCatching { resolvePortableProgress(settings, history, details, true) }.exceptionOrNull() is BackupProblem)
        assertNull(history.find("007", "f5_a"))
        history.recordMetadataVisit("007", "f5_a", "风眼", "", "", System.currentTimeMillis() + 1, 1)
        val json = Json.parseToJsonElement(backup.portableContent()).jsonObject
        assertEquals(2, json.getValue("host").jsonObject.rows("online").single().number("page"))
        val unique = details.copy(chapters = ComicChapters.Grouped(
            linkedMapOf("上卷" to linkedMapOf("e/1" to "另一章"), "下卷" to linkedMapOf("e/2" to "归途"))))
        val saved = requireNotNull(resolvePortableProgress(settings, history, unique, true))
        assertEquals(2, saved.page)
        assertEquals(2, saved.chapterGroup)
        assertEquals("", settings.pendingBookmarks())
    }

    @Test fun newerReadWinsWithoutDiscardingAnUnresolvedSibling() = runBlocking {
        val row = HistoryEntity("007", "f5_a", "风眼", cover = "", updatedAt = 1, eid = "e/1")
        db.historyDao().upsert(row)
        backup.applyPortable(preview())
        db.historyDao().upsert(row.copy(page = 5, updatedAt = System.currentTimeMillis()))
        val json = Json.parseToJsonElement(backup.portableContent()).jsonObject
        val online = json.getValue("host").jsonObject.rows("online")
        assertEquals(2, online.size)
        assertEquals(5, online.first().number("page"))
        assertEquals(identity("", "e/1"), online.first().str("chapter"))
        assertEquals(identity("下卷", "e/2"), online.last().str("chapter"))
        val details = ComicDetails("007", "f5_a", "风眼", "url", chapters = ComicChapters.Grouped(
            linkedMapOf("下卷" to linkedMapOf("e/2" to "归途"))))
        val history = HistoryRepository(db.historyDao())
        assertNull(resolvePortableProgress(settings, history, details))
        assertEquals(5, history.find("007", "f5_a")?.page)
        assertEquals(2, history.positions("007", "f5_a").last().page)
        assertEquals("", settings.pendingBookmarks())
    }

    @Test fun nativeHistoryReplacementClearsPendingBookmarks() = runBlocking {
        val row = HistoryEntity("007", "f5_a", "风眼", cover = "", updatedAt = 1, eid = "e/1")
        db.historyDao().upsert(row)
        val original = backup.exportTo { it.readBytes() }
        backup.applyPortable(preview())
        assertTrue(settings.pendingBookmarks().isNotEmpty())
        original.inputStream().use { backup.import(it, false) }
        assertEquals("", settings.pendingBookmarks())
        assertEquals(row, db.historyDao().find("007", "f5_a"))
    }

    @Test fun startupRollsBackBothStoresAfterInterruptedRestore() = runBlocking(Dispatchers.IO) {
        db.favoriteDao().ensureFolderAtomic("保留")
        val user = settings.current()
        val base = context.noBackupFilesDir.resolve("library-restore")
        val previous = base.resolve("previous").apply { mkdirs() }
        db.openHelper.writableDatabase.snapshotRows(
            previous.resolve(NATIVE_DB), setOf("history", "favorite_folders", "favorite_items"),
        ) {}
        previous.resolve(APP_DATA).writeText(buildJsonObject {
            user.portableSettings(true).forEach { (key, value) -> put(key, value) }
            put("pending", "")
            putJsonArray("tasks") { add("new") }
            putJsonObject("layers") {}
        }.toString())
        base.resolve("portable-pending").createNewFile()
        db.favoriteDao().ensureFolderAtomic("部分恢复")
        for (id in listOf("old", "new")) {
            db.downloadTaskDao().upsert(DownloadTaskEntity(id, "IMAGES", id, "remote", "title", status = "PAUSED"))
        }
        settings.applyPortable("[]") { it.copy(themeMode = ThemeMode.DARK) }
        repeat(2) { backup.recover() }
        assertEquals(user.themeMode, settings.current().themeMode)
        assertEquals("", settings.pendingBookmarks())
        assertEquals(listOf("old"), db.downloadTaskDao().ids())
        assertEquals(listOf("保留"), db.favoriteDao().observeFolders().first().map { it.folderName })
        assertFalse(base.exists())
    }

    @Test fun conditionalUploadChecksActualBookCopiesChaptersAndSyncScope() = runBlocking {
        val dir = context.filesDir.resolve("local/retitled").apply { mkdirs() }
        File(requireNotNull(System.getProperty("reading.fixture"))).copyTo(dir.resolve("book.cbz"))
        dir.resolve("record.json").writeText("""{"title":"新文件名"}""")
        db.localComicDao().upsert(LocalComicEntity("new", "local", "新文件名", directory = dir.path, cover = "", createdAt = 0))
        val grant = requireNotNull(backup.applyPortable(remote()))
        assertEquals("\"v1\"", grant.tag)
        val storage = PortableBackup(context, db, settings)
        assertEquals(backup.portableContent(), storage.content(grant))
        settings.update { it.copy(disableSyncFields = AppSettingsKeys.READER_MODE) }
        assertTrue(runCatching { storage.content(grant) }.exceptionOrNull() is BackupProblem)
        settings.update { it.copy(disableSyncFields = "") }
        val file = dir.resolve("book.cbz")
        val moved = dir.resolve("missing.cbz")
        assertTrue(file.renameTo(moved))
        assertTrue(runCatching { storage.content(grant) }.exceptionOrNull() is BackupProblem)
        assertTrue(moved.renameTo(file))
        assertEquals(backup.portableContent(), storage.content(grant))

        // The same queued book has a different chapter on the other device.
        val other = remote(sample.replace("\"id\": \"e/2\"", "\"id\": \"e/3\""))
        val blocked = requireNotNull(backup.applyPortable(other))
        assertTrue(runCatching { storage.content(blocked) }.exceptionOrNull() is BackupProblem)
        assertEquals(backup.portableContent(), storage.content(grant))
    }

    @Test fun partialPreferenceImportCannotReplaceRemoteBackup() = runBlocking {
        val raw = """{"format":"revenera.portable","version":1,"host":{"preferences":{"theme":"dark"}}}"""
        assertEquals("\"v1\"", remote(raw).replacement()?.tag)
        settings.update { it.copy(disableSyncFields = AppSettingsKeys.THEME_MODE) }
        val partial = remote(raw)
        assertNull(partial.replacement())
        assertEquals(1, partial.skipped)
        val unsupported = raw.replace("\"theme\":\"dark\"", "\"start\":\"history\"")
        assertNull(remote(unsupported).replacement())
        backup.applyPortable(partial)
        assertFalse(backup.portableContent().contains("\"theme\""))
    }

    @Test fun skippedContentDoesNotAuthorizeOverwritingRemoteLibrary() = runBlocking {
        val plan = remote()
        assertTrue(plan.skipped > 0)
        assertNull(plan.replacement())
        val pictures = """{"id":"chapters.cbz","page":1}"""
        val raw = """{"format":"revenera.portable","version":1,"host":{"pictures":[$pictures]}}"""
        val partial = remote(raw)
        assertEquals(1, partial.skipped)
        assertEquals(1, partial.unmatched)
        assertNull(partial.replacement())
        val download = Json.parseToJsonElement(sample).jsonObject.rows("downloads").single()
        val online = buildJsonObject {
            put("book", download.getValue("book"))
            put("chapter", download.getValue("chapter"))
            put("page", 1)
            put("image", "YQ==")
        }
        val unsupported = remote("""{"format":"revenera.portable","version":1,"host":{},"pictures":[$online,$online]}""")
        assertEquals(1, unsupported.unsupportedPictures)
        assertEquals(2, unsupported.skipped)
        assertNull(unsupported.replacement())
    }

    @Test fun sqlFailureKeepsOriginalShelfQueueAndPreferences() = runBlocking {
        db.favoriteDao().ensureFolderAtomic("已有")
        val before = settings.current()
        val plan = preview()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER deny BEFORE INSERT ON download_tasks BEGIN SELECT RAISE(ABORT, 'storage'); END")
        assertTrue(runCatching { backup.applyPortable(plan) }.isFailure)
        assertEquals(listOf("已有"), db.favoriteDao().observeFolders().first().map { it.folderName })
        assertTrue(db.downloadTaskDao().observeAll().first().isEmpty())
        assertEquals(before, settings.current())
        Unit
    }

    @Test fun scopeIsDeviceOnlyAndChangingItExpiresThePreview() = runBlocking {
        val plan = preview()
        settings.setPortableExclusions(setOf("history", "preferences", "downloads", "pictures"))
        assertTrue(runCatching { backup.applyPortable(plan) }.exceptionOrNull() is BackupProblem)
        val filtered = remote()
        assertEquals(0, filtered.local)
        assertEquals(0, filtered.online)
        assertEquals(0, filtered.downloads)
        assertNull(backup.applyPortable(filtered))
        assertEquals(1, db.favoriteDao().observeAllItems().first().size)
        assertTrue(db.historyDao().observeAll().first().isEmpty())
        assertTrue(db.downloadTaskDao().ids().isEmpty())
        assertEquals("", settings.pendingBookmarks())
        val saved = Json.parseToJsonElement(backup.portableContent()).jsonObject
        assertEquals(setOf<String>(), saved.getValue("host").jsonObject.keys)
        assertFalse("order" in saved || "insert" in saved || "portableExclusions" in settings.backupSnapshot())
        assertEquals(listOf("favorites"), filtered.rollback)
        Unit
    }

    @Test fun bookmarksOnlyRoundTripRestoresOriginalChapterWithoutMovingHistory() = runBlocking {
        val dir = context.filesDir.resolve("local/new").apply { mkdirs() }
        File(requireNotNull(System.getProperty("reading.fixture"))).copyTo(dir.resolve("book.cbz"))
        dir.resolve("record.json").writeText("""{"title":"改名"}""")
        db.localComicDao().upsert(LocalComicEntity("new", "local", "改名", directory = dir.path, cover = "", createdAt = 0,
            chaptersJson = """{"1":"第一话","2":"第十话"}""", downloadedChaptersJson = """["1","2"]"""))
        val mark = JsonObject(Json.parseToJsonElement(sample).jsonObject.getValue("host").jsonObject.rows("local").single() - "mode")
        val raw = """{"format":"revenera.portable","version":1,"host":{"pictures":[$mark,$mark]}}"""
        settings.setPortableExclusions(setOf("history", "preferences", "downloads", "favorites"))
        val plan = preview(raw)
        assertEquals(1, plan.pictures)
        assertEquals(1, plan.skipped)
        assertEquals(listOf("pictures"), plan.rollback)
        backup.applyPortable(plan)
        val item = db.imageFavoriteDao().allItems().single()
        assertEquals("2", item.eid)
        assertEquals(2, item.ep)
        assertEquals(2, item.page)
        assertEquals("", item.imageKey)
        ShelfFiles(context).use { shelf ->
            shelf.open(dir).use { book ->
                assertArrayEquals(book.openPage(4).use { it.readBytes() }, book.openPage(item.ep, item.page).use { it.readBytes() })
            }
        }
        val content = backup.portableContent()
        val row = Json.parseToJsonElement(content).jsonObject.getValue("host").jsonObject.rows("pictures").single()
        assertEquals("改名.cbz", row.str("id"))
        assertEquals("卷二/第10话/10.png", row.str("pageKey"))
        assertEquals(4, row.number("page"))
        db.imageFavoriteDao().clearItems()
        repeat(2) { backup.applyPortable(preview(content)) }
        assertEquals(item, db.imageFavoriteDao().allItems().single())
        assertTrue(db.historyDao().observeAll().first().isEmpty())
        Unit
    }
}
