package com.github.gwx90.revenera.feature.explore

import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.view.allViews
import androidx.lifecycle.lifecycleScope
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraHaptics
import com.github.gwx90.revenera.feature.details.data.ExploreEntry
import com.github.gwx90.revenera.feature.details.data.ExploreKind
import com.github.gwx90.revenera.feature.explore.ui.ExploreTab
import com.github.gwx90.revenera.feature.explore.ui.ExploreTabDialog
import java.time.Duration
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w420dp-h800dp-mdpi")
class ExploreTabDialogTest {
    private lateinit var activityRoot: RootForTest
    private val open = mutableStateOf(false)
    private var saved: List<Int>? = null
    private val feedback = mutableListOf<String>()

    @After fun drainWindowCallbacks() = idle()

    private fun idle(ms: Long = 80) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    }

    private fun withDialog(count: Int, check: RootForTest.() -> Unit) {
        ShadowChoreographer.setPaused(true)
        val tabs = List(count) { ExploreTab("demo", "Demo", ExploreEntry(it, "页$it", ExploreKind.MULTI_PAGE_LIST)) }
        val haptics = object : ReVeneraHaptics {
            override fun tap() { feedback += "tap" }
            override fun select() { feedback += "swap" }
            override fun longPress() { feedback += "hold" }
        }
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get()
            val recomposer = Recomposer(activity.lifecycleScope.coroutineContext)
            activity.lifecycleScope.launch(AndroidUiDispatcher.Main) { recomposer.runRecomposeAndApplyChanges() }
            activity.setContent(recomposer) {
                CompositionLocalProvider(LocalReVeneraHaptics provides haptics) {
                    if (open.value) ExploreTabDialog(
                        currentTabs = tabs, available = tabs, source = { null },
                        onDismiss = { open.value = false },
                        onConfirm = { result -> saved = result.map { it.entry.index } },
                    )
                }
            }
            idle()
            activityRoot = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
            openDialog().check()
        }
    }

    private fun openDialog(): RootForTest {
        open.value = true
        repeat(100) {
            idle(32)
            val root = WindowInspector.getGlobalWindowViews().asSequence()
                .flatMap { it.allViews }.filterIsInstance<RootForTest>().singleOrNull { it !== activityRoot }
            if (root != null && (root as View).height > 0) {
                idle(400)
                root.measureAndLayoutForTest()
                return root
            }
        }
        error("Tab manager did not open")
    }

    private fun RootForTest.node(label: String) = semanticsOwner.getAllSemanticsNodes(true).single {
        it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == label } ||
            label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
    }

    private fun RootForTest.click(label: String) {
        assertTrue(label, node(label).config[SemanticsActions.OnClick].action!!.invoke())
        idle()
    }

    private fun RootForTest.press(start: Offset, endY: Float? = null, holdFrames: Int = 22) {
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, y: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, start.x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try {
                assertTrue((this as View).dispatchTouchEvent(event))
            } finally {
                event.recycle()
            }
        }
        send(MotionEvent.ACTION_DOWN, start.y)
        if (endY != null) {
            idle(640)
            if (start.y != endY) repeat(8) {
                send(MotionEvent.ACTION_MOVE, start.y + (endY - start.y) * ((it + 1) / 8f))
                idle(32)
                measureAndLayoutForTest()
            }
            repeat(holdFrames) {
                idle(16)
                measureAndLayoutForTest()
            }
        }
        send(MotionEvent.ACTION_UP, endY ?: start.y)
        idle(320)
        measureAndLayoutForTest()
    }

    @Test fun movingFirstTabKeepsAnchorAndSelectionAndSwapsOnlyOnce() = withDialog(16) {
        val first = node("页0").boundsInRoot.center
        press(first, node("页1").boundsInRoot.center.y)
        assertEquals(listOf("hold", "swap"), feedback)
        assertEquals(first.y, node("页1").boundsInRoot.center.y, 1f)
        val second = node("页0").boundsInRoot.center
        press(second, second.y)
        assertEquals(listOf("hold", "swap", "hold"), feedback)
        click("保存")
        assertEquals(listOf(1, 0) + (2..15), saved)
    }

    @Test fun ordinaryTapAndArrowKeepTheSameSelectionAndViewport() = withDialog(16) {
        val first = node("页0").boundsInRoot.center
        press(first)
        click("下移页0")
        repeat(32) { idle(16); measureAndLayoutForTest() }
        assertEquals(first.y, node("页1").boundsInRoot.center.y, 1f)
        click("保存")
        assertEquals((1..15).toList(), saved)
    }

    @Test fun edgeScrollStopsAtBothEndsAndDoesNotToggleTabs() = withDialog(12) {
        val list = semanticsOwner.getAllSemanticsNodes(true).single { SemanticsProperties.VerticalScrollAxisRange in it.config }
        val range = list.config[SemanticsProperties.VerticalScrollAxisRange]
        val bounds = list.boundsInRoot
        press(node("页0").boundsInRoot.center, bounds.bottom - 2f, holdFrames = 150)
        assertTrue(range.value() > 0f)
        assertEquals("bottom after $feedback", range.maxValue(), range.value(), 1f)
        assertEquals(11, feedback.count { it == "swap" })
        press(node("页0").boundsInRoot.center, bounds.top + 2f, holdFrames = 150)
        assertEquals(0f, range.value(), 1f)
        assertEquals(22, feedback.count { it == "swap" })
        click("保存")
        assertEquals((0..11).toList(), saved)
    }

    @Test fun cancelDiscardsDragAndCheckboxChangesAndArrowsStillWork() = withDialog(3) {
        press(node("页0").boundsInRoot.center, node("页1").boundsInRoot.center.y)
        assertTrue(node("页0").boundsInRoot.top > node("页1").boundsInRoot.top)
        click("页2")
        click("取消")
        assertNull(saved)
        assertTrue(!open.value)
        with(openDialog()) {
            assertTrue(SemanticsProperties.Disabled in node("上移页0").config)
            assertTrue(SemanticsProperties.Disabled in node("下移页2").config)
            click("下移页0")
            click("上移页2")
            click("保存")
            assertEquals(listOf(1, 2, 0), saved)
            (0..2).forEach { click("页$it") }
            click("保存")
            assertEquals(emptyList<Int>(), saved)
        }
    }
}
