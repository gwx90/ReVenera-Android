@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.home.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.github.gwx90.revenera.core.designsystem.ContinueReadingBook
import com.github.gwx90.revenera.core.designsystem.DayNightMorphIcon
import com.github.gwx90.revenera.core.designsystem.HomeLogoMark
import com.github.gwx90.revenera.core.designsystem.LibraryEntry
import com.github.gwx90.revenera.core.designsystem.LibraryStrip
import com.github.gwx90.revenera.core.designsystem.LocalDockSearchShown
import com.github.gwx90.revenera.core.designsystem.LocalFloatingDockInset
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.LocalReduceMotion
import com.github.gwx90.revenera.core.designsystem.OpenComic
import com.github.gwx90.revenera.core.designsystem.ReVeneraBreakpoints
import com.github.gwx90.revenera.core.designsystem.ReVeneraLoadingIndicator
import com.github.gwx90.revenera.core.designsystem.ReVeneraRadii
import com.github.gwx90.revenera.core.designsystem.RecentReadingBook
import com.github.gwx90.revenera.core.designsystem.SourceShortcut
import com.github.gwx90.revenera.core.designsystem.effectsSpec
import com.github.gwx90.revenera.core.designsystem.isDarkTheme
import com.github.gwx90.revenera.core.designsystem.sharedComicCover
import com.github.gwx90.revenera.core.designsystem.sharedCoverKey
import com.github.gwx90.revenera.core.model.ThemeMode
import com.github.gwx90.revenera.feature.details.ui.ComicCover
import java.time.Duration
import java.time.ZonedDateTime
import kotlinx.coroutines.delay

/** Maximum dashboard width from the design system. */
private val DashboardMaxWidth = 1040.dp

@Composable
fun HomeRoute(
    onOpenComic: OpenComic,
    onResumeComic: (sourceKey: String, comicId: String, ep: Int, page: Int, chapterGroup: Int?) -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSources: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSettings: () -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
    onOpenLibrary: (() -> Unit)? = null,
    onOpenImageFavorites: (() -> Unit)? = null,
    onLogoEasterEgg: (() -> Unit)? = null,
    onOpenFollow: (() -> Unit)? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val dark = isDarkTheme(state.themeMode, isSystemInDarkTheme())
    val haptics = LocalReVeneraHaptics.current
    // Installing or removing a source outside this page must show up without a restart.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.checkDaily()
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val now = ZonedDateTime.now()
                val midnight = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
                delay(Duration.between(now, midnight).toMillis().coerceAtLeast(1))
                viewModel.checkDaily()
            }
        }
    }
    val hasSources = state.sourceCount > 0
    DashboardLayout(
        ready = state.ready,
        header = {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HomeLogoMark(onEasterEggUnlocked = onLogoEasterEgg)
                    Text(
                        "ReVenera", Modifier.clearAndSetSemantics {},
                        style = MaterialTheme.typography.titleLargeEmphasized,
                    )
                }
                Row {
                    if (!LocalDockSearchShown.current) {
                        IconButton(shapes = IconButtonDefaults.shapes(), onClick = { haptics.tap(); onOpenSearch() }) {
                            Icon(Icons.Filled.Search, contentDescription = "搜索")
                        }
                    }
                    IconButton(shapes = IconButtonDefaults.shapes(), onClick = { haptics.tap(); onOpenSettings() }) {
                        Icon(Icons.Filled.Settings, contentDescription = "设置")
                    }
                }
            }
        },
        controls = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SourceShortcut(state.sourceNames, state.sourceUpdates, onOpenSources, Modifier.weight(1f))
                DayNightMorphIcon(
                    dark = dark,
                    onClick = { viewModel.toggleTheme(dark) },
                    onFollowSystem = { viewModel.setThemeMode(ThemeMode.SYSTEM) },
                )
            }
        },
        daily = {
            if (!hasSources) {
                SourceGuideCard {
                    haptics.tap()
                    onOpenSources()
                }
            } else {
                DailySection(state, { viewModel.checkDaily(changeBatch = true) }, viewModel::selectDaily,
                    viewModel::selectPoster) { book, key ->
                    onOpenComic(book.sourceKey, book.id, book.title, book.cover, key)
                }
            }
        },
        library = { gap ->
            Column(verticalArrangement = Arrangement.spacedBy(gap)) {
                state.lastRead?.let { record ->
                    val books = state.recent.map { item ->
                        val coverKey = sharedCoverKey("home.resume", item.sourceKey, item.comicId)
                        RecentReadingBook(
                            title = item.title,
                            position = "第${item.ep}话 · ${item.page}/${item.maxPage ?: "?"}",
                            onOpen = { onOpenComic(item.sourceKey, item.comicId, item.title, item.cover, coverKey) },
                            cover = {
                                key(coverKey) {
                                    ComicCover(
                                        item.cover, item.sourceKey, item.comicId,
                                        Modifier.sharedComicCover(coverKey).fillMaxSize(),
                                    )
                                }
                            },
                        )
                    }
                    val main = books.first()
                    ContinueReadingBook(
                        title = main.title,
                        position = main.position,
                        progress = record.maxPage?.takeIf { it > 0 }?.let { record.page.toFloat() / it },
                        onOpen = main.onOpen,
                        onResume = {
                            onResumeComic(record.sourceKey, record.comicId, record.ep, record.page, record.chapterGroup)
                        },
                        recent = books.drop(1),
                        cover = main.cover,
                    )
                }
                LibraryStrip(
                    counts = remember(state.historyCount, state.localCount, state.followUnreadCount, state.imageFavoriteCount) {
                        listOf(state.historyCount, state.localCount, state.followUnreadCount, state.imageFavoriteCount)
                    },
                    onClick = { entry ->
                        when (entry) {
                            LibraryEntry.HISTORY -> onOpenHistory()
                            LibraryEntry.LOCAL -> onOpenLibrary?.invoke()
                            LibraryEntry.FOLLOW -> onOpenFollow?.invoke()
                            LibraryEntry.IMAGES -> onOpenImageFavorites?.invoke()
                        }
                    },
                )
            }
        },
    )
}

