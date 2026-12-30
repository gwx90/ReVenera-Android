package com.github.gwx90.revenera.core.designsystem

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

data class HomeEditActions(
    val canAdd: Boolean,
    val saving: Boolean,
    val onReset: () -> Unit,
    val onAdd: () -> Unit,
    val onDone: () -> Unit,
    val onCancel: () -> Unit,
)

data class HomeEditBridge(
    val requestId: Long?,
    val consume: (Long) -> Unit,
    val publish: (HomeEditActions?) -> Unit,
)

val LocalHomeEditBridge: ProvidableCompositionLocal<HomeEditBridge?> = compositionLocalOf { null }

@Composable
fun HomeEditBar(actions: HomeEditActions, modifier: Modifier = Modifier) {
    val haptics = LocalReVeneraHaptics.current
    Surface(
        modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            .padding(horizontal = 12.dp, vertical = 4.dp).fillMaxWidth().height(64.dp),
        shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, shadowElevation = 3.dp,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            @Composable
            fun Action(title: String, enabled: Boolean, action: () -> Unit) {
                TextButton(
                    modifier = Modifier.weight(1f),
                    enabled = enabled && !actions.saving,
                    onClick = { haptics.tap(); action() },
                ) {
                    Text(title, maxLines = 1, autoSize = TextAutoSize.StepBased(10.sp, 16.sp))
                }
            }
            Action("恢复默认", true, actions.onReset)
            Action("添加模块", actions.canAdd, actions.onAdd)
            Action("完成", true, actions.onDone)
        }
    }
}
