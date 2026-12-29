package com.github.gwx90.revenera.feature.explore

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.toArgb
import com.github.gwx90.revenera.feature.details.data.ExploreEntry
import com.github.gwx90.revenera.feature.details.data.ExploreKind
import com.github.gwx90.revenera.feature.explore.ui.ExploreTab
import com.github.gwx90.revenera.feature.explore.ui.ExploreTabContent
import com.github.gwx90.revenera.feature.explore.ui.ExploreTabState
import java.time.Duration
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExploreRefreshTest {
    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Test fun refreshShowsTheExpressiveIndicatorOnlyWhileTheTabIsBusy() {
        ShadowChoreographer.setPaused(true)
        val refreshing = mutableStateOf(false)
        val entry = ExploreEntry(0, "Today", ExploreKind.MULTI_PAGE_LIST)
        val tab = ExploreTabState(ExploreTab("demo", "Demo", entry), loaded = true)
        var container = 0
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            host.get().setContent {
                MaterialTheme {
                    container = PullToRefreshDefaults.loadingIndicatorContainerColor.toArgb()
                    ExploreTabContent(
                        tab = tab.copy(refreshing = refreshing.value),
                        onOpenComic = { _, _, _, _, _ -> }, onOpenCategory = { _, _, _, _ -> },
                        onOpenSearch = { _, _, _ -> }, onRefresh = {}, onLoadMore = {}, onRetry = {},
                    )
                }
            }
            val main = shadowOf(Looper.getMainLooper())
            main.idleFor(Duration.ofMillis(64))
            val view = host.get().window.decorView
            val pixels = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            fun visible(): Boolean {
                Snapshot.sendApplyNotifications()
                repeat(12) { main.idleFor(Duration.ofMillis(64)) }
                view.draw(Canvas(pixels))
                // Sample the stable container at top center, not the continuously morphing glyph.
                val x = view.width / 2
                return (0 until view.height / 3).any { y ->
                    (x - 24..x + 24).count { pixels.getPixel(it, y) == container } >= 12
                }
            }
            assertFalse(visible())
            refreshing.value = true
            assertTrue("missing MD3E refresh container", visible())
            refreshing.value = false
            assertFalse(visible())
        }
    }
}
