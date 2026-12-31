package com.github.gwx90.revenera.feature.settings

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.datastore.*
import com.github.gwx90.revenera.core.model.ReaderMode
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

internal fun assertCustomizeHomeAction(nodes: List<SemanticsNode>, calls: () -> Int) {
    fun row(title: String) = nodes.single { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == title } == true
    }
    val action = row("自定义首页")
    assertTrue(action.config[SemanticsProperties.Text].any { it.text == "调整首页模块顺序与显示" })
    assertTrue(action.boundsInRoot.bottom <= row("应用图标").boundsInRoot.top)
    val before = calls()
    assertTrue(action.config[SemanticsActions.OnClick].action!!.invoke())
    assertEquals(before + 1, calls())
}

// Both the visible card and the badge are measured in the same mdpi window.
internal fun assertSectionAlignment(nodes: List<SemanticsNode>): Float {
    val badge = nodes.single { it.config.getOrNull(SemanticsProperties.TestTag) == "settings.network.badge" }
    val list = nodes.single { SemanticsProperties.VerticalScrollAxisRange in it.config }
    val card = nodes.first {
        SemanticsProperties.Selected in it.config && !it.boundsInRoot.isEmpty
    }
    assertEquals(40f, badge.boundsInRoot.width, 1f)
    assertEquals(list.boundsInRoot.right - 12f, card.boundsInRoot.right, 1f)
    assertEquals(card.boundsInRoot.right, badge.boundsInRoot.right, 1f)
    return list.boundsInRoot.top
}

class SettingsTest {
    @Test fun nonPresetLanguageUsesAReadableChineseName() {
        assertEquals("跟随系统", languageLabel("system"))
        assertEquals("繁體中文", languageLabel("zh-TW"))
        assertTrue(languageLabel("zh-Hans-CN").contains("中文"))
        assertTrue(languageLabel("ja-JP").contains("日语"))
    }

    @Test fun everySettingHasExactlyOneHomeAndTheEditorKeepsWireTypes() {
        val fields = Section.entries.flatMap { it.fields.keys }
        assertEquals(9, Section.entries.size)
        assertTrue(Section.fromId("modules")!!.fields.isEmpty())
        assertEquals(70, fields.size)
        assertEquals(AppSettingsKeys.ALL.toSet(), fields.toSet())
        assertTrue(setOf("homeLayout", "disabledComicSources").intersect(syncChoices.keys).isEmpty())
        val defaults = AppSettings()
        assertEquals(fields.toSet(), defaults.values().keys)
        assertEquals(defaults, defaults.patch(defaults.values()))
        for ((key, choices) in options) for (choice in choices.keys) {
            val value = JsonPrimitive(choice)
            assertEquals(key, value, defaults.patch(mapOf(key to value)).values()[key])
        }
        assertEquals(ReaderMode.entries.map { it.key }.toSet(), options.getValue("readerMode").keys)
        assertTrue(syncChoices.keys.intersect(AppSettingsStore.NON_SYNCABLE_KEYS).isEmpty())
    }

    @Test fun sectionKeysAndGroupsAreStableAcrossLocalizationAndLayout() {
        val ids = listOf("discover", "reader", "appearance", "modules", "favorites", "app", "network", "about", "debug")
        assertEquals(ids, sectionGroups.flatten().map { it.id })
        assertEquals(listOf(5, 2, 2), sectionGroups.map { it.size })
        assertEquals(ids.map { "settings.$it" }, Section.entries.map { it.sharedKey })
        assertEquals(null, Section.fromId("unknown"))
        for (section in Section.entries) assertEquals(section, Section.fromId(section.id))
    }

    @Test fun inputLimitsAndNonEnglishWordLists() {
        for ((key, range) in limits) {
            assertEquals(JsonPrimitive(range.last), parseField(key, range.last.toString()))
            assertThrows(IllegalArgumentException::class.java) { parseField(key, (range.last + 1).toString()) }
        }
        assertEquals(listOf("甲", "乙"), " 甲  \n乙\n甲\n".linesList())
        assertEquals("127.0.0.1", parseField("dnsOverrides", "nas.local=127.0.0.1").jsonObject["nas.local"]!!.jsonPrimitive.content)
        assertThrows(IllegalArgumentException::class.java) { parseField("readerScrollSpeed", "NaN") }
    }

    @Test fun discoveryDefaultsClearedOrderedAndV1AliasesDiffer() {
        val key = "explore_pages"
        assertEquals("[]", selectedIds(key, emptyList(), true).toString())
        assertEquals("""["#none"]""", selectedIds(key, emptyList(), false).toString())
        val titles = mapOf("a#2" to "新作", "b#1" to "排行", "c#0" to "排行")
        assertEquals(listOf("b#1", "a#2"), normalizeExplore(listOf("b#1", "新作", "新作"), titles))
        assertEquals(listOf("排行", "#none"), normalizeExplore(listOf("排行", "#none"), titles))
        assertEquals(JsonNull, selectedIds("searchSources", emptyList(), true))
        assertEquals(JsonArray(emptyList()), selectedIds("searchSources", emptyList(), false))
    }

    @Test fun readerUsesTheSelectedComicAndKeepsADeviceFallback() {
        val key = "preloadImageCount"
        val state = AppSettings(deviceId = "device", comicSpecificSettings = mapOf(
            "7@a" to mapOf("enabled" to JsonPrimitive(true), key to JsonPrimitive(12))),
            deviceSpecificSettings = mapOf("device" to mapOf("enabled" to JsonPrimitive(true), key to JsonPrimitive(8))))
        assertTrue(ReaderLayer().enabled(state))
        assertTrue(ReaderLayer("7", "a").enabled(state))
        assertFalse(ReaderLayer("7", "b").enabled(state))
        val reader = ReaderConfigResolver()
        assertEquals(12, reader.resolveInt(state, "7", "a", key, 4))
        assertEquals(8, reader.resolveInt(state, "7", "b", key, 4))
        assertEquals(4, reader.resolveInt(state.copy(deviceId = "new"), "7", "b", key, 4))
    }

    @Test fun fossAlwaysSkipsUpdateChecks() {
        val platform = object : SettingsPlatform {
            override val versionName = "1"
            override val versionCode = 1L
            override val edition = "foss"
            override suspend fun redactedLogs(maxBytes: Int) = ""
        }
        assertTrue(platform.skipUpdateCheck)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LanguageTest {
    @Test fun languageFollowsTheSystemApplicationLocales() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        app.applyLanguage("zh-TW")
        assertEquals("zh-TW", app.actualLanguage())
        app.applyLanguage("system")
        assertEquals("system", app.actualLanguage())
    }
}
