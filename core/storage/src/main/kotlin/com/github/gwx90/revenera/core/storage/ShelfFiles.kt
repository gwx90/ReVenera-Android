package com.github.gwx90.revenera.core.storage

import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import com.github.gwx90.revenera.core.common.io.DetectedFormat
import com.github.gwx90.revenera.core.common.io.FileMagicDetector
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.nio.file.Files
import java.util.UUID
import kotlinx.serialization.json.*

enum class ShelfImport(val label: String) {
    SINGLE("单本目录"), MULTIPLE("多本目录"), ARCHIVE("单个归档"), ARCHIVES("批量归档目录"),
    EH("EhViewer 数据库和下载目录"), REBUILD("重建本地索引")
}

data class ShelfEntry(
    val directory: File, val cover: String, val title: String, val author: String, val tags: List<String>,
    val chapters: List<BookChapter>, val created: Long, val folder: String?,
    val chapterIds: List<String>? = null,
)

private val archiveTypes = setOf("cbz", "zip", "cb7", "7z")
const val ARCHIVE_LIMIT = 8L * 1024 * 1024 * 1024

/** The caller owns the empty staging directory and removes it on any failure. */
internal fun stageArchive(input: InputStream, stage: File, cache: File) {
    val file = File.createTempFile("archive-", ".tmp", cache)
    try {
        file.outputStream().use { input.transfer(it, ARCHIVE_LIMIT) }
        when (file.inputStream().use { FileMagicDetector.detect(it.readNBytes(64)) }) {
            DetectedFormat.ZIP -> Files.move(file.toPath(), stage.resolve("book.cbz").toPath())
            DetectedFormat.SEVEN_Z -> {
                val images = stage.resolve("images")
                check(images.mkdir())
                try {
                    SevenZipArchive(file, cache).use { archive ->
                        val names = HashSet<String>()
                        for (member in archive.entries) {
                            checkpoint()
                            val path = safeName(member.name.removeSuffix("/"))
                            if (member.isDirectory || !path.bookPart()) continue
                            require(names.add(path.lowercase())) { "7z 条目重名：$path" }
                            val target = images.resolve(path)
                            target.parentFile!!.mkdirs()
                            archive.export(member.index, target, if (path.imageName()) MEMBER_LIMIT else META_LIMIT)
                        }
                    }
                } catch (e: InterruptedIOException) {
                    throw e
                } catch (e: IOException) {
                    throw IOException("7z 解压失败（不支持加密，固实块限 1 GiB，成员限 256 MiB）。请检查归档完整性和可用空间：${e.message}", e)
                }
            }
            else -> throw IOException("归档格式不支持，仅支持 ZIP/CBZ 和 7Z/CB7")
        }
    } finally {
        file.delete()
    }
}

private data class Node(val uri: Uri, val name: String, val directory: Boolean)
internal data class Gallery(val name: String, val title: String, val category: String, val time: Long, val folder: String)

internal fun galleries(file: File): List<Gallery> {
    val categories = listOf("MISC","DOUJINSHI","MANGA","ARTISTCG","GAMECG","IMAGE SET","COSPLAY","ASIAN PORN","NON-H","WESTERN")
    return SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
        db.rawQuery("""SELECT n.DIRNAME,d.TITLE_JPN,d.TITLE,d.CATEGORY,d.TIME,d.LABEL
            FROM DOWNLOAD_DIRNAME n JOIN DOWNLOADS d ON n.GID=d.GID
            WHERE d.STATE=3 ORDER BY d.TIME DESC""", null).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    checkpoint()
                    val name = rows.getString(0).orEmpty()
                    add(Gallery(name, rows.getString(1).orEmpty().ifBlank { rows.getString(2) ?: name },
                        categories.getOrElse(31 - rows.getInt(3).countLeadingZeroBits()) { "MISC" },
                        rows.getLong(4), "(EhViewer)" + rows.getString(5).orEmpty().ifBlank { "默认" }))
                }
            }
        }
    }
}

/** One import batch. Close rolls back only newly created, private directories until committed. */
class ShelfFiles(private val context: Context) : AutoCloseable {
    private val resolver = context.contentResolver
    private val root = context.filesDir.resolve("local")
    // Only delete files created by this batch, including regenerated thumbnails on rebuild.
    private val pending = linkedMapOf<File, File>()

    private val failures = mutableListOf<String>()
    val skipped: List<String> get() = failures

    fun discard(directory: File) {
        val target = pending[directory] ?: return
        check(target.deleteRecursively()) { "无法清理导入文件" }
        pending.remove(directory)
    }

