package com.github.gwx90.revenera.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.github.gwx90.revenera.core.database.entity.FavoriteFolderEntity
import com.github.gwx90.revenera.core.database.entity.FavoriteItemEntity
import com.github.gwx90.revenera.core.model.FollowBook
import kotlinx.coroutines.flow.Flow

data class FavoriteStamp(val folder: String, val addedTime: String)

private const val FOLLOW_ROWS = "SELECT folder_name AS folderName, comic_id AS comicId, source_key AS sourceKey, " +
    "added_time AS addedTime, name, cover_path AS coverPath, last_update_time AS lastUpdateTime, " +
    "has_new_update AS hasNewUpdate, last_remote_update AS lastRemoteUpdate FROM favorite_items WHERE folder_name=:folder "

@Dao
abstract class FavoriteDao {

    @Query("SELECT EXISTS(SELECT 1 FROM favorite_folders WHERE folder_name=:folder)")
    abstract fun observeFolderExists(folder: String): Flow<Boolean>

    @Query("SELECT COUNT(*) FROM favorite_items WHERE folder_name=:folder")
    abstract fun observeFolderCount(folder: String): Flow<Int>

    @Query("SELECT COUNT(*) FROM favorite_items WHERE folder_name=:folder AND has_new_update=1")
    abstract fun observeUnreadCount(folder: String): Flow<Int>

    @Query(FOLLOW_ROWS + "AND (:unread=0 OR has_new_update=1) " +
        "ORDER BY last_update_time DESC, display_order, comic_id, source_key LIMIT :limit")
    abstract fun observeFollowing(folder: String, unread: Boolean, limit: Int): Flow<List<FollowBook>>

    // Keyset pagination stays stable while a checked book is removed or its date changes.
    @Query(FOLLOW_ROWS + "AND (:id IS NULL OR comic_id>:id OR (comic_id=:id AND source_key>:source)) " +
        "ORDER BY comic_id, source_key LIMIT 100")
    abstract suspend fun followPage(folder: String, id: String?, source: String?): List<FollowBook>

    @Query("UPDATE favorite_items SET has_new_update=0 WHERE folder_name=:folder AND has_new_update=1")
    abstract suspend fun markAllFollowRead(folder: String)

    @Query("UPDATE favorite_items SET has_new_update=0 WHERE folder_name=:folder AND comic_id=:id " +
        "AND source_key=:source AND added_time=:added AND last_update_time IS :date AND last_remote_update IS :remote")
    abstract suspend fun markFollowRead(
        folder: String, id: String, source: String, added: String, date: String?, remote: Long?,
    )

    // Preserve a read action racing this check. A re-added or refreshed book is a different snapshot.
    @Query("UPDATE favorite_items SET last_update_time=:date, last_remote_update=:remote, " +
        "last_check_time=:checkedAt, has_new_update=has_new_update OR :markNew " +
        "WHERE folder_name=:folder AND comic_id=:id AND source_key=:source AND added_time=:added " +
        "AND last_update_time IS :previousDate AND last_remote_update IS :previousRemote")
    abstract suspend fun commitCheck(
        folder: String, id: String, source: String, added: String, previousDate: String?, previousRemote: Long?,
        date: String?, remote: Long?, markNew: Boolean, checkedAt: Long,
    ): Int

    @Query("SELECT * FROM favorite_folders ORDER BY order_value ASC, folder_name ASC")
    abstract fun observeFolders(): Flow<List<FavoriteFolderEntity>>

    @Query("SELECT * FROM favorite_folders WHERE folder_name = :folderName")
    abstract suspend fun findFolder(folderName: String): FavoriteFolderEntity?

    @Upsert
    internal abstract suspend fun upsertFolder(entity: FavoriteFolderEntity)

    /** Renames a folder; ON UPDATE CASCADE moves its items along. */
    @Query("UPDATE favorite_folders SET folder_name = :newName WHERE folder_name = :oldName")
    internal abstract suspend fun renameFolder(oldName: String, newName: String): Int

    @Query("DELETE FROM favorite_folders WHERE folder_name = :folderName")
    abstract suspend fun deleteFolder(folderName: String): Int

    @Query("SELECT COUNT(*) FROM favorite_items")
    abstract fun observeCount(): Flow<Int>

    @Query("SELECT * FROM favorite_items WHERE folder_name = :folderName ORDER BY display_order, added_time")
    abstract fun observeItems(folderName: String): Flow<List<FavoriteItemEntity>>

    @Query("SELECT * FROM favorite_items ORDER BY folder_name, display_order, added_time")
    abstract fun observeAllItems(): Flow<List<FavoriteItemEntity>>

