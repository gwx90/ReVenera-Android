package com.github.gwx90.revenera.feature.search

import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.view.allViews
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.common.text.EhTagAssetLoader
import com.github.gwx90.revenera.core.network.CloudflareChallengeHandler
import com.github.gwx90.revenera.feature.search.ui.SearchRoute
import com.github.gwx90.revenera.feature.search.ui.SearchViewModel
import java.time.Duration
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h800dp")
class SearchInputTest {
    private fun frames(count: Int = 5) {
        repeat(count) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        }
    }

    private fun await(ready: () -> Boolean) {
        // Robolectric's virtual time can advance before the IO collector starts.
        repeat(250) {
            frames()
            if (ready()) {
                frames()
                return
            }
            Thread.sleep(10)
        }
        assertTrue("Search state did not reach the expected value", ready())
    }

    @Test fun firstTapOpensEditorAndImeSubmitsBeforeClearingDraft() {
        ShadowChoreographer.setPaused(true)
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        SearchTestEnvironment(context).use { env ->
            runBlocking {
                env.manager.install("""
                    class Demo extends ComicSource {
                        key = 'demo'; name = 'Demo'; version = '1.0.0';
                        search = { optionList: [{label:'Order', options:['new-最新','hot-热门']}],
                            load(q) { globalThis.sent = q; return {comics: [], maxPage: 1}; } };
                    }
                """.trimIndent(), "demo.js")
            }
            val model = SearchViewModel(env.manager, env.settings, EhTagAssetLoader(context),
                CloudflareChallengeHandler { error("unexpected network request") }, env.implicit)
            try {
                Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                    host.get().setContent {
                        SearchRoute(onBack = {}, onOpenComic = { _, _, _, _, _ -> }, viewModel = model)
                    }
                    await { model.state.value.sourceKey == "demo" }
                    val root = host.get().window.decorView.allViews.filterIsInstance<RootForTest>().single()
                    val view = root as View
                    fun nodes() = root.run {
                        measureAndLayoutForTest()
                        semanticsOwner.getAllSemanticsNodes(true)
                    }
                    fun field() = nodes().single { SemanticsActions.SetText in it.config }
                    val filter = root.semanticsOwner.getAllSemanticsNodes(true).single { node ->
                        node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "最新" } &&
                            SemanticsActions.OnClick in node.config
                    }
                    assertEquals(field().boundsInRoot.left, filter.boundsInRoot.left, 1f)
                    fun tap(center: Offset) {
                        val down = SystemClock.uptimeMillis()
                        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, center.x, center.y, 0)
                            event.source = InputDevice.SOURCE_TOUCHSCREEN
                            assertTrue(view.dispatchTouchEvent(event))
                            event.recycle()
                            frames()
                        }
                    }

                    tap(field().boundsInRoot.center)
                    assertTrue("field focused after one tap", field().config[SemanticsProperties.Focused])
                    val info = EditorInfo()
                    val connection = checkNotNull(view.onCreateInputConnection(info)) { "no IME connection after tap" }
                    assertEquals(EditorInfo.IME_ACTION_SEARCH, info.imeOptions and EditorInfo.IME_MASK_ACTION)
                    assertTrue(connection.commitText("云海", 1))
                    frames()
                    assertEquals("云海", model.state.value.query)
                    assertFalse(model.state.value.submitted)
                    assertTrue(connection.performEditorAction(EditorInfo.IME_ACTION_SEARCH))
                    await { model.state.value.page == 1 && "云海" in model.state.value.history }
                    assertEquals("云海", runBlocking { env.manager.evaluateDebugJs("sent") })
                    val clearButton = nodes().single {
                        "清空输入" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                    }
                    assertFalse(clearButton.boundsInRoot.isEmpty)
                    tap(clearButton.boundsInRoot.center)
                    assertEquals("", field().config[SemanticsProperties.EditableText].text)
                    assertEquals("", model.state.value.query)
                    tap(field().boundsInRoot.center)
                    assertTrue(checkNotNull(view.onCreateInputConnection(EditorInfo())).commitText("山川", 1))
                    frames()
                    val search = nodes().single {
                        "搜索" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                    }
                    tap(search.boundsInRoot.center)
                    await { model.state.value.page == 1 && "山川" in model.state.value.history }
                    assertEquals("山川", runBlocking { env.manager.evaluateDebugJs("sent") })
                    assertTrue("云海" in model.state.value.history)
                }
            } finally {
                model.viewModelScope.cancel()
                frames()
            }
        }
    }
}
