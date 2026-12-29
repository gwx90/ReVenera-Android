package com.github.gwx90.revenera.core.common

import com.github.gwx90.revenera.core.common.text.EhTagTranslator
import com.github.gwx90.revenera.core.common.text.TagVariant
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

/** Parses the real shipped `tags.json` / `tags_tw.json` assets. */
class EhTagTranslatorTest {

    companion object {
        private lateinit var cn: EhTagTranslator
        private lateinit var tw: EhTagTranslator

        @JvmStatic
        @BeforeClass
        fun load() {
            val cnFile = File("src/main/assets/tags.json")
            val twFile = File("src/main/assets/tags_tw.json")
            assertTrue(cnFile.exists())
            assertTrue(twFile.exists())
            cn = EhTagTranslator.fromJson(cnFile.readText(), TagVariant.SIMPLIFIED)
            tw = EhTagTranslator.fromJson(twFile.readText(), TagVariant.TRADITIONAL)
        }
    }

    @Test
    fun allNamespacesAreParsed() {
        // 10 translation namespaces + artist + rows (category headers).
        assertEquals(
            setOf(
                "male", "female", "mixed", "other", "parody", "character",
                "group", "cosplayer", "reclass", "language", "artist",
            ),
            cn.namespaces,
        )
        assertEquals(10, cn.translationNamespaces.size)
        assertTrue(cn.namespaceTable("female").size > 500)
        assertEquals("女性", cn.categoryLabels["female"])
        assertEquals(13136, cn.namespaceTable("artist").size)
    }

    @Test
    fun namespaceTranslation() {
        assertEquals("长筒袜", cn.translateTag("female:stockings"))
        assertEquals("连身袜", cn.translateTag("female:bodystocking"))
        assertEquals("汉语", cn.translateTag("language:chinese"))
        assertEquals("日语", cn.translateTag("language:japanese"))
        assertEquals("同人志", cn.translateTag("reclass:doujinshi"))
        assertEquals("爱丽丝", cn.translateTag("character:alice"))
    }

    @Test
    fun bareTagFallsBackToCrossNamespaceLookup() {
        assertEquals("长筒袜", cn.translateTag("stockings"))
        assertEquals("汉语", cn.translateTag("chinese"))
        assertEquals("untouched-tag", cn.translateTag("untouched-tag"))
    }

    @Test
    fun pipeAlternativesUseFirstKnownSide() {
        assertEquals("长筒袜", cn.translateTag("stockings|pantyhose"))
        assertEquals("长筒袜", cn.translateTag("unknown|stockings"))
        assertEquals("a|b", cn.translateTag("a|b"))
    }

    @Test
    fun unknownNamespaceIsReturnedVerbatim() {
        assertEquals("foo:bar", cn.translateTag("foo:bar"))
        // Reference behaviour for extra colons: only the second segment is translated.
        assertEquals("a", cn.translateTag("female:a:b"))
        assertEquals("长筒袜", cn.translateTag("female:stockings:extra"))
    }

    @Test
    fun pluralStemFallsBackToSingularAndKeepsLiteralHits() {
        // "stockings" exists literally.
        assertEquals("长筒袜", cn.translationTagWithNamespace("stockings", "female"))
        // "lolicons" only exists as "lolicon" (stem fallback resolves it).
        assertEquals("萝莉", cn.translationTagWithNamespace("lolicons", "female"))
        assertEquals("dosomething", cn.translationTagWithNamespace("dosomething", "female"))
    }

    @Test
    fun categoryLabelsAndTraditionalVariant() {
        assertEquals("語言", tw.categoryLabels["language"])
        assertEquals("语言", cn.categoryLabels["language"])
        assertEquals("長筒襪", tw.translateTag("female:stockings"))
        assertEquals("漢語", tw.translateTag("language:chinese"))
    }

    @Test
    fun headingsUseTheReferenceLabelsInBothVariants() {
        for ((key, simplified, traditional) in listOf(
            Triple("Languages", "语言", "語言"), Triple("Artists", "画师", "畫師"),
            Triple("Characters", "角色", "角色"), Triple("Groups", "团队", "團隊"),
            Triple("Tags", "标签", "標籤"), Triple("Parodies", "原作", "原作"),
            Triple("Categories", "分类", "分類"), Triple("Author", "作者", "作者"),
            Triple("Authors", "作者", "作者"), Triple("Status", "状态", "狀態"),
            Triple("Time", "时间", "時間"),
        )) {
            assertEquals(key, simplified, cn.translateCategory(key))
            assertEquals(key, traditional, tw.translateCategory(key.uppercase()))
        }
        assertEquals("Custom-Tag", cn.translateCategory("Custom-Tag"))
    }

    @Test
    fun namespaceLookupNormalizesCaseWithoutChangingSuggestionKeys() {
        val tags = EhTagTranslator.fromJson(
            """{"Rows":{"Custom":"自定义"},"Artist":{"demo":"画师甲"},"group":{"demo":"团队甲"}}""",
        )
        assertEquals("自定义", tags.translateCategory("CUSTOM"))
        assertEquals("画师甲", tags.namespaceTable("aRtIsT")["demo"])
        assertEquals("画师甲", tags.translateTag("ARTIST:Demo"))
        assertEquals("团队甲", tags.translationTagWithNamespace("demo", "Groups"))
        assertEquals("Artist:demo", tags.suggest("画", "Artists").single().raw)
        assertEquals("group:demo", tags.search("甲", "GROUP").single().raw)
        assertEquals("Unknown:Demo", tags.translateTag("Unknown:Demo"))
    }

    @Test
    fun prefixSuggestionsAreCappedAt100() {
        val suggestions = cn.suggest("a", limit = 100)
        assertTrue(suggestions.isNotEmpty())
        assertTrue(suggestions.size <= 100)
        assertTrue(suggestions.all { it.key.startsWith("a") || it.translation.startsWith("a") })
        assertEquals(0, cn.suggest("", limit = 100).size)
    }

    @Test
    fun bilingualPrefixAndSubstringSuggestions() {
        val english = cn.suggest("stock")
        assertTrue(english.any { it.key == "stockings" && it.translation == "长筒袜" })
        assertEquals(
            "female:stockings",
            english.first { it.namespace == "female" && it.key == "stockings" }.raw,
        )
        val chinese = cn.suggest("长筒")
        assertTrue(chinese.any { it.key == "stockings" })

        val substring = cn.search("筒袜", limit = 200)
        assertTrue(substring.any { it.translation == "长筒袜" })
        assertTrue(substring.size <= 200)

        val namespaced = cn.suggest("stock", namespace = "male")
        assertTrue(namespaced.isNotEmpty())
        assertTrue(namespaced.all { it.namespace == "male" })
    }
}
