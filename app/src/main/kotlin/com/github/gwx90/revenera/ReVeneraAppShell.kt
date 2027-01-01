package com.github.gwx90.revenera

import android.graphics.RectF
import androidx.activity.BackEventCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ShortNavigationBar
import androidx.compose.material3.ShortNavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.material3.WideNavigationRailValue
import androidx.compose.material3.rememberWideNavigationRailState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toAndroidRectF
import androidx.compose.ui.graphics.toComposeRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.toRoute
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventTransitionState
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import com.github.gwx90.revenera.core.datastore.AppearanceSettings
import com.github.gwx90.revenera.core.designsystem.FloatingNavigation
import com.github.gwx90.revenera.core.designsystem.FlowerSearchTransition
import com.github.gwx90.revenera.core.designsystem.HomeEditActions
import com.github.gwx90.revenera.core.designsystem.HomeEditBar
import com.github.gwx90.revenera.core.designsystem.HomeEditBridge
import com.github.gwx90.revenera.core.designsystem.LocalAnimatedVisibilityScope
import com.github.gwx90.revenera.core.designsystem.LocalHomeEditBridge
import com.github.gwx90.revenera.core.designsystem.LocalDockSearchShown
import com.github.gwx90.revenera.core.designsystem.LocalFloatingDockInset
import com.github.gwx90.revenera.core.designsystem.LocalPredictiveBack
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.LocalReduceMotion
import com.github.gwx90.revenera.core.designsystem.LocalSharedTransitionScope
import com.github.gwx90.revenera.core.designsystem.ReVeneraBreakpoints
import com.github.gwx90.revenera.core.designsystem.ReVeneraWindowClass
import com.github.gwx90.revenera.core.designsystem.effectsSpec
import com.github.gwx90.revenera.core.designsystem.pixelSpatialSpec
import com.github.gwx90.revenera.core.designsystem.pressFeedback
import com.github.gwx90.revenera.core.designsystem.predictiveBackSpec
import com.github.gwx90.revenera.core.model.ComicDetails
import com.github.gwx90.revenera.core.model.ImageFavoriteItem
import com.github.gwx90.revenera.core.model.SourceKeys
import com.github.gwx90.revenera.feature.details.data.ComicDownload
import com.github.gwx90.revenera.feature.details.ui.ComicDetailsRoute as DetailsScreen
import com.github.gwx90.revenera.feature.details.ui.ReadingPoint
import com.github.gwx90.revenera.feature.explore.ui.CategoriesRoute
import com.github.gwx90.revenera.feature.explore.ui.CategoryComicsRoute as CategoryScreen
import com.github.gwx90.revenera.feature.explore.ui.ExploreRoute
import com.github.gwx90.revenera.feature.favorites.ui.FavoritesRoute
import com.github.gwx90.revenera.feature.favorites.ui.ImageFavoritesRoute as ImageFavoritesScreen
import com.github.gwx90.revenera.feature.follow.FollowRoute as FollowScreen
import com.github.gwx90.revenera.feature.home.ui.HomeRoute
import com.github.gwx90.revenera.feature.library.download.DownloadQueue
import com.github.gwx90.revenera.feature.library.ui.DownloadsRoute as DownloadsScreen
import com.github.gwx90.revenera.feature.library.ui.HistoryRoute as HistoryScreen
import com.github.gwx90.revenera.feature.library.ui.LibraryRoute as LibraryScreen
import com.github.gwx90.revenera.feature.reader.ReaderRoute
import com.github.gwx90.revenera.feature.search.ui.SearchRoute as SearchScreen
import com.github.gwx90.revenera.feature.settings.SettingsScreen
import com.github.gwx90.revenera.feature.settings.SettingsSectionScreen
import com.github.gwx90.revenera.feature.sources.ui.DebugEvaluatorRoute as DebugEvaluatorScreen
import com.github.gwx90.revenera.feature.sources.ui.SourceCatalogRoute as SourceCatalogScreen
import com.github.gwx90.revenera.feature.sources.ui.SourceDetailRoute as SourceDetailScreen
import com.github.gwx90.revenera.feature.sources.ui.SourcesRoute as SourcesScreen
import kotlinx.coroutines.CancellationException

private val NavBackStackEntry.isFlower: Boolean
    get() = destination.hasRoute<SearchRoute>() && savedStateHandle.contains(FLOWER_ORIGIN)

