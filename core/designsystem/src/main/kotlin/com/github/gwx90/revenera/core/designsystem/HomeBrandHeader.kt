@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.core.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val SourceHeaderHeight = 52.dp

/** Native branding can reuse the host's animated logo without receiving its navigation callbacks. */
val LocalHomeBrand = staticCompositionLocalOf<@Composable (logo: @Composable () -> Unit) -> Unit> {
    { logo ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            logo()
            Spacer(Modifier.width(6.dp))
            Text(
                "ReVenera", Modifier.weight(1f).clearAndSetSemantics {},
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.ExtraBold),
                maxLines = 1, softWrap = false, autoSize = TextAutoSize.StepBased(12.sp, 34.sp),
            )
        }
    }
}

@Composable
fun HomeBrandHeader(
    dark: Boolean,
    onToggleTheme: () -> Unit,
    onFollowSystem: () -> Unit,
    onSettings: () -> Unit,
    onSearch: (() -> Unit)? = null,
    onLogoEasterEgg: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    source: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val haptics = LocalReVeneraHaptics.current
    Box(modifier.fillMaxWidth()) {
        // Only the backdrop stops at the capsule's midline. Its entire touch area stays in layout.
        Box(
            Modifier.matchParentSize().padding(bottom = SourceHeaderHeight / 2)
                .clip(RoundedCornerShape(28.dp, 28.dp, 56.dp, 28.dp)).background(colors.primaryContainer),
        ) {
            Spacer(
                Modifier.align(Alignment.BottomEnd).offset(x = 12.dp, y = 52.dp).size(118.dp)
                    .background(colors.onPrimaryContainer.copy(alpha = .08f), MaterialShapes.Cookie6Sided.toShape()),
            )
        }
        Column {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // The host measures its actions first, even for a full-width replacement.
                Box(Modifier.weight(1f).height(64.dp), contentAlignment = Alignment.CenterStart) {
                    LocalHomeBrand.current { HomeLogoMark(Modifier.size(64.dp), onLogoEasterEgg) }
                }
                if (onSearch != null && !LocalDockSearchShown.current) {
                    IconButton({ haptics.tap(); onSearch() }, shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.Filled.Search, "搜索", tint = colors.onPrimaryContainer)
                    }
                }
                DayNightMorphIcon(dark, onToggleTheme, onFollowSystem = onFollowSystem)
                IconButton({ haptics.tap(); onSettings() }, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.Filled.Settings, "设置", tint = colors.onPrimaryContainer)
                }
            }
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) { source() }
        }
    }
}
