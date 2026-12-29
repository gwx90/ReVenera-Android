package com.github.gwx90.revenera.push

import android.Manifest
import android.app.Activity
import android.graphics.Rect
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.core.view.allViews
import com.github.gwx90.revenera.BrowseNavHostTest.NavigationApplicationShadow
import com.github.gwx90.revenera.ReVeneraApplication
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraTheme
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.nio.ByteBuffer
import java.time.Duration
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ReVeneraApplication::class, shadows = [NavigationApplicationShadow::class])
class InviteScanTest {
    private val events = mutableListOf<String>()
    private val feedback = object : ReVeneraHaptics {
        override fun tap() { events += "tap" }
        override fun select() { events += "select" }
        override fun longPress() = Unit
    }

    @After fun finishFrames() {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
    }

    private fun scan() = Robolectric.buildActivity(InviteScanActivity::class.java).also {
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.CAMERA)
        it.setup()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
    }

    @Test fun readsOnlyCroppedLumaWithPaddingAndAllFourRotations() {
        val decoder = InviteDecoder()
        val crop = Rect(19, 11, 339, 275)
        val qr = QRCodeWriter().encode("test", BarcodeFormat.QR_CODE, crop.width(), crop.height())
        for (stride in listOf(1, 2)) {
            val rowStride = 368 * stride
            val y = ByteBuffer.allocateDirect(rowStride * 300)
            y.position(7)
            assertNull(decoder.decode(y, rowStride, stride, crop, 0))
            for (row in 0 until qr.height) for (col in 0 until qr.width) {
                val index = y.position() + (crop.top + row) * rowStride + (crop.left + col) * stride
                y.put(index, (if (qr[col, row]) 0 else -1).toByte())
            }
            for (angle in listOf(0, 90, 180, 270)) {
                assertEquals("test", decoder.decode(y, rowStride, stride, crop, angle))
                assertEquals(7, y.position())
            }
        }
    }

    @Test fun onlyTheVisibleCodeDecodesForEveryRotationAndFrontCameraMirror() {
        val target = ScanFrame(IntSize(720, 480), IntRect(40, 40, 320, 320))
        val decoder = InviteDecoder()
        // Hand-placed buffers for the left and right codes, independent of the mapping under test.
        val positions = mapOf(
            0 to ((20 to 20) to (200 to 20)),
            90 to ((20 to 200) to (20 to 20)),
            180 to ((200 to 80) to (20 to 80)),
            270 to ((80 to 20) to (80 to 200)),
        )
        for ((angle, pair) in positions) {
            val crop = if (angle % 180 == 0) Rect(19, 11, 379, 251) else Rect(19, 11, 259, 371)
            val stride = crop.right + 13
            val y = ByteBuffer.wrap(ByteArray(stride * crop.bottom) { -1 })
            fun draw(label: String, position: Pair<Int, Int>) {
                val code = QRCodeWriter().encode(label, BarcodeFormat.QR_CODE, 140, 140)
                val start = (crop.top + position.second) * stride + crop.left + position.first
                for (row in 0 until code.height) for (col in 0 until code.width) {
                    if (code[col, row]) y.put(start + row * stride + col, 0)
                }
            }
            val back = requireNotNull(target.mapTo(crop, angle, mirrored = false))
            val front = requireNotNull(target.mapTo(crop, angle, mirrored = true))
            draw("right", pair.second)
            assertNull(decoder.decode(y, stride, 1, back, angle))
            draw("left", pair.first)
            assertEquals("left", decoder.decode(y, stride, 1, back, angle))
            assertEquals("right", decoder.decode(y, stride, 1, front, angle))
        }
    }

    @Test fun previewCenterCropIsClippedAndMissingGeometryNeverUsesTheWholeFrame() {
        val crop = Rect(20, 15, 420, 315)
        val frame = ScanFrame(IntSize(600, 600), IntRect(60, 80, 260, 280))
        assertEquals(Rect(100, 55, 200, 155), frame.mapTo(crop, 0, false))
        assertEquals(Rect(70, 15, 120, 65), frame.copy(bounds = IntRect(0, -20, 100, 100)).mapTo(crop, 0, false))
        assertNull(frame.copy(viewport = IntSize.Zero).mapTo(crop, 0, false))
        assertNull(frame.copy(bounds = IntRect.Zero).mapTo(crop, 0, false))
        assertNull(frame.mapTo(Rect(), 0, false))
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-mdpi")
    fun torchIsAnIndependentIconAndReflectsOnlyCameraState() {
        ShadowChoreographer.setPaused(true)
        val torch = mutableStateOf(false)
        val granted = mutableStateOf(true)
        var target: ScanFrame? = null
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get()
            activity.setContent {
                ReVeneraTheme {
                    CompositionLocalProvider(LocalReVeneraHaptics provides feedback) {
                        InviteScanScreen(null, granted.value, false, torch.value,
                            onTorch = { events += "torch" }, onRequest = { events += "allow" }, onClose = { events += "close" },
                            onFrame = { target = it })
                    }
                }
            }
            finishFrames()
            val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
            fun nodes() = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
            fun icon(label: String) = nodes().single {
                label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            }
            assertFalse(nodes().any { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "手电筒" } })
            val light = icon("手电筒")
            val close = icon("关闭扫码")
            assertEquals(48f, close.boundsInRoot.width, 1f)
            assertEquals(56f, light.boundsInRoot.width, 1f)
            assertEquals(56f, light.boundsInRoot.height, 1f)
            val frame = requireNotNull(target).bounds
            assertTrue(frame.top >= close.boundsInRoot.bottom)
            assertEquals(frame.center.x.toFloat(), light.boundsInRoot.center.x, 1f)
            assertEquals(frame.bottom + 12f, light.boundsInRoot.top, 1f)
            assertTrue(light.config[SemanticsActions.OnClick].action!!.invoke())
            assertEquals(ToggleableState.Off, icon("手电筒").config[SemanticsProperties.ToggleableState])
            torch.value = true
            finishFrames()
            assertEquals(ToggleableState.On, icon("手电筒").config[SemanticsProperties.ToggleableState])
            assertTrue(icon("关闭扫码").config[SemanticsActions.OnClick].action!!.invoke())
            granted.value = false
            finishFrames()
            for (label in listOf("允许相机", "返回手动粘贴")) {
                val button = nodes().single { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } }
                assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
            }
            assertEquals(listOf("select", "torch", "tap", "close", "tap", "allow", "tap", "close"), events)
        }
    }

    @Test fun deniedPermissionKeepsManualEntryWithoutTorch() {
        scan().use { host ->
            val activity = host.get()
            val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
            val nodes = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
            fun button(label: String) = nodes.singleOrNull { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true
            }
            assertNotNull(button("允许相机"))
            assertFalse(nodes.any { "手电筒" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() })
            assertTrue(requireNotNull(button("返回手动粘贴")).config[SemanticsActions.OnClick].action!!.invoke())
            assertTrue(activity.isFinishing)
            assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).resultCode)
        }
    }

    @Test fun onlyFirstForegroundMatchIsReturnedAndBackgroundDiscardsLateFrames() {
        scan().use { host ->
            val activity = host.get()
            activity.complete("first", feedback)
            activity.complete("late", feedback)
            val result = shadowOf(activity)
            assertEquals("first", InviteScanner.parseResult(result.resultCode, result.resultIntent))
        }
        scan().use { host ->
            val activity = host.get()
            host.pause()
            activity.complete("late", feedback)
            assertFalse(activity.isFinishing)
            host.stop()
            assertTrue(activity.isFinishing)
            assertEquals(InviteScanActivity.BACKGROUNDED, shadowOf(activity).resultCode)
            assertNull(shadowOf(activity).resultIntent)
        }
        assertEquals(listOf("select"), events)
    }
}
