package com.github.gwx90.revenera.core.storage

import android.content.Context
import com.github.gwx90.revenera.core.database.entity.*
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.datastore.*
import com.github.gwx90.revenera.core.model.SourceKeys
import com.github.gwx90.revenera.core.rustbridge.BackupCopy
import com.github.gwx90.revenera.core.rustbridge.BackupPageRef
import com.github.gwx90.revenera.core.rustbridge.backupCopyPlan
import com.github.gwx90.revenera.core.rustbridge.backupPages
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*
import okio.ByteString.Companion.toByteString

internal fun portableBook(key: String, id: String, title: String, subtitle: String = "") = buildJsonObject {
    put("key", key)
    put("id", id)
    put("title", title.ifBlank { id })
    put("subtitle", subtitle)
}

private fun File.digest(job: Job): String {
    val digest = MessageDigest.getInstance("SHA-256")
    inputStream().buffered().use {
        val buffer = ByteArray(65536)
        while (true) {
            job.ensureActive()
            val n = it.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().toByteString().hex()
}

// Consult only private copies already authorized by the device. No path or
// document URI from the exchange file is ever opened.
internal class PortableBooks(private val context: Context, rows: List<LocalComicEntity>, private val job: Job) {
    private val base = context.filesDir.resolve("local").canonicalFile
    private val files = rows.filter { it.sourceKey == SourceKeys.LOCAL }.mapNotNull { row ->
        val dir = File(row.directory).canonicalFile
        if (dir.parentFile != base || !dir.resolve("record.json").isFile) return@mapNotNull null
        val archive = dir.resolve("book.cbz")
        if (!archive.isFile || archive.canonicalFile != archive) return@mapNotNull null
        val label = dir.resolve("record.json").backupObject().str("title")
        val name = label.takeIf { it.isNotBlank() && it.none { c -> c in "/\\:" || c.isISOControl() } }
            ?.take(200)?.plus(".cbz") ?: return@mapNotNull null
        Copy(row, name, archive)
    }
    internal inner class Copy(val row: LocalComicEntity, val name: String, val file: File) {
        val digest by lazy { file.digest(job) }
        fun verify(current: Job) {
            if (!file.isFile || file.canonicalFile != file || file.digest(current) != digest) {
                throw BackupProblem("本地漫画已变化，请重新预览后导入")
            }
        }

        internal fun <T> read(action: (ComicPages) -> T) = ShelfFiles(context).use { shelf ->
            shelf.open(file.parentFile!!).use(action)
        }

        fun mark(position: HistoryEntity?, mode: String?): JsonObject = read { book ->
            val chapter = book.chapters.getOrNull((position?.ep ?: 1) - 1)
            val page = ((chapter?.start ?: 1) - 1 + (position?.page ?: 1)).coerceIn(1, book.count)
            buildJsonObject {
                put("id", name)
                put("digest", digest)
                put("title", row.title)
                put("page", page)
                put("total", book.count)
                put("pageKey", book.pages[page - 1].path)
                mode?.let { put("mode", it) }
            }
        }

        fun history(mark: JsonObject, now: Long, old: HistoryEntity?): HistoryEntity = read { book ->
            val spot = BackupPageRef(mark.str("pageKey"), mark.number("page")!!)
            val page = backupPages(book.pages.map(Part::path), book.count, listOf(spot)).single() + 1
            if (page !in 1..book.count) throw BackupProblem("未找到原始漫画页，请核对本机文件")
            val index = book.chapters.indexOfFirst { page in it.start..it.end }
            val chapter = book.chapters.getOrNull(index)
            val ep = (index + 1).coerceAtLeast(1)
            HistoryEntity(
                row.comicId, row.sourceKey, row.title, row.subtitle, row.cover, now, ep,
                page - (chapter?.start ?: 1) + 1, readEpisodes = old?.readEpisodes.orEmpty(),
                maxPage = chapter?.let { it.end - it.start + 1 } ?: book.count,
                eid = row.toModel().chapters?.chapterIds?.getOrNull(ep - 1),
            )
        }
    }
    private val names = files.groupBy { it.name }
    private val ids = files.associateBy { it.row.comicId }
    fun byId(id: String) = ids[id]?.also {
        if (names[it.name]?.size != 1) throw BackupProblem("书库中有同名漫画，请先区分文件名再导出")
    }

    fun matches(data: JsonObject, fileHints: Map<String, String> = emptyMap()): Map<String, Copy> {
        val host = data.getValue("host").jsonObject
        val entries = buildList {
            for (row in host.rows("local") + host.rows("pictures")) {
                add(BackupCopy(row.str("id"), row.str("digest")))
            }
            for (item in data.rows("favorites")) {
                val book = item.getValue("book").jsonObject
                if (book.str("key") == LOCAL) add(BackupCopy(book.str("id"), ""))
            }
            for ((name, hash) in fileHints) add(BackupCopy(name, hash))
        }
        if (entries.isEmpty()) return emptyMap()
        val copies = files.map { BackupCopy(it.name, "") }.toMutableList()
        while (true) {
            val plan = backupCopyPlan(entries, copies)
            if (plan.fingerprint.isEmpty()) return buildMap {
                plan.targets.forEachIndexed { i, target ->
                    files.getOrNull(target)?.let { put(entries[i].id, it) }
                }
            }
            for (index in plan.fingerprint) {
                val copy = files[index]
                copies[index] = BackupCopy(copy.name, copy.digest)
            }
        }
    }
}

internal fun DownloadTaskEntity.transfers(imported: List<JsonObject> = emptyList()): List<JsonObject> {
    if (taskType != "IMAGES") return emptyList()
    val task = toModel()
    val chapters = task.comicDetails?.chapters
    val ids = task.requestedChapters ?: chapters?.chapterIds ?: if (task.comicDetails != null) listOf("") else return emptyList()
    if (chapters == null && imported.isNotEmpty() &&
        imported.map { it.getValue("chapter").jsonObject.str("id") }.distinct() == ids
    ) return imported.map { JsonObject(it + ("book" to portableBook(sourceKey, comicId, title))) }
    val order = chapters?.chapterIds?.withIndex()?.associate { it.value to it.index }.orEmpty()
    return ids.mapIndexed { index, id ->
        buildJsonObject {
            put("book", portableBook(sourceKey, comicId, title))
            put("position", order[id] ?: index)
            putJsonObject("chapter") {
                put("id", id)
                put("title", chapters?.chapterName(id) ?: id)
                val groups = chapters as? com.github.gwx90.revenera.core.model.ComicChapters.Grouped
                groups?.groups?.entries?.singleOrNull { id in it.value }?.let { put("group", it.key) }
            }
        }
    }
}
