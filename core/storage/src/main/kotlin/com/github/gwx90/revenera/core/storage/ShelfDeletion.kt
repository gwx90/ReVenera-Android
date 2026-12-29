package com.github.gwx90.revenera.core.storage

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID
import kotlinx.serialization.json.*

/** Only direct private imports and downloads are disposable. Never follow a link into another book. */
fun Context.ownsShelfDirectory(directory: File): Boolean {
    val root = filesDir.resolve("local")
    if (directory.parentFile != root || Files.isSymbolicLink(root.toPath())) return false
    val id = directory.name.removePrefix("dl-")
    return runCatching { UUID.fromString(id).toString() }.getOrNull() == id &&
        Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS) &&
        Files.isRegularFile(directory.resolve("record.json").toPath(), NOFOLLOW_LINKS) &&
        !Files.isSymbolicLink(directory.resolve("images").toPath()) &&
        !Files.isSymbolicLink(directory.resolve("book.cbz").toPath())
}

/** Prepare a complete sibling before detaching the old book. Chapter IDs are never paths. */
fun ShelfFiles.retainChapters(directory: File, stage: File, downloaded: Set<String>, keep: Set<String>) {
    val record = Json.parseToJsonElement(directory.resolve("record.json").readText()).jsonObject
    check(stage.mkdir())
    open(directory).use { book ->
        val disk = book.diskChapterIds(downloaded)
        val indices = disk.indices.filter { disk[it] in keep }
        require(indices.isNotEmpty() && indices.size == keep.size) { "保留章节与书架不符" }
        val linked = "uri" in record
        val previous = record["keptOrdinals"] as? JsonArray
        val updated = buildJsonObject {
            record.forEach { (k, v) -> put(k, v) }
            put("chapterIds", JsonArray(indices.map { JsonPrimitive(disk[it]) }))
            if (linked) put("keptOrdinals", JsonArray(indices.map { previous?.get(it) ?: JsonPrimitive(it) }))
        }
        stage.resolve("record.json").writeText(updated.toString())
        val first = book.pages[book.chapters[indices.first()].start - 1]
        val cover = if (book.cover in book.pages) first else book.cover
        stage.resolve("thumbnail").outputStream().use { cover.copy(it) }
        if (linked) return
        val images = stage.resolve("images")
        check(images.mkdir())
        fun save(part: Part, target: File) {
            target.outputStream().use { part.copy(it) }
        }
        if (cover !== first) save(cover, images.resolve("cover." + cover.path.substringAfterLast('.')))
        var page = 1
        val chapters = buildJsonArray {
            indices.forEachIndexed { ordinal, index ->
                val ch = book.chapters[index]
                val folder = images.resolve((ordinal + 1).toString())
                check(folder.mkdir())
                val start = page
                for (n in ch.start..ch.end) {
                    val part = book.pages[n - 1]
                    save(part, folder.resolve("${n - ch.start + 1}.${part.path.substringAfterLast('.')}"))
                    page++
                }
                addJsonObject {
                    (book.meta?.get("chapters") as? JsonArray)?.get(index)?.jsonObject?.forEach { (k,v) -> put(k,v) }
                    put("title", ch.title)
                    put("start", start)
                    put("end", page - 1)
                }
            }
        }
        val metadata = JsonObject(book.meta.orEmpty() + ("chapters" to chapters)).toString()
        require(metadata.toByteArray().size <= META_LIMIT)
        images.resolve("metadata.json").writeText(metadata)
    }
    ComicPages.open(stage.resolve("images")).use { check(it.chapters.size == keep.size) }
}
