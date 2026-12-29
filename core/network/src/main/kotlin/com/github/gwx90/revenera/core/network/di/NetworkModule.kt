package com.github.gwx90.revenera.core.network.di

import android.content.Context
import com.github.gwx90.revenera.core.database.dao.CookieDao
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.network.AndroidWebViewCloudflareChallengeHandler
import com.github.gwx90.revenera.core.network.CloudflareChallengeCoordinator
import com.github.gwx90.revenera.core.network.CloudflareChallengeHandler
import com.github.gwx90.revenera.core.network.MemoryResponseCache
import com.github.gwx90.revenera.core.network.OkHttpClientProvider
import com.github.gwx90.revenera.core.network.ProxySpecParser
import com.github.gwx90.revenera.core.network.ReVeneraHttpClientFactory
import com.github.gwx90.revenera.core.network.RoomCookieJar
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {
    @Provides
    @Singleton
    fun provideRoomCookieJar(cookieDao: CookieDao): RoomCookieJar = RoomCookieJar(cookieDao)

    @Provides
    @Singleton
    fun provideResponseCache(): MemoryResponseCache = MemoryResponseCache()

    @Provides
    @Singleton
    fun provideClientProvider(factory: ReVeneraHttpClientFactory): OkHttpClientProvider = factory

    @Provides
    @Singleton
    fun provideCloudflareHandler(
        @ApplicationContext context: Context,
        cookieJar: RoomCookieJar,
        implicitDataStore: ImplicitDataStore,
        settings: AppSettingsStore,
    ): CloudflareChallengeHandler = AndroidWebViewCloudflareChallengeHandler(
        context = context,
        cookieJar = cookieJar,
        implicitDataStore = implicitDataStore,
        proxyProvider = { ProxySpecParser.parse(settings.current().proxy) },
    )

    @Provides
    @Singleton
    fun provideCloudflareCoordinator(handler: CloudflareChallengeHandler): CloudflareChallengeCoordinator =
        CloudflareChallengeCoordinator(handler)

}
