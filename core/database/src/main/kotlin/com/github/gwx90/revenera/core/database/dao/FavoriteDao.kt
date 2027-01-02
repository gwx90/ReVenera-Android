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
import com.github.gwx90.revenera.core.rustbridge.RuleBookKey
import com.github.gwx90.revenera.core.rustbridge.favoriteFolder
import com.github.gwx90.revenera.core.rustbridge.favoriteInsertions
import java.util.concurrent.ThreadLocalRandom
import kotlinx.coroutines.flow.Flow

data class FavoriteStamp(val folder: String, val addedTime: String)

// The v3 table has a composite primary key and an implicit SQLite rowid. Use
// that rowid only to guard in-flight checks, never as a portable identifier.
// Leave room below -1 for older APKs inserting with the default MAX(rowid) + 1.
fun newMembershipRevision(): Long = ThreadLocalRandom.current().nextLong(Long.MIN_VALUE, -(1L shl 32))

private const val FOLLOW_ROWS = "SELECT folder_name AS folderName, comic_id AS comicId, source_key AS sourceKey, " +
    "added_time AS addedTime, name, cover_path AS coverPath, last_update_time AS lastUpdateTime, " +
    "has_new_update AS hasNewUpdate, last_remote_update AS lastRemoteUpdate, " +
    "rowid AS membershipRevision FROM favorite_items WHERE folder_name=:folder "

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
        "AND source_key=:source AND added_time=:added AND last_update_time IS :date AND last_remote_update IS :remote " +
        "AND rowid=:revision")
    abstract suspend fun markFollowRead(
        folder: String, id: String, source: String, added: String, date: String?, remote: Long?, revision: Long,
    )

    // Preserve a read action racing this check. A re-added or refreshed book is a different snapshot.
    @Query("UPDATE favorite_items SET last_update_time=:date, last_remote_update=:remote, " +
        "last_check_time=:checkedAt, has_new_update=has_new_update OR :markNew " +
        "WHERE folder_name=:folder AND comic_id=:id AND source_key=:source AND added_time=:added " +
        "AND last_update_time IS :previousDate AND last_remote_update IS :previousRemote AND rowid=:revision")
    abstract suspend fun commitCheck(
        folder: String, id: String, source: String, added: String, previousDate: String?, previousRemote: Long?,
        date: String?, remote: Long?, markNew: Boolean, checkedAt: Long, revision: Long,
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
        var target = requireNotNull(favoriteFolder(name, null))
        var suffix = 0
        while (findFolder(target) != null) {
            target = requireNotNull(favoriteFolder(name, suffix++))
        }
        createNewFolder(FavoriteFolderEntity(target))
        items.forEachIndexed { index, row ->
            val entry = row.copy(folderName = target, displayOrder = index)
            check(insertMembership(entry))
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
        require(items.all { it.folderName == name && it.sourceKey == link.syncSourceKey })
        return appendUnique(items, name)
    }

    @Transaction
    open suspend fun transfer(items: List<FavoriteItemEntity>, target: String?, remove: Boolean) {
        require(remove || target != null)
        if (target != null) requireNotNull(findFolder(target))
        val current = items.mapNotNull { item ->
            if (item.folderName == target) null
            else findItem(item.folderName, item.comicId, item.sourceKey)?.takeIf { it.addedTime == item.addedTime }
        }
        if (target != null) appendUnique(current, target)
        if (remove) current.forEach { deleteItem(it.folderName, it.comicId, it.sourceKey) }
    }

    // A sync page can be tiny compared to the folder. SQLite's unique index rejects
    // existing memberships without reading the entire destination for each page.
    private suspend fun appendUnique(items: List<FavoriteItemEntity>, target: String): Int {
        if (items.isEmpty()) return 0
        val indices = favoriteInsertions(items.map { RuleBookKey(it.sourceKey, it.comicId) }, emptyList())
        var order = nextOrder(target, first = false, count = indices.size)
        var added = 0
        for (i in indices) {
            val row = items[i].copy(folderName = target, displayOrder = order)
            if (insertMembership(row)) {
                order++
                added++
            }
        }
        return added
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
        "AND folder_name = :folder AND added_time = :addedTime AND (:revision IS NULL OR rowid=:revision)")
    abstract suspend fun deleteMembership(
        comicId: String, sourceKey: String, folder: String, addedTime: String, revision: Long? = null,
    )

    @Query("SELECT * FROM favorite_items WHERE folder_name=:folderName AND comic_id=:comicId AND source_key=:sourceKey")
    abstract suspend fun findItem(folderName: String, comicId: String, sourceKey: String): FavoriteItemEntity?

    @Upsert
    internal abstract suspend fun upsertItem(entity: FavoriteItemEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    internal abstract suspend fun insertItemIfAbsent(entity: FavoriteItemEntity): Long

    @Query("UPDATE favorite_items SET rowid = :revision WHERE rowid = :inserted")
    internal abstract suspend fun assignMembership(inserted: Long, revision: Long): Int

    // Every caller holds a write transaction. Only a genuinely new row gets
    // a fresh ID, even when added_time is identical down to the second.
    private suspend fun insertMembership(row: FavoriteItemEntity): Boolean {
        val inserted = insertItemIfAbsent(row)
        if (inserted == -1L) return false
        check(assignMembership(inserted, newMembershipRevision()) == 1)
        return true
    }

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

    @Query("SELECT COALESCE(MIN(display_order), 1) FROM favorite_items WHERE folder_name = :folderName")
    internal abstract suspend fun minDisplayOrder(folderName: String): Int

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
    open suspend fun addItemAtomic(item: FavoriteItemEntity, first: Boolean = false): FavoriteItemEntity =
        findItem(item.folderName, item.comicId, item.sourceKey) ?: appendItem(item, first)

    @Transaction
    open suspend fun toggleItemAtomic(item: FavoriteItemEntity, first: Boolean = false): Boolean {
        if (deleteItem(item.folderName, item.comicId, item.sourceKey) != 0) return false
        appendItem(item, first)
        return true
    }

    @Transaction
    open suspend fun quickFavoriteAtomic(
        preferredFolderName: String,
        defaultFolderName: String,
        item: FavoriteItemEntity,
        first: Boolean = false,
    ): String {
        val target = preferredFolderName.takeIf { it.isNotEmpty() && findFolder(it) != null }
            ?: defaultFolderName
        addItemAtomic(item.copy(folderName = target), first)
        return target
    }

    private suspend fun nextOrder(folder: String, first: Boolean, count: Int = 1): Int {
        if (first) {
            val min = minDisplayOrder(folder)
            if (min > Int.MIN_VALUE) return min - 1
        } else {
            val max = maxDisplayOrder(folder)
            if (max <= Int.MAX_VALUE - count) return max + 1
        }
        val current = folderItems(folder)
        orderItems(folder, current)
        return if (first) -1 else current.size
    }

    private suspend fun appendItem(item: FavoriteItemEntity, first: Boolean): FavoriteItemEntity {
        ensureFolderAtomic(item.folderName)
        val ordered = item.copy(displayOrder = nextOrder(item.folderName, first))
        check(insertMembership(ordered))
        return ordered
    }
}
