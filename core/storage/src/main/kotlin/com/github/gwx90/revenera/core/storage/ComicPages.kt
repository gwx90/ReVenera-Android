package com.github.gwx90.revenera.core.storage

import android.graphics.ImageDecoder
import com.github.gwx90.revenera.core.common.io.FileMagicDetector
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.*

internal const val MEMBER_LIMIT = 256L * 1024 * 1024
internal const val META_LIMIT = 4L * 1024 * 1024

internal fun checkpoint() {
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException("已取消")
}

fun InputStream.transfer(
    out: OutputStream, limit: Long, crc: CRC32? = null, checkActive: () -> Unit = {},
): Long {
    val buffer = ByteArray(65536)
    var count = 0L
    while (true) {
        checkpoint()
        checkActive()
        val n = read(buffer)
        if (n < 0) return count
        count += n
        if (count > limit) throw IOException("文件超过配额 ${limit / 1048576} MiB")
        checkActive()
        crc?.update(buffer, 0, n)
        out.write(buffer, 0, n)
    }
}

private val driveLetter = Regex("[A-Za-z]:")

internal fun safeName(name: String): String {
    require(name.length in 1..4096 && name.count { it == '/' } <= 64 &&
        '\\' !in name && name.none { it.isISOControl() } &&
        name.split('/').none { it.isBlank() || it == "." || it == ".." || driveLetter.matches(it) }
    ) { "不安全的文件路径" }
    return name
}

internal fun String.imageName() = substringAfterLast('.').lowercase() in
    setOf("jpg","jpeg","jpe","png","gif","webp","bmp","avif","heic","heif")

internal fun String.bookPart(): Boolean {
    require(substringAfterLast('.').lowercase() !in setOf("tiff", "tif", "jxl", "jp2", "svg", "ico", "psd")) {
        "包含不支持的图片：$this"
    }
    return imageName() || substringAfterLast('/').lowercase() in setOf("metadata.json", "comicinfo.xml")
}

internal data class Part(val path: String, val size: Long = -1, val crc: Long = -1, val open: () -> InputStream) {
    fun copy(out: OutputStream, limit: Long = MEMBER_LIMIT, checkActive: () -> Unit = {}) {
        val check = if (crc >= 0) CRC32() else null
        val length = open().use { it.transfer(out, limit, check, checkActive) }
        if ((size >= 0 && size != length) || (check != null && check.value != crc)) {
            throw IOException("文件损坏或不完整：$path")
        }
    }

    fun bytes(): ByteArray = java.io.ByteArrayOutputStream().also { copy(it, META_LIMIT) }.toByteArray()
}

fun verifyPageImage(file: File): String {
    val name = file.name
    if (file.length() !in 1..MEMBER_LIMIT) throw IOException("图片大小无效：$name")
    val format = file.inputStream().use { FileMagicDetector.detect(it.readNBytes(64)) }
    if (!format.isImage) throw IOException("图片格式不支持或已损坏：$name")
    decodePage(file, name)
    return format.extension
}

private fun decodePage(file: File, name: String) {
    checkpoint()
    try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val largest = maxOf(info.size.width, info.size.height)
            decoder.setTargetSampleSize(1 + (largest - 1) / 512)
            decoder.setOnPartialImageListener { false }
        }.recycle()
    } catch (e: IOException) {
        throw IOException("图片无法完整解码：$name（${e.message}）", e)
    }
}

data class BookChapter(val title: String, val start: Int, val end: Int)

/** The decoder owns this one file independently of the open book. */
class TemporaryPage internal constructor(val file: File) : Closeable {
    override fun close() { file.delete() }
}

