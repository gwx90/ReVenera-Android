package com.github.gwx90.revenera.core.storage

import android.content.ContentResolver
import android.content.ContentValues
import java.nio.file.Files
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import com.github.gwx90.revenera.core.common.io.FileMagicDetector
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.*

enum class BookFormat(val mime: String) {
    CBZ("application/vnd.comicbook+zip"), EPUB("application/epub+zip"), PDF("application/pdf")
}

private fun Appendable.xmlText(value: String) {
    var i = 0
    while (i < value.length) {
        when (val ch = value[i++]) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\r' -> append("&#13;")
            '\t', '\n', in ' '..'\uD7FF', in '\uE000'..'\uFFFD' -> append(ch)
            in '\uD800'..'\uDBFF' -> if (i < value.length && value[i].isLowSurrogate()) {
                append(ch).append(value[i++])
            }
        }
    }
}

private fun ZipOutputStream.xml(path: String, body: Appendable.() -> Unit) {
    putNextEntry(ZipEntry(path))
    val writer = bufferedWriter()
    writer.body()
    writer.flush()
    closeEntry()
}

private fun Part.format() = open().use { FileMagicDetector.detect(it.readNBytes(64)) }.also {
    require(it.isImage) { "无法识别图片：$path" }
}

private fun ZipOutputStream.image(path: String, part: Part): Pair<String, String> {
    val format = part.format()
    val name = "$path.${format.extension}"
    putNextEntry(ZipEntry(name))
    part.copy(this)
    closeEntry()
    return name to format.mimeType
}

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
private fun ComicPages.cbz(zip: ZipOutputStream) {
    val metadata = buildJsonObject {
        meta?.forEach { (key, value) -> put(key, value) }
        put("title", title)
        put("author", author)
        put("tags", JsonArray(tags.map(::JsonPrimitive)))
        put("chapters", if (chapters.isEmpty()) JsonNull else buildJsonArray {
            val previous = meta?.get("chapters") as? JsonArray
            chapters.forEachIndexed { index, ch ->
                addJsonObject {
                    (previous?.getOrNull(index) as? JsonObject)?.forEach { (key, value) -> put(key, value) }
                    put("title", ch.title)
                    put("start", ch.start)
                    put("end", ch.end)
                }
            }
        })
    }
    val entry = ZipEntry("metadata.json")
    zip.putNextEntry(entry)
    Json.encodeToStream(metadata, zip)
    zip.closeEntry()
    if (entry.size > META_LIMIT) throw IOException("metadata.json 超过 4 MiB")

    zip.xml("ComicInfo.xml") {
        append("<ComicInfo><Title>")
        xmlText(title)
        append("</Title><Series>")
        xmlText(title)
        append("</Series><Writer>")
        xmlText(author)
        append("</Writer><Genre>")
        tags.forEachIndexed { index, tag ->
            if (index > 0) append(", ")
            xmlText(tag)
        }
        append("</Genre><Notes>")
        chapters.forEachIndexed { index, chapter ->
            append(if (index == 0) "Chapters: " else "; ")
            xmlText(chapter.title)
            append(": ${chapter.start}-${chapter.end}")
        }
        append("</Notes><PageCount>$count</PageCount></ComicInfo>")
    }
    zip.image("cover", cover)
    pages.forEachIndexed { i, part -> zip.image((i + 1).toString().padStart(count.toString().length, '0'), part) }
}

