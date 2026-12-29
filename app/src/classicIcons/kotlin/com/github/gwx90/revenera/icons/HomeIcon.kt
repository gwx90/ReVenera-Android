package com.github.gwx90.revenera.icons

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.github.gwx90.revenera.LauncherArtwork
import com.github.gwx90.revenera.R

@Composable
internal fun AppIconController.HomeIconBadge() {
    LauncherArtwork(R.mipmap.ic_write, Modifier.fillMaxSize())
}

@Composable
internal fun AppIconController.HomeIconOffer(content: @Composable ((() -> Unit)?) -> Unit) {
    content(null)
}
