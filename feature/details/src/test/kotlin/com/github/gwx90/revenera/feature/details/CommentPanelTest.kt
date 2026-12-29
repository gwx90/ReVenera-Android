package com.github.gwx90.revenera.feature.details

import android.os.Looper
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.view.allViews
import androidx.lifecycle.lifecycleScope
import com.github.gwx90.revenera.core.designsystem.LocalReduceMotion
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraHaptics
import com.github.gwx90.revenera.core.model.Comment
import com.github.gwx90.revenera.feature.details.data.loadDetails
import com.github.gwx90.revenera.feature.details.ui.BookInteractions
import com.github.gwx90.revenera.feature.details.ui.CommentPanel
import com.github.gwx90.revenera.feature.details.ui.DetailsDrawer
import com.github.gwx90.revenera.feature.details.ui.ThreadState
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CommentPanelTest {
    @After fun drainWindowCallbacks() {
        frames(4)
    }

    private fun frames(count: Int) {
        repeat(count) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        }
    }

    private fun OnBackPressedDispatcher.dragToPartialProgress() {
        dispatchOnBackStarted(BackEventCompat(0f, 80f, 0f, BackEventCompat.EDGE_LEFT))
        dispatchOnBackProgressed(BackEventCompat(100f, 80f, .6f, BackEventCompat.EDGE_LEFT))
        frames(4)
    }

    @Test fun predictiveBackTracksProgressCancelsAndFinishesExit() {
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val open = mutableStateOf(true)
            var dismissed = 0
            lateinit var back: OnBackPressedDispatcher
            lateinit var panel: LayoutCoordinates
            host.get().setContent {
                if (open.value) DetailsDrawer(dismiss = { dismissed++; open.value = false }) {
                    back = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
                    Box(Modifier.fillMaxSize().onGloballyPositioned { panel = it })
                }
            }
            frames(60)
            assertSame("Back must use the active window", (ShadowDialog.getLatestDialog() as OnBackPressedDispatcherOwner).onBackPressedDispatcher, back)
            val start = panel.positionInRoot().x
            fun drag() {
                back.dragToPartialProgress()
                assertTrue("Panel must follow back progress", panel.positionInRoot().x > start)
            }
            drag()
            back.dispatchOnBackCancelled()
            frames(40)
            assertEquals(start, panel.positionInRoot().x, .5f)
            assertEquals(0, dismissed)
            drag()
            val release = panel.positionInRoot().x
            back.onBackPressed()
            frames(2)
            assertEquals(0, dismissed)
            assertTrue("No jump on commit", panel.positionInRoot().x >= release - .5f)
            frames(60)
            assertEquals(1, dismissed)
            assertFalse(panel.isAttached)
            assertFalse(host.get().isFinishing)
        }
    }

    @Test
    @Config(qualifiers = "w400dp-h1000dp-mdpi")
    fun reactionsFollowTheirCommentAndVoteAndOnlyTheClickedRowVibrates() {
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get()
            DetailsTestEnvironment(activity.applicationContext).use { env ->
                val actions = runBlocking {
                    val source = env.manager.install("""
                        class Talk extends ComicSource {
                            key = 'talk'; name = 'Talk'; version = '1.0.0';
                            comic = {
                                loadInfo(id) { return {id,title:'Title',cover:''}; },
                                likeComment(id, sub, cid, liked) { return liked ? 10 : 9; },
                                voteComment(id, sub, cid, up, cancel) { return cancel ? 10 : up ? 11 : 9; }
                            };
                        }
                    """.trimIndent(), "talk.js")
                    BookInteractions(activity.lifecycleScope, source.loadDetails("book"), source, env.local, emptyList())
                }
                val row = Comment("作者", "正文", id = "first", score = 9)
                actions.thread.value = ThreadState(rows = listOf(row), page = 1, more = false)
                val reduce = mutableStateOf(false)
                val feedback = object : ReVeneraHaptics {
                    var selections = 0
                    override fun select() { selections++ }
                    override fun tap() = fail("Unexpected tap")
                    override fun longPress() = fail("Unexpected long press")
                }
                activity.setContent {
                    CompositionLocalProvider(LocalReVeneraHaptics provides feedback, LocalReduceMotion provides reduce.value) {
                        CommentPanel(actions) {}
                    }
                }
                frames(60)
                val root = ShadowDialog.getLatestDialog().window!!.decorView.allViews.filterIsInstance<RootForTest>().single()
                fun label(text: String, merged: Boolean = true) = root.semanticsOwner.getAllSemanticsNodes(merged).single {
                    it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == text
                }
                fun react(text: String) {
                    assertTrue(label(text).config[SemanticsActions.OnClick].action!!.invoke())
                    val deadline = System.nanoTime() + Duration.ofSeconds(4).toNanos()
                    while (actions.thread.value.busy.isNotEmpty() && System.nanoTime() < deadline) frames(1)
                    assertTrue(actions.thread.value.busy.isEmpty())
                    assertNull(actions.thread.value.error)
                    frames(4)
                }
                react("赞")
                assertNull(label("取消赞").config.getOrNull(SemanticsProperties.ContentDescription))
                label("10")
                frames(40)
                react("支持")
                label("11")
                fun voteWidth(text: String) = label(text, false).boundsInRoot.width
                val pulse = List(10) { voteWidth("取消支持").also { frames(1) } }
                frames(40)
                val settled = voteWidth("取消支持")
                assertTrue("Active vote: $pulse vs $settled", settled > 0f && pulse.max() > settled * 1.1f)
                actions.thread.value = actions.thread.value.copy(rows = listOf(row.copy(id = "next", voteStatus = -1)))
                frames(4)
                val initial = voteWidth("取消反对")
                frames(40)
                assertEquals(initial, voteWidth("取消反对"), .1f)
                reduce.value = true
                frames(4)
                react("支持")
                val instant = voteWidth("取消支持")
                frames(40)
                assertEquals(instant, voteWidth("取消支持"), .1f)
                assertEquals(3, feedback.selections)
            }
        }
    }

    @Test fun replyBackPreservesDraftAndOnlyNextBackClosesPanel() {
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get()
            DetailsTestEnvironment(activity.applicationContext).use { env ->
                val actions = runBlocking {
                    val source = env.manager.install("""
                        class Talk extends ComicSource {
                            key = 'talk'; name = 'Talk'; version = '1.0.0';
                            comic = {
                                loadInfo(id) { return {id,title:'Title',cover:'cover'}; },
                                loadComments() { return {maxPage:1,comments:[]}; }
                            };
                        }
                    """.trimIndent(), "talk.js")
                    BookInteractions(activity.lifecycleScope, source.loadDetails("book"), source, env.local, emptyList())
                }
                val row = Comment("作者", "正文", id = "parent")
                val original = ThreadState(rows = listOf(row), page = 1, more = false, draft = "草稿")
                actions.thread.value = original
                actions.openReplies(row)
                val deadline = System.nanoTime() + Duration.ofSeconds(4).toNanos()
                while (actions.thread.value.loading && System.nanoTime() < deadline) frames(1)
                assertFalse("Replies must be loaded", actions.thread.value.loading)
                val open = mutableStateOf(true)
                activity.setContent { if (open.value) CommentPanel(actions) { open.value = false } }
                frames(60)
                val dialog = ShadowDialog.getLatestDialog()
                assertTrue(dialog.isShowing)
                val root = dialog.window!!.decorView.allViews.filterIsInstance<RootForTest>().single()
                val titles = root.semanticsOwner.getAllSemanticsNodes(true).mapNotNull { it.config.getOrNull(SemanticsProperties.PaneTitle) }
                assertTrue(titles.toString(), "回复 作者" in titles)
                val back = (dialog as OnBackPressedDispatcherOwner).onBackPressedDispatcher
                assertFalse(root.semanticsOwner.getAllSemanticsNodes(true).any {
                    it.config.getOrNull(SemanticsProperties.Focused) == true && SemanticsProperties.EditableText in it.config
                })
                assertTrue("dialog callback registered", back.hasEnabledCallbacks())
                back.dragToPartialProgress()
                back.dispatchOnBackCancelled()
                frames(8)
                assertEquals(row, actions.thread.value.parent)
                back.dragToPartialProgress()
                back.onBackPressed()
                frames(40)
                assertTrue(open.value)
                assertEquals(original, actions.thread.value)
                assertTrue(root.semanticsOwner.getAllSemanticsNodes(true).any { it.config.getOrNull(SemanticsProperties.PaneTitle) == "全部评论" })
                back.dragToPartialProgress()
                back.onBackPressed()
                frames(60)
                assertFalse(open.value)
                assertFalse(activity.isFinishing)
            }
        }
    }
}
