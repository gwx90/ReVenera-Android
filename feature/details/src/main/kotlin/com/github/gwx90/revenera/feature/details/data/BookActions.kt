package com.github.gwx90.revenera.feature.details.data

import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.rustbridge.sourceBlocked
import com.github.gwx90.revenera.core.model.ArchiveInfo
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.model.ComicDetails
import com.github.gwx90.revenera.core.model.Comment
import com.github.gwx90.revenera.feature.details.ui.toComic
import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

fun ComicSource.hasComicMethod(name: String) = (metadata["comic"] as? Map<*, *>)?.get(name) != null

private val displayTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

internal fun parseComments(raw: Any?): List<Comment> = (raw as? List<*>).orEmpty().mapNotNull { item ->
    val row = item as? Map<*, *> ?: return@mapNotNull null
    val time = row["time"]
    Comment(
        userName = row["userName"]?.toString().orEmpty(),
        content = row["content"] as? String ?: return@mapNotNull null,
        id = row["id"]?.toString()?.takeIf { it.isNotBlank() },
        avatar = row["avatar"] as? String,
        time = if (time is Number) {
            val epoch = time.toLong()
            val instant = if (epoch < 10_000_000_000) Instant.ofEpochSecond(epoch) else Instant.ofEpochMilli(epoch)
            displayTime.format(instant.atZone(ZoneId.systemDefault()))
        } else time?.toString(),
        replyCount = (row["replyCount"] as? Number)?.toInt(),
        score = (row["score"] as? Number)?.toInt(),
        isLiked = row["isLiked"] as? Boolean,
        voteStatus = (row["voteStatus"] as? Number)?.toInt(),
    )
}

internal fun List<Comment>.visibleToReader(blocked: List<String>) = filter { row ->
    blocked.isEmpty() || !sourceBlocked(row.content, blocked)
}

data class CommentPage(val rows: List<Comment>, val more: Boolean)

/** Both comment protocols paginate on the source page, even when every row is blocked. */
fun parseCommentPage(raw: Any?, page: Int, blocked: List<String>): CommentPage {
    val result = raw as? Map<*, *> ?: error("无法读取评论")
    val rows = parseComments(result["comments"])
    val max = (result["maxPage"] as? Number)?.toInt()
    return CommentPage(rows.visibleToReader(blocked), if (max != null) page < max else rows.isNotEmpty())
}

internal suspend fun ComicSource.comments(book: ComicDetails, page: Int, replyTo: String?, blocked: List<String>) =
    call("comic.loadComments", listOf(book.id, book.subId, page, replyTo)) { parseCommentPage(it, page, blocked) }

internal suspend fun ComicSource.post(book: ComicDetails, text: String, replyTo: String?) =
    call("comic.sendComment", listOf(book.id, book.subId, text, replyTo)) { check(it != false) { "发送失败" } }

/** null toggles a like. Repeating the same vote cancels it. */
internal suspend fun ComicSource.react(book: ComicDetails, row: Comment, direction: Int?): Comment {
    val args = listOf(book.id, book.subId, requireNotNull(row.id))
    if (direction == null) {
        val like = row.isLiked != true
        return call("comic.likeComment", args + like) {
            check(it != false) { "点赞失败" }
            val score = (it as? Number)?.toInt() ?: (row.score ?: 0) + if (like) 1 else -1
            row.copy(isLiked = like, score = score)
        }
    }
    val cancel = row.voteStatus == direction
    return call("comic.voteComment", args + listOf(direction == 1, cancel)) {
        row.copy(voteStatus = if (cancel) 0 else direction, score = (it as? Number)?.toInt() ?: row.score)
    }
}

internal data class ThumbnailPage(val urls: List<String>, val next: String?)

internal suspend fun ComicSource.thumbnails(id: String, cursor: String?) =
    call("comic.loadThumbnails", listOf(id, cursor)) { raw ->
        val result = raw as? Map<*, *> ?: error("无法读取预览")
        val urls = (result["thumbnails"] as? List<*>).orEmpty().filterIsInstance<String>()
        ThumbnailPage(urls, result["next"]?.toString()?.takeIf { it.isNotBlank() && it != cursor })
    }

/** The shell forwards either request to DownloadQueue without a details -> library dependency. */
sealed interface ComicDownload {
    val book: Comic

    /** null is reserved for a book with no chapter list. */
    data class Images(override val book: Comic, val chapterIds: List<String>?) : ComicDownload {
        init { require(chapterIds == null || chapterIds.isNotEmpty()) }
    }

    data class Archive(override val book: Comic, val url: String) : ComicDownload
}

internal fun ComicDetails.imageDownload(selected: Set<String>, downloaded: Set<String>): ComicDownload.Images? {
    val ids = chapters?.chapterIds.orEmpty()
    if (ids.isEmpty()) return if (downloaded.isEmpty()) ComicDownload.Images(toComic(), null) else null
    val requested = ids.filter { it in selected && it !in downloaded }.distinct()
    return if (requested.isEmpty()) null else ComicDownload.Images(toComic(), requested)
}

internal suspend fun ComicSource.archives(id: String) = call("comic.archive.getArchives", listOf(id)) { raw ->
    (raw as? List<*>).orEmpty().mapNotNull {
        val item = it as? Map<*, *> ?: return@mapNotNull null
        val aid = item["id"]?.toString() ?: return@mapNotNull null
        ArchiveInfo(aid, item["title"]?.toString() ?: aid, item["description"]?.toString().orEmpty())
    }
}

internal suspend fun ComicSource.archiveDownload(book: ComicDetails, aid: String) =
    call("comic.archive.getDownloadUrl", listOf(book.id, aid)) { raw ->
        val url = raw as? String ?: error("缺少归档地址")
        val uri = URI(url)
        require(uri.scheme in setOf("https", "http") && uri.host != null) { "无效的归档地址" }
        ComicDownload.Archive(book.toComic(), url)
    }
