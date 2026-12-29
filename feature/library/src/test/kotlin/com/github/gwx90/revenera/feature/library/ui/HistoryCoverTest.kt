package com.github.gwx90.revenera.feature.library.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.unit.dp
import androidx.core.view.allViews
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.designsystem.LocalAnimatedVisibilityScope
import com.github.gwx90.revenera.core.designsystem.LocalSharedTransitionScope
import com.github.gwx90.revenera.core.designsystem.sharedComicCover
import com.github.gwx90.revenera.core.designsystem.sharedCoverKey
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.feature.library.LibraryTestEnvironment
import java.time.Duration
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
@Config(sdk = [35], application = ComicTileHapticsTest.CoverApp::class)
class HistoryCoverTest {
    @Test
    fun tapResumesAndLongPressSharesTheRenderedCover() = runBlocking {
        ShadowChoreographer.setPaused(true)
        val main = shadowOf(Looper.getMainLooper())
        val book = HistoryRecord("1/?", "标题", "cover", 42, "src:a", ep = 3, page = 7, chapterGroup = 2)
        LibraryTestEnvironment(ApplicationProvider.getApplicationContext()).use { env ->
            env.history.recordVisit(book)
            val vm = HistoryViewModel(env.history, env.settings) { null }
            try {
                withTimeout(10_000) {
                    while (vm.state.value.records.isEmpty()) {
                        main.idle()
                        delay(1)
                    }
                }
                Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                    val activity = host.get()
                    val details = mutableStateOf<String?>(null)
                    val resumes = mutableListOf<List<Any?>>()
                    lateinit var shared: SharedTransitionScope
                    activity.setContent {
                        SharedTransitionLayout {
                            shared = this
                            CompositionLocalProvider(LocalSharedTransitionScope provides this) {
                                AnimatedContent(details.value) { key ->
                                    CompositionLocalProvider(LocalAnimatedVisibilityScope provides this) {
                                        if (key == null) HistoryRoute(
                                            onOpenComic = { source, id, title, cover, sharedKey ->
                                                assertEquals(listOf("src:a", "1/?", "标题", "cover"), listOf(source, id, title, cover))
                                                details.value = sharedKey
                                            },
                                            onResumeComic = { source, id, ep, page, group ->
                                                resumes += listOf(source, id, ep, page, group)
                                            },
                                            viewModel = vm,
                                        ) else Box(Modifier.sharedComicCover(key).size(100.dp))
                                    }
                                }
                            }
                        }
                    }
                    main.idleFor(Duration.ofMillis(48))
                    val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
                    fun frames(count: Int) = repeat(count) {
                        Snapshot.sendApplyNotifications()
                        main.idleFor(Duration.ofMillis(16))
                        root.measureAndLayoutForTest()
                    }
                    frames(5)
                    val tile = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
                        .single { SemanticsActions.OnLongClick in it.config }.config
                    assertTrue(tile[SemanticsActions.OnClick].action!!.invoke())
                    assertEquals(listOf(listOf("src:a", "1/?", 3, 7, 2)), resumes)
                    assertEquals(null, details.value)
                    assertTrue(tile[SemanticsActions.OnLongClick].action!!.invoke())
                    assertEquals(sharedCoverKey("history", "src:a", "1/?"), details.value)
                    assertEquals(1, resumes.size)
                    frames(5)
                    assertTrue(shared.isTransitionActive)
                    frames(30)
                    assertFalse(shared.isTransitionActive)
                }
            } finally {
                vm.viewModelScope.cancel()
                main.idleFor(Duration.ofMillis(64))
            }
        }
    }
}