    @Query(
        "SELECT f.* FROM favorite_items f LEFT JOIN history h " +
            "ON h.source_key=f.source_key AND h.comic_id=f.comic_id " +
            "WHERE (:folder IS NULL OR f.folder_name=:folder) AND " +
            "COALESCE(h.page=h.max_page, 0)=:completed " +
            "ORDER BY f.folder_name, f.display_order, f.added_time",
    )
    abstract fun observeProgress(folder: String?, completed: Boolean): Flow<List<FavoriteItemEntity>>

    @Query("SELECT * FROM favorite_items WHERE folder_name=:name ORDER BY display_order, added_time")
    abstract suspend fun folderItems(name: String): List<FavoriteItemEntity>

    @Query("UPDATE favorite_folders SET order_value = :orderValue WHERE folder_name = :name")
    internal abstract suspend fun updateFolderOrder(name: String, orderValue: Int)

    @Transaction
    open suspend fun orderFolders(names: List<String>) {
        require(names.size == countFolders() && names.distinct().size == names.size)
        names.forEachIndexed { index, name ->
            val folder = requireNotNull(findFolder(name))
            if (folder.orderValue != index) updateFolderOrder(name, index)
        }
    }

    @Transaction
    open suspend fun orderItems(name: String, items: List<FavoriteItemEntity>) {
        val current = folderItems(name)
        fun FavoriteItemEntity.key() = sourceKey to comicId
        require(items.size == current.size && items.map { it.key() }.toSet() == current.map { it.key() }.toSet())
        items.forEachIndexed { index, row ->
            updateItemOrder(name, row.comicId, row.sourceKey, index)
        }
    }

    @Transaction
    open suspend fun importFolder(name: String, items: List<FavoriteItemEntity>): String {
        var target = name
        var suffix = 0
        while (findFolder(target) != null) {
            val tail = "(${suffix++})"
            target = name.take(128 - tail.length) + tail
        }
        createNewFolder(FavoriteFolderEntity(target))
        items.forEachIndexed { index, row ->
            check(insertItemIfAbsent(row.copy(folderName = target, displayOrder = index)) != -1L)
        }
        return target
    }

    /** A changed or removed link invalidates this page. Never adopt another folder's records. */
    @Transaction
    open suspend fun appendSyncedPage(
        link: FavoriteFolderEntity,
        create: Boolean,
        items: List<FavoriteItemEntity>,
    ): Int? {
        requireNotNull(link.syncSourceKey)
        val name = link.folderName
        val current = findFolder(name)
        if (current == null) {
            if (!create) return null
            createNewFolder(link)
        } else if (current.syncSourceKey != link.syncSourceKey ||
            current.syncSourceFolder.orEmpty() != link.syncSourceFolder.orEmpty()
        ) return null
        var order = maxDisplayOrder(name)
        var added = 0
        for (item in items) {
            require(item.folderName == name && item.sourceKey == link.syncSourceKey)
            if (insertItemIfAbsent(item.copy(displayOrder = order + 1)) != -1L) {
                order++
                added++
            }
        }
        return added
    }

    @Transaction
    open suspend fun transfer(items: List<FavoriteItemEntity>, target: String?, remove: Boolean) {
        require(remove || target != null)
        if (target != null) requireNotNull(findFolder(target))
        var order = target?.let { maxDisplayOrder(it) } ?: -1
        for (item in items) {
            if (item.folderName == target) continue
            val row = findItem(item.folderName, item.comicId, item.sourceKey) ?: continue
            if (row.addedTime != item.addedTime) continue
            if (target != null && insertItemIfAbsent(row.copy(folderName = target, displayOrder = order + 1)) != -1L) {
                order++
            }
            if (remove) deleteItem(row.folderName, row.comicId, row.sourceKey)
        }
    }

    @Transaction
    open suspend fun refreshMetadata(item: FavoriteItemEntity) {
        val row = findItem(item.folderName, item.comicId, item.sourceKey) ?: return
        if (row.addedTime != item.addedTime) return
        val merged = row.copy(
            name = item.name.ifBlank { row.name },
            author = item.author.ifBlank { row.author },
            coverPath = item.coverPath.ifBlank { row.coverPath },
            tagsJson = item.tagsJson,
            translatedTagsJson = if (row.tagsJson == item.tagsJson) row.translatedTagsJson else "[]",
        )
        upsertItem(merged)
    }

    /** Folder names holding this comic, used by the details page favorite state. */
    @Query(
        "SELECT f.folder_name FROM favorite_items f WHERE comic_id = :comicId " +
            "AND source_key = :sourceKey ORDER BY folder_name ASC",
    )
    abstract fun observeFoldersContaining(comicId: String, sourceKey: String): Flow<List<String>>

