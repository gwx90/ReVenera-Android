package com.github.gwx90.revenera.settings

import android.app.Activity
import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.shadows.ShadowDisplayManager.ModeBuilder.modeBuilder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class DisplayRefreshControllerTest {
    @Test
    fun fastestModeNeverChangesPhysicalResolutionAndReaderReleasesVote() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val display = requireNotNull(activity.window.decorView.display)
        val current = display.mode
        fun mode(id: Int, hz: Float, width: Int = current.physicalWidth) = modeBuilder(id)
            .setWidth(width).setHeight(current.physicalHeight).setRefreshRate(hz).build()
        val modes = arrayOf(current, mode(21, 90f), mode(22, 144f, current.physicalWidth + 100), mode(23, 120f))
        assertEquals(23, DisplayRefreshController.fastestMode(current, modes))
        assertEquals(0, DisplayRefreshController.fastestMode(current, arrayOf(modes[2])))
        ShadowDisplayManager.setSupportedModes(display.displayId, *modes)
        DisplayRefreshController.apply(activity, enabled = true)
        assertEquals(23, activity.window.attributes.preferredDisplayModeId)
        DisplayRefreshController.apply(activity, enabled = false)
        assertEquals(0, activity.window.attributes.preferredDisplayModeId)
    }
}
