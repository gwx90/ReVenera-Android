package com.github.gwx90.revenera.feature.library

import android.content.*
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.common.di.CommonAssetsModule
import com.github.gwx90.revenera.core.database.LibrarySearch
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.storage.*
import com.github.gwx90.revenera.feature.library.ui.ShelfCleanup
import com.github.gwx90.revenera.feature.library.ui.chapterNames
import com.github.gwx90.revenera.feature.library.ui.importBooks
import java.io.File
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShelfContractTest {
    private val ctx = ApplicationProvider.getApplicationContext<Context>()
    private val db = DatabaseModule.provideDatabase(ctx)
    private val files = ctx.cacheDir.resolve("fixture").apply { mkdirs() }
    private val local = ctx.filesDir.resolve("local")
    private val png = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=")
    private val output = ctx.cacheDir.resolve("out")
    private val names = mutableSetOf<String>()
    private val events = mutableListOf<String>()
    private var fail = false
    private var revoked: String? = null
    private var cancelAfterFirst = false
    private fun tree(name: String) = DocumentsContract.buildTreeDocumentUri("books",name)
    private fun doc(name: String) = DocumentsContract.buildDocumentUri("books",name)

    private inner class Provider : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri) = "application/octet-stream"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                           args: Array<out String>?, sort: String?): MatrixCursor {
            val id = DocumentsContract.getDocumentId(uri)
            if (id == "many/slow") throw java.net.SocketTimeoutException("timeout")
            if (id == revoked) throw SecurityException("授权失效")
            if (cancelAfterFirst && id.startsWith("many/") &&
                local.listFiles().orEmpty().any { it.resolve("record.json").isFile }) {
                throw android.os.OperationCanceledException()
            }
            val file = files.resolve(id)
            return MatrixCursor(projection!!).apply {
                if (uri.lastPathSegment == "children") {
                    file.listFiles()!!.forEach {
                        if (it.name == "clash") addRow(arrayOf("other","CLASH",DocumentsContract.Document.MIME_TYPE_DIR))
                        addRow(arrayOf("$id/${it.name}",it.name,if (it.isDirectory) DocumentsContract.Document.MIME_TYPE_DIR else "image/png"))
                    }
                } else addRow(arrayOf(file.name))
            }
        }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
            if (mode.contains('w')) ParcelFileDescriptor.open(output, ParcelFileDescriptor.MODE_CREATE or
                ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_WRITE_ONLY)
            else ParcelFileDescriptor.open(files.resolve(DocumentsContract.getDocumentId(uri)), ParcelFileDescriptor.MODE_READ_ONLY)
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            events += "insert:" + values!!.getAsInteger(MediaStore.MediaColumns.IS_PENDING)
            val name = values.getAsString(MediaStore.MediaColumns.DISPLAY_NAME)
            check(names.add(name)) { "Duplicate MediaStore name: $name" }
            return Uri.withAppendedPath(uri,"123")
        }
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int {
            events += "update:" + values!!.getAsInteger(MediaStore.MediaColumns.IS_PENDING)
            return if (fail) 0 else 1
        }
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int {
            events += "delete"
            output.delete()
            return 1
        }
    }

    @Before fun register() {
        for (authority in listOf("books","media")) {
            val provider = Provider()
            provider.attachInfo(ctx, ProviderInfo().apply { this.authority = authority })
            ShadowContentResolver.registerProviderInternal(authority,provider)
        }
    }
    @After fun close() = db.close()

    private fun image(path: String) = files.resolve(path).apply { parentFile!!.mkdirs(); writeBytes(png) }
    private fun zip(path: String) {
        val file = files.resolve(path)
        file.parentFile!!.mkdirs()
        ZipOutputStream(file.outputStream()).use {
            it.putNextEntry(ZipEntry("1.png"))
            it.write(png)
        }
    }

    @Test fun invalidFavoriteNameCannotCommitBooks() = runBlocking {
        image("books/1.png")
        suspend fun load(folder: String) = importBooks(ctx, db, ShelfImport.SINGLE, tree("books"), null, true, folder)
        assertTrue(runCatching { load("x".repeat(129)) }.isFailure)
        assertEquals(0, db.favoriteDao().countFolders())
        assertEquals(0, db.localComicDao().count())
        assertTrue(local.listFiles().orEmpty().none { it.isDirectory })
    }

    @Test fun oversizedGalleryLabelCannotBlockHealthyBooks() = runBlocking {
        image("eh/ok/1.png")
        image("eh/bad/1.png")
        SQLiteDatabase.openOrCreateDatabase(files.resolve("test.db"), null).use {
            it.execSQL("CREATE TABLE DOWNLOAD_DIRNAME(GID,DIRNAME)")
            it.execSQL("INSERT INTO DOWNLOAD_DIRNAME VALUES(1,'ok'),(2,'bad')")
            it.execSQL("CREATE TABLE DOWNLOADS(GID,TITLE_JPN,TITLE,CATEGORY,TIME,LABEL,STATE)")
            it.execSQL("INSERT INTO DOWNLOADS VALUES(1,'Good','title',4,1,'read',3),(2,'Bad','title',4,2,?,3)",
                arrayOf("x".repeat(129)))
        }
        val skipped = mutableListOf<String>()
        assertEquals(1, importBooks(ctx, db, ShelfImport.EH, tree("eh"), doc("test.db"), true, "", skipped))
        assertEquals(1, skipped.size)
        assertEquals("Good", db.localComicDao().bySource("local").single().title)
        assertEquals(1, db.favoriteDao().countItems("(EhViewer)read"))
        assertEquals(1, db.favoriteDao().countFolders())
        assertEquals(1, local.listFiles().orEmpty().count { it.isDirectory })
    }

    @Test fun sixModesAndDatabaseRollback() = runBlocking {
        image("single/第一章/1.png")
        image("multi/A/1.png")
        image("multi/B/1.png")
        zip("single.cbz")
        zip("batch/C.zip")
        zip("batch/D.cbz")
        image("eh/gallery/01.png")
        files.resolve("eh/gallery/ComicInfo.xml").writeText("<old/>")
        image("eh/clash/01.png")
        SQLiteDatabase.openOrCreateDatabase(files.resolve("eh.db"), null).use {
            it.execSQL("CREATE TABLE DOWNLOAD_DIRNAME(GID,DIRNAME)")
            it.execSQL("INSERT INTO DOWNLOAD_DIRNAME VALUES(1,'gallery')")
            it.execSQL("INSERT INTO DOWNLOAD_DIRNAME VALUES(2,'Missing: Vol. 2'),(3,''),(4,'clash')")
            it.execSQL("CREATE TABLE DOWNLOADS(GID,TITLE_JPN,TITLE,CATEGORY,TIME,LABEL,STATE)")
            it.execSQL("INSERT INTO DOWNLOADS VALUES(2,'Missing','title',4,1235,'read',3)")
            it.execSQL("INSERT INTO DOWNLOADS VALUES(1,'書庫','title',4,1234,'read',3)")
            it.execSQL("INSERT INTO DOWNLOADS VALUES(4,'Ambiguous','title',4,1237,'read',3)")
            it.execSQL("INSERT INTO DOWNLOADS VALUES(3,'Empty','title',4,1236,'read',3)")
        }
        suspend fun load(mode: ShelfImport, uri: Uri?) = importBooks(ctx,db,mode,uri,doc("eh.db"),true,"test")
        assertEquals(1,load(ShelfImport.SINGLE,tree("single")))
        assertEquals(2,load(ShelfImport.MULTIPLE,tree("multi")))
        // Same title must not overwrite the directory import.
        assertTrue(runCatching { load(ShelfImport.ARCHIVE,doc("single.cbz")) }.isFailure)
        zip("other.cbz")
        assertEquals(1,load(ShelfImport.ARCHIVE,doc("other.cbz")))
        assertEquals(2,load(ShelfImport.ARCHIVES,tree("batch")))
        val issues = mutableListOf<String>()
        assertEquals(1,importBooks(ctx,db,ShelfImport.EH,tree("eh"),doc("eh.db"),true,"test",issues))
        assertEquals(3,issues.size)
        assertTrue(issues.any { "目录重名" in it })
        assertEquals(7,db.localComicDao().count())
        assertEquals(7,db.favoriteDao().countItems("test"))
        assertEquals(1,db.favoriteDao().countItems("(EhViewer)read"))
        val rows = db.localComicDao().bySource("local")
        val gallery = rows.single { it.title == "書庫" }
        assertEquals(1234L,gallery.createdAt)
        exportBooks(ctx,listOf(File(gallery.directory)),BookFormat.CBZ)
        java.util.zip.ZipFile(output).use { zip ->
            val xml = zip.getInputStream(zip.getEntry("ComicInfo.xml")).bufferedReader().readText()
            assertTrue("<Genre>MANGA</Genre>" in xml && "<Title>書庫</Title>" in xml)
        }
        ComicPages.open(output).use {
            assertEquals("書庫",it.title)
            assertEquals(listOf("MANGA"),it.tags)
        }
        rows.forEach { db.localComicDao().delete(it.comicId,it.sourceKey) }
        assertEquals(7,load(ShelfImport.REBUILD,null))
        val search = LibrarySearch(db) { CommonAssetsModule.provideOpenCcConverter(ctx) }
        assertEquals(1,search.search("书库","local_comics").size)
        zip("more/new.zip")
        zip("more/C.zip")
        assertEquals(1,load(ShelfImport.ARCHIVES,tree("more")))
        assertEquals(8,local.listFiles()!!.count { it.isDirectory })
        assertEquals(8,db.localComicDao().count())
        assertEquals(8,db.favoriteDao().countItems("test"))
        assertEquals(listOf("favorite_items","local_comics"), search.search("new").map { it.kind }.sorted())
    }

    @Test fun importedTagsPreservePunctuation() = runBlocking {
        val tags = listOf("科幻: 太空", "A & B", "冒险/日常")
        image("tags/1.png")
        files.resolve("tags/metadata.json").writeText("""{"tags":${org.json.JSONArray(tags)}}""")
        importBooks(ctx, db, ShelfImport.SINGLE, tree("tags"), null, true, "")
        val stored = org.json.JSONArray(db.localComicDao().bySource("local").single().tagsJson)
        assertEquals(tags, List(stored.length()) { stored.getString(it) })
    }

    @Test fun failedWriteRollsBackStagedFiles() = runBlocking(kotlinx.coroutines.Dispatchers.IO) {
        image("disk/1.png")
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_write BEFORE INSERT ON local_comics BEGIN SELECT RAISE(ABORT,'disk full'); END"
        )
        val result = runCatching { importBooks(ctx,db,ShelfImport.SINGLE,tree("disk"),null,true,"test") }
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("disk full"))
        assertEquals(0,db.localComicDao().count())
        assertFalse(local.listFiles()!!.any { it.isDirectory })
    }

    @Test fun cbzEscapesTitleAndCleansUpFailedPublication() {
        image("story/1.png")
        files.resolve("story/metadata.json").writeText("""{"title":"猫 & 狗 <上>"}""")
        ShelfFiles(ctx).use { batch ->
            val dir = batch.prepare(ShelfImport.SINGLE, tree("story")).single().directory
            exportBooks(ctx, listOf(dir), BookFormat.CBZ)
            java.util.zip.ZipFile(output).use { zip ->
                val xml = zip.getInputStream(zip.getEntry("ComicInfo.xml")).bufferedReader().use { it.readText() }
                assertTrue("<Title>猫 &amp; 狗 &lt;上&gt;</Title>" in xml)
            }
            ComicPages.open(output).use { assertEquals("猫 & 狗 <上>", it.title) }
            events.clear()
            fail = true
            assertThrows(IllegalStateException::class.java) { exportBooks(ctx, listOf(dir), BookFormat.CBZ) }
            assertEquals(listOf("insert:1", "update:0", "delete"), events)
            assertFalse(output.exists())
        }
    }

    @Test fun originalImageAndAtomicPublishFailure() {
        val folder = image("one/1.png").parentFile!!
        ComicPages.open(folder).use {
            it.savePage(ctx.contentResolver,1)
            assertArrayEquals(png,output.readBytes())
            assertEquals(listOf("insert:1","update:0"),events)
            events.clear()
            fail = true
            assertThrows(IllegalStateException::class.java) { it.savePage(ctx.contentResolver,1) }
            assertEquals(listOf("insert:1","update:0","delete"),events)
            assertFalse(output.exists())
        }
    }

    @Test @Config(sdk = [33]) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun pdfA4AndBatch() {
        image("one/1.png")
        image("one/cover.png")
        files.resolve("one/metadata.json").writeText("""{"title":"Test","author":"書"}""")
        image("two/2.png")
        ShelfFiles(ctx).use { batch ->
            val dirs = listOf("one","two").map { batch.prepare(ShelfImport.SINGLE, tree(it)).single().directory }
            exportBooks(ctx,dirs,BookFormat.CBZ)
            java.util.zip.ZipFile(output).use { assertEquals(2,it.size()) }
            exportBooks(ctx,dirs.take(1),BookFormat.PDF)
            assertTrue(output.readBytes().decodeToString().startsWith("%PDF-1.7"))
            val bytes = output.readBytes()
            val text = bytes.toString(Charsets.ISO_8859_1)
            assertTrue(text.contains("/Count 2 /Kids [3 0 R 7 0 R]"))
            assertTrue(text.contains("/Title") && text.contains("/Author"))
            assertTrue(text.contains("/MediaBox [0 0 595 842]"))
            val pos = text.indexOf("stream\n", text.indexOf("/FlateDecode")) + 7
            val rgb = java.util.zip.InflaterInputStream(bytes.inputStream(pos,bytes.size-pos)).use { it.readBytes() }
            assertArrayEquals(byteArrayOf(0,0,0),rgb)
        }
    }

    @Test fun truncatedPagesCannotBePublished() = runBlocking {
        image("broken/1.png")
        image("broken/2.png").writeBytes(png.copyOf(36))
        ZipOutputStream(files.resolve("broken.zip").outputStream()).use { zip ->
            for (n in 1..2) {
                zip.putNextEntry(ZipEntry("$n.png"))
                zip.write(files.resolve("broken/$n.png").readBytes())
            }
        }
        for ((mode,uri) in listOf(ShelfImport.SINGLE to tree("broken"), ShelfImport.ARCHIVE to doc("broken.zip"))) {
            assertTrue(runCatching { importBooks(ctx,db,mode,uri,null,true,"test") }.isFailure)
            assertEquals(0,db.localComicDao().count())
            assertFalse(local.listFiles()!!.any { it.isDirectory })
        }
    }

    @Test fun mixedSourcesPreserveGoodBooks() = runBlocking {
        image("many/good/1.png")
        files.resolve("many/empty").mkdir()
        zip("archives/valid.zip")
        image("archives/bad.zip")
        val issues = mutableListOf<String>()
        assertEquals(1,importBooks(ctx,db,ShelfImport.MULTIPLE,tree("many"),null,true,"test",issues))
        assertTrue("empty" in issues.single())
        assertEquals(1,importBooks(ctx,db,ShelfImport.ARCHIVES,tree("archives"),null,true,"test",issues))
        assertTrue("bad.zip" in issues.last())
        assertEquals(2,local.listFiles()!!.count { it.isDirectory })
        assertEquals(2,db.localComicDao().count())
    }

    @Test fun cancellationAndFavoriteFailurePreserveExistingShelf() = runBlocking {
        image("saved/1.png")
        importBooks(ctx,db,ShelfImport.SINGLE,tree("saved"),null,true,"test")
        val before = db.localComicDao().bySource("local")
        image("many/A/1.png")
        image("many/B/1.png")
        suspend fun load() = importBooks(ctx,db,ShelfImport.MULTIPLE,tree("many"),null,true,"test")
        suspend fun verifyRollback() {
            assertEquals(before,db.localComicDao().bySource("local"))
            assertEquals(1,db.favoriteDao().countItems("test"))
            assertEquals(before.single().directory,local.listFiles()!!.single { it.isDirectory }.path)
            val search = LibrarySearch(db) { CommonAssetsModule.provideOpenCcConverter(ctx) }
            assertTrue(search.search("B","local_comics").isEmpty())
        }
        cancelAfterFirst = true
        assertTrue(runCatching { load() }.exceptionOrNull() is android.os.OperationCanceledException)
        verifyRollback()
        cancelAfterFirst = false
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            db.openHelper.writableDatabase.execSQL(
                "CREATE TRIGGER stop BEFORE INSERT ON favorite_items WHEN (SELECT count(*) FROM local_comics)=3 " +
                    "BEGIN SELECT RAISE(ABORT,'favorite failed'); END"
            )
        }
        assertTrue(runCatching { load() }.exceptionOrNull()?.message.orEmpty().contains("favorite failed"))
        verifyRollback()
    }

    @Test fun revokedLinkCannotBlockRebuild() = runBlocking {
        image("link/1.png")
        importBooks(ctx,db,ShelfImport.SINGLE,tree("link"),null,false,"test")
        val linked = db.localComicDao().bySource("local").single()
        val record = File(linked.directory,"record.json")
        val previous = record.readBytes()
        revoked = "link"
        val base = ctx.getExternalFilesDir(null)!!.resolve("local")
        base.resolve("empty").mkdirs()
        base.resolve("offline").apply { mkdirs() }.resolve("1.png").writeBytes(png)
        val issues = mutableListOf<String>()
        assertEquals(1,importBooks(ctx,db,ShelfImport.REBUILD,null,null,true,"",issues))
        assertEquals(2,issues.size)
        assertTrue(issues.any { "授权失效" in it })
        assertEquals(linked,db.localComicDao().find(linked.comicId,linked.sourceKey))
        assertArrayEquals(previous,record.readBytes())
        assertEquals(2,db.localComicDao().count())
    }

    @Test fun candidateNames() {
        image("many/Good/1.png")
        image("many/Series: Vol 2/1.png")
        image("many/clash/1.png")
        zip("batch/Valid.cbz")
        files.resolve("batch/Series: Vol 2").mkdir()
        ShelfFiles(ctx).use {
            assertEquals("Valid",it.prepare(ShelfImport.ARCHIVES,tree("batch")).single().title)
            assertTrue(it.skipped.isEmpty())
            val titles = it.prepare(ShelfImport.MULTIPLE, tree("many")).map { book -> book.title }
            assertEquals(listOf("Good", "Series: Vol 2"), titles.sorted())
            assertEquals(2, it.skipped.size)
        }
    }

    @Test fun timeoutIsLocal() {
        image("many/slow/1.png")
        image("many/Good/1.png")
        ShelfFiles(ctx).use {
            assertEquals("Good",it.prepare(ShelfImport.MULTIPLE,tree("many")).single().title)
            assertTrue("timeout" in it.skipped.single())
        }
    }

    @Test fun rebuildCannotStealTitle() = runBlocking {
        for (name in listOf("A","B")) image("many/$name/1.png")
        importBooks(ctx,db,ShelfImport.MULTIPLE,tree("many"),null,true,"")
        val row = db.localComicDao().bySource("local").single { it.title=="A" }
        val meta = File(row.directory,"images/metadata.json")
        meta.writeText("""{"title":"b"}""")
        assertEquals(1,importBooks(ctx,db,ShelfImport.REBUILD,null,null,true,""))
        assertEquals(row,db.localComicDao().find(row.comicId,row.sourceKey))
        meta.writeText("""{"title":"C"}""")
        assertEquals(2,importBooks(ctx,db,ShelfImport.REBUILD,null,null,true,""))
        assertEquals("C",db.localComicDao().find(row.comicId,row.sourceKey)?.title)
    }

    @Test fun linkedChapterRemovalPreservesOriginalsAndIdsAfterRebuild() = runBlocking {
        val first = image("linked/1/1.png")
        val second = image("linked/2/1.png")
        importBooks(ctx, db, ShelfImport.SINGLE, tree("linked"), null, false, "")
        val dao = db.localComicDao()
        val row = dao.bySource("local").single()
        val ids = row.chapterNames().keys.toList()
        assertEquals(2, ids.size)
        val file = ShelfCleanup.prepare(ctx, db, listOf(row), setOf(ids.first()), false, false, true, 15_000)
        ShelfCleanup.finish(ctx, db, file)
        assertEquals(1, importBooks(ctx, db, ShelfImport.REBUILD, null, null, true, ""))
        assertEquals(setOf(ids.last()), dao.find(row.comicId, row.sourceKey)!!.chapterNames().keys)
        assertArrayEquals(png, first.readBytes())
        assertArrayEquals(png, second.readBytes())
    }

    @Test fun epubAndPdfPreserveTitleAndAuthor() {
        image("story/1.png")
        files.resolve("story/metadata.json").writeText("""{"title":"猫 & 狗","author":"小林"}""")
        ShelfFiles(ctx).use { batch ->
            val dirs = listOf(batch.prepare(ShelfImport.SINGLE, tree("story")).single().directory)
            exportBooks(ctx, dirs, BookFormat.EPUB)
            assertTrue(names.last().endsWith(".epub"))
            java.util.zip.ZipFile(output).use { zip ->
                fun xml(name: String) = zip.getInputStream(zip.getEntry(name)).bufferedReader().use { it.readText() }
                assertTrue("<title>猫 &amp; 狗</title>" in xml("nav.xhtml"))
                assertTrue("<dc:creator>小林</dc:creator>" in xml("content.opf"))
            }
            exportBooks(ctx, dirs, BookFormat.PDF)
            assertTrue(names.last().endsWith(".pdf"))
            val pdf = output.readBytes().toString(Charsets.ISO_8859_1)
            assertTrue("/Title <FEFF732b00200026002072d7> /Author <FEFF5c0f6797>" in pdf)
            assertEquals(listOf("insert:1", "update:0", "insert:1", "update:0"), events)
        }
    }

    @Test fun repeatedExportsKeepRealExtensionsAndReimport() {
        image("source/1.png")
        val title = "本:" + "長".repeat(58) + "discard"
        val safe = "本_" + "長".repeat(58)
        files.resolve("source/metadata.json").writeText("""{"title":"$title"}""")
        val imports = files.resolve("downloads").apply { mkdirs() }
        ShelfFiles(ctx).use { batch ->
            val dir = batch.prepare(ShelfImport.SINGLE, tree("source")).single().directory
            repeat(3) {
                exportBooks(ctx, listOf(dir), BookFormat.CBZ)
                val name = names.last()
                assertTrue(name.matches(Regex("$safe-[A-Za-z0-9_-]+[.]cbz")))
                output.copyTo(imports.resolve(name))
                assertEquals(title, batch.prepare(ShelfImport.ARCHIVE, doc("downloads/$name")).single().title)
            }
            val restored = batch.prepare(ShelfImport.ARCHIVES, tree("downloads"))
            assertEquals(List(3) { title }, restored.map { it.title })
            assertTrue(batch.skipped.isEmpty())
            batch.open(dir).use { book ->
                repeat(2) {
                    book.savePage(ctx.contentResolver, 1)
                    assertTrue(names.last().matches(Regex("page-1-[A-Za-z0-9_-]+[.]png")))
                }
            }
            assertEquals(5, names.size)
        }
    }

    @Test fun repeatedBatchExportsKeepExtensions() {
        image("one/1.png")
        image("two/1.png")
        ShelfFiles(ctx).use { batch ->
            val dirs = listOf("one", "two").map { batch.prepare(ShelfImport.SINGLE, tree(it)).single().directory }
            for (format in BookFormat.entries) {
                val ext = format.name.lowercase()
                repeat(2) {
                    exportBooks(ctx, dirs, format)
                    assertTrue(names.last().matches(Regex("comics_export_$ext-[A-Za-z0-9_-]+[.]zip")))
                    java.util.zip.ZipFile(output).use { zip ->
                        assertEquals(listOf("1-one.$ext", "2-two.$ext"), zip.entries().asSequence().map { it.name }.toList())
                    }
                }
            }
            assertEquals(6, names.size)
        }
    }
}
