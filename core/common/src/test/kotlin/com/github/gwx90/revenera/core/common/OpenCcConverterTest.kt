package com.github.gwx90.revenera.core.common

import com.github.gwx90.revenera.core.common.text.OpenCcConverter
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

/**
 * Runs against the real `src/main/assets/opencc.txt` shipped from the reference
 * repository, not a fixture.
 */
class OpenCcConverterTest {

    companion object {
        private lateinit var converter: OpenCcConverter
        private val assetFile = File("src/main/assets/opencc.txt")

        @JvmStatic
        @BeforeClass
        fun load() {
            assertTrue("opencc.txt missing at ${assetFile.absolutePath}", assetFile.exists())
            converter = OpenCcConverter.fromTable(assetFile.readText())
        }
    }

    @Test
    fun tableParsesFourThousandPairs() {
        assertEquals(3980, converter.tableSize)
    }

    @Test
    fun simplifiedToTraditionalCoversUpstreamBugWord() {
        assertEquals("監禁", converter.simplifiedToTraditional("监禁"))
        assertEquals("簡體漢語", converter.simplifiedToTraditional("简体汉语"))
        assertEquals("愛", converter.simplifiedToTraditional("爱"))
    }

    @Test
    fun traditionalToSimplifiedIsTheReverseDirection() {
        assertEquals("监禁", converter.traditionalToSimplified("監禁"))
        assertEquals("简体汉语", converter.traditionalToSimplified("簡體漢語"))
    }

    @Test
    fun simplifiedDetectionIsNotLimitedToTheBugWord() {
        // Upstream returned false for everything except "监禁"; both must work now.
        assertTrue(converter.hasChineseSimplified("监禁"))
        assertTrue(converter.hasChineseSimplified("简体"))
        assertTrue(converter.hasChineseSimplified("汉语绘本"))
        assertFalse(converter.hasChineseSimplified("hello world"))
        assertFalse(converter.hasChineseSimplified(""))
    }

    @Test
    fun traditionalDetectionWorks() {
        assertTrue(converter.hasChineseTraditional("監禁"))
        assertTrue(converter.hasChineseTraditional("繁體"))
        assertFalse(converter.hasChineseTraditional("hello"))
    }

    @Test
    fun detectionDirection() {
        assertEquals(OpenCcConverter.TextDirection.SIMPLIFIED, converter.detectDirection("简体"))
        assertEquals(OpenCcConverter.TextDirection.TRADITIONAL, converter.detectDirection("繁體"))
        assertNull(converter.detectDirection("plain ascii"))
    }

    @Test
    fun asciiAndPunctuationPassThroughUntouched() {
        val input = "abc 123 !@# がぎ"
        assertEquals(input, converter.simplifiedToTraditional(input))
        assertEquals(input, converter.traditionalToSimplified(input))
    }

    @Test
    fun roundTripKeepsSimplifiedText() {
        val input = "简体汉语漫画"
        assertEquals(input, converter.traditionalToSimplified(converter.simplifiedToTraditional(input)))
    }
}
