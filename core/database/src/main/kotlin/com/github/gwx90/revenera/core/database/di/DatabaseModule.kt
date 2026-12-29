package com.github.gwx90.revenera.core.database.di

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.github.gwx90.revenera.core.database.DatabaseMigrations
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.database.dao.CookieDao
import com.github.gwx90.revenera.core.database.dao.DownloadTaskDao
import com.github.gwx90.revenera.core.database.dao.FavoriteDao
import com.github.gwx90.revenera.core.database.dao.HistoryDao
import com.github.gwx90.revenera.core.database.dao.ImageFavoriteDao
import com.github.gwx90.revenera.core.database.dao.LocalComicDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): ReVeneraDatabase =
        Room.databaseBuilder(context, ReVeneraDatabase::class.java, ReVeneraDatabase.NAME)
            // WAL is the cold/hot split contract: single-row progress writes must
            // never serialise readers. AUTOMATIC falls back to TRUNCATE on some
            // low-RAM devices, so the mode is requested explicitly.
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .addMigrations(DatabaseMigrations.fromV1(context))
            // ON UPDATE / ON DELETE CASCADE for favorite folders and image
            // favorites must never rely on a platform default.
            .addCallback(callback(context))
            .build()

    internal fun callback(context: Context) = object : RoomDatabase.Callback() {
        override fun onCreate(db: SupportSQLiteDatabase) = DatabaseMigrations.install(db, context)

        override fun onOpen(db: SupportSQLiteDatabase) {
            db.execSQL("PRAGMA foreign_keys = ON")
        }
    }

    @Provides
    fun provideHistoryDao(database: ReVeneraDatabase): HistoryDao = database.historyDao()

    @Provides
    fun provideImageFavoriteDao(database: ReVeneraDatabase): ImageFavoriteDao =
        database.imageFavoriteDao()

    @Provides
    fun provideFavoriteDao(database: ReVeneraDatabase): FavoriteDao = database.favoriteDao()

    @Provides
    fun provideLocalComicDao(database: ReVeneraDatabase): LocalComicDao = database.localComicDao()

    @Provides
    fun provideDownloadTaskDao(database: ReVeneraDatabase): DownloadTaskDao =
        database.downloadTaskDao()

    @Provides
    fun provideCookieDao(database: ReVeneraDatabase): CookieDao = database.cookieDao()
}
