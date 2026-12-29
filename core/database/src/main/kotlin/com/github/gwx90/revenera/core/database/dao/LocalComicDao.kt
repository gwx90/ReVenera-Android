package com.github.gwx90.revenera.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.github.gwx90.revenera.core.database.entity.LocalComicEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface LocalComicDao {

    @Query("SELECT * FROM local_comics ORDER BY created_at DESC")
    fun observeAll(): Flow<List<LocalComicEntity>>

    @Query("SELECT * FROM local_comics WHERE comic_id = :comicId AND source_key = :sourceKey")
    suspend fun find(comicId: String, sourceKey: String): LocalComicEntity?

    @Query("SELECT * FROM local_comics WHERE source_key = :sourceKey ORDER BY created_at DESC")
    suspend fun bySource(sourceKey: String): List<LocalComicEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM local_comics WHERE directory=:path)")
    suspend fun references(path: String): Boolean

    @Upsert
    suspend fun upsert(entity: LocalComicEntity)

    @Query("UPDATE local_comics SET downloaded_chapters_json = :json WHERE comic_id = :comicId AND source_key = :sourceKey")
    suspend fun updateDownloadedChapters(comicId: String, sourceKey: String, json: String)

    @Query("DELETE FROM local_comics WHERE comic_id = :comicId AND source_key = :sourceKey")
    suspend fun delete(comicId: String, sourceKey: String): Int

    @Query("SELECT directory FROM local_comics WHERE comic_id != :comicId OR source_key != :sourceKey")
    suspend fun otherDirectories(comicId: String, sourceKey: String): List<String>

    @Query("SELECT EXISTS(SELECT 1 FROM download_tasks WHERE comic_id = :comicId AND source_key = :sourceKey)")
    suspend fun hasDownload(comicId: String, sourceKey: String): Boolean

    @Query("SELECT target_directory FROM download_tasks WHERE target_directory IS NOT NULL")
    suspend fun downloadDirectories(): List<String>

    @Query("SELECT COUNT(*) FROM local_comics")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM local_comics")
    fun observeCount(): Flow<Int>
}
