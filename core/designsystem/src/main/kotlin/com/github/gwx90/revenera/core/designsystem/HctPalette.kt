package com.github.gwx90.revenera.core.designsystem

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import com.github.gwx90.revenera.core.model.ThemeColorKey
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

// CAM16 under standard D65 viewing conditions. The matrices combine linear sRGB → XYZ,
// CAT16 and the illuminant discount. Linear channels and Y use the 0..100 scale.
internal fun camHue(color: Color): Double {
    val rgb = color.convert(ColorSpaces.LinearSrgb)
    val r = rgb.red * 100.0
    val g = rgb.green * 100.0
    val b = rgb.blue * 100.0
    fun response(x: Double): Double {
        val f = x.pow(0.42)
        return 400 * f / (27.13 + f)
    }
    val l = response(0.001200833569 * r + 0.002389694492 * g + 0.000279574289 * b)
    val m = response(0.000589108665 * r + 0.002978550257 * g + 0.000327066610 * b)
    val s = response(0.000101466925 * r + 0.000536421436 * g + 0.003297940177 * b)
    val angle = atan2((l + m - 2 * s) / 9, (11 * l - 12 * m + s) / 11)
    return (Math.toDegrees(angle) + 360) % 360
}

private class TonalPalette(hue: Double, private val chroma: Double) {
    private val angle = Math.toRadians(hue)
    private val a = cos(angle)
    private val b = sin(angle)
    private val eccentricity = 0.25 * (cos(angle + 2) + 3.8) * 50000 / 13 * NBB

    // HCT fixes hue and CIE L*. Search chroma only when the requested colour is outside sRGB.
    fun tone(tone: Int): Color {
        if (tone == 100) return Color.White
        val y = if (tone > 8) 100 * ((tone + 16) / 116.0).pow(3) else tone / 9.032963
        solve(y, chroma)?.let { return it }
        var low = 0.0
        var high = chroma
        var best = checkNotNull(solve(y, low))
        repeat(10) {
            val mid = (low + high) / 2
            val candidate = solve(y, mid)
            if (candidate == null) high = mid else {
                low = mid
                best = candidate
            }
        }
        return best
    }

    // Invert CAM16 for a trial lightness J, correcting it against the target luminance Y.
    private fun solve(y: Double, c: Double): Color? {
        var j = sqrt(y) * 11
        repeat(8) {
            val t = (c / sqrt(j / 100) / CHROMA_FACTOR).pow(1 / 0.9)
            val p = 29.98099719 * (j / 100).pow(1 / (0.69 * 1.90916957)) / NBB
            val k = 23 * (p + 0.305) * t / (23 * eccentricity + (11 * a + 108 * b) * t)
            val l = inverse((460 * p + (451 * a + 288 * b) * k) / 1403)
            val m = inverse((460 * p - (891 * a + 261 * b) * k) / 1403)
            val s = inverse((460 * p - (220 * a + 6300 * b) * k) / 1403)
            val r = 1373.219871 * l - 1100.425119 * m - 7.278681 * s
            val g = -271.815969 * l + 559.658047 * m - 32.460475 * s
            val blue = 1.962290 * l - 57.173815 * m + 308.723320 * s
            val actual = 0.2126 * r + 0.7152 * g + 0.0722 * blue
            if (actual <= 0) return null
            if (abs(actual - y) < 0.001) {
                if (minOf(r, g, blue) < 0 || maxOf(r, g, blue) > 100) return null
                return Color((r / 100).toFloat(), (g / 100).toFloat(), (blue / 100).toFloat(),
                    colorSpace = ColorSpaces.LinearSrgb).convert(ColorSpaces.Srgb)
            }
            j -= (actual - y) * j / (2 * actual)
        }
        return null
    }

    private fun inverse(x: Double) = sign(x) * (27.13 * abs(x) / (400 - abs(x))).pow(1 / 0.42)

    companion object {
        private const val NBB = 1.01691918
        private val CHROMA_FACTOR = (1.64 - 0.29.pow(0.18418652)).pow(0.73)
    }
}

// Only compute requested palettes. The appearance picker reuses the theme's exact tones.
private val palettes = ThemeColorKey.PRESETS.associateWith { seed ->
    val hue = lazy { camHue(Color(requireNotNull(seed.argb))) }
    lazy { scheme(hue.value, false) } to lazy { scheme(hue.value, true) }
}

fun manualColorScheme(seed: ThemeColorKey, dark: Boolean): ColorScheme {
    val pair = palettes.getValue(resolveManualColor(seed, ThemeColorKey.PURPLE))
    return if (dark) pair.second.value else pair.first.value
}

private fun scheme(hue: Double, dark: Boolean): ColorScheme {
    val primary = TonalPalette(hue, 64.0)
    val secondary = TonalPalette(hue + 32, 32.0)
    val tertiary = TonalPalette(hue + 90, 48.0)
    val neutral = TonalPalette(hue, 8.0)
    val variant = TonalPalette(hue, 12.0)
    fun TonalPalette.at(day: Int, night: Int) = tone(if (dark) night else day)
    val surface = neutral.at(98, 6)
    val text = neutral.at(10, 90)
    val accent = primary.at(40, 80)
    return (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = accent, onPrimary = primary.at(100, 20),
        primaryContainer = primary.at(90, 30), onPrimaryContainer = primary.at(10, 90),
        secondary = secondary.at(40, 80), onSecondary = secondary.at(100, 20),
        secondaryContainer = secondary.at(90, 30), onSecondaryContainer = secondary.at(10, 90),
        tertiary = tertiary.at(40, 80), onTertiary = tertiary.at(100, 20),
        tertiaryContainer = tertiary.at(90, 30), onTertiaryContainer = tertiary.at(10, 90),
        primaryFixed = primary.tone(90), primaryFixedDim = primary.tone(80),
        onPrimaryFixed = primary.tone(10), onPrimaryFixedVariant = primary.tone(30),
        secondaryFixed = secondary.tone(90), secondaryFixedDim = secondary.tone(80),
        onSecondaryFixed = secondary.tone(10), onSecondaryFixedVariant = secondary.tone(30),
        tertiaryFixed = tertiary.tone(90), tertiaryFixedDim = tertiary.tone(80),
        onTertiaryFixed = tertiary.tone(10), onTertiaryFixedVariant = tertiary.tone(30),
        surface = surface, onSurface = text, surfaceTint = accent,
        background = surface, onBackground = text,
        inversePrimary = primary.at(80, 40), inverseSurface = neutral.at(20, 90),
        inverseOnSurface = neutral.at(95, 20),
        surfaceVariant = variant.at(90, 30), onSurfaceVariant = variant.at(30, 80),
        outline = variant.at(50, 60), outlineVariant = variant.at(80, 30),
        surfaceContainerLowest = neutral.at(100, 4), surfaceContainerLow = neutral.at(96, 10),
        surfaceContainer = neutral.at(94, 12), surfaceContainerHigh = neutral.at(92, 17),
        surfaceContainerHighest = neutral.at(90, 22), surfaceDim = neutral.at(87, 6),
        surfaceBright = neutral.at(98, 24),
    )
}
