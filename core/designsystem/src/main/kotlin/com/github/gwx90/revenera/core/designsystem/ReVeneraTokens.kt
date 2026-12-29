package com.github.gwx90.revenera.core.designsystem

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Shared radii from the ReVenera design system. */
object ReVeneraRadii {
    val Card = 24.dp
    val DetailedComicCard = 20.dp
    val DetailedComicCover = 16.dp
    val BriefComicCard = 18.dp
    val BriefFavoriteBadge = 22.dp
    val ReadStatus = 12.dp
    val Tag = 10.dp
    val Dialog = 28.dp
    val BottomSheet = 28.dp
    val SideBar = 16.dp
    val Input = 18.dp
    val Fab = 20.dp
    val SettingsGroupOuter = 24.dp
    val SettingsGroupInner = 6.dp
    val SettingsGroupGap = 2.dp
    val ExpressiveButton = 28.dp
    val ExpressiveButtonPressed = 12.dp
    val Menu = 24.dp
}

val ReVeneraShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    largeIncreased = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
    extraLargeIncreased = RoundedCornerShape(32.dp),
    extraExtraLarge = RoundedCornerShape(48.dp),
)

// Keep M3's 15 base styles and their metrics. Emphasis must also work on static CJK fonts.
val ReVeneraTypography = with(Typography()) {
    copy(
        displayLargeEmphasized = displayLargeEmphasized.copy(fontWeight = FontWeight.Bold),
        displayMediumEmphasized = displayMediumEmphasized.copy(fontWeight = FontWeight.Bold),
        displaySmallEmphasized = displaySmallEmphasized.copy(fontWeight = FontWeight.Bold),
        headlineLargeEmphasized = headlineLargeEmphasized.copy(fontWeight = FontWeight.Bold),
        headlineMediumEmphasized = headlineMediumEmphasized.copy(fontWeight = FontWeight.Bold),
        headlineSmallEmphasized = headlineSmallEmphasized.copy(fontWeight = FontWeight.Bold),
        titleLargeEmphasized = titleLargeEmphasized.copy(fontWeight = FontWeight.Bold),
        titleMediumEmphasized = titleMediumEmphasized.copy(fontWeight = FontWeight.Bold),
        titleSmallEmphasized = titleSmallEmphasized.copy(fontWeight = FontWeight.Bold),
        bodyLargeEmphasized = bodyLargeEmphasized.copy(fontWeight = FontWeight.SemiBold),
        bodyMediumEmphasized = bodyMediumEmphasized.copy(fontWeight = FontWeight.SemiBold),
        bodySmallEmphasized = bodySmallEmphasized.copy(fontWeight = FontWeight.SemiBold),
        labelLargeEmphasized = labelLargeEmphasized.copy(fontWeight = FontWeight.Bold),
        labelMediumEmphasized = labelMediumEmphasized.copy(fontWeight = FontWeight.Bold),
        labelSmallEmphasized = labelSmallEmphasized.copy(fontWeight = FontWeight.Bold),
    )
}

/** True when the supplied font scale crosses the compact-layout threshold. */
fun isLargeFontScale(
    fontScale: Float,
    baseTextSizeSp: Float = 12f,
    thresholdDp: Float = 14f,
): Boolean = baseTextSizeSp * fontScale > thresholdDp
