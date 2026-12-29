package com.github.gwx90.revenera.core.common.di

import android.content.Context
import com.github.gwx90.revenera.core.common.text.EhTagAssetLoader
import com.github.gwx90.revenera.core.common.text.OpenCcConverter
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * Binds the shipped static assets (`opencc.txt`, `tags.json`, `tags_tw.json`)
 * to their parsed, immutable singletons.
 */
@Module
@InstallIn(SingletonComponent::class)
object CommonAssetsModule {

    @Provides
    @Singleton
    fun provideOpenCcConverter(@ApplicationContext context: Context): OpenCcConverter =
        context.assets.open(OpenCcConverter.ASSET).bufferedReader().use {
            OpenCcConverter.fromTable(it.readText())
        }
}
