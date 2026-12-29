package com.github.gwx90.revenera

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.snapshots.Snapshot
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.github.gwx90.revenera.core.datastore.AppSettings
import com.github.gwx90.revenera.feature.reader.LocalReaderScrolling
import com.github.gwx90.revenera.feature.settings.AuthResult
import com.github.gwx90.revenera.privacy.PrivacyController
import com.github.gwx90.revenera.privacy.PrivacyState
import java.time.Duration
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDisplayManager
import org.robolectric.shadows.ShadowDisplayManager.ModeBuilder.modeBuilder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ReaderRefreshTest {
    @After fun finishPostedComposeFrames() {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
    }

    @Test
    fun readerVotesBelongToTheResumedEntryAndClearOnLockOrDisposal() {
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { host ->
            val activity = host.get()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
            val display = requireNotNull(activity.window.decorView.display)
            val mode = display.mode
            val fast = modeBuilder(23).setWidth(mode.physicalWidth).setHeight(mode.physicalHeight)
                .setRefreshRate(120f).build()
            ShadowDisplayManager.setSupportedModes(display.displayId, mode, fast)
            var answer = AuthResult.SUCCESS
            val privacy = PrivacyController(activity, flowOf(AppSettings(authorizationRequired = true))) { answer }
            lateinit var nav: NavHostController
            lateinit var report: (Boolean) -> Unit
            activity.setContent {
                nav = rememberNavController()
                activity.PrivacyGate(privacy, nav, mutableListOf()) {
                    NavHost(nav, startDestination = ReaderRootRoute("book", "one")) {
                        composable<ReaderRootRoute> { report = LocalReaderScrolling.current }
                    }
                }
            }
            fun expect(id: Int) {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
                assertEquals(id, activity.window.attributes.preferredDisplayModeId)
            }
            expect(0)
            val first = report
            first(true)
            expect(23)
            first(false)
            expect(0)
            first(true)
            expect(23)
            nav.navigate(ReaderRootRoute("book", "two"))
            expect(0)
            report(true)
            first(false)
            expect(23)
            answer = AuthResult.CANCELLED
            host.pause()
            expect(0)
            host.resume()
            expect(0)
            assertEquals(PrivacyState.LOCKED, privacy.state.value)
            answer = AuthResult.SUCCESS
            privacy.retry()
            expect(0)
            report(true)
            expect(23)
            activity.setContent {}
            expect(0)
        }
    }
}
