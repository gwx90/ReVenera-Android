package com.github.gwx90.revenera.feature.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.designsystem.LocalReduceMotion
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.jsengine.*
import com.github.gwx90.revenera.core.model.Comment
import com.github.gwx90.revenera.core.network.*
import java.time.Duration
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChapterCommentsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = DatabaseModule.provideDatabase(context)
    private val http = ReVeneraHttpClient(object : OkHttpClientProvider {
        override suspend fun currentClient(): OkHttpClient = error("Unexpected network call")
    }, MemoryResponseCache(), CloudflareChallengeCoordinator())
    private val dispatcher = JsMessageDispatcher(context, http, RoomCookieJar(db.cookieDao()))
    private val runtime = QuickJsRuntime(context, dispatcher)
    private val sources = ComicSourceManager(context, ComicSourceParser(context, runtime), runtime)

    @After fun close() {
        // Settle any remaining Compose frames after closing the host, including on assertion failure.
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
        runtime.close()
        dispatcher.close()
        db.close()
    }

    private suspend fun install() = sources.install("""
        class Discussion extends ComicSource {
            key = 'discussion'; name = 'Discussion'; version = '1.0.0';
            comic = {
                loadInfo() { return {}; },
                async loadChapterComments(id,eid,page,replyTo) {
                    if (eid === 'cards') return {maxPage:1, comments: replyTo
                        ? [{userName:'甲', content:'第一条'}, {userName:'乙', content:'第二条'}]
                        : [{userName:'作者', id:'p', content:'父评论', replyCount:2}]};
                    if (eid === 'slow') {
                        globalThis.started = true;
                        await new Promise(resolve => setTimeout(resolve, 2000));
                    }
                    if (replyTo) return {maxPage:1,comments:[{content:[id,eid,page,replyTo].join('|')}]};
                    if (page === 1) return {comments:[{content:'SPAM'}]};
                    if (!globalThis.retried) { globalThis.retried = true; return null; }
                    return {maxPage:2,comments:[{id:'thread7',content:[id,eid,page,replyTo].join('|')}]};
                },
                sendChapterComment(id,eid,text,replyTo) {
                    if (!globalThis.sent) { globalThis.sent = 'failed'; return false; }
                    globalThis.sent = [id,eid,text,replyTo].join('|');
                }
            };
        }
    """.trimIndent(), "discussion.js")

    private suspend fun ChapterThread.idle() = withTimeout(5000) { state.first { !it.loading && !it.sending } }

    @Test fun sharedPaginationRetryAndReplyUseChapterIdentity() = runBlocking {
        val thread = ChapterThread(install(), "bk", "ep47", listOf("spam"), this)
        assertEquals(0, thread.state.value.page)
        thread.loadNext()
        thread.loadNext()
        thread.edit("root draft")
        val first = thread.idle()
        assertTrue(first.rows.isEmpty() && first.more)
        assertEquals(1, first.page)
        thread.loadNext()
        assertNotNull(thread.idle().loadError)
        thread.loadNext()
        val root = thread.idle()
        assertFalse(root.more)
        assertEquals("bk|ep47|2|", root.rows.single().content)
        thread.replies(root.rows.single())
        assertEquals("bk|ep47|1|thread7", thread.idle().rows.single().content)
        thread.edit(" Hello ")
        thread.send()
        thread.send()
        val failed = thread.idle()
        assertNotNull(failed.sendError)
        assertEquals(" Hello ", failed.draft)
        thread.send()
        val refreshed = thread.idle()
        assertEquals("", refreshed.draft)
        assertEquals(1, refreshed.page)
        assertEquals("bk|ep47|Hello|thread7", sources.evaluateDebugJs("sent"))
        thread.back()
        assertEquals(root, thread.state.value)
        assertEquals("root draft", thread.state.value.draft)
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-port-mdpi")
    fun portraitRepliesUseSpacedTonalCards() = checkReplyCards(wide = false)

    @Test
    @Config(qualifiers = "w720dp-h480dp-land-mdpi")
    fun landscapeRepliesShareTwoColumnsBelowTheFullWidthParent() = checkReplyCards(wide = true)

    private fun checkReplyCards(wide: Boolean) = runBlocking<Unit> {
        ShadowChoreographer.setPaused(true)
        val thread = ChapterThread(install(), "book", "cards", emptyList(), this)
        thread.loadNext()
        thread.idle()
        thread.edit("原草稿")
        val main = shadowOf(Looper.getMainLooper())
        val colors = lightColorScheme()
        val shapes = Shapes()
        val haptics = RecordingHaptics()
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            lateinit var view: View
            host.get().setContent {
                view = LocalView.current
                CompositionLocalProvider(LocalReVeneraHaptics provides haptics) {
                    MaterialTheme(colorScheme = colors, shapes = shapes) { ChapterComments(thread) }
                }
            }
            fun settle() = repeat(6) {
                Snapshot.sendApplyNotifications()
                main.idleFor(Duration.ofMillis(16))
                (view as RootForTest).measureAndLayoutForTest()
            }
            fun node(text: String) = (view as RootForTest).semanticsOwner.getAllSemanticsNodes(true).single {
                it.config.getOrNull(SemanticsProperties.Text)?.any { part -> part.text == text } == true
            }
            settle()
            assertTrue(node("回复 2").config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals("p", thread.idle().parent?.id)
            settle()
            val frame = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(frame))
            fun card(text: String, color: Int): Rect {
                val body = node(text)
                val surface = checkNotNull(body.parent)
                assertEquals(text, shapes.large, surface.config.getOrNull(SemanticsProperties.Shape))
                val bounds = surface.boundsInRoot
                assertEquals(12f, body.boundsInRoot.left - bounds.left, 1f)
                assertEquals(text, color, frame.getPixel(bounds.center.x.toInt(), bounds.top.toInt() + 5))
                return bounds
            }
            val parent = card("父评论", colors.surfaceContainerHigh.toArgb())
            val first = card("第一条", colors.surfaceContainer.toArgb())
            val second = card("第二条", colors.surfaceContainer.toArgb())
            assertEquals(10f, first.top - parent.bottom, 1f)
            assertEquals(parent.left, first.left, 1f)
            assertEquals(parent.right, second.right, 1f)
            if (wide) {
                assertEquals(first.top, second.top, 1f)
                assertEquals(12f, second.left - first.right, 1f)
            } else {
                assertEquals(first.width, parent.width, 1f)
                assertEquals(10f, second.top - first.bottom, 1f)
            }
            host.get().onBackPressedDispatcher.onBackPressed()
            settle()
            assertNull(thread.state.value.parent)
            assertEquals("原草稿", thread.state.value.draft)
            assertEquals(listOf("tap"), haptics.events)
            view.draw(Canvas(frame))
            card("父评论", colors.surfaceContainer.toArgb())
        }
    }

    @Test fun pendingReplyShowsIndeterminateProgressAndRespectsReducedMotion() {
        ShadowChoreographer.setPaused(true)
        val reduce = mutableStateOf(false)
        // Hold the page request pending without depending on a wall-clock delay.
        val pending = CoroutineScope(StandardTestDispatcher())
        val thread = ChapterThread(runBlocking { install() }, "book", "chapter", emptyList(), pending)
        thread.edit("草稿")
        thread.replies(Comment("作者", "原文", id = "1"))
        try {
            Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
                lateinit var view: View
                host.get().setContent {
                    view = LocalView.current
                    CompositionLocalProvider(LocalReduceMotion provides reduce.value) { ChapterComments(thread) }
                }
                val main = shadowOf(Looper.getMainLooper())
                fun nodes() = (view as RootForTest).semanticsOwner.getAllSemanticsNodes(true)
                fun progress(): IntArray {
                    repeat(16) {
                        Snapshot.sendApplyNotifications()
                        main.idleFor(Duration.ofMillis(16))
                        (view as RootForTest).measureAndLayoutForTest()
                    }
                    val bounds = nodes().single {
                        it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) == ProgressBarRangeInfo.Indeterminate
                    }.boundsInRoot
                    val image = Bitmap.createBitmap(bounds.width.toInt(), bounds.height.toInt(), Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(image)
                    canvas.translate(-bounds.left, -bounds.top)
                    view.draw(canvas)
                    return IntArray(image.width * image.height).also {
                        image.getPixels(it, 0, image.width, 0, 0, image.width, image.height)
                    }
                }
                assertFalse(progress().contentEquals(progress()))
                reduce.value = true
                val still = progress()
                assertTrue(still.any { it != 0 })
                assertArrayEquals(still, progress())
                val editor = nodes().single { SemanticsActions.SetText in it.config }
                assertTrue(editor.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString("回复草稿")))
                assertEquals("回复草稿", thread.state.value.draft)
                host.get().onBackPressedDispatcher.onBackPressed()
                assertNull(thread.state.value.parent)
                assertEquals("草稿", thread.state.value.draft)
            }
        } finally {
            pending.cancel()
        }
    }

    @Test fun leavingChapterCancelsPendingPage() = runBlocking {
        val chapter = Job(coroutineContext.job)
        val thread = ChapterThread(install(), "bk", "slow", emptyList(), CoroutineScope(coroutineContext + chapter))
        try {
            thread.loadNext()
            withTimeout(5000) {
                while (sources.evaluateDebugJs("globalThis.started === true") != true) delay(10)
            }
        } finally {
            chapter.cancelAndJoin()
        }
        assertEquals(0, thread.state.value.page)
        assertNull(thread.state.value.loadError)
    }
}
