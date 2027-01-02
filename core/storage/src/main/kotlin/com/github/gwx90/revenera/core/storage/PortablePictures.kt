package com.github.gwx90.revenera.core.storage

import com.github.gwx90.revenera.core.database.dao.ImageFavoriteDao
import com.github.gwx90.revenera.core.database.entity.ImageFavoriteComicEntity
import com.github.gwx90.revenera.core.database.entity.ImageFavoriteItemEntity
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.model.SourceKeys
import com.github.gwx90.revenera.core.rustbridge.BackupPageRef
import com.github.gwx90.revenera.core.rustbridge.backupPages
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Only page references travel. Never copy an Android image key, URL or device path.
internal fun PortableBooks.Copy.pictureMarks(items: List<ImageFavoriteItemEntity>): List<JsonObject> = read { book ->
    val ranges = book.chapters.ifEmpty { listOf(BookChapter(row.title, 1, book.count)) }
    val chapters = row.toModel().chapters
    items.map { item ->
        val position = item.toModel().positionIn(chapters)
        val episode = position?.flatEp ?: if (chapters == null) item.ep else 0
        val chapter = ranges.getOrNull(episode - 1)
        if (chapter == null || item.page !in 1..chapter.end - chapter.start + 1) {
            throw BackupProblem("图片收藏的原页已变化，请核对本地漫画")
        }
        val page = chapter.start + item.page - 1
        buildJsonObject {
            put("id", name)
            put("title", row.title)
            put("digest", digest)
            put("page", page)
            put("total", book.count)
            put("pageKey", book.pages[page - 1].path)
        }
    }
}

internal data class LocalPicture(val title: String, val subtitle: String, val item: ImageFavoriteItemEntity)

internal fun PortableBooks.Copy.restorePictures(marks: List<JsonObject>): List<LocalPicture> = read { book ->
    val keys = marks.map { BackupPageRef(it.str("pageKey"), it.number("page")!!) }
    val ranges = book.chapters.ifEmpty { listOf(BookChapter(row.title, 1, book.count)) }
    val episodes = row.toModel().chapters?.chapterIds
    backupPages(book.pages.map(Part::path), book.count, keys).distinct().map { index ->
        val page = index + 1
        val chapter = ranges.indexOfFirst { page in it.start..it.end }
        val part = ranges.getOrNull(chapter) ?: throw BackupProblem("未找到收藏的原始漫画页，请核对本机文件")
        LocalPicture(row.title, row.subtitle, ImageFavoriteItemEntity(
            row.comicId, row.sourceKey, episodes?.getOrNull(chapter).orEmpty(), chapter + 1, part.title,
            part.end - part.start + 1, page - part.start + 1, imageKey = "",
        ))
    }
}

internal suspend fun ImageFavoriteDao.mergePictures(pages: List<LocalPicture>, now: Long) {
    val known = allItems().filter { it.sourceKey == SourceKeys.LOCAL && !it.isAutoFavorite }
        .mapTo(hashSetOf()) { Triple(it.comicId, it.ep, it.page) }
    for ((id, items) in pages.groupBy { it.item.comicId }) {
        val add = items.map { it.item }.filter { known.add(Triple(id, it.ep, it.page)) }
        if (add.isEmpty()) continue
        val first = items.first()
        if (findComic(id, SourceKeys.LOCAL) == null) {
            upsertComic(ImageFavoriteComicEntity(id, SourceKeys.LOCAL, first.title, first.subtitle, updatedAt = now))
        }
        upsertItems(add)
    }
}
