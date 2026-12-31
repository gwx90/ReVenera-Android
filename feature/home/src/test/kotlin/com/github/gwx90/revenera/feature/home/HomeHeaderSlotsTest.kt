package com.github.gwx90.revenera.feature.home

import android.os.Looper
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.core.view.allViews
import com.github.gwx90.revenera.core.designsystem.HomeBrandHeader
import com.github.gwx90.revenera.core.designsystem.HomeSourceItem
import com.github.gwx90.revenera.core.designsystem.HomeSourceMenu
import com.github.gwx90.revenera.core.designsystem.HomeSourceSelectorView
import com.github.gwx90.revenera.core.designsystem.LocalHomeBrand
import com.github.gwx90.revenera.core.designsystem.LocalHomeSourceSelector
import java.time.Duration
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
@Config(sdk = [35], qualifiers = "w360dp-h800dp-mdpi")
class HomeHeaderSlotsTest {
    private fun frames(count: Int = 6) = repeat(count) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
    }

    @After fun settle() = frames()

    private fun RootForTest.node(label: String) = semanticsOwner.getAllSemanticsNodes(true).single {
        label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() ||
            it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == label }
    }

    private fun RootForTest.tap(label: String) {
        measureAndLayoutForTest()
        val target = node(label)
        assertFalse(label, target.boundsInRoot.isEmpty)
        assertTrue(label, target.config[SemanticsActions.OnClick].action!!.invoke())
        frames()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun alternateBrandAndSelectorLeaveSettingsNavigationAndSourceWritesInTheHost() {
        ShadowChoreographer.setPaused(true)
        Robolectric.buildActivity(ComponentActivity::class.java).setup().use { activity ->
            val events = mutableListOf<String>()
            val source = mutableStateOf(HomeSourceItem("test", "本地源", false))
            val expanded = mutableStateOf(false)
            val replaceSelector = mutableStateOf(false)
            val alternate = HomeSourceSelectorView(
                title = { sources, updates, open, _ ->
                    Text("选择 ${sources.size} / $updates / $open")
                },
                item = { Text("切换 ${it.name}") },
            )
            activity.get().setContent {
                CompositionLocalProvider(
                    LocalHomeBrand provides { Text("自选品牌栏", Modifier.fillMaxSize()) },
                    LocalHomeSourceSelector provides if (replaceSelector.value) alternate else LocalHomeSourceSelector.current,
                ) {
                    HomeBrandHeader(false, { events += "theme" }, {}, { events += "settings" }, { events += "search" }) {
                        HomeSourceMenu(
                            listOf(source.value), expanded.value, { expanded.value = it },
                            { key, enabled ->
                                events += "$key=$enabled"
                                source.value = source.value.copy(enabled = enabled)
                            },
                            { events += "manage" }, updates = 2,
                        )
                    }
                }
            }
            frames()
            val root = activity.get().window.decorView.allViews.filterIsInstance<RootForTest>().single()
            root.node("自选品牌栏")
            root.node("漫画源")
            root.tap("设置")
            root.tap("搜索")
            root.tap("切换至夜间")
            replaceSelector.value = true
            frames()
            root.tap("选择 1 / 2 / false")
            frames(25)
            fun popup() = WindowInspector.getGlobalWindowViews().asSequence().flatMap { it.allViews }
                .filterIsInstance<RootForTest>().singleOrNull { it !== root }
            val panel = requireNotNull(popup())
            panel.node("选择 1 / 2 / true")
            panel.tap("切换 本地源")
            assertEquals(ToggleableState.On, panel.node("切换 本地源").config[SemanticsProperties.ToggleableState])
            panel.tap("管理漫画源")
            assertFalse(expanded.value)
            assertFalse("manage" in events)
            frames(20)
            assertNull(popup())
            assertEquals(listOf("settings", "search", "theme", "test=true", "manage"), events)
        }
    }
}