    @Query("SELECT folder_name AS folder, added_time AS addedTime FROM favorite_items " +
        "WHERE comic_id = :comicId AND source_key = :sourceKey")
    abstract suspend fun memberships(comicId: String, sourceKey: String): List<FavoriteStamp>

    @Query("DELETE FROM favorite_items WHERE comic_id = :comicId AND source_key = :sourceKey " +
        "AND folder_name = :folder AND added_time = :addedTime")
    abstract suspend fun deleteMembership(comicId: String, sourceKey: String, folder: String, addedTime: String)

    @Query("SELECT * FROM favorite_items WHERE folder_name=:folderName AND comic_id=:comicId AND source_key=:sourceKey")
    abstract suspend fun findItem(folderName: String, comicId: String, sourceKey: String): FavoriteItemEntity?

    @Upsert
    internal abstract suspend fun upsertItem(entity: FavoriteItemEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    internal abstract suspend fun insertItemIfAbsent(entity: FavoriteItemEntity): Long

    @Query("DELETE FROM favorite_items WHERE folder_name=:folderName AND comic_id=:comicId AND source_key=:sourceKey")
    abstract suspend fun deleteItem(folderName: String, comicId: String, sourceKey: String): Int

    @Query(
        "UPDATE favorite_items SET display_order = :displayOrder WHERE folder_name = :folderName " +
            "AND comic_id = :comicId AND source_key = :sourceKey",
    )
    internal abstract suspend fun updateItemOrder(
        folderName: String,
        comicId: String,
        sourceKey: String,
        displayOrder: Int,
    )

    @Query(
        "UPDATE favorite_items SET last_update_time=:lastUpdateTime, has_new_update=:hasNewUpdate, " +
            "last_check_time=:lastCheckTime, last_remote_update=:lastRemoteUpdate " +
            "WHERE folder_name=:folderName AND comic_id=:comicId AND source_key=:sourceKey",
    )
    abstract suspend fun updateFollowState(
        folderName: String,
        comicId: String,
        sourceKey: String,
        lastUpdateTime: String?,
        hasNewUpdate: Boolean,
        lastCheckTime: Long?,
        lastRemoteUpdate: Long?,
    )

    @Query("SELECT COALESCE(MAX(display_order), -1) FROM favorite_items WHERE folder_name = :folderName")
    abstract suspend fun maxDisplayOrder(folderName: String): Int

    @Query("SELECT COALESCE(MAX(order_value), -1) FROM favorite_folders")
    abstract suspend fun maxFolderOrder(): Int

    @Query("SELECT COUNT(*) FROM favorite_items WHERE folder_name = :folderName")
    abstract suspend fun countItems(folderName: String): Int

    @Query("SELECT COUNT(*) FROM favorite_folders")
    abstract suspend fun countFolders(): Int

    private suspend fun createNewFolder(folder: FavoriteFolderEntity): FavoriteFolderEntity {
        val created = folder.copy(orderValue = maxFolderOrder() + 1)
        upsertFolder(created)
        return created
    }

    @Transaction
    open suspend fun ensureFolderAtomic(folderName: String): FavoriteFolderEntity =
        findFolder(folderName) ?: createNewFolder(FavoriteFolderEntity(folderName))

    @Transaction
    open suspend fun createFolderAtomic(folderName: String): Boolean {
        if (findFolder(folderName) != null) return false
        createNewFolder(FavoriteFolderEntity(folderName))
        return true
    }

    @Transaction
    open suspend fun renameFolderAtomic(oldName: String, newName: String): Boolean {
        if (findFolder(newName) != null) return false
        return renameFolder(oldName, newName) == 1
    }

    @Transaction
    open suspend fun addItemAtomic(item: FavoriteItemEntity): FavoriteItemEntity =
        findItem(item.folderName, item.comicId, item.sourceKey) ?: appendItem(item)

    @Transaction
    open suspend fun toggleItemAtomic(item: FavoriteItemEntity): Boolean {
        if (deleteItem(item.folderName, item.comicId, item.sourceKey) != 0) return false
        appendItem(item)
        return true
    }

    @Transaction
    open suspend fun quickFavoriteAtomic(
        preferredFolderName: String,
        defaultFolderName: String,
        item: FavoriteItemEntity,
    ): String {
        val target = preferredFolderName.takeIf { it.isNotEmpty() && findFolder(it) != null }
            ?: defaultFolderName
        addItemAtomic(item.copy(folderName = target))
        return target
    }

    private suspend fun appendItem(item: FavoriteItemEntity): FavoriteItemEntity {
        ensureFolderAtomic(item.folderName)
        val ordered = item.copy(displayOrder = maxDisplayOrder(item.folderName) + 1)
        upsertItem(ordered)
        return ordered
    }
}
