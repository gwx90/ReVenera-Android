package com.github.gwx90.revenera.feature.home.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.github.gwx90.revenera.core.designsystem.HomeBrandHeader
import com.github.gwx90.revenera.core.designsystem.HomeSourceItem
import com.github.gwx90.revenera.core.designsystem.HomeSourceMenu
import com.github.gwx90.revenera.core.designsystem.LibraryEntry
import com.github.gwx90.revenera.core.designsystem.LocalDockSearchShown
import com.github.gwx90.revenera.core.designsystem.LocalFloatingDockInset
import com.github.gwx90.revenera.core.designsystem.OpenComic
import com.github.gwx90.revenera.core.designsystem.ReVeneraBreakpoints
import com.github.gwx90.revenera.core.designsystem.ReVeneraLoadingIndicator
import com.github.gwx90.revenera.core.designsystem.effectsSpec
import com.github.gwx90.revenera.core.designsystem.isDarkTheme
import com.github.gwx90.revenera.core.designsystem.sharedCoverKey
import com.github.gwx90.revenera.core.model.ThemeMode
import java.time.Duration
import java.time.ZonedDateTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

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
    onOpenSourceAccount: (String) -> Unit = { onOpenSources() },
) {
    val uiState by viewModel.state.collectAsStateWithLifecycle()
    val dark = isDarkTheme(uiState.themeMode, isSystemInDarkTheme())
    val editor = viewModel.layout
    val layout by editor.state.collectAsStateWithLifecycle()
    val menu = viewModel.sourceMenu
    val sources by menu.state.collectAsStateWithLifecycle()
    val editing = layout.draft != null
    val registry = layout.registry
    val preview = layout.draft ?: remember(layout.saved, registry) {
        layout.saved?.let(registry::resolveInstances)
    }
    val modules = remember(registry, preview?.copies) { preview?.let(registry::modulesFor).orEmpty() }
    val begin = {
        menu.close()
        editor.begin()
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, viewModel) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            viewModel.packages.resumeAccount()
            viewModel.dailyEnabled.collectLatest { enabled ->
                // Refresh the host's source menu on resume, even with an empty dashboard.
                viewModel.checkDaily()
                if (!enabled) return@collectLatest
                while (true) {
                    val now = ZonedDateTime.now()
                    val midnight = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
                    delay(Duration.between(now, midnight).toMillis().coerceAtLeast(1))
                    viewModel.checkDaily()
                }
            }
        }
    }
    val host = object : HomeModuleHost {
        override val state get() = uiState
        override val editing = editing
        override val packages = viewModel.packages

        override fun dispatch(action: HomeAction) {
            if (editor.state.value.draft != null) return
            val current = viewModel.state.value
            when (action) {
                HomeAction.Refresh -> viewModel.checkDaily(changeBatch = true)
                HomeAction.ManageSources -> onOpenSources()
                is HomeAction.SourceAccount -> packages.accountFor(action.feed)?.let(onOpenSourceAccount)
                HomeAction.ChooseSources -> menu.open()
                is HomeAction.Filter -> viewModel.selectDaily(action.value)
                is HomeAction.Settled -> viewModel.selectPoster(action.batch, action.key)
                is HomeAction.Shortcut -> {
                    if (action.module != null && !packages.permits(action.module, "data.shortcut-counts", "open-shortcut")) return
                    when (action.entry) {
                        LibraryEntry.HISTORY -> onOpenHistory()
                        LibraryEntry.LOCAL -> onOpenLibrary?.invoke()
                        LibraryEntry.FOLLOW -> onOpenFollow?.invoke()
                        LibraryEntry.IMAGES -> onOpenImageFavorites?.invoke()
                    }
                }
                is HomeAction.OpenRanked -> {
                    val book = packages.book(action.module, action.feed, action.key) ?: return
                    onOpenComic(book.sourceKey, book.id, book.title, book.cover,
                        sharedCoverKey(action.module.origin, book.sourceKey, book.id))
                }
                is HomeAction.OpenDaily -> {
                    if (action.module != null && !packages.permits(action.module, "data.daily-recommendations", "open-details")) return
                    if (current.dailyBatch != action.batch) return
                    val (source, id) = action.key
                    val book = current.daily.find { it.sourceKey == source && it.id == id } ?: return
                    onOpenComic(source, id, book.title, book.cover, sharedCoverKey(action.module?.origin ?: "home.daily", source, id))
                }
                is HomeAction.OpenRecent -> {
                    if (action.module != null && !packages.permits(action.module, "data.recent-reading", "open-details")) return
                    val (source, id) = action.key
                    val book = current.recent.find { it.sourceKey == source && it.comicId == id } ?: return
                    onOpenComic(source, id, book.title, book.cover, sharedCoverKey(action.module?.origin ?: "home.resume", source, id))
                }
                is HomeAction.Resume -> {
                    if (action.module != null && !packages.permits(action.module, "data.recent-reading", "resume")) return
                    val (source, id) = action.key
                    val book = current.recent.find { it.sourceKey == source && it.comicId == id } ?: return
                    onResumeComic(source, id, book.ep, book.page, book.chapterGroup)
                }
            }
        }
    }
    HomeEditControls(editor, layout, modules, begin)
    val snackbar = remember { SnackbarHostState() }
    val notice = layout.message.takeIf { layout.phase == EditPhase.EDITING || !editing }
    LaunchedEffect(notice) {
        if (notice != null) {
            snackbar.showSnackbar(notice)
            editor.dismissMessage()
        }
    }
    LaunchedEffect(sources.message, sources.open) {
        val message = sources.message ?: return@LaunchedEffect
        if (!sources.open) {
            snackbar.showSnackbar(message)
            menu.dismissMessage()
        }
    }

    val ready = preview != null
    val opacity = animateFloatAsState(if (ready) 1f else 0f, effectsSpec(), label = "Home content")
    BoxWithConstraints(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerLow),
        contentAlignment = Alignment.TopCenter,
    ) {
        val margin = if (maxWidth > ReVeneraBreakpoints.CompactMaxWidth) 24.dp else 16.dp
        Column(Modifier.widthIn(max = 1040.dp).fillMaxSize().padding(top = 8.dp)) {
            HomeBrandHeader(
                dark = dark,
                onToggleTheme = { viewModel.toggleTheme(dark) },
                onFollowSystem = { viewModel.setThemeMode(ThemeMode.SYSTEM) },
                onSettings = { if (!editing) onOpenSettings() },
                onSearch = if (editing || LocalDockSearchShown.current) null else onOpenSearch,
                onLogoEasterEgg = if (editing) null else onLogoEasterEgg,
                modifier = Modifier.padding(horizontal = margin),
            ) {
                HomeSourceMenu(
                    sources = uiState.installedSources.map { (key, name) ->
                        HomeSourceItem(key, name, key !in sources.disabled)
                    },
                    expanded = sources.open,
                    onExpandedChange = { if (it) menu.open() else menu.close() },
                    onToggle = { key, enabled -> menu.setEnabled(key, enabled) },
                    onManage = { if (!editing) onOpenSources() },
                    // Wait for the initial disabled-key snapshot before accepting changes.
                    enabled = !editing && uiState.sourcesReady && sources.initialized,
                    updates = uiState.sourceUpdates,
                )
            }
            if (ready) {
                val visible = preview.visibleIds.map(modules::getValue).filter { editing || it.hasContent(uiState) }
                HomeModuleList(
                    visible, host, editor, layout.phase, begin, margin,
                    Modifier.fillMaxSize().graphicsLayer { alpha = opacity.value },
                )
            } else if (layout.readFailed) {
                Text("无法读取首页布局", Modifier.padding(16.dp))
                TextButton(onClick = editor::retryRead) { Text("重试") }
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    ReVeneraLoadingIndicator(Modifier.semantics { contentDescription = "正在加载首页" }, contained = true)
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = LocalFloatingDockInset.current))
    }
}
