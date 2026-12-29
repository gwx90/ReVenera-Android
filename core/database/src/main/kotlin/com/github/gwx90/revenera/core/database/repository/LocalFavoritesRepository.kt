package com.github.gwx90.revenera.core.database.repository

import com.github.gwx90.revenera.core.database.dao.FavoriteDao
import com.github.gwx90.revenera.core.database.entity.FavoriteItemEntity
import com.github.gwx90.revenera.core.database.mapper.toEntity
import com.github.gwx90.revenera.core.database.mapper.toModel
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.model.FavoriteComic
import com.github.gwx90.revenera.core.model.FavoriteFolder
import com.github.gwx90.revenera.core.model.FollowBook
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

@Singleton
class LocalFavoritesRepository @Inject constructor(
    private val dao: FavoriteDao,
) {
    fun observeFolders(): Flow<List<FavoriteFolder>> =
        dao.observeFolders().map { rows -> rows.map { it.toModel() } }

    fun observeItems(folderName: String): Flow<List<FavoriteComic>> =
        dao.observeItems(folderName).map { rows -> rows.map { it.toModel() } }

    fun observeCount(): Flow<Int> = dao.observeCount()

    fun observeAllItems(): Flow<List<FavoriteComic>> =
        dao.observeAllItems().map { rows -> rows.map { it.toModel() } }

    fun observeProgress(folder: String?, completed: Boolean): Flow<List<FavoriteComic>> =
        dao.observeProgress(folder, completed).map { rows -> rows.map { it.toModel() } }

    suspend fun folderItems(name: String) = dao.folderItems(name).map { it.toModel() }

    fun observeFolderExists(folder: String) = dao.observeFolderExists(folder)

    fun observeFolderCount(folder: String) = dao.observeFolderCount(folder)

    fun observeUnreadCount(folder: String): Flow<Int> = dao.observeUnreadCount(folder)

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeUnreadCount(folders: Flow<String?>): Flow<Int> =
        folders.distinctUntilChanged().flatMapLatest { folder ->
            if (folder.isNullOrBlank()) flowOf(0) else observeUnreadCount(folder)
        }.distinctUntilChanged()

    fun observeFollowing(folder: String, unread: Boolean, limit: Int) = dao.observeFollowing(folder, unread, limit)

    suspend fun followPage(folder: String, after: FollowBook?) =
        dao.followPage(folder, after?.comicId, after?.sourceKey)

    suspend fun markAllFollowRead(folder: String) = dao.markAllFollowRead(folder)

    suspend fun markFollowRead(book: FollowBook) = dao.markFollowRead(
        book.folderName, book.comicId, book.sourceKey, book.addedTime, book.lastUpdateTime, book.lastRemoteUpdate,
    )

    suspend fun removeFollow(book: FollowBook) =
        dao.deleteMembership(book.comicId, book.sourceKey, book.folderName, book.addedTime)

    /** A first local date is a baseline. A confirmed remote revision can advance even on the same day. */
    suspend fun recordCheck(
        book: FollowBook, date: LocalDate?, remoteSeconds: Long? = null,
    ): Boolean {
        val previous = book.lastUpdateTime?.let { runCatching { LocalDate.parse(it, SOURCE_DATE) }.getOrNull() }
        val newer = date != null && (previous == null || date > previous)
        val remote = remoteSeconds != null && remoteSeconds > (book.lastRemoteUpdate ?: 0)
        if (remoteSeconds != null && !remote) return false
        val markNew = remote || newer && previous != null
        val written = dao.commitCheck(
            book.folderName, book.comicId, book.sourceKey, book.addedTime, book.lastUpdateTime, book.lastRemoteUpdate,
            if (newer) date.toString() else book.lastUpdateTime, remoteSeconds ?: book.lastRemoteUpdate,
            markNew, System.currentTimeMillis(),
        )
        return written == 1 && markNew
    }

    suspend fun orderFolders(names: List<String>) = dao.orderFolders(names)

    suspend fun orderItems(folder: String, items: List<FavoriteComic>) =
        dao.orderItems(folder, items.map { it.toEntity() })

    suspend fun importFolder(name: String, items: List<FavoriteComic>): String {
        val base = name.trim()
        require(validFolderName(base))
        return dao.importFolder(base, items.map { it.toEntity() })
    }

    suspend fun transfer(items: List<FavoriteComic>, target: String?, remove: Boolean) =
        dao.transfer(items.map { it.toEntity() }, target, remove)

    suspend fun refreshMetadata(item: FavoriteComic) =
        dao.refreshMetadata(item.toEntity())

    /** Folders containing this comic, for the details page favorite state. */
    fun observeFoldersContaining(comicId: String, sourceKey: String): Flow<Set<String>> =
        dao.observeFoldersContaining(comicId, sourceKey).map { it.toSet() }

    /** Creates the default folder once; safe to call on every screen start. */
    suspend fun ensureDefaultFolder(name: String = DEFAULT_FOLDER): FavoriteFolder {
        require(validFolderName(name))
        return dao.ensureFolderAtomic(name).toModel()
    }

    suspend fun createFolder(name: String): Boolean {
        val trimmed = name.trim()
        if (!validFolderName(trimmed)) return false
        return dao.createFolderAtomic(trimmed)
    }

    /** Returns false for blank names, a missing source folder or a name clash. */
    suspend fun renameFolder(oldName: String, newName: String): Boolean {
        val name = newName.trim()
        return validFolderName(name) && dao.renameFolderAtomic(oldName, name)
    }

    suspend fun deleteFolder(name: String): Boolean = dao.deleteFolder(name) == 1

    /** Adds the comic, creating the folder when missing; re-adding keeps its order. */
    suspend fun addToFolder(folderName: String, comic: Comic): FavoriteComic =
        dao.addItemAtomic(itemFor(folderName, comic)).toModel()

    suspend fun removeFromFolder(folderName: String, comicId: String, sourceKey: String): Boolean =
        dao.deleteItem(folderName, comicId, sourceKey) > 0

    /** Adds when absent, removes when present; returns true when now favorited. */
    suspend fun toggleInFolder(folderName: String, comic: Comic): Boolean =
        dao.toggleItemAtomic(itemFor(folderName, comic))

    /**
     * Adds to [preferredFolderName] when it exists, otherwise to the default
     * folder. Returns the folder that now holds the comic.
     */
    suspend fun quickFavorite(comic: Comic, preferredFolderName: String? = null): String =
        dao.quickFavoriteAtomic(preferredFolderName?.trim().orEmpty(), DEFAULT_FOLDER, itemFor(DEFAULT_FOLDER, comic))

    private fun itemFor(folderName: String, comic: Comic): FavoriteItemEntity = FavoriteComic(
        folderName = folderName.trim().ifEmpty { DEFAULT_FOLDER }.also { require(validFolderName(it)) },
        comicId = comic.id,
        name = comic.title,
        coverPath = comic.cover,
        addedTime = nowStamp(),
        sourceKey = comic.sourceKey,
        author = "",
        tags = comic.tags,
        translatedTags = emptyList(),
    ).toEntity()

    private fun nowStamp(): String = LocalDateTime.now().format(STAMP)

    companion object {
        const val DEFAULT_FOLDER: String = "默认"

        fun validFolderName(name: String) = name.isNotBlank() && name.length <= 128

        private val SOURCE_DATE = DateTimeFormatter.ofPattern("uuuu-M-d")
        private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    }
}
