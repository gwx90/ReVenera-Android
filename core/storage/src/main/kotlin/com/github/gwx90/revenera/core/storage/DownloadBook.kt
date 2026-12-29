package com.github.gwx90.revenera.core.storage

import java.io.File
import kotlinx.serialization.json.*

/** Validate off-shelf, before the queue atomically installs the prepared directory. */
fun prepareDownloadedBook(
    stage: File, title: String, ids: List<String>, archive: File? = null,
): ShelfEntry {
    if (archive != null) archive.inputStream().use { stageArchive(it, stage, stage) }
    val source = stage.resolve("book.cbz").takeIf(File::exists) ?: stage.resolve("images")
    return ComicPages.open(source, title).use { book ->
        val scratch = stage.resolve("verify.tmp")
        try { book.verify(scratch) } finally { scratch.delete() }
        val now = System.currentTimeMillis()
        val chapters = ids.ifEmpty { book.chapters.indices.map { (it + 1).toString() } }
        check(chapters.size == book.chapters.size) { "章节索引不一致" }
        stage.resolve("record.json").writeText(buildJsonObject {
            put("title", title)
            put("time", now)
            put("download", true)
            put("chapterIds", JsonArray(chapters.map(::JsonPrimitive)))
        }.toString())
        stage.resolve("thumbnail").outputStream().use { book.cover.copy(it) }
        ShelfEntry(stage, "thumbnail", book.title, book.author, book.tags, book.chapters, now, null, chapters)
    }
}
