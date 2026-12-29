package com.github.gwx90.revenera.core.common.io

/** Detected container/image kind plus the MIME type the picker and importer need. */
enum class DetectedFormat(
    val category: FileCategory,
    val mimeType: String,
    val extension: String,
) {
    JPEG(FileCategory.IMAGE, "image/jpeg", "jpg"),
    PNG(FileCategory.IMAGE, "image/png", "png"),
    WEBP(FileCategory.IMAGE, "image/webp", "webp"),
    GIF(FileCategory.IMAGE, "image/gif", "gif"),
    BMP(FileCategory.IMAGE, "image/bmp", "bmp"),
    AVIF(FileCategory.IMAGE, "image/avif", "avif"),
    HEIF(FileCategory.IMAGE, "image/heif", "heif"),
    ZIP(FileCategory.ARCHIVE, "application/zip", "zip"),
    SEVEN_Z(FileCategory.ARCHIVE, "application/x-7z-compressed", "7z"),
    RAR(FileCategory.ARCHIVE, "application/vnd.rar", "rar"),
    PDF(FileCategory.ARCHIVE, "application/pdf", "pdf"),
    HTML(FileCategory.HTML, "text/html", "html"),
    UNKNOWN(FileCategory.UNKNOWN, "application/octet-stream", ""),
    ;

    val isImage: Boolean get() = category == FileCategory.IMAGE
    val isArchive: Boolean get() = category == FileCategory.ARCHIVE

    /** CBZ / CB7 / CBR aliases used by the local comic importer. */
    val comicArchiveExtension: String
        get() = when (this) {
            ZIP -> "cbz"
            SEVEN_Z -> "cb7"
            RAR -> "cbr"
            else -> extension
        }
}

enum class FileCategory { IMAGE, ARCHIVE, HTML, UNKNOWN }

/**
 * Magic number detection for downloaded images and imported archives, mirroring
 * `lib/utils/file_type.dart` plus explicit HTML error page interception.
 *
 * Sources behind Cloudflare frequently answer with an HTML challenge page and a
 * 200 status; those bytes must never reach the image cache or an importer, so
 * [detect] reports [DetectedFormat.HTML] and [isHtmlErrorPage] is exposed
 * separately for callers that only need the boolean.
 */
object FileMagicDetector {

    fun detect(bytes: ByteArray, length: Int = bytes.size): DetectedFormat {
        val size = minOf(length, bytes.size)
        if (size == 0) return DetectedFormat.UNKNOWN
        if (isHtmlErrorPage(bytes, size)) return DetectedFormat.HTML

        magic(bytes, size)?.let { return it }

        if (size >= 12 && matchesAscii(bytes, 4, "ftyp")) {
            fun avif(offset: Int) = matchesAscii(bytes, offset, "avif") || matchesAscii(bytes, offset, "avis")
            val box = java.nio.ByteBuffer.wrap(bytes).int.toLong() and 0xffffffffL
            val end = if (box == 0L) size else minOf(size.toLong(), box).toInt()
            if (avif(8) || (16..end - 4 step 4).any(::avif)) return DetectedFormat.AVIF
            val brand = ascii(bytes, 8, 4)
            if (brand == "heic" || brand == "heix" || brand == "heif" || brand == "mif1" || brand == "msf1") {
                return DetectedFormat.HEIF
            }
        }
        if (size >= 12 && matchesAscii(bytes, 0, "RIFF") && matchesAscii(bytes, 8, "WEBP")) {
            return DetectedFormat.WEBP
        }
        return DetectedFormat.UNKNOWN
    }

    fun isImage(bytes: ByteArray, length: Int = bytes.size): Boolean = detect(bytes, length).isImage

    fun isArchive(bytes: ByteArray, length: Int = bytes.size): Boolean = detect(bytes, length).isArchive