private fun NavigationEventDispatcher?.backEdge(): Int? {
    val state = this?.transitionState?.value as? NavigationEventTransitionState.InProgress ?: return null
    return state.latestEvent.swipeEdge.takeIf { state.direction == NavigationEventTransitionState.TRANSITIONING_BACK }
}

private fun edgeDirection(edge: Int) = if (edge == BackEventCompat.EDGE_RIGHT) -1 else 1

private const val CUSTOMIZE_HOME = "customizeHome"
private const val CUSTOMIZE_HOME_SEQUENCE = "customizeHomeSequence"

internal fun NavHostController.customizeHome(from: NavBackStackEntry) {
    // An outgoing settings pane may still dispatch a tap. Only its live entry can pop the stack.
    if (currentBackStackEntry !== from || !popBackStack<MainTabRoute>(inclusive = false)) return
    val root = currentBackStackEntry?.takeIf { it.destination.hasRoute<MainTabRoute>() } ?: return
    val handle = root.savedStateHandle
    // Keep the sequence across recreation, independent of the one-shot value cleared by consume.
    val id = (handle.get<Long>(CUSTOMIZE_HOME_SEQUENCE) ?: 0L) + 1L
    handle[CUSTOMIZE_HOME_SEQUENCE] = id
    handle[CUSTOMIZE_HOME] = id
}

@Composable
internal fun MainTabs(
    nav: NavHostController,
    entry: NavBackStackEntry,
    floating: Boolean,
    showFloatingSearch: Boolean,
    content: @Composable (MainTab, () -> Unit) -> Unit,
) {
    val size = ReVeneraBreakpoints.classify(LocalWindowInfo.current.containerDpSize.width)
    val compact = size == ReVeneraWindowClass.COMPACT
    // On resize, never pass the rail-only item to the compact bar, even for a single frame.
    var base by rememberSaveable { mutableIntStateOf(clampInitialPage(entry.toRoute<MainTabRoute>().index)) }
    var following by rememberSaveable { mutableStateOf(false) }
    val current by nav.currentBackStackEntryAsState()
    val handle = remember(entry) { entry.savedStateHandle }
    val request by remember(handle) { handle.getStateFlow<Long?>(CUSTOMIZE_HOME, null) }.collectAsState()
    val requested = current == entry && request != null
    val selected = when {
        requested -> MainTab.HOME
        following && !compact -> MainTab.FOLLOW
        else -> MainTab.fromIndex(base)
    }
    if (requested) SideEffect {
        following = false
        base = MainTab.HOME.index
    }
    // A leaving AnimatedContent can still publish or dispose. Give each visit its own slot.
    val homeActive = current == entry && selected == MainTab.HOME
    val actions = remember(entry, homeActive) { mutableStateOf<HomeEditActions?>(null) }
    val edit = actions.value
    val bridge = if (!homeActive) null else remember(actions, request) {
        HomeEditBridge(
            requestId = request,
            consume = { id ->
                if (handle.get<Long>(CUSTOMIZE_HOME) == id) handle[CUSTOMIZE_HOME] = null
            },
            publish = { actions.value = it },
        )
    }
    BackHandler(enabled = edit != null) {
        if (edit != null && !edit.saving) edit.onCancel()
    }
    if (compact && following) SideEffect { following = false }
    val select: (MainTab) -> Unit = { tab ->
        if (actions.value == null) {
            following = tab == MainTab.FOLLOW
            if (!following) base = tab.index
        }
    }
    val leaveFollow = { following = false }
    BackHandler(enabled = selected == MainTab.FOLLOW && current == entry, onBack = leaveFollow)

    val routeScope = LocalAnimatedVisibilityScope.current
    val holder = rememberSaveableStateHolder()
    val docked = compact && floating
    val dockInset = if (docked) with(LocalDensity.current) {
        val bottom = WindowInsets.navigationBars.getBottom(this)
        (bottom + 64.dp.roundToPx() + 2 * 4.dp.roundToPx()).toDp()
    } else 0.dp
    Row(Modifier.fillMaxSize()) {
        if (!compact && edit == null) {
            WideNavigation(
                windowClass = size,
                selectedTab = selected,
                onTabSelected = select,
                onSearch = { nav.openSearchWith(null, "", emptyList()) },
                onSettings = { nav.navigate(SettingsRoute) { launchSingleTop = true } },
            )
        }
        Scaffold(
            modifier = Modifier.weight(1f),
            contentWindowInsets = if (docked) {
                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
            } else WindowInsets.safeDrawing,
            containerColor = if (selected.usesLowSurface) MaterialTheme.colorScheme.surfaceContainerLow
                else MaterialTheme.colorScheme.surface,
            bottomBar = {
                if (!docked && edit != null) {
                    HomeEditBar(edit)
                } else if (compact && !floating) {
                    CompactNavigationBar(selected, false, showFloatingSearch, select, nav::openFlowerSearch)
                }
            },
        ) { padding ->
            val reduce = LocalReduceMotion.current
            val spatial = pixelSpatialSpec(IntOffset.VisibilityThreshold)
            val effects = effectsSpec<Float>()
            val sign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
            // The dock handles navigation bars separately. Nested scaffolds still need the IME.
            val contentInsets = if (docked) {
                Modifier.consumeWindowInsets(WindowInsets.safeDrawing.exclude(WindowInsets.ime)).imePadding()
            } else Modifier.consumeWindowInsets(padding)
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                AnimatedContent(
                    targetState = selected,
                    modifier = Modifier.fillMaxSize().padding(padding).then(contentInsets).clipToBounds(),
                    contentKey = { it.index },
                    transitionSpec = {
                        val direction = if (targetState.index > initialState.index) sign else -sign
                        val motion = when {
                            reduce -> EnterTransition.None togetherWith ExitTransition.None
                            !compact -> fadeIn(effects) togetherWith fadeOut(effects)
                            else -> {
                                val enter = slideInHorizontally(spatial) { it * direction / 2 }
                                val exit = slideOutHorizontally(spatial) { -it * direction / 2 }
                                (enter + fadeIn(effects)) togetherWith (exit + fadeOut(effects))
                            }
                        }
                        motion.using(null)
                    },
                    label = "MainTab",
                ) { tab ->
                    val guard = if (tab == selected) Modifier else Modifier
                        .clearAndSetSemantics { hideFromAccessibility() }
                        .focusProperties { canFocus = false }
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                            }
                        }
                    Box(Modifier.fillMaxSize().then(guard)) {
                        // Covers participate in route transitions, not the nested tab slide.
                        CompositionLocalProvider(
                            LocalAnimatedVisibilityScope provides if (tab == selected) routeScope else null,
                            LocalHomeEditBridge provides if (tab == MainTab.HOME) bridge else null,
                            LocalDockSearchShown provides (docked && showFloatingSearch),
                            LocalFloatingDockInset provides dockInset,
                        ) {
                            holder.SaveableStateProvider(tab.index) { content(tab, leaveFollow) }
                        }
                    }
                }
                if (docked && edit != null) {
                    HomeEditBar(edit)
                } else if (docked) {
                    CompactNavigationBar(selected, true, showFloatingSearch, select, nav::openFlowerSearch)
                }
            }
        }
    }
}