    private inline fun attempt(name: String, load: () -> ShelfEntry?): ShelfEntry? {
        checkpoint()
        val before = pending.size
        return try {
            load()
        } catch (e: Exception) {
            if (e is InterruptedException ||
                e is java.util.concurrent.CancellationException || e is android.os.OperationCanceledException) throw e
            checkpoint()
            if (pending.size > before) discard(pending.keys.last())
            failures.add("$name：${e.message ?: e.javaClass.simpleName}")
            null
        }
    }

    private val acquired = mutableSetOf<Uri>()

    fun commit() {
        pending.clear()
        acquired.clear()
    }
    override fun close() {
        pending.values.forEach { it.deleteRecursively() }
        acquired.forEach { resolver.releasePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        acquired.clear()
        pending.clear()
    }

    private fun input(uri: Uri): InputStream = resolver.openInputStream(uri) ?: throw IOException("无法读取所选文件")

    private fun listNodes(uri: Uri): List<Node> {
        val parent = DocumentsContract.buildChildDocumentsUriUsingTree(uri, DocumentsContract.getDocumentId(uri))
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE)
        return checkNotNull(resolver.query(parent, columns, null, null, null)).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    checkpoint()
                    val name = cursor.getString(1).orEmpty()
                    add(Node(DocumentsContract.buildDocumentUriUsingTree(uri, cursor.getString(0)), name,
                        cursor.getString(2) == Document.MIME_TYPE_DIR))
                }
                check(!cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING)) { "目录尚未加载完成，请重试" }
            }
        }
    }

    private fun validateName(name: String) {
        require('/' !in safeName(name)) { "文件名称无效：$name" }
    }

    private fun children(uri: Uri): List<Node> {
        val names = HashSet<String>()
        return listNodes(uri).onEach {
            validateName(it.name)
            require(names.add(it.name.lowercase())) { "文件重名：${it.name}" }
        }
    }

    private fun candidates(tree: Uri, archives: Boolean, copy: Boolean): List<ShelfEntry> {
        val nodes = listNodes(tree).filter {
            if (archives) !it.directory && it.name.substringAfterLast('.', "").lowercase() in archiveTypes
            else it.directory && !it.name.startsWith('.')
        }
        val counts = nodes.groupingBy { it.name.lowercase() }.eachCount()
        return nodes.mapNotNull { node ->
            attempt(node.name) {
                require(counts[node.name.lowercase()] == 1) { "文件重名" }
                stage(node, copy)
            }
        }
    }

    private fun parts(uri: Uri): List<Part> = buildList {
        fun addFile(node: Node, prefix: String) {
            if (node.name.bookPart()) add(Part(prefix + node.name) { input(node.uri) })
        }
        for (node in children(uri)) {
            if (!node.directory) addFile(node, "")
            else if (!node.name.startsWith('.')) {
                for (child in children(node.uri)) {
                    require(!child.directory) { "章节中不能再嵌套目录：${node.name}" }
                    addFile(child, node.name + "/")
                }
            }
        }
    }

    private fun displayName(uri: Uri): String =
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: "本地漫画"

    /** Pass the library row's directory. Only app-owned library paths may be reopened. */
    fun open(directory: File): ComicPages {
        val canonical = directory.canonicalFile
        require(canonical.parentFile == root.canonicalFile ||
            canonical.parentFile == context.getExternalFilesDir(null)?.resolve("local")?.canonicalFile)
        if (canonical.parentFile != root.canonicalFile) return ComicPages.open(canonical)
        val record = record(canonical)
        val name = record.getValue("title").jsonPrimitive.content
        val link = record["uri"]?.jsonPrimitive?.content
        if (link != null) return ComicPages.fromParts(parts(Uri.parse(link)), name, record = record)
        val archive = canonical.resolve("book.cbz")
        return ComicPages.open(if (archive.exists()) archive else canonical.resolve("images"), name, record)
    }

    private fun record(dir: File) = Json.parseToJsonElement(dir.resolve("record.json").readText()).jsonObject

    private fun describe(dir: File, meta: JsonObject): ShelfEntry = open(dir).use { book ->
        val scratch = File.createTempFile("verify-", ".img", context.cacheDir)
        try { book.verify(scratch) } finally { scratch.delete() }
        val cover = if (dir.parentFile == root) {
            val target = dir.resolve("thumbnail")
            if (!target.exists()) {
                pending.putIfAbsent(dir, target)
                target.outputStream().use { book.cover.copy(it) }
            }
            target.name
        } else book.cover.path
        ShelfEntry(dir, cover, book.title, book.author, book.tags,
            book.chapters, meta["time"]?.jsonPrimitive?.long ?: dir.lastModified(), meta["folder"]?.jsonPrimitive?.content,
            book.chapterIds?.takeIf { it.size == book.chapters.size && it.distinct().size == it.size })
    }

    private fun stage(node: Node, copy: Boolean, gallery: Gallery? = null): ShelfEntry {
        checkpoint()
        validateName(node.name)
        val dir = root.resolve(UUID.randomUUID().toString())
        check(dir.mkdir()) { "无法创建漫画目录" }
        pending[dir] = dir
        if (!node.directory) {
            require(node.name.substringAfterLast('.', "").lowercase() in archiveTypes) {
                "请选择 CBZ、ZIP、CB7 或 7z 漫画归档，备份请使用迁移入口"
            }
            input(node.uri).use { stageArchive(it, dir, context.cacheDir) }
        } else if (copy) {
            val images = dir.resolve("images")
            check(images.mkdir())
            for (part in parts(node.uri)) {
                val out = images.resolve(part.path)
                out.parentFile!!.mkdirs()
                out.outputStream().use { part.copy(it) }
            }
        }
        val meta = buildJsonObject {
            put("title", gallery?.title ?: if (node.directory) node.name else node.name.substringBeforeLast('.'))
            if (node.directory && !copy) put("uri", node.uri.toString())
            put("time", gallery?.time?.takeIf { it > 0 } ?: System.currentTimeMillis())
            if (gallery != null) {
                put("override", gallery.title)
                put("category", gallery.category)
                put("folder", gallery.folder)
            }
        }
        dir.resolve("record.json").writeText(meta.toString())
        return describe(dir, meta)
    }

    fun prepare(mode: ShelfImport, uri: Uri? = null, database: Uri? = null, copy: Boolean = true): List<ShelfEntry> {
        root.mkdirs()
        root.resolve(".nomedia").createNewFile()
        val entries = when (mode) {
            ShelfImport.REBUILD -> {
                val managed = checkNotNull(root.listFiles()).filter {
                    !it.name.startsWith('.') && it.isDirectory &&
                        !Files.isSymbolicLink(it.toPath()) && it.resolve("record.json").isFile
                }
                val external = context.getExternalFilesDir(null)?.resolve("local")?.listFiles().orEmpty()
                    .filter { it.isDirectory && !it.name.startsWith('.') && !Files.isSymbolicLink(it.toPath()) }
                managed.mapNotNull { dir ->
                    attempt(dir.name) {
                        val meta = record(dir)
                        if (meta["download"] == JsonPrimitive(true)) null else describe(dir, meta)
                    }
                } +
                    external.mapNotNull { attempt(it.name) { describe(it, JsonObject(emptyMap())) } }
            }
            ShelfImport.ARCHIVE -> listOf(stage(Node(requireNotNull(uri), displayName(uri), false), true))
            else -> {
                requireNotNull(uri)
                val tree = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
                if (!copy && mode != ShelfImport.ARCHIVES) {
                    if (resolver.persistedUriPermissions.none { it.uri == uri && it.isReadPermission }) {
                        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        acquired.add(uri)
                    }
                }
                when (mode) {
                    ShelfImport.SINGLE -> listOf(stage(Node(tree, displayName(tree), true), copy))
                    ShelfImport.MULTIPLE -> candidates(tree, archives = false, copy = copy)
                    ShelfImport.ARCHIVES -> candidates(tree, archives = true, copy = true)
                    else -> {
                        val folders = listNodes(tree).filter { it.directory }.groupBy { it.name.lowercase() }
                        val file = File.createTempFile("eh-", ".db", context.cacheDir)
                        try {
                            input(requireNotNull(database)).use { src -> file.outputStream().use { src.transfer(it, ARCHIVE_LIMIT) } }
                            galleries(file).mapNotNull { gallery ->
                                attempt(gallery.name) {
                                    validateName(gallery.name)
                                    val matches = requireNotNull(folders[gallery.name.lowercase()]) { "缺少 EhViewer 目录" }
                                    stage(requireNotNull(matches.singleOrNull()) { "EhViewer 目录重名" }, copy, gallery)
                                }
                            }
                        } finally { file.delete() }
                    }
                }
            }
        }
        require(entries.isNotEmpty()) { skipped.joinToString("\n").ifEmpty { "没有可导入的漫画" } }
        return entries
    }
}