    /** True when the payload starts with an HTML/XML document instead of real bytes. */
    fun isHtmlErrorPage(bytes: ByteArray, length: Int = bytes.size): Boolean {
        var i = 0
        val size = minOf(length, bytes.size)
        // UTF-8 BOM.
        if (size >= 3 &&
            bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        ) {
            i = 3
        }
        while (i < size && (bytes[i] == 0x20.toByte() || bytes[i] == 0x09.toByte() ||
                bytes[i] == 0x0A.toByte() || bytes[i] == 0x0D.toByte())
        ) {
            i++
        }
        val remaining = size - i
        if (remaining <= 0) return false
        val head = ascii(bytes, i, minOf(remaining, 16)).lowercase()
        return head.startsWith("<!doctype") || head.startsWith("<html") ||
            head.startsWith("<?xml") || head.startsWith("<head") || head.startsWith("<body")
    }

    /** Replaces the characters Android/Linux reject in a file name (matches v1). */
    fun sanitizeFileName(name: String): String {
        val out = StringBuilder(name.length)
        name.forEach { ch ->
            out.append(
                when {
                    ch in ILLEGAL_CHARS -> '_'
                    ch.code < 0x20 || ch.code == 0x7F -> '_'
                    else -> ch
                }
            )
        }
        val trimmed = out.toString().trim().trimEnd('.')
        return trimmed.ifEmpty { "_" }
    }

    private val ILLEGAL_CHARS = charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')

    private fun magic(bytes: ByteArray, size: Int): DetectedFormat? = when {
        size >= 3 && u(bytes[0]) == 0xFF && u(bytes[1]) == 0xD8 && u(bytes[2]) == 0xFF ->
            DetectedFormat.JPEG
        size >= 8 && u(bytes[0]) == 0x89 && ascii(bytes, 1, 3) == "PNG" &&
            u(bytes[4]) == 0x0D && u(bytes[5]) == 0x0A && u(bytes[6]) == 0x1A && u(bytes[7]) == 0x0A ->
            DetectedFormat.PNG
        size >= 6 && (matchesAscii(bytes, 0, "GIF87a") || matchesAscii(bytes, 0, "GIF89a")) ->
            DetectedFormat.GIF
        size >= 2 && matchesAscii(bytes, 0, "BM") -> DetectedFormat.BMP
        size >= 5 && matchesAscii(bytes, 0, "%PDF-") -> DetectedFormat.PDF
        size >= 6 && u(bytes[0]) == 0x37 && u(bytes[1]) == 0x7A && u(bytes[2]) == 0xBC &&
            u(bytes[3]) == 0xAF && u(bytes[4]) == 0x27 && u(bytes[5]) == 0x1C ->
            DetectedFormat.SEVEN_Z
        size >= 7 && matchesAscii(bytes, 0, "Rar!\u001A\u0007") -> DetectedFormat.RAR
        size >= 4 && u(bytes[0]) == 0x50 && u(bytes[1]) == 0x4B &&
            ((u(bytes[2]) == 0x03 && u(bytes[3]) == 0x04) ||
                (u(bytes[2]) == 0x05 && u(bytes[3]) == 0x06) ||
                (u(bytes[2]) == 0x07 && u(bytes[3]) == 0x08)) ->
            DetectedFormat.ZIP
        else -> null
    }

    private fun u(b: Byte): Int = b.toInt() and 0xFF

    private fun ascii(bytes: ByteArray, offset: Int, count: Int): String {
        val sb = StringBuilder(count)
        for (i in offset until minOf(offset + count, bytes.size)) {
            sb.append((bytes[i].toInt() and 0xFF).toChar())
        }
        return sb.toString()
    }

    private fun matchesAscii(bytes: ByteArray, offset: Int, literal: String): Boolean {
        if (offset + literal.length > bytes.size) return false
        for (i in literal.indices) {
            if (u(bytes[offset + i]) != literal[i].code) return false
        }
        return true
    }
}
