package com.github.gwx90.revenera.core.datastore.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.github.gwx90.revenera.core.common.di.IoDispatcher
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class SettingsPreferences

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class ImplicitPreferences

@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class HomePackagePreferences

/** File names are frozen: they are the v2 storage contract. */
object DataStoreFiles {
    const val DIRECTORY: String = "datastore"
    const val SETTINGS: String = "settings.preferences_pb"
    const val IMPLICIT: String = "implicit.preferences_pb"
}

@Module
@InstallIn(SingletonComponent::class)
object DataStoreModule {
    @Provides
    @Singleton
    @HomePackagePreferences
    fun homePackagePreferences(
        @ApplicationContext context: Context,
        @IoDispatcher dispatcher: CoroutineDispatcher,
    ): DataStore<Preferences> = PreferenceDataStoreFactory.create(
        scope = CoroutineScope(dispatcher + SupervisorJob()),
        produceFile = { File(context.noBackupFilesDir, "home-packages.preferences_pb") },
    )

    @Provides
    @Singleton
    @SettingsPreferences
    fun provideSettingsDataStore(
        @ApplicationContext context: Context,
        @IoDispatcher dispatcher: CoroutineDispatcher,
    ): DataStore<Preferences> = PreferenceDataStoreFactory.create(
        scope = CoroutineScope(dispatcher + SupervisorJob()),
        produceFile = { File(context.filesDir, "${DataStoreFiles.DIRECTORY}/${DataStoreFiles.SETTINGS}") },
    )

    @Provides
    @Singleton
    @ImplicitPreferences
    fun provideImplicitDataStore(
        @ApplicationContext context: Context,
        @IoDispatcher dispatcher: CoroutineDispatcher,
    ): DataStore<Preferences> = PreferenceDataStoreFactory.create(
        scope = CoroutineScope(dispatcher + SupervisorJob()),
        produceFile = { File(context.filesDir, "${DataStoreFiles.DIRECTORY}/${DataStoreFiles.IMPLICIT}") },
    )
}