@Composable
private fun DashboardLayout(
    ready: Boolean,
    header: @Composable () -> Unit,
    controls: @Composable () -> Unit,
    daily: @Composable () -> Unit,
    library: @Composable (Dp) -> Unit,
) {
    BoxWithConstraints(
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLow),
        contentAlignment = Alignment.TopCenter,
    ) {
        val dockInset = LocalFloatingDockInset.current
        // On return the state is already ready, so the first frame starts fully opaque.
        val opacity = if (LocalReduceMotion.current) null else animateFloatAsState(
            if (ready) 1f else 0f, effectsSpec(), label = "Home content",
        )
        if (!ready) {
            ReVeneraLoadingIndicator(
                Modifier.align(Alignment.Center).semantics { contentDescription = "正在加载首页" },
                contained = true,
            )
        }
        val margin = if (maxWidth > ReVeneraBreakpoints.CompactMaxWidth) 24.dp else 12.dp
        val contentWidth = minOf(maxWidth, DashboardMaxWidth) - margin * 2
        val gap = if (maxHeight < 540.dp) 10.dp else 16.dp
        Column(
            Modifier.widthIn(max = DashboardMaxWidth).fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = margin, end = margin, top = 8.dp, bottom = 8.dp + dockInset),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            header()
            if (ready) Column(
                Modifier.fillMaxWidth().graphicsLayer { alpha = opacity?.value ?: 1f },
                verticalArrangement = Arrangement.spacedBy(gap),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                controls()
                if (contentWidth >= 720.dp) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        Box(Modifier.weight(1f), contentAlignment = Alignment.TopCenter) { daily() }
                        Box(Modifier.weight(1f)) { library(gap) }
                    }
                } else {
                    daily()
                    library(gap)
                }
            }
        }
    }
}

@Composable
private fun SourceGuideCard(onOpenSources: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(ReVeneraRadii.Card),
        color = MaterialTheme.colorScheme.primaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("还没有漫画源", style = MaterialTheme.typography.titleMediumEmphasized)
            Text(
                "先到漫画源商店挑一个源安装，首页和搜索才会有内容。",
                style = MaterialTheme.typography.bodySmall,
            )
            Button(shapes = ButtonDefaults.shapes(), onClick = onOpenSources) { Text("去安装源") }
        }
    }
}
