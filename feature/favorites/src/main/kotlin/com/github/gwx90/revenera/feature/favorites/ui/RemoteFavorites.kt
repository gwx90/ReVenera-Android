package com.github.gwx90.revenera.feature.favorites.ui

import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.database.entity.FavoriteFolderEntity
import com.github.gwx90.revenera.core.database.mapper.toEntity
import com.github.gwx90.revenera.core.database.repository.LocalFavoritesRepository
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.jsengine.JsCallbackRef
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.model.FavoriteComic
import com.github.gwx90.revenera.feature.details.data.ComicMapping
import com.github.gwx90.revenera.feature.details.data.PageResult
import com.github.gwx90.revenera.feature.details.data.call
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class RemoteFavorites(val source: ComicSource) {
    private val api = source.metadata["favorites"] as? Map<*, *> ?: emptyMap<Any, Any>()
    val multi = api["multiFolder"] == true
    val allId = api["allFavoritesId"] as? String
    val cursor = api["loadComics"] !is JsCallbackRef
    val oldestFirst = api["isOldToNewSort"] == true
    val supported = (!cursor || api["loadNext"] is JsCallbackRef) &&
        (!multi || api["loadFolders"] is JsCallbackRef)
    val canCreate = multi && api["addFolder"] is JsCallbackRef
    val canDelete = multi && api["deleteFolder"] is JsCallbackRef
    val canRemove = api["addOrDelFavorite"] is JsCallbackRef

    suspend fun folders(): Map<String, String> =
        source.call("favorites.loadFolders", listOf(null)) { raw ->
            val folders = (raw as Map<*, *>)["folders"] as Map<*, *>
            buildMap {
                allId?.let { put(it, "全部") }
                folders.forEach { (id, name) -> put(id as String, name as String) }
            }
        }

    suspend fun create(name: String) {
        check(canCreate && name.isNotBlank())
        source.call("favorites.addFolder", listOf(name)) { }
    }

    suspend fun delete(id: String) {
        check(canDelete && id != allId)
        source.call("favorites.deleteFolder", listOf(id)) { }
    }

    suspend fun remove(id: String?, comic: Comic) {
        check(canRemove && comic.sourceKey == source.key && (!multi || id != null))
        source.call("favorites.addOrDelFavorite", listOf(comic.id, id.orEmpty(), false, comic.favoriteId)) { }
    }

    suspend fun page(id: String?, page: Int, token: String?): PageResult {
        check(supported && multi == (id != null))
        val method = if (cursor) "loadNext" else "loadComics"
        return source.call("favorites.$method", listOf(if (cursor) token else page, id)) { raw ->
            val rows = (raw as Map<*, *>)["comics"] as List<*>
            ComicMapping.page(raw, source.key).also {
                require(it.comics.size == rows.size && it.comics.none { comic -> comic.id.isBlank() })
            }
        }
    }
}

internal fun PageResult.hasMore(cursor: Boolean, page: Int): Boolean =
    comics.isNotEmpty() && if (cursor) !next.isNullOrEmpty() else page < (maxPage ?: 1)

internal suspend fun syncFavoritePages(
    limit: Int?,
    cursor: Boolean,
    oldestFirst: Boolean,
    load: suspend (Int, String?) -> PageResult,
    save: suspend (List<Comic>) -> Int,
): Int {
    require(limit == null || limit in 1..200)
    var page = 1
    var token: String? = null
    val seen = mutableSetOf<String>()
    var result = load(page, token)
    if (oldestFirst && !cursor && limit != null && result.comics.isNotEmpty()) {
        page = ((result.maxPage ?: 1) - limit + 1).coerceAtLeast(1)
        if (page > 1) result = load(page, null)
    }
    var added = 0
    var count = 0
    while (true) {
        currentCoroutineContext().ensureActive()
        val more = result.hasMore(cursor, page)
        if (cursor && more) check(seen.add(requireNotNull(result.next)))
        added += save(result.comics)
        count++
        if (!more || count == limit) return added
        token = result.next
        result = load(++page, token)
    }
}

internal class FolderSyncConflict : Exception()

// Commit one page at a time. Recheck the link under the write lock before each append.
internal suspend fun ReVeneraDatabase.appendFavorites(
    name: String,
    sourceKey: String,
    folderId: String,
    create: Boolean,
    comics: List<Comic>,
): Int {
    require(LocalFavoritesRepository.validFolderName(name))
    val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
    val link = FavoriteFolderEntity(name, syncSourceKey = sourceKey, syncSourceFolder = folderId)
    val items = comics.map { comic ->
        FavoriteComic(
            folderName = name, comicId = comic.id, name = comic.title, coverPath = comic.cover,
            addedTime = stamp, sourceKey = comic.sourceKey, author = comic.subtitle.orEmpty(), tags = comic.tags,
        ).toEntity()
    }
    return favoriteDao().appendSyncedPage(link, create, items) ?: throw FolderSyncConflict()
}

internal fun Exception.favoriteMessage(): String = when {
    this is CancellationException -> throw this
    this is FolderSyncConflict -> "本地收藏夹已变更或同名收藏夹关联不同，请检查名称"
    message.orEmpty().contains("Login expired", ignoreCase = true) -> "登录已过期，请在漫画源中重新登录"
    else -> "操作失败，请检查网络和漫画源登录状态"
}
