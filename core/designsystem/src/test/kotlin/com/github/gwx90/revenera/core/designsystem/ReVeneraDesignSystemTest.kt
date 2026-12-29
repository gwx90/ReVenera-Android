package com.github.gwx90.revenera.core.designsystem

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.github.gwx90.revenera.core.model.ComicDisplayMode
import com.github.gwx90.revenera.core.model.ThemeColorKey
import com.github.gwx90.revenera.core.model.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReVeneraDesignSystemTest {
    @Test
    fun sourceDisplayNameUsesLocalThenInstalledNameThenKey() {
        val names = mapOf("local" to "覆盖", "demo" to "示例", "empty" to "  ")
        assertEquals("本地", sourceDisplayName("local", names))
        assertEquals("示例", sourceDisplayName("demo", names))
        assertEquals("empty", sourceDisplayName("empty", names))
        assertEquals("removed", sourceDisplayName("removed", names))
    }

    @Test
    fun allEightManualSeedsHaveLightAndDarkSchemes() {
        assertEquals(8, ThemeColorKey.PRESETS.size)
        assertEquals(8, ThemeColorKey.PRESETS.distinctBy { it.argb }.size)
        fun checkContrast(fg: Color, bg: Color) {
            val a = fg.luminance()
            val b = bg.luminance()
            assertTrue("$fg on $bg", (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f) >= 4.5f)
        }
        for (dark in listOf(false, true)) {
            val schemes = ThemeColorKey.PRESETS.map { manualColorScheme(it, dark) }
            assertEquals(8, schemes.distinctBy { it.surfaceContainerHigh }.size)
            for (scheme in schemes) with(scheme) {
                assertEquals(3, setOf(primary, secondary, tertiary).size)
                assertNotEquals(surface, surfaceContainerLow)
                assertNotEquals(surface, surfaceContainerHigh)
                checkContrast(onPrimary, primary)
                checkContrast(onSecondary, secondary)
                checkContrast(onTertiary, tertiary)
                checkContrast(onPrimaryContainer, primaryContainer)
                checkContrast(onSecondaryContainer, secondaryContainer)
                checkContrast(onTertiaryContainer, tertiaryContainer)
                checkContrast(onSurface, surface)
                checkContrast(onSurfaceVariant, surfaceContainerHighest)
                checkContrast(primary, surface)
            }
        }
        ThemeColorKey.PRESETS.forEach {
            assertNotEquals(manualColorScheme(it, false).primary, manualColorScheme(it, true).primary)
        }
    }

    @Test
    fun manualPalettesKeepCam16HueAndSeparateAccents() {
        assertEquals(27.41, camHue(Color.Red), 0.1)
        assertEquals(298.98, camHue(Color(0xFF6750A4)), 0.2)
        for (seed in ThemeColorKey.PRESETS) {
            val hue = camHue(Color(requireNotNull(seed.argb)))
            fun checkHue(color: Color, rotation: Double) {
                val delta = (camHue(color) - hue - rotation + 540) % 360 - 180
                assertEquals("$seed · $color", 0.0, delta, 4.0)
            }
            for (night in listOf(false, true)) with(manualColorScheme(seed, night)) {
                checkHue(primary, 0.0)
                checkHue(secondary, 32.0)
                checkHue(tertiary, 90.0)
                val targetY = if (night) 0.567f else 0.113f // L* 80 / 40
                for (accent in listOf(primary, secondary, tertiary)) {
                    assertEquals(targetY, accent.luminance(), 0.005f)
                }
            }
        }
    }

    @Test
    fun expressiveTokensKeepEightCornerSizesAndPairedTypeMetrics() {
        with(ReVeneraShapes) {
            val shapes = listOf(extraSmall, small, medium, large, largeIncreased, extraLarge, extraLargeIncreased, extraExtraLarge)
            assertEquals(listOf(4, 8, 12, 16, 20, 28, 32, 48), shapes.map {
                it.topStart.toPx(Size(100f, 100f), Density(1f)).toInt()
            })
        }
        with(ReVeneraTypography) {
            val styles = listOf(
                displayLarge to displayLargeEmphasized, displayMedium to displayMediumEmphasized,
                displaySmall to displaySmallEmphasized, headlineLarge to headlineLargeEmphasized,
                headlineMedium to headlineMediumEmphasized, headlineSmall to headlineSmallEmphasized,
                titleLarge to titleLargeEmphasized, titleMedium to titleMediumEmphasized, titleSmall to titleSmallEmphasized,
                bodyLarge to bodyLargeEmphasized, bodyMedium to bodyMediumEmphasized, bodySmall to bodySmallEmphasized,
                labelLarge to labelLargeEmphasized, labelMedium to labelMediumEmphasized, labelSmall to labelSmallEmphasized,
            )
            for ((normal, emphasized) in styles) {
                assertEquals(normal.fontSize, emphasized.fontSize)
                assertTrue(emphasized.fontWeight!! > normal.fontWeight!!)
            }
        }
    }

    @Test
    fun systemColorFallsBackToManualColor() {
        assertEquals(
            ThemeColorKey.BLUE,
            resolveManualColor(ThemeColorKey.SYSTEM, ThemeColorKey.BLUE),
        )
        assertEquals(
            ThemeColorKey.PURPLE,
            resolveManualColor(ThemeColorKey.SYSTEM, ThemeColorKey.SYSTEM),
        )
        assertEquals(
            ThemeColorKey.RED,
            resolveManualColor(ThemeColorKey.RED, ThemeColorKey.BLUE),
        )
        assertFalse(isDarkTheme(ThemeMode.LIGHT, true))
        assertTrue(isDarkTheme(ThemeMode.DARK, false))
        assertTrue(isDarkTheme(ThemeMode.SYSTEM, true))
    }

    @Test
    fun breakpointsRespectAllDocumentedBoundaries() {
        assertEquals(ReVeneraWindowClass.COMPACT, ReVeneraBreakpoints.classify(500.dp))
        assertEquals(ReVeneraWindowClass.COMPACT, ReVeneraBreakpoints.classify(600.dp))
        assertEquals(ReVeneraWindowClass.MEDIUM, ReVeneraBreakpoints.classify(601.dp))
        assertEquals(ReVeneraWindowClass.MEDIUM, ReVeneraBreakpoints.classify(720.dp))
        assertEquals(ReVeneraWindowClass.MEDIUM, ReVeneraBreakpoints.classify(721.dp))
        assertEquals(ReVeneraWindowClass.MEDIUM, ReVeneraBreakpoints.classify(1300.dp))
        assertEquals(ReVeneraWindowClass.EXPANDED, ReVeneraBreakpoints.classify(1301.dp))
        assertFalse(ReVeneraBreakpoints.isDualPane(720.dp))
        assertTrue(ReVeneraBreakpoints.isDualPane(721.dp))
        assertFalse(ReVeneraBreakpoints.isPopupDialog(500.dp))
        assertTrue(ReVeneraBreakpoints.isPopupDialog(501.dp))
    }

    @Test
    fun comicGridMatchesDetailedAndBriefRules() {
        val detailed = ComicGridSpec.forMode(720.dp, ComicDisplayMode.DETAILED)
        assertEquals(2, detailed.columns)
        assertEquals(360f, detailed.itemWidth.value, 0.001f)
        assertEquals(152f, detailed.itemHeight.value, 0.001f)
        assertEquals(103.36f, detailed.coverWidth.value, 0.01f)

        for (width in listOf(320, 360, 384, 412)) {
            assertEquals("$width dp", 3, ComicGridSpec.brief(width.dp).columns)
        }
        val brief = ComicGridSpec.forMode(384.dp, ComicDisplayMode.BRIEF)
        assertEquals(128f, brief.itemWidth.value, 0.001f)
        assertEquals(200f, brief.itemHeight.value, 0.001f)
        assertEquals(0.64f, brief.childAspectRatio, 0.001f)
        assertEquals(1, ComicGridSpec.brief(192.dp).columns)
        assertEquals(2, ComicGridSpec.brief(319.dp).columns)
        assertEquals(2, ComicGridSpec.brief(412.dp, 1.5f).columns)
        assertEquals(3, ComicGridSpec.brief(480.dp, 1.5f).columns)
        assertEquals(4, ComicGridSpec.brief(384.dp, .5f).columns)
        assertEquals(4, ComicGridSpec.brief(720.dp).columns)
    }

    @Test
    fun hapticCoalescerKeepsTheMostSpecificEvent() {
        val coalescer = HapticCoalescer()
        assertEquals(ReVeneraHapticKind.TAP, coalescer.offer(ReVeneraHapticKind.TAP))
        assertEquals(ReVeneraHapticKind.SELECT, coalescer.offer(ReVeneraHapticKind.SELECT))
        assertEquals(ReVeneraHapticKind.SELECT, coalescer.offer(ReVeneraHapticKind.TAP))
        assertEquals(ReVeneraHapticKind.LONG_PRESS, coalescer.offer(ReVeneraHapticKind.LONG_PRESS))
        assertEquals(ReVeneraHapticKind.LONG_PRESS, coalescer.drain())
        assertEquals(null, coalescer.drain())

        var enabled = true
        val gated = HapticCoalescer { enabled }
        gated.offer(ReVeneraHapticKind.SELECT)
        enabled = false
        assertEquals(null, gated.drain())
        assertEquals(null, gated.offer(ReVeneraHapticKind.LONG_PRESS))
        enabled = true
        assertEquals(null, gated.drain())
    }
}
