package com.github.gwx90.revenera.core.jsengine.di

import android.content.Context
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.jsengine.AndroidJsUiBridge
import com.github.gwx90.revenera.core.jsengine.JsImageCanvasBridge
import com.github.gwx90.revenera.core.jsengine.JsMessageDispatcher
import com.github.gwx90.revenera.core.jsengine.QuickJsRuntime
import com.github.gwx90.revenera.core.jsengine.QuickJsWorkerPool
import com.github.gwx90.revenera.core.network.ReVeneraHttpClient
import com.github.gwx90.revenera.core.network.RoomCookieJar
import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object JsEngineModule {
    @Provides
    @Singleton
    fun provideJsMessageDispatcher(
        @ApplicationContext context: Context,
        httpClient: ReVeneraHttpClient,
        cookieJar: RoomCookieJar,
        workerPool: Lazy<QuickJsWorkerPool>,
        imageBridge: JsImageCanvasBridge,
        settings: AppSettingsStore,
    ): JsMessageDispatcher = JsMessageDispatcher(
        context = context,
        httpClient = httpClient,
        uiBridge = AndroidJsUiBridge(context, httpClient),
        cookieJar = cookieJar,
        workerPoolProvider = { workerPool.get() },
        imageBridge = imageBridge,
        configuredLanguage = settings::sourceLanguage,
    )

    @Provides
    @Singleton
    fun provideQuickJsWorkerPool(
        @ApplicationContext context: Context,
        dispatcher: JsMessageDispatcher,
    ): QuickJsWorkerPool = QuickJsWorkerPool(context, dispatcher)

    @Provides
    @Singleton
    fun provideQuickJsRuntime(
        @ApplicationContext context: Context,
        dispatcher: JsMessageDispatcher,
    ): QuickJsRuntime = QuickJsRuntime(context, dispatcher)
}
