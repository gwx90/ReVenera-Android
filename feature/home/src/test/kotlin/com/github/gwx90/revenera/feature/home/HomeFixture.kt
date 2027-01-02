package com.github.gwx90.revenera.feature.home

import android.content.Context
import android.os.Looper
import androidx.compose.runtime.snapshots.Snapshot
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.common.text.EhTagAssetLoader
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.model.HomeLayoutConfig
import com.github.gwx90.revenera.feature.home.ui.DailyRecommendations
import com.github.gwx90.revenera.feature.home.ui.HomeDataStreams
import com.github.gwx90.revenera.feature.home.ui.HomeModule
import com.github.gwx90.revenera.feature.home.ui.HomeModuleBindings
import com.github.gwx90.revenera.feature.home.ui.HomeModuleCatalog
import com.github.gwx90.revenera.feature.home.ui.HomeViewModel
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
internal abstract class HomeFixture {
    protected lateinit var environment: HomeTestEnvironment
        private set
    protected lateinit var viewModel: HomeViewModel
        private set

    protected val daily by lazy {
        DailyRecommendations(ApplicationProvider.getApplicationContext(), environment.history, environment.local)
    }

    protected val streams by lazy {
        with(environment) { HomeDataStreams(history, local, images, favorites, settings) }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        environment = HomeTestEnvironment(ApplicationProvider.getApplicationContext<Context>())
    }

    @After
    fun tearDown() {
        cancelViewModel()
        environment.close()
        Dispatchers.resetMain()
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
    }

    protected fun cancelViewModel() {
        if (::viewModel.isInitialized) viewModel.viewModelScope.cancel()
    }

    protected fun interceptWrites(before: suspend () -> Unit): ImplicitDataStore {
        val data = environment.implicitData
        return ImplicitDataStore(object : DataStore<Preferences> by data {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                before()
                return data.updateData(transform)
            }
        })
    }

    protected fun openHome(
        store: ImplicitDataStore = environment.implicit,
        extra: HomeModule? = null,
        data: HomeDataStreams = streams,
    ) {
        viewModel = with(environment) {
            HomeViewModel(manager, data, settings, daily,
                EhTagAssetLoader(ApplicationProvider.getApplicationContext<Context>()), store,
                HomeModuleCatalog(with(HomeModuleBindings) { setOfNotNull(daily(), shortcuts(), continueReading(), extra) },
                    packages))
        }
    }

    protected fun awaitUntil(timeoutMs: Long = 4_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !condition()) Thread.sleep(20)
        assertTrue("condition not met within " + timeoutMs + "ms", condition())
    }

    protected suspend fun hideAllModules() {
        val base = HomeLayoutConfig.DEFAULT_B
        environment.implicit.saveHomeLayout(base, base.copy(hiddenIds = base.orderedIds.toSet(), isCustomized = true))
    }

    protected fun pendingFeed() = runBlocking {
        environment.manager.install("""
            class Pending extends ComicSource {
                key='feed'; name='Feed'; version='1.0.0';
                explore=[{title:'Slow',type:'multiPageComicList',async load(){
                    globalThis.calls = (globalThis.calls || 0) + 1;
                    if (calls === 1) await new Promise(r => globalThis.resumeFeed = r);
                    return {comics:[{id:'1', title:'今日样书'}]};
                }}];
            }
        """.trimIndent(), "pending.js")
    }

    protected fun installDailyFeed() {
        runBlocking {
            environment.manager.install("""
                class Feed extends ComicSource {
                    key='feed'; name='Feed'; version='1.0.0';
                    explore = [{title:'Today',type:'multiPageComicList',load() {
                        globalThis.calls = (globalThis.calls || 0) + 1;
                        return {comics:[1,2,3].map(id=>({id:String(id),title:'推荐'+id}))};
                    }}];
                }
            """.trimIndent(), "feed.js")
        }
    }
}