internal fun NavHostController.openFollow() {
    navigate(FollowRoute) { launchSingleTop = true }
}

internal fun NavHostController.consumePendingRoutes(pending: MutableList<IncomingRoute>) {
    while (pending.isNotEmpty()) {
        when (val route = pending.first()) {
            FollowRoute -> openFollow()
            is ComicDetailsRoute -> navigate(route)
            is SearchRoute -> {
                // A second delivery of the same text must start a fresh search even after edits.
                val replaceSearch = currentDestination?.hasRoute<SearchRoute>() == true
                navigate(route) {
                    if (replaceSearch) popUpTo<SearchRoute> { inclusive = true }
                }
            }
        }
        pending.removeAt(0)
    }
}

internal fun NavHostController.resumeBook(key: String, id: String) {
    navigate(ReaderRootRoute(key, id, resume = true))
}

internal fun NavHostController.openBook(key: String, id: String, title: String, cover: String, sharedKey: String) {
    if (key == SourceKeys.LOCAL) resumeBook(key, id)
    else navigate(ComicDetailsRoute(key, id, title, cover, sharedKey))
}

internal fun NavHostController.readFavorite(item: ImageFavoriteItem) {
    navigate(ReaderRootRoute(item.sourceKey, item.comicId, item.ep, item.page, favoriteEid = item.eid))
}

// Keep the source directory with this reader entry, out of the saved-state Bundle.
internal class ReaderSelection : ViewModel() {
    var book: ComicDetails? = null
}

