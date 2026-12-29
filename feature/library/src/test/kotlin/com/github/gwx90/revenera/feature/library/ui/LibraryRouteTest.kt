package com.github.gwx90.revenera.feature.library.ui

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.view.allViews
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraHaptics
import java.time.Duration
import org.junit.Assert.assertEquals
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
class LibraryRouteTest {
    @Test
    fun downloadsButtonRequiresCallbackAndDispatchesOneTap() {
        ShadowChoreographer.setPaused(true)
        val main = shadowOf(Looper.getMainLooper())
        val events = mutableListOf<String>()
        val haptics = object : ReVeneraHaptics {
            override fun tap() { events += "tap" }
            override fun select() = error("Unexpected selection")
            override fun longPress() = error("Unexpected long press")
        }
        var open by mutableStateOf<(() -> Unit)?>(null)
        val db = DatabaseModule.provideDatabase(ApplicationProvider.getApplicationContext())
        try {
            Robolectric.buildActivity(ComponentActivity::class.java).setup().use { controller ->
                val activity = controller.get()
                val vm = ShelfViewModel(activity.applicationContext, db)
                activity.setContent {
                    CompositionLocalProvider(LocalReVeneraHaptics provides haptics) {
                        LibraryRoute({}, { _, _ -> }, vm, onOpenDownloads = open)
                    }
                }
                fun buttons(): List<SemanticsNode> {
                    Snapshot.sendApplyNotifications()
                    main.idleFor(Duration.ofMillis(64))
                    val root = activity.window.decorView.allViews.filterIsInstance<RootForTest>().single()
                    root.measureAndLayoutForTest()
                    return root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).filter {
                        "下载队列" in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                    }
                }
                assertTrue(buttons().isEmpty())
                open = { events += "downloads" }
                val button = buttons().single()
                assertEquals(Role.Button, button.config[SemanticsProperties.Role])
                assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
                assertEquals(listOf("tap", "downloads"), events)
                open = null
                assertTrue(buttons().isEmpty())
            }
        } finally {
            main.idleFor(Duration.ofMillis(64))
            db.close()
        }
    }
}
