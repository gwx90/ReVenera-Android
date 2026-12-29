package com.github.gwx90.revenera.core.storage

import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.lang.ref.Cleaner
import java.lang.ref.Reference
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Collections

/**
 * Blocking access to a local 7z/CB7. Stage SAF input first and keep the file immutable
 * until [close]. Use on an IO dispatcher. Reads share the last decoded solid block.
 * At most 65,536 entries, 4,096 UTF-16 units per name and 64 MiB per [read] result.
 * The SDK has 32 MiB for opening and 256 MiB total per archive, including any solid block.
 * Oversized LZMA/LZMA2 solid blocks (optionally Delta-filtered) share one anonymous
 * file in private [scratchDir] for dictionary history and verified output.
 * Disk limits are 1 GiB per block and 256 MiB per member.
 * Use runInterruptible on an IO dispatcher for cancellation during streaming.
 */
class SevenZipArchive @JvmOverloads constructor(
    file: File,
    scratchDir: File = File(checkNotNull(System.getProperty("java.io.tmpdir"))),
) : Closeable {
    data class Entry(val index: Int, val name: String, val size: Long, val isDirectory: Boolean)

    val entries: List<Entry>
    private val scratch = File(scratchDir, "revenera-7z-XXXXXX").absolutePath.encodeToByteArray()
    @Volatile private var closing = false
    private var extracting = false
    private val checkpoint = Runnable {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("7z 读取已中断")
        check(!closing) { "7z 归档已关闭" }
    }
    private val handle = sevenZipIo { SevenZipNative.open(file.absolutePath.encodeToByteArray()) }
    private val cleanup: Cleaner.Cleanable

    init {
        val address = handle
        try {
            entries = Collections.unmodifiableList(List(SevenZipNative.count(address)) { index ->
                val name = sevenZipIo { SevenZipNative.name(address, index) }.replace('\\', '/')
                if (
                    name.startsWith('/') || name.getOrNull(1) == ':' ||
                    name.split('/').any { it == ".." || it == "." }
                ) {
                    throw IOException("7z 条目路径不安全（索引 $index）")
                }
                val size = sevenZipIo { SevenZipNative.size(address, index) }
                Entry(index, name, size.coerceAtLeast(0), size == -1L)
            })
            cleanup = SevenZipNative.cleaner.register(this) { SevenZipNative.close(address) }
        } catch (failure: Throwable) {
            SevenZipNative.close(address)
            throw failure
        }
    }

    /** Reads one regular file by archive index. Corruption and resource limits raise [IOException]. */
    @Synchronized
    @Throws(IOException::class)
    fun read(index: Int): ByteArray {
        checkEntry(index)
        return sevenZipIo { checkNotNull(extract(index, null)) { "7z 未返回条目数据" } }
    }

    /**
     * Writes one member (up to 256 MiB) into a caller-chosen private file. A successful
     * atomic rename replaces [destination]. On failure the prior destination is untouched.
     * For SAF, export to local staging first and publish only after this method returns.
     */
    @Synchronized
    @Throws(IOException::class)
    fun export(index: Int, destination: File, maxBytes: Long): Long {
        val size = checkEntry(index).size
        if (size > maxBytes) throw IOException("7z 条目大小超过导出上限")
        return sevenZipIo {
            val target = destination.toPath().toAbsolutePath()
            val staging = Files.createTempFile(target.parent, ".revenera-", ".partial")
            try {
                FileOutputStream(staging.toFile()).use { output ->
                    extract(index, output)
                    if (output.channel.size() != size) throw EOFException()
                    output.fd.sync()
                }
                checkpoint.run()
                Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                size
            } catch (failure: Throwable) {
                Files.deleteIfExists(staging)
                throw failure
            }
        }
    }

    private fun checkEntry(index: Int): Entry {
        checkpoint.run()
        val entry = entries.getOrNull(index) ?: throw IndexOutOfBoundsException("7z 条目索引越界：$index")
        require(!entry.isDirectory) { "无法将 7z 目录作为文件读取" }
        return entry
    }

    private fun extract(index: Int, output: FileOutputStream?): ByteArray? {
        // A JVM callback may re-enter the same monitor. Protect the native cursor until return.
        check(!closing && !extracting) { "7z 归档已关闭或正在读取" }
        extracting = true
        try {
            val result = SevenZipNative.read(handle, index, scratch, checkpoint, output)
            checkpoint.run()
            return result
        } finally {
            extracting = false
            if (closing) cleanup.clean()
            Reference.reachabilityFence(this)
        }
    }

    override fun close() {
        // Request cancellation before waiting for an active read to leave JNI.
        closing = true
        synchronized(this) { if (!extracting) cleanup.clean() }
    }
}

// Translate failures at the JNI/file boundary. Keep the diagnostic cause out of import UI.
private inline fun <T> sevenZipIo(action: () -> T): T = try {
    action()
} catch (e: InterruptedIOException) {
    throw e
} catch (e: EOFException) {
    throw IOException("7z 条目导出不完整", e)
} catch (e: IOException) {
    throw IOException(sevenZipError(e.message), e)
}

private fun sevenZipError(message: String?): String =
    when (message?.substringBefore(" (SDK error ")) {
        "7z memory limit exceeded", "Cannot allocate 7z state" -> "7z 解压所需内存或条目大小超过限制"
        "7z solid block exceeds temporary storage quota" -> "7z 固实块大小超过 1 GiB"
        "7z entry exceeds export quota" -> "7z 条目大小超过 256 MiB 导出上限"
        "7z entry exceeds 64 MiB" -> "7z 条目大小超过 64 MiB，请使用文件导出"
        "7z CRC mismatch" -> "7z 归档 CRC 校验失败"
        "7z unsupported method or encryption" -> "不支持此 7z 压缩方式或加密归档"
        "7z invalid or corrupt archive" -> "7z 归档格式无效或文件已损坏"
        "7z temporary storage write failed", "Cannot read 7z temporary storage" -> "7z 临时文件读写失败，请检查可用空间"
        "Too many 7z entries" -> "7z 条目数量超过上限"
        "Invalid 7z path" -> "7z 文件路径无效"
        "Invalid 7z entry name length" -> "7z 条目名称长度无效"
        "Invalid 7z entry size" -> "7z 条目大小无效"
        "Invalid 7z index", "Invalid 7z file index" -> "7z 条目索引无效"
        "Expected a readable regular 7z file with a complete start header", "Cannot map 7z file" ->
            "无法读取 7z 归档，请检查文件和权限"
        else -> "7z 文件读写失败，请检查归档完整性和可用空间"
    }

private object SevenZipNative {
    init {
        System.loadLibrary("revenera_7z")
    }

    val cleaner: Cleaner = Cleaner.create()
    external fun open(path: ByteArray): Long
    external fun count(handle: Long): Int
    external fun name(handle: Long, index: Int): String
    external fun size(handle: Long, index: Int): Long
    external fun read(
        handle: Long,
        index: Int,
        scratch: ByteArray,
        checkpoint: Runnable,
        output: FileOutputStream?,
    ): ByteArray?
    external fun close(handle: Long)
}
