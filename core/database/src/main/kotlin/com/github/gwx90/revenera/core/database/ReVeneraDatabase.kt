package com.github.gwx90.revenera.core.database

import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.RoomDatabase
import com.github.gwx90.revenera.core.database.dao.CookieDao
import com.github.gwx90.revenera.core.database.dao.DownloadTaskDao
import com.github.gwx90.revenera.core.database.dao.FavoriteDao
import com.github.gwx90.revenera.core.database.dao.HistoryDao
import com.github.gwx90.revenera.core.database.dao.ImageFavoriteDao
import com.github.gwx90.revenera.core.database.dao.LocalComicDao
import com.github.gwx90.revenera.core.database.entity.ChapterProgressEntity
import com.github.gwx90.revenera.core.database.entity.CookieEntity
import com.github.gwx90.revenera.core.database.entity.DownloadTaskEntity
import com.github.gwx90.revenera.core.database.entity.FavoriteFolderEntity
import com.github.gwx90.revenera.core.database.entity.FavoriteItemEntity
import com.github.gwx90.revenera.core.database.entity.HistoryEntity
import com.github.gwx90.revenera.core.database.entity.ImageFavoriteComicEntity
import com.github.gwx90.revenera.core.database.entity.ImageFavoriteItemEntity
import com.github.gwx90.revenera.core.database.entity.LocalComicEntity

/**
 * Single Room database replacing the four loose SQLite files of v1
 * (history.db, local_favorite.db, local.db, cookie.db) plus the JSON download
 * queue.
 *
 * [DatabaseMigrations.fromV1] builds the search index. Room handles the
 * nullable chapter ID added in v3 and the optional volume name and child table in v4.
 */
@Database(
    entities = [
        HistoryEntity::class,
        ChapterProgressEntity::class,
        ImageFavoriteComicEntity::class,
        ImageFavoriteItemEntity::class,
        FavoriteFolderEntity::class,
        FavoriteItemEntity::class,
        LocalComicEntity::class,
        DownloadTaskEntity::class,
        CookieEntity::class,
        SearchDocument::class,
        SearchFts::class,
    ],
    version = ReVeneraDatabase.VERSION,
    autoMigrations = [AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4)],
    exportSchema = true,
)
abstract class ReVeneraDatabase : RoomDatabase() {

    abstract fun searchDao(): SearchDao

    abstract fun historyDao(): HistoryDao

    abstract fun imageFavoriteDao(): ImageFavoriteDao

    abstract fun favoriteDao(): FavoriteDao

    abstract fun localComicDao(): LocalComicDao

    abstract fun downloadTaskDao(): DownloadTaskDao

    abstract fun cookieDao(): CookieDao

    companion object {
        const val VERSION: Int = 4

        const val NAME: String = "revenera.db"

        /** Tables that must exist in every schema version. */
        val TABLES: List<String> = listOf(
            "history",
            "image_favorite_comics",
            "image_favorite_items",
            "favorite_folders",
            "favorite_items",
            "local_comics",
            "download_tasks",
            "cookies",
        )
    }
}