private fun ComicPages.epub(zip: ZipOutputStream) {
    val mime = BookFormat.EPUB.mime.toByteArray()
    zip.putNextEntry(ZipEntry("mimetype").apply {
        method = ZipEntry.STORED
        size = mime.size.toLong()
        crc = CRC32().apply { update(mime) }.value
    })
    zip.write(mime)
    zip.closeEntry()
    zip.xml("META-INF/container.xml") {
        append("""<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles>
            <rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
    }
    val id = "urn:uuid:${UUID.randomUUID()}"
    val sections = chapters.ifEmpty { listOf(BookChapter(title, 1, count)) }
    zip.xml("nav.xhtml") {
        append("""<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>""")
        xmlText(title)
        append("""</title></head><body><nav epub:type="toc"><ol>""")
        sections.forEachIndexed { index, chapter ->
            append("""<li><a href="OEBPS/${index + 1}.html">""")
            xmlText(chapter.title)
            append("</a></li>")
        }
        append("</ol></nav></body></html>")
    }
    zip.xml("toc.ncx") {
        append("""<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
            <head><meta name="dtb:uid" content="$id"/></head><docTitle><text>""")
        xmlText(title)
        append("</text></docTitle><navMap>")
        sections.forEachIndexed { index, chapter ->
            val n = index + 1
            append("""<navPoint id="p$n" playOrder="$n"><navLabel><text>""")
            xmlText(chapter.title)
            append("""</text></navLabel><content src="OEBPS/$n.html"/></navPoint>""")
        }
        append("</navMap></ncx>")
    }

    // Index 0 is the cover. Page numbers directly index the remaining image entries.
    val images = ArrayList<Pair<String, String>>(count + 1)
    images.add(zip.image("OEBPS/images/cover", cover))
    pages.forEachIndexed { index, part -> images.add(zip.image("OEBPS/images/img${index + 1}", part)) }
    sections.forEachIndexed { index, chapter ->
        zip.xml("OEBPS/${index + 1}.html") {
            append("""<html xmlns="http://www.w3.org/1999/xhtml"><head><title>""")
            xmlText(chapter.title)
            append("</title></head><body>")
            for (page in chapter.start..chapter.end) {
                val src = images[page].first.removePrefix("OEBPS/")
                append("""<div><img src="$src" alt="$page" style="width:100%"/></div>""")
            }
            append("</body></html>")
        }
    }
    zip.xml("content.opf") {
        append("""<package xmlns="http://www.idpf.org/2007/opf" unique-identifier="uid" version="3.0">
            <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="uid">$id</dc:identifier><dc:title>""")
        xmlText(title)
        append("</dc:title><dc:language>und</dc:language><dc:creator>")
        xmlText(author)
        append("</dc:creator>")
        for (tag in tags) {
            append("<dc:subject>")
            xmlText(tag)
            append("</dc:subject>")
        }
        val modified = Instant.now().truncatedTo(ChronoUnit.SECONDS)
        append("""<meta property="dcterms:modified">$modified</meta></metadata><manifest>
            <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
            <item id="toc" href="toc.ncx" media-type="application/x-dtbncx+xml"/>""")
        images.forEachIndexed { index, (href, type) ->
            val name = if (index == 0) "cover" else "img$index"
            append("""<item id="$name" href="$href" media-type="$type" """)
            if (index == 0) append("properties=\"cover-image\"")
            append("/>")
        }
        for (n in 1..sections.size) {
            append("""<item id="c$n" href="OEBPS/$n.html" media-type="application/xhtml+xml"/>""")
        }
        append("""</manifest><spine toc="toc">""")
        for (n in 1..sections.size) append("""<itemref idref="c$n"/>""")
        append("</spine></package>")
    }
}

// PDF Info strings are UTF-16BE code units, prefixed with a BOM and encoded as ASCII hex.
private fun RandomAccessFile.infoText(value: String) {
    writeBytes("<FEFF${value.toByteArray(Charsets.UTF_16BE).toHexString()}>")
}

// One bounded bitmap and one scanline at a time. Indirect lengths avoid buffering image streams.
private fun ComicPages.pdf(target: File) {
    val scratch = File.createTempFile("page-", ".img", target.parentFile)
    try {
        RandomAccessFile(target, "rw").use { pdf ->
            val offsets = mutableListOf<Long>()
            fun beginObject() {
                offsets.add(pdf.filePointer)
                pdf.writeBytes("${offsets.size} 0 obj\n")
            }
            fun obj(body: String) {
                beginObject()
                pdf.writeBytes("$body\n")
            }
            pdf.writeBytes("%PDF-1.7\n%\u00e2\u00e3\u00cf\u00d3\n")
            obj("<< /Type /Catalog /Pages 2 0 R >>\nendobj")
            val sheets = if (cover === pages.first()) pages else listOf(cover) + pages
            val kids = sheets.indices.joinToString(" ") { "${3 + 4 * it} 0 R" }
            obj("<< /Type /Pages /Count ${sheets.size} /Kids [$kids] >>\nendobj")
            for (part in sheets) {
                scratch.outputStream().use { part.copy(it) }
                val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(scratch)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val scale = minOf(1f, 2480f / info.size.width, 3508f / info.size.height)
                    decoder.setTargetSize(maxOf(1,(info.size.width * scale).toInt()), maxOf(1,(info.size.height * scale).toInt()))
                }
                try {
                    val w = bitmap.width
                    val h = bitmap.height
                    val scale = minOf(595.0 / w, 842.0 / h)
                    val matrix = java.lang.String.format(java.util.Locale.ROOT, "%.5f 0 0 %.5f %.5f %.5f",
                        w * scale, h * scale, (595 - w * scale) / 2, (842 - h * scale) / 2)
                    val command = "q $matrix cm /I Do Q"
                    val id = offsets.size + 1
                    obj("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents ${id+1} 0 R " +
                        "/Resources << /XObject << /I ${id+2} 0 R >> >> >>\nendobj")
                    obj("<< /Length ${command.length} >>\nstream\n$command\nendstream\nendobj")
                    obj("<< /Type /XObject /Subtype /Image /Width $w /Height $h /ColorSpace /DeviceRGB " +
                        "/BitsPerComponent 8 /Filter /FlateDecode /Length ${id+3} 0 R >>\nstream")
                    val start = pdf.filePointer
                    val sink = object : OutputStream() {
                        override fun write(b: Int) = pdf.write(b)
                        override fun write(b: ByteArray, off: Int, len: Int) = pdf.write(b, off, len)
                    }
                    java.util.zip.DeflaterOutputStream(sink.buffered()).use { out ->
                        val pixels = IntArray(w)
                        val rgb = ByteArray(w * 3)
                        for (y in 0 until h) {
                            checkpoint()
                            bitmap.getPixels(pixels, 0, w, 0, y, w, 1)
                            var j = 0
                            for (pixel in pixels) {
                                val alpha = pixel ushr 24
                                for (shift in 16 downTo 0 step 8) {
                                    val channel = (pixel ushr shift) and 255
                                    rgb[j++] = (255 - (255 - channel) * alpha / 255).toByte()
                                }
                            }
                            out.write(rgb)
                        }
                    }
                    val length = pdf.filePointer - start
                    pdf.writeBytes("\nendstream\nendobj\n")
                    obj("$length\nendobj")
                } finally { bitmap.recycle() }
            }
            beginObject()
            pdf.writeBytes("<< /Title ")
            pdf.infoText(title)
            pdf.writeBytes(" /Author ")
            pdf.infoText(author)
            pdf.writeBytes(" >>\nendobj\n")
            val xref = pdf.filePointer
            val size = offsets.size + 1
            pdf.writeBytes("xref\n0 $size\n0000000000 65535 f \n")
            offsets.forEach {
                require(it < 10_000_000_000L) { "PDF 超过交叉引用表容量" }
                pdf.writeBytes("${it.toString().padStart(10,'0')} 00000 n \n")
            }
            pdf.writeBytes("trailer\n<< /Size $size /Root 1 0 R /Info ${offsets.size} 0 R >>\nstartxref\n$xref\n%%EOF\n")
            pdf.setLength(pdf.filePointer)
        }
    } finally { scratch.delete() }
}

internal fun ComicPages.writeBook(target: File, format: BookFormat) {
    if (format == BookFormat.PDF) pdf(target)
    else ZipOutputStream(target.outputStream().buffered()).use {
        if (format == BookFormat.CBZ) cbz(it) else epub(it)
    }
}

@JvmOverloads
fun publish(
    resolver: ContentResolver, name: String, mime: String, image: Boolean,
    checkActive: () -> Unit = {}, write: (OutputStream) -> Unit,
): Uri {
    checkActive()
    val collection = if (image) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Downloads.EXTERNAL_CONTENT_URI
    val values = ContentValues().apply {
        // Android 13 can append a collision number after the extension, making CBZ unrecognizable.
        val unique = "${name.substringBeforeLast('.')}-${UUID.randomUUID()}.${name.substringAfterLast('.')}"
        put(MediaStore.MediaColumns.DISPLAY_NAME, safeName(unique))
        put(MediaStore.MediaColumns.MIME_TYPE, mime)
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = checkNotNull(resolver.insert(collection, values)) { "无法创建输出文件" }
    try {
        checkNotNull(resolver.openOutputStream(uri)).use(write)
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        checkpoint()
        checkActive()
        check(resolver.update(uri, values, null, null) == 1) { "发布失败" }
        return uri
    } catch (error: Throwable) {
        try { resolver.delete(uri, null, null) } catch (cleanup: Throwable) { error.addSuppressed(cleanup) }
        throw error
    }
}

fun ComicPages.savePage(resolver: ContentResolver, page: Int): Uri {
    val part = pages[page - 1]
    val format = part.format()
    return publish(resolver, "page-$page.${format.extension}", format.mimeType, true) { part.copy(it) }
}

fun exportBooks(context: android.content.Context, books: List<File>, format: BookFormat): Uri {
    require(books.isNotEmpty())
    val scratch = Files.createTempDirectory(context.cacheDir.toPath(), "export").toFile()
    try {
        val ext = format.name.lowercase()
        val files = books.mapIndexed { index, dir ->
            ShelfFiles(context).open(dir).use { book ->
                val name = buildString {
                    for (ch in book.title.take(60)) append(if (ch.isLetterOrDigit() || ch == '-') ch else '_')
                }.ifEmpty { "comic" }
                val target = scratch.resolve(if (books.size == 1) "$name.$ext" else "${index + 1}-$name.$ext")
                book.writeBook(target, format)
                target
            }
        }
        val result = files.singleOrNull() ?: scratch.resolve("comics_export_$ext.zip").also { batch ->
            ZipOutputStream(batch.outputStream().buffered()).use { zip ->
                files.forEach { file ->
                    zip.putNextEntry(ZipEntry(file.name))
                    file.inputStream().use { it.transfer(zip, Long.MAX_VALUE) }
                    zip.closeEntry()
                }
            }
        }
        return publish(context.contentResolver, result.name, if (files.size == 1) format.mime else "application/zip", false) { out ->
            result.inputStream().use { it.transfer(out, Long.MAX_VALUE) }
        }
    } finally { scratch.deleteRecursively() }
}
