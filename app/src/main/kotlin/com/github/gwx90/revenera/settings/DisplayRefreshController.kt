package com.github.gwx90.revenera.settings

import android.app.Activity
import android.view.Display

object DisplayRefreshController {
    /** Pass false when idle or reading so the reader's per-view LTPO votes remain authoritative. */
    fun apply(activity: Activity, enabled: Boolean) {
        val window = activity.window
        val display = window.decorView.display
        val id = if (enabled && display != null) fastestMode(display.mode, display.supportedModes) else 0
        val attributes = window.attributes
        if (attributes.preferredDisplayModeId != id) {
            attributes.preferredDisplayModeId = id
            window.attributes = attributes
        }
    }

    internal fun fastestMode(current: Display.Mode, modes: Array<Display.Mode>): Int =
        modes.filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
            .maxByOrNull { it.refreshRate }?.modeId ?: 0
}
