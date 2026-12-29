package com.github.gwx90.revenera.feature.sources

import com.github.gwx90.revenera.core.jsengine.SourceCatalogEntry
import com.github.gwx90.revenera.feature.sources.data.BuiltInCatalog
import com.github.gwx90.revenera.feature.sources.data.filterBy
import com.github.gwx90.revenera.feature.sources.data.officialScriptMirror
import com.github.gwx90.revenera.feature.sources.data.scriptFileName
import com.github.gwx90.revenera.feature.sources.domain.InputSetting
import com.github.gwx90.revenera.feature.sources.domain.LoginOutcome
import com.github.gwx90.revenera.feature.sources.domain.SelectOption
import com.github.gwx90.revenera.feature.sources.domain.SelectSetting
import com.github.gwx90.revenera.feature.sources.domain.WebViewCapture
import com.github.gwx90.revenera.feature.sources.domain.formatDebugResult
import com.github.gwx90.revenera.feature.sources.domain.isSameOrigin
import com.github.gwx90.revenera.feature.sources.domain.loginOutcomeOf
import com.github.gwx90.revenera.feature.sources.domain.parseWebViewCapture
import com.github.gwx90.revenera.feature.sources.ui.inlineSelection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogLogicTest {
    private val officialScript =
        "https://cdn.jsdelivr.net/gh/venera-app/venera-configs@main/ehentai.js"

    @Test
    fun mirrorOnlyRewritesTheOfficialRepository() {
        assertEquals(
            "https://raw.githubusercontent.com/venera-app/venera-configs/main/ehentai.js",
            officialScriptMirror(officialScript),
        )
        assertNull(officialScriptMirror("https://example.org/ehentai.js"))
        assertNull(officialScriptMirror("https://raw.githubusercontent.com/other/repo/main/a.js"))
        assertNull(
            officialScriptMirror(
                "https://cdn.jsdelivr.net/gh/venera-app/venera-configs@main/nested/ehentai.js",
            ),
        )
        assertNull(
            officialScriptMirror(
                "https://cdn.jsdelivr.net/gh/venera-app/venera-configs@main/ehentai.json",
            ),
        )
    }

    @Test
    fun scriptFileNameRejectsForeignPaths() {
        assertEquals("ehentai.js", scriptFileName(officialScript))
        assertThrows(IllegalArgumentException::class.java) { scriptFileName("https://example.org/") }
        val failure = assertThrows(IllegalArgumentException::class.java) { scriptFileName("https://example.org/a.txt") }
        assertEquals("源脚本文件名无效，请使用 .js 文件", failure.message)
        assertThrows(IllegalArgumentException::class.java) { scriptFileName("not a url") }
    }

    @Test
    fun builtInCatalogAddressesAreExact() {
        assertEquals(BuiltInCatalog.ORIGINAL, BuiltInCatalog.forAddress(BuiltInCatalog.ORIGINAL.address))
        assertEquals(BuiltInCatalog.COMMUNITY, BuiltInCatalog.forAddress(" " + BuiltInCatalog.COMMUNITY.address + " "))
        assertNull(BuiltInCatalog.forAddress("https://example.org/index.json"))
    }

    @Test
    fun catalogFilterMatchesNameKeyAndUrl() {
        val entries = listOf(
            entry("Demo One", "demo1"),
            entry("Other", "copymanga"),
            entry("Third", "third", "https://cdn.example.org/special.js"),
        )
        assertEquals(3, entries.filterBy("").size)
        assertEquals(listOf("demo1"), entries.filterBy("demo").map { it.key })
        assertEquals(listOf("copymanga"), entries.filterBy("COPY").map { it.key })
        assertEquals(listOf("third"), entries.filterBy("special").map { it.key })
        assertTrue(entries.filterBy("nothing").isEmpty())
        val names = mapOf("copymanga" to "拷贝漫画")
        assertEquals(entries[1], entries.filterBy("拷贝", names).single())
        assertEquals(entries[1], entries.filterBy("Other", names).single())
    }

    @Test
    fun webViewCaptureAcceptsBothEncodings() {
        val plain = """{"href":"https://example.org/home","storage":{"token":"abc"}}"""
        val quoted = "\"{\\\"href\\\":\\\"https://example.org/home\\\",\\\"storage\\\":{\\\"token\\\":\\\"abc\\\"}}\""
        for (payload in listOf(plain, quoted)) {
            val capture = parseWebViewCapture(payload)
            assertEquals("https://example.org/home", capture.href)
            assertEquals(mapOf("token" to "abc"), capture.storage)
        }
        assertEquals(WebViewCapture(null, emptyMap()), parseWebViewCapture(null))
        assertEquals(WebViewCapture(null, emptyMap()), parseWebViewCapture(""))
        assertEquals(WebViewCapture(null, emptyMap()), parseWebViewCapture("null"))
        assertEquals(WebViewCapture(null, emptyMap()), parseWebViewCapture("\"not json\""))
        assertEquals(WebViewCapture(null, emptyMap()), parseWebViewCapture("{}"))
    }

    @Test
    fun webViewOriginMustMatchSchemeHostAndPort() {
        assertTrue(isSameOrigin("https://example.org/home", "https://example.org/other?x=1"))
        assertTrue(isSameOrigin("https://example.org:443/home", "https://example.org/home"))
        assertTrue(isSameOrigin("http://example.org/home", "http://example.org:80/a"))
        assertTrue(isSameOrigin("https://Example.ORG/a", "https://example.org/b"))
        assertFalse(isSameOrigin("https://example.org/home", "https://example.org:8443/home"))
        assertFalse(isSameOrigin("https://example.org/home", "http://example.org/home"))
        assertFalse(isSameOrigin("https://example.org/home", "https://evil.example.org/home"))
        assertFalse(isSameOrigin("https://example.org/home", null))
        assertFalse(isSameOrigin("https://example.org/home", "about:blank"))
    }

    @Test
    fun inlineSelectionUsesScriptValuesAndFallsBackToTheFullPicker() {
        val light = SelectOption("light", "浅色")
        val dark = SelectOption("dark", "深色")
        val spec = SelectSetting("theme", "主题", listOf(light, dark), "light")
        assertEquals(light, spec.inlineSelection(null))
        assertEquals(dark, spec.copy(options = listOf(dark, light)).inlineSelection("dark"))
        assertNull(spec.inlineSelection("removed"))
        assertNull(spec.copy(defaultValue = null).inlineSelection(null))
        assertNull(spec.copy(options = listOf(light, light)).inlineSelection("light"))
        assertNull(spec.copy(options = listOf(light, dark.copy(text = "跟随设备的深色模式设置"))).inlineSelection("light"))
        assertNull(spec.copy(options = (1..4).map { SelectOption("$it", "$it") }).inlineSelection("1"))
    }

    @Test
    fun brokenValidatorPatternFailsClosed() {
        assertEquals("校验规则无效", InputSetting("k", "K", "", "[unclosed").validationError("x"))
        assertNull(InputSetting("k", "K", "", "^[0-9]+$").validationError("42"))
        assertEquals("输入格式不正确", InputSetting("k", "K", "", "^[0-9]+$").validationError("4x"))
    }

    @Test
    fun loginResultShapes() {
        assertEquals(LoginOutcome(false, "登录失败"), loginOutcomeOf(false))
        assertEquals(LoginOutcome(true, null), loginOutcomeOf(true))
        assertEquals(LoginOutcome(true, null), loginOutcomeOf(null))
    }

    @Test
    fun debugFormattingCoversNestedValues() {
        assertEquals("null", formatDebugResult(null))
        assertEquals("42", formatDebugResult(42L))
        assertEquals("text", formatDebugResult("text"))
        assertEquals("ArrayBuffer(2 字节)", formatDebugResult(byteArrayOf(1, 2)))
        assertTrue(formatDebugResult((1..202).toList()).endsWith("… 另有 2 项\n]"))
        assertTrue(formatDebugResult((1..201).associateWith { it }).endsWith("… 另有 1 项\n}"))
        val nested = formatDebugResult(mapOf("list" to listOf(1L, 2L), "flag" to true))
        assertTrue(nested, nested.contains("list: [") && nested.contains("flag: true"))
        assertEquals("[]", formatDebugResult(emptyList<Any>()))
        assertEquals("{}", formatDebugResult(emptyMap<String, Any?>()))
    }

    private fun entry(name: String, key: String, url: String = "") =
        SourceCatalogEntry(name, key, "1.0.0", key + ".js", url)
}