internal val NavBackStackEntry.readerSelection: ReaderSelection
    get() = ViewModelProvider.create(this)[ReaderSelection::class]

internal fun NavHostController.readDetails(book: ComicDetails, point: ReadingPoint, eid: String?) {
    navigate(ReaderRootRoute(book.sourceKey, book.id, point.ep, point.page, point.chapterGroup, detailEid = eid.orEmpty()))
    checkNotNull(currentBackStackEntry).readerSelection.book = book
}

internal fun NavHostController.openReader(key: String, id: String, ep: Int, page: Int, group: Int?) {
    navigate(ReaderRootRoute(key, id, ep, page, group)) { launchSingleTop = true }
}

internal fun NavHostController.openCategory(key: String, name: String, param: String?, options: List<String>) {
    navigate(CategoryComicsRoute(key, name, param, options))
}

private suspend fun DownloadQueue.enqueueComic(request: ComicDownload) {
    val book = request.book
    when (request) {
        is ComicDownload.Images -> enqueueImages(
            book.sourceKey, book.id, book.title, book.cover, request.chapterIds.orEmpty(),
        )
        is ComicDownload.Archive -> enqueueArchive(book.sourceKey, book.id, book.title, request.url, book.cover)
    }
}

internal fun NavHostController.openSearchWith(key: String?, query: String, options: List<String>) {
    navigate(SearchRoute(key, query, options)) { launchSingleTop = true }
}

// Only this entry owns the flower's bounds. Shares and ordinary searches have no anchor.
private const val FLOWER_ORIGIN = "flowerOrigin"

internal fun NavHostController.openFlowerSearch(origin: Rect) {
    navigate(SearchRoute()) { launchSingleTop = true }
    currentBackStackEntry?.savedStateHandle?.set(FLOWER_ORIGIN, origin.toAndroidRectF())
}

@Composable
internal fun SearchTransition(
    nav: NavHostController,
    entry: NavBackStackEntry,
    content: @Composable () -> Unit,
) {
    val origin = remember(entry) { entry.savedStateHandle.get<RectF>(FLOWER_ORIGIN)?.toComposeRect() }
    if (origin == null || origin.isEmpty) {
        content()
        return
    }
    var progress by remember(entry) { mutableFloatStateOf(0f) }
    PredictiveBackHandler(enabled = nav.currentBackStackEntryAsState().value == entry) { events ->
        try {
            events.collect { progress = it.progress }
        } catch (cancelled: CancellationException) {
            progress = 0f
            throw cancelled
        }
        // The outgoing entry stays composed while NavHost finishes the pop.
        progress = 1f
        if (nav.currentBackStackEntry == entry) nav.popBackStack()
    }
    FlowerSearchTransition(origin, { progress }, Modifier.fillMaxSize(), content)
}

@Composable
fun ReVeneraAppShell(
    appearance: AppearanceSettings,
    downloads: DownloadQueue,
    nav: NavHostController,
    onLogoEasterEgg: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val dispatcher = LocalNavigationEventDispatcherOwner.current?.navigationEventDispatcher
    val isPredictiveBack = remember(dispatcher) { { dispatcher.backEdge() != null } }
    SharedTransitionLayout(modifier.fillMaxSize()) {
        CompositionLocalProvider(LocalSharedTransitionScope provides this, LocalPredictiveBack provides isPredictiveBack) {
            AppNavHost(appearance, downloads, nav, onLogoEasterEgg, dispatcher)
        }
    }
}

internal inline fun <reified T : Any> NavGraphBuilder.coverRoute(
    crossinline content: @Composable (NavBackStackEntry) -> Unit,
) {
    composable<T> { entry ->
        CompositionLocalProvider(LocalAnimatedVisibilityScope provides this) { content(entry) }
    }
}

