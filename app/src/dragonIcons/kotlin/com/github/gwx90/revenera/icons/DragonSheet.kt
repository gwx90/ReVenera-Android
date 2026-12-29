package com.github.gwx90.revenera.icons

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.gwx90.revenera.LauncherArtwork
import com.github.gwx90.revenera.R
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.feature.settings.IconOption

private const val OriginalArtworkUrl = "https://www.bilibili.com/opus/1238613841710940181"

@Composable
internal fun AppIconController.HomeIconBadge() {
    val options by icons.collectAsStateWithLifecycle()
    val resource = when (options.single { it.selected }.id) {
        "classic" -> R.mipmap.ic_launcher
        extraIcon?.id -> R.mipmap.ic_alternate
        else -> R.mipmap.ic_write
    }
    LauncherArtwork(resource, Modifier.fillMaxSize())
}

@Composable
internal fun AppIconController.HomeIconOffer(content: @Composable ((() -> Unit)?) -> Unit) {
    // This state belongs to the unlocked composition and must not survive a privacy lock.
    var offer by remember { mutableStateOf<IconOption?>(null) }
    val context = LocalContext.current
    fun changeIcon(action: () -> Unit) {
        try {
            action()
        } catch (_: RuntimeException) {
            Toast.makeText(context, "切换应用图标失败，请重试", Toast.LENGTH_SHORT).show()
        }
    }
    content { changeIcon { offer = unlockDragon() } }
    offer?.let { icon ->
        DragonSheet(icon.selected, onDismiss = { offer = null }) {
            offer = null
            changeIcon { selectIcon(if (icon.selected) "write" else icon.id) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun DragonSheet(active: Boolean, onDismiss: () -> Unit, onSelect: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val haptics = LocalReVeneraHaptics.current
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("你发现了白龙娘！", style = type.headlineSmall, textAlign = TextAlign.Center)
            Spacer(Modifier.height(6.dp))
            Text(
                "她正躲在书后，和你读同一页。",
                style = type.bodyMedium, color = colors.onSurfaceVariant, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(20.dp))
            Row(Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    LauncherArtwork(R.mipmap.ic_alternate, Modifier.size(84.dp), tint = null)
                    Text("彩色图标", Modifier.padding(top = 8.dp), style = type.labelLarge)
                }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    LauncherArtwork(
                        R.mipmap.ic_alternate,
                        Modifier.size(84.dp).clip(CircleShape).background(colors.primaryContainer),
                        tint = colors.onPrimaryContainer,
                    )
                    Text("主题图标", Modifier.padding(top = 8.dp), style = type.labelLarge)
                }
            }
            Spacer(Modifier.height(12.dp))
            TextButton(shapes = ButtonDefaults.shapes(), onClick = {
                haptics.tap()
                try {
                    uriHandler.openUri(OriginalArtworkUrl)
                } catch (_: IllegalArgumentException) {
                    Toast.makeText(context, OriginalArtworkUrl, Toast.LENGTH_LONG).show()
                }
            }) { Text("角色原设 · ZipZipPipe", textAlign = TextAlign.Center) }
            Text(
                "白龙娘 · AI 辅助改编 · 仅限非商业使用",
                style = type.bodySmall, color = colors.onSurfaceVariant, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = {
                    haptics.select()
                    onSelect()
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                shapes = ButtonDefaults.shapes(shape = AbsoluteRoundedCornerShape(22.dp, 22.dp, 6.dp, 22.dp)),
            ) { Text(if (active) "恢复默认图标" else "使用白龙娘") }
            TextButton(shapes = ButtonDefaults.shapes(), onClick = {
                haptics.tap()
                onDismiss()
            }) {
                Text(if (active) "关闭" else "先不换")
            }
        }
    }
}
