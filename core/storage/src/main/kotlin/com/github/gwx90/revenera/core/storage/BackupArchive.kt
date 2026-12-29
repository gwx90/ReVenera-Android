package com.github.gwx90.revenera.core.storage

import com.github.gwx90.revenera.core.common.io.DartStringHash
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

internal const val BACKUP_TOTAL = 1024L * 1024 * 1024
internal const val TEXT_LIMIT = 16L * 1024 * 1024
internal const val NATIVE_DB = "library.db"
internal const val APP_DATA = "appdata.json"
internal const val SOURCES = "comic_source"
private val sourceName = Regex("""(?:[a-zA-Z0-9_.-]+(?:\(\d+\))?\.js|[a-zA-Z0-9_]+\.data)""")
private val declaredKey = Regex("""(?:^|[;{\s])(?:this\.)?key\s*=\s*["']([a-zA-Z0-9_]+)["']""")

internal fun File.backupText(): String = inputStream().use { input ->
    val bytes = ByteArrayOutputStream()
    input.transfer(bytes, TEXT_LIMIT)
    bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)
}

internal fun File.backupObject(): JsonObject = Json.parseToJsonElement(backupText()).jsonObject

internal fun File.sourceFiles(): List<File> = listFiles().orEmpty().filter {
    sourceName.matches(it.name) && !Files.isSymbolicLink(it.toPath()) && it.isFile
}

private const val DART_ZIP64_TAIL = 56 + 20 // Fixed ZIP64 end record and its locator.

// Android 13/14 locates CEN relative to the ordinary end. Only edit the private staging
// file when Dart's single-disk ZIP64 and ordinary records describe exactly the same bytes.
private fun File.stripRedundantZip64(): Boolean = RandomAccessFile(this, "rw").use { file ->
    val tail = ByteArray(minOf(file.length(), 0xffffL + 22 + DART_ZIP64_TAIL).toInt())
    val start = file.length() - tail.size
    file.seek(start)
    file.readFully(tail)
    val data = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)
    fun ushort(at: Int) = data.getShort(at).toInt() and 0xffff
    fun uint(at: Int) = data.getInt(at).toLong() and 0xffffffffL

    val end = (tail.size - 22 downTo DART_ZIP64_TAIL).firstOrNull {
        data.getInt(it) == 0x06054b50 && it + 22 + ushort(it + 20) == tail.size
    } ?: return false
    val count = ushort(end + 10)
    val size = uint(end + 12)
    val offset = uint(end + 16)
    val zip64 = end - DART_ZIP64_TAIL
    if (data.getInt(end + 4) != 0 || count !in 1 until 0xffff || ushort(end + 8) != count ||
        size !in (46L * count) until 0xffffffffL || offset == 0xffffffffL || offset + size != start + zip64) return false

    val locator = end - 20
    if (data.getInt(locator) != 0x07064b50 || data.getInt(locator + 4) != 0 ||
        data.getLong(locator + 8) != offset + size || data.getInt(locator + 16) != 1) return false
    if (data.getInt(zip64) != 0x06064b50 || data.getLong(zip64 + 4) != 44L ||
        data.getLong(zip64 + 16) != 0L || data.getLong(zip64 + 24) != count.toLong() ||
        data.getLong(zip64 + 32) != count.toLong() || data.getLong(zip64 + 40) != size ||
        data.getLong(zip64 + 48) != offset) return false
    file.seek(offset)
    if (Integer.reverseBytes(file.readInt()) != 0x02014b50) return false

    file.seek(offset + size)
    file.write(tail, end, tail.size - end)
    file.setLength(file.filePointer)
    true
}

/** Both directions meter actual bytes, including ZIP members with missing or inaccurate sizes. */
internal class BackupBudget(private val checkActive: () -> Unit) {
    private var left = BACKUP_TOTAL
    fun copy(file: File, out: OutputStream) = file.inputStream().use {
        left -= it.transfer(out, limit(file.name), checkActive = checkActive)
    }

    private fun limit(name: String) = minOf(left, if (name.endsWith(".db")) MEMBER_LIMIT else TEXT_LIMIT)

    fun unpack(zip: File, dir: File, remote: Boolean, openZip: (File) -> ZipFile = ::ZipFile) {
        val seen = HashSet<String>()
        var extracted = false
        val opened = try {
            openZip(zip)
        } catch (error: ZipException) {
            checkActive()
            if (!zip.stripRedundantZip64()) throw error
            openZip(zip)
        }
        opened.use { archive ->
            for (member in archive.entries()) {
                checkActive()
                val name = safeName(member.name.removeSuffix("/"))
                require(seen.add(name)) { "备份含重复路径" }
                if (member.isDirectory) continue
                val source = name.startsWith("$SOURCES/") && sourceName.matches(name.substringAfter('/'))
                val allowed = name in listOf(NATIVE_DB, APP_DATA, "history.db", "local_favorite.db", "cookie.db")
                // Unknown files in old Pica archives are never opened or extracted.
                if (!allowed && !source || remote && (name == "cookie.db" || name.endsWith(".data"))) continue
                val max = limit(name)
                require(member.size in 0..max) { "备份文件超过配额" }
                val file = dir.resolve(name)
                if (source) file.parentFile!!.mkdirs()
                require(!file.exists()) { "备份含重名文件" }
                val crc = CRC32()
                val count = archive.getInputStream(member).use { input ->
                    file.outputStream().use { input.transfer(it, max, crc, checkActive) }
                }
                require(count == member.size && crc.value == member.crc) { "备份校验失败" }
                left -= count
                extracted = true
            }
        }
        require(extracted) { "未找到可还原的备份" }
    }

    fun pack(dir: File, sources: File, remote: Boolean, target: File) {
        ZipOutputStream(target.outputStream().buffered()).use { zip ->
            fun add(file: File, name: String) {
                zip.putNextEntry(ZipEntry(name))
                copy(file, zip)
                zip.closeEntry()
            }
            add(dir.resolve(NATIVE_DB), NATIVE_DB)
            add(dir.resolve(APP_DATA), APP_DATA)
            for (file in sources.sourceFiles()) {
                if (!remote || file.extension == "js") add(file, "$SOURCES/${file.name}")
            }
        }
    }
}

class SourceMappingProblem(type: Int) : IllegalArgumentException("漫画源编号 $type 缺失或冲突，请检查源后重试")

internal class LegacySourceKeys(known: Collection<String>, dir: File) {
    private val keys = buildSet {
        addAll(known)
        addAll(listOf("picacg", "ehentai", "jm", "hitomi", "wnacg", "nhentai"))
        for (file in dir.sourceFiles()) {
            if (file.extension == "data") add(file.nameWithoutExtension)
            else declaredKey.find(file.backupText())?.let { add(it.groupValues[1]) }
        }
    }.groupBy { DartStringHash.maskedHash(it) }

    fun resolve(type: Int, pica: Boolean, history: Boolean): String {
        if (!pica && type == 0) return "local"
        if (pica) when (type) {
            0 -> return "picacg"
            1 -> return "ehentai"
            2 -> return "jm"
            3 -> return "hitomi"
            4 -> return "wnacg"
            if (history) 5 else 6 -> return "nhentai"
        }
        val matches = keys[type and 0x3fffffff].orEmpty().filter {
            DartStringHash.maskedHash(it) == type || DartStringHash.hash(it) == type
        }
        return matches.singleOrNull() ?: throw SourceMappingProblem(type)
    }
}