@Composable
private fun AppNavHost(
    appearance: AppearanceSettings,
    downloads: DownloadQueue,
    nav: NavHostController,
    onLogoEasterEgg: (() -> Unit)?,
    dispatcher: NavigationEventDispatcher?,
) {
    // Only a fresh launch reads the legacy preference. Changes must not replace a live graph.
    val start = rememberSaveable { clampInitialPage(appearance.initialPage) }
    val settings by rememberUpdatedState(appearance)
    val reduce = LocalReduceMotion.current
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    val spatial = pixelSpatialSpec(IntOffset.VisibilityThreshold)
    val effects = effectsSpec<Float>()

    // Predictive back already carries the system gesture curve. Seek both tracks linearly.
    fun pageEnter(sign: Int, behind: Boolean = false, predictive: Boolean = false): EnterTransition {
        val slide = if (predictive) predictiveBackSpec<IntOffset>() else spatial
        val alpha = if (predictive) predictiveBackSpec<Float>() else effects
        return slideInHorizontally(slide) { sign * it / if (behind) 10 else 4 } +
            fadeIn(alpha, initialAlpha = if (behind) 0.8f else 0f)
    }

    fun pageExit(sign: Int, behind: Boolean = false, predictive: Boolean = false): ExitTransition {
        val slide = if (predictive) predictiveBackSpec<IntOffset>() else spatial
        val alpha = if (predictive) predictiveBackSpec<Float>() else effects
        return slideOutHorizontally(slide) { sign * it / if (behind) 10 else 4 } +
            fadeOut(alpha, targetAlpha = if (behind) 0.8f else 0f)
    }

    // AnimatedContent can reuse the push callbacks when a back gesture interrupts entry.
    // Resolve the edge on invocation, and only for the exact reverse of the live stack pair.
    fun AnimatedContentTransitionScope<NavBackStackEntry>.interruptedBackEdge() =
        dispatcher.backEdge()?.takeIf {
            initialState === nav.currentBackStackEntry && targetState === nav.previousBackStackEntry
        }

    fun AnimatedContentTransitionScope<NavBackStackEntry>.previewEnter(edge: Int) =
        if (reduce || initialState.isFlower) EnterTransition.None
        else pageEnter(-edgeDirection(edge), behind = true, predictive = true)

    fun AnimatedContentTransitionScope<NavBackStackEntry>.previewExit(edge: Int) =
        if (reduce || initialState.isFlower) ExitTransition.None
        else pageExit(edgeDirection(edge), predictive = true)

    val openReader = nav::openReader
    val openCategory = nav::openCategory
    val openSearchWith = nav::openSearchWith
    val openSources = { nav.navigate(SourcesRoute) { launchSingleTop = true } }
    val openDebug = { nav.navigate(DebugEvaluatorRoute) { launchSingleTop = true } }
    val onBack: () -> Unit = { nav.popBackStack() }

    NavHost(
        nav, startDestination = MainTabRoute(start),
        modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface),
        enterTransition = {
            interruptedBackEdge()?.let { previewEnter(it) }
                ?: if (reduce || targetState.isFlower) EnterTransition.None else pageEnter(direction)
        },
        exitTransition = {
            interruptedBackEdge()?.let { previewExit(it) }
                ?: if (reduce || targetState.isFlower) ExitTransition.None else pageExit(-direction, behind = true)
        },
        popEnterTransition = {
            if (reduce || initialState.isFlower) EnterTransition.None else pageEnter(-direction, behind = true)
        },
        popExitTransition = {
            if (reduce || initialState.isFlower) ExitTransition.None else pageExit(direction)
        },
        predictivePopEnterTransition = { edge -> previewEnter(edge) },
        predictivePopExitTransition = { edge -> previewExit(edge) },
    ) {
        coverRoute<MainTabRoute> { entry ->
            MainTabs(nav, entry, settings.floatingBar, settings.floatingBarSearch) { tab, leaveFollow ->
                when (tab) {
                    MainTab.HOME -> HomeRoute(
                        onOpenComic = nav::openBook,
                        onResumeComic = openReader,
                        onOpenLibrary = { nav.navigate(LibraryRoute) },
                        onOpenFollow = nav::openFollow,
                        onOpenImageFavorites = { nav.navigate(ImageFavoritesRoute) },
                        onOpenHistory = { nav.navigate(HistoryRoute) },
                        onOpenSources = openSources,
                        onOpenSourceAccount = { key -> nav.navigate(SourceDetailRoute(key)) { launchSingleTop = true } },
                        onOpenSearch = { openSearchWith(null, "", emptyList()) },
                        onOpenSettings = { nav.navigate(SettingsRoute) },
                        onLogoEasterEgg = onLogoEasterEgg,
                    )
                    MainTab.FAVORITES -> FavoritesRoute(nav::openBook, openReader)
                    MainTab.EXPLORE -> ExploreRoute(nav::openBook, openCategory, openSearchWith)
                    MainTab.CATEGORIES -> CategoriesRoute(openCategory, openSearchWith)
                    MainTab.FOLLOW -> FollowScreen(onBack = leaveFollow, onOpenComic = nav::openBook)
                }
            }
        }
        coverRoute<LibraryRoute> {
            LibraryScreen(onBack, nav::resumeBook, onOpenDownloads = { nav.navigate(DownloadsRoute) })
        }
        coverRoute<ImageFavoritesRoute> { ImageFavoritesScreen(onBack, nav::readFavorite) }
        composable<DownloadsRoute> { DownloadsScreen(onBack) }
        coverRoute<FollowRoute> { FollowScreen(onBack = onBack, onOpenComic = nav::openBook) }
        coverRoute<HistoryRoute> { HistoryScreen(onBack, nav::openBook, openReader) }
        coverRoute<CategoryComicsRoute> { entry ->
            val route = entry.toRoute<CategoryComicsRoute>()
            CategoryScreen(
                route.sourceKey, route.category, route.param, onBack, nav::openBook,
                initialOptions = route.options,
            )
        }
        coverRoute<SearchRoute> { entry ->
            val route = entry.toRoute<SearchRoute>()
            SearchTransition(nav, entry) {
                SearchScreen(
                    onBack, nav::openBook, route.sourceKey, route.query,
                    initialOptions = route.options, sharedText = route.sharedText,
                )
            }
        }
        coverRoute<ComicDetailsRoute> { entry ->
            val route = entry.toRoute<ComicDetailsRoute>()
            DetailsScreen(
                sourceKey = route.sourceKey,
                comicId = route.comicId,
                onBack = onBack,
                onOpenReader = nav::readDetails,
                onOpenComic = nav::openBook,
                onSearchTag = openSearchWith,
                onOpenCategory = openCategory,
                onDownload = downloads::enqueueComic,
                initialTitle = route.title,
                initialCoverUrl = route.coverUrl,
                sharedKey = route.sharedKey,
            )
        }
        composable<ReaderRootRoute> { entry ->
            val route = entry.toRoute<ReaderRootRoute>()
            val activity = checkNotNull(LocalActivity.current)
            ReaderRoute(
                sourceKey = route.sourceKey,
                comicId = route.comicId,
                ep = route.ep,
                page = route.page,
                chapterGroup = route.chapterGroup,
                onBack = onBack,
                resume = route.resume,
                favoriteEid = route.favoriteEid,
                detailEid = route.detailEid,
                initialDetails = route.detailEid?.let { entry.readerSelection.book },
                share = { mime, write -> ReaderShareProvider.share(activity, mime, write) },
            )
        }
        coverRoute<SettingsRoute> { entry ->
            SettingsScreen(
                onBack = onBack, onOpenSources = openSources, onOpenDebug = openDebug,
                onOpenSection = { id -> nav.navigate(SettingsSectionRoute(id)) { launchSingleTop = true } },
                onCustomizeHome = { nav.customizeHome(entry) },
            )
        }
        coverRoute<SettingsSectionRoute> { entry ->
            val owner = remember(nav, entry) {
                runCatching { nav.getBackStackEntry<SettingsRoute>() }.getOrNull()
            }
            if (owner == null) {
                // A restored orphan must not replace a newer destination during exit or back preview.
                val current by nav.currentBackStackEntryAsState()
                LaunchedEffect(current) {
                    if (nav.currentBackStackEntry == entry) {
                        nav.navigate(SettingsRoute) {
                            popUpTo<SettingsSectionRoute> { inclusive = true }
                            launchSingleTop = true
                        }
                    }
                }
            } else {
                SettingsSectionScreen(
                    sectionId = entry.toRoute<SettingsSectionRoute>().sectionId,
                    settingsOwner = owner, onBack = onBack, onOpenSources = openSources, onOpenDebug = openDebug,
                    onCustomizeHome = { nav.customizeHome(entry) },
                )
            }
        }
        composable<SourcesRoute> {
            SourcesScreen(
                onBack = onBack,
                onOpenCatalog = { address ->
                    nav.navigate(SourceCatalogRoute(address)) { launchSingleTop = true }
                },
                onOpenSource = { key ->
                    nav.navigate(SourceDetailRoute(key)) { launchSingleTop = true }
                },
                onOpenDebug = openDebug,
            )
        }
        composable<SourceCatalogRoute> { entry ->
            SourceCatalogScreen(
                address = entry.toRoute<SourceCatalogRoute>().address,
                onBack = onBack,
            )
        }
        composable<SourceDetailRoute> { entry ->
            SourceDetailScreen(
                sourceKey = entry.toRoute<SourceDetailRoute>().sourceKey,
                onBack = onBack,
            )
        }
        composable<DebugEvaluatorRoute> {
            DebugEvaluatorScreen(onBack = onBack)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun CompactNavigationBar(
    selectedTab: MainTab,
    floating: Boolean,
    showFloatingSearch: Boolean,
    onTabSelected: (MainTab) -> Unit,
    onSearch: (Rect) -> Unit,
) {
    if (!floating) {
        val haptics = LocalReVeneraHaptics.current
        ShortNavigationBar {
            MainTab.compactTabs.forEach { tab ->
                val selected = selectedTab == tab
                ShortNavigationBarItem(
                    selected = selected,
                    onClick = {
                        if (!selected) {
                            haptics.select()
                            onTabSelected(tab)
                        }
                    },
                    icon = { Icon(tab.icon(selected), tab.title) },
                    label = { Text(tab.title) },
                    modifier = Modifier.pressFeedback(),
                )
            }
        }
    } else {
        FloatingNavigation(
            tabs = MainTab.compactTabs,
            selected = selectedTab,
            onSelect = onTabSelected,
            label = MainTab::title,
            shape = { tab ->
                when (tab) {
                    MainTab.HOME -> MaterialShapes.Cookie12Sided
                    MainTab.FAVORITES -> MaterialShapes.Square
                    MainTab.EXPLORE -> MaterialShapes.Sunny
                    MainTab.CATEGORIES -> MaterialShapes.Clover4Leaf
                    MainTab.FOLLOW -> error("Follow is only available on the rail")
                }
            },
            onSearch = if (showFloatingSearch) onSearch else null,
        ) { tab, selected -> Icon(tab.icon(selected), null) }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun WideNavigation(
    windowClass: ReVeneraWindowClass,
    selectedTab: MainTab,
    onTabSelected: (MainTab) -> Unit,
    onSearch: () -> Unit,
    onSettings: () -> Unit,
) {
    val expanded = windowClass == ReVeneraWindowClass.EXPANDED
    val state = rememberWideNavigationRailState(
        initialValue = if (expanded) WideNavigationRailValue.Expanded
        else WideNavigationRailValue.Collapsed,
    )
    val haptics = LocalReVeneraHaptics.current
    WideNavigationRail(
        modifier = Modifier.fillMaxHeight().width(ReVeneraBreakpoints.railWidth(windowClass)),
        state = state,
        windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical),
        content = {
            @Composable
            fun RailItem(title: String, icon: ImageVector, selected: Boolean = false, onClick: () -> Unit) {
                WideNavigationRailItem(
                    selected = selected,
                    onClick = {
                        if (!selected) {
                            haptics.select()
                            onClick()
                        }
                    },
                    icon = { Icon(icon, title) },
                    label = { Text(title) },
                    railExpanded = expanded,
                    modifier = Modifier.pressFeedback(),
                )
            }
            // Measure header, spacer and actions within a single inset-constrained height.
            Column(
                Modifier.fillMaxHeight().verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (expanded) {
                    Text(
                        "ReVenera", style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    )
                } else {
                    Icon(Icons.Rounded.Home, "ReVenera", Modifier.padding(vertical = 12.dp))
                }
                MainTab.entries.forEach { tab ->
                    val selected = selectedTab == tab
                    RailItem(tab.title, tab.icon(selected), selected) { onTabSelected(tab) }
                }
                Spacer(Modifier.weight(1f))
                RailItem("搜索", Icons.Outlined.Search, onClick = onSearch)
                RailItem("设置", Icons.Outlined.Settings, onClick = onSettings)
            }
        },
    )
}

private fun MainTab.icon(selected: Boolean): ImageVector = when (this) {
    MainTab.HOME -> if (selected) Icons.Rounded.Home else Icons.Outlined.Home
    MainTab.FAVORITES -> if (selected) NavigationIcons.Bookmarks else NavigationIcons.BookmarksOutline
    MainTab.EXPLORE -> if (selected) NavigationIcons.Explore else NavigationIcons.ExploreOutline
    MainTab.CATEGORIES -> if (selected) NavigationIcons.Category else NavigationIcons.CategoryOutline
    MainTab.FOLLOW -> Icons.Outlined.Notifications
}