/** Blocking, 1-based. Keep this handle open while consuming streams. */
class ComicPages private constructor(parts: List<Part>, fallback: String, private val zip: ZipFile?, record: JsonObject?) : Closeable {
    private val images = parts.filter { it.path.imageName() }
    private val covers = images.filter { part ->
        val folder = part.path.substringBeforeLast('/', "")
        part.path.substringAfterLast('/').substringBeforeLast('.').equals("cover", true) &&
            (folder.isEmpty() || images.all { it.path.startsWith("$folder/") })
    }
    private val groups = (images - covers.toSet()).groupBy { it.path.substringBeforeLast('/', "") }
        .toSortedMap(compareBy({ natural(it) }, { it }))
    internal val pages = groups.values.flatMap { group ->
        group.sortedWith(compareBy({ natural(it.path) }, { it.path }))
    }
    val count get() = pages.size
    internal val cover = covers.singleOrNull() ?: pages.firstOrNull() ?: error("没有可读图片")
    internal val original = parts.singleNamed("metadata.json")?.bytes()
    internal val meta = original?.let {
        try {
            Json.parseToJsonElement(it.decodeToString(throwOnInvalidSequence = true)) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: java.nio.charset.CharacterCodingException) {
            null
        }
    }
    val title = record?.get("override")?.jsonPrimitive?.content
        ?: (meta?.get("title") as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) ?: fallback
    val author = (meta?.get("author") as? JsonPrimitive)?.contentOrNull.orEmpty()
    val tags = (meta?.get("tags") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        .let { tags -> record?.get("category")?.let { (tags + it.jsonPrimitive.content).distinct() } ?: tags }
    val chapters: List<BookChapter>
    internal val chapterIds = (record?.get("chapterIds") as? JsonArray)?.map { it.jsonPrimitive.content }

    /** Physical order, independent of the online chapter groups. Older books used Room order. */
    fun diskChapterIds(downloaded: Collection<String>): List<String> {
        val ids = chapterIds ?: downloaded.toList()
        require(ids.size == chapters.size && ids.size == downloaded.size &&
            ids.toSet() == downloaded.toSet()) { "章节索引已变化" }
        return ids
    }

    init {
        require(count > 0 && covers.size <= 1) { "缺少正文或封面重名" }
        val ranges = meta?.get("chapters")?.takeUnless { it is JsonNull }?.jsonArray.orEmpty()
        if (ranges.isNotEmpty()) {
            val parsed = ranges.map { entry ->
                val row = entry.jsonObject
                BookChapter(row.getValue("title").jsonPrimitive.content, row.getValue("start").jsonPrimitive.int,
                    row.getValue("end").jsonPrimitive.int)
            }
            // Flutter wrote the chapter ordinal as start. Recover only if all lengths cover every page.
            var next = 1
            val ordinal = parsed.withIndex().all { (i, ch) -> ch.start == i + 1 }
            chapters = parsed.map { ch ->
                require(ch.start > 0 && ch.end in ch.start..count && (ordinal || ch.start == next)) { "章节页码无效" }
                val start = next
                next += ch.end - ch.start + 1
                BookChapter(ch.title, start, next - 1)
            }
            require(next == count + 1) { "章节范围未覆盖全部图片" }
        } else {
            var start = 1
            chapters = if (groups.size == 1 && "" in groups) emptyList() else groups.map { (name, group) ->
                val n = group.size
                BookChapter(name.ifBlank { title }, start, start + n - 1).also { start += n }
            }
        }
    }

    fun openPage(page: Int): InputStream = pages[page - 1].open()
    fun openCover(): InputStream = cover.open()
    private fun part(ep: Int, page: Int): Part {
        val chapter = chapters.ifEmpty { listOf(BookChapter(title, 1, count)) }[ep - 1]
        require(page in 1..chapter.end - chapter.start + 1)
        return pages[chapter.start + page - 2]
    }

    fun openPage(ep: Int, page: Int): InputStream = part(ep, page).open()

    /** Both numbers are 1-based. Retain until all decoders using this page have closed. */
    suspend fun materializePage(cacheDir: File, ep: Int, page: Int): TemporaryPage {
        val source = part(ep, page)
        val caller = currentCoroutineContext()
        var pending: File? = null
        try {
            return runInterruptible(Dispatchers.IO) {
                val file = File.createTempFile("page-", "." + source.path.substringAfterLast('.'), cacheDir)
                pending = file
                file.outputStream().use { out -> source.copy(out) { caller.ensureActive() } }
                caller.ensureActive()
                TemporaryPage(file)
            }
        } catch (failure: Throwable) {
            pending?.delete()
            throw failure
        }
    }

    /** Container checks for host callers. Shelf imports additionally decode each page from scratch. */
    fun verify() = verify(null)

    internal fun verify(scratch: File?) {
        for (part in images) {
            val header = part.open().use { it.readNBytes(64) }
            require(FileMagicDetector.detect(header).isImage) { "图片格式不支持或已损坏：${part.path}" }
            if (scratch == null) part.copy(OutputStream.nullOutputStream())
            else {
                scratch.outputStream().use { part.copy(it) }
                decodePage(scratch, part.path)
            }
        }
    }

    override fun close() { zip?.close() }

    companion object {
        private val digits = Regex("[0-9]+")
        private fun natural(path: String) = digits.replace(path) { it.value.padStart(20, '0') }
        private fun List<Part>.singleNamed(name: String): Part? {
            val matches = filter { it.path.substringAfterLast('/').equals(name, true) }
            require(matches.size <= 1) { "元数据重名：$name" }
            return matches.firstOrNull()
        }

        internal fun fromParts(parts: List<Part>, fallback: String, zip: ZipFile? = null, record: JsonObject? = null): ComicPages {
            require(parts.map { safeName(it.path).lowercase() }.toSet().size == parts.size) { "文件重名" }
            val book = ComicPages(parts, fallback, zip, record)
            val keep = record?.get("keptOrdinals") as? JsonArray ?: return book
            val retained = mutableListOf<Part>()
            if (book.cover !in book.pages) retained.add(book.cover)
            var next = 1
            val ranges = buildJsonArray {
                for (ordinal in keep) {
                    val chapter = book.chapters[ordinal.jsonPrimitive.int]
                    retained.addAll(book.pages.subList(chapter.start - 1, chapter.end))
                    addJsonObject {
                        put("title", chapter.title)
                        put("start", next)
                        next += chapter.end - chapter.start + 1
                        put("end", next - 1)
                    }
                }
            }
            val meta = JsonObject(book.meta.orEmpty() + ("chapters" to ranges)).toString().toByteArray()
            retained.add(Part("metadata.json", meta.size.toLong()) { meta.inputStream() })
            return ComicPages(retained, fallback, zip, record)
        }

        fun open(file: File, fallback: String = file.nameWithoutExtension) = open(file, fallback, null)

        internal fun open(file: File, fallback: String, record: JsonObject?): ComicPages {
            if (file.isDirectory) {
                val parts = file.walkTopDown().onEnter { require(!Files.isSymbolicLink(it.toPath())); true }
                    .onFail { _, error -> throw error }.filter { it.isFile && it.name.bookPart() }.map {
                        require(!Files.isSymbolicLink(it.toPath()))
                        Part(it.relativeTo(file).invariantSeparatorsPath, it.length(), open = it::inputStream)
                    }.toList()
                return fromParts(parts, fallback, record = record)
            }
            val zip = try { ZipFile(file) } catch (e: java.util.zip.ZipException) {
                throw IOException("ZIP 格式不支持或归档已损坏：${e.message}", e)
            }
            try {
                require(zip.size() <= 65536) { "归档条目超过 65536" }
                val parts = zip.entries().asSequence().mapNotNull { entry ->
                    checkpoint()
                    val name = safeName(entry.name.removeSuffix("/"))
                    if (entry.isDirectory || !name.bookPart()) return@mapNotNull null
                    require(entry.size in 0..MEMBER_LIMIT) { "单页超过 256 MiB" }
                    Part(name, entry.size, entry.crc) { zip.getInputStream(entry) }
                }.toList()
                return fromParts(parts, fallback, zip, record)
            } catch (failure: Throwable) {
                zip.close()
                throw failure
            }
        }
    }
}
