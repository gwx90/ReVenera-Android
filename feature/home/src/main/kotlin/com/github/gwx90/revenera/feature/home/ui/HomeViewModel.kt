package com.github.gwx90.revenera.feature.home.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.gwx90.revenera.core.common.text.EhTagAssetLoader
import com.github.gwx90.revenera.core.common.text.EhTagTranslator
import com.github.gwx90.revenera.core.database.dao.ImageFavoriteDao
import com.github.gwx90.revenera.core.database.dao.LocalComicDao
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.database.repository.LocalFavoritesRepository
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.model.DailySelection
import com.github.gwx90.revenera.core.model.HistoryRecord
import com.github.gwx90.revenera.core.model.ThemeMode
import com.github.gwx90.revenera.feature.details.data.effectiveLanguage
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class HomeUiState(
    val daily: List<Comic> = emptyList(),
    val dailySelection: DailySelection = DailySelection.DEFAULT,
    val dailyLoading: Boolean = false,
    val dailyBatch: Int = 0,
    val selectedDailyKey: Pair<String, String>? = null,
    val dailySources: Map<String, String> = emptyMap(),
    val dailyTags: List<String> = emptyList(),
    val dailyLabels: DailyLabels? = null,
    val translator: EhTagTranslator? = null,
    val sourcesReady: Boolean = false,
    val dailyCacheChecked: Boolean = false,
    val recent: List<HistoryRecord> = emptyList(),
    val historyCount: Int = 0,
    val localCount: Int = 0,
    val imageFavoriteCount: Int = 0,
    val followUnreadCount: Int = 0,
    val installedSources: Map<String, String> = emptyMap(),
    val allSourcesDisabled: Boolean = false,
    val sourceUpdates: Int = 0,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
) {
    val lastRead: HistoryRecord? get() = recent.firstOrNull()
    val sourceNames: List<String> get() = installedSources.values.toList()
    val sourceCount: Int get() = installedSources.size
}

/** Cold database flows. Reading progress and shortcut counters can become available independently. */
internal data class HomeDataStreams(
    val recent: Flow<List<HistoryRecord>>,
    val historyCount: Flow<Int>,
    val localCount: Flow<Int>,
    val imageCount: Flow<Int>,
    val followUnread: Flow<Int>,
) {
    @Inject constructor(
        history: HistoryRepository,
        local: LocalComicDao,
        images: ImageFavoriteDao,
        favorites: LocalFavoritesRepository,
        settings: AppSettingsStore,
    ) : this(
        history.observeRecent(3), history.observeCount(), local.observeCount(), images.observeCount(),
        favorites.observeUnreadCount(settings.settings.map { it.followUpdatesFolder }),
    )
}

/** Dashboard: continue reading, live counts and the theme switch. */
@HiltViewModel
class HomeViewModel @Inject internal constructor(
    private val manager: ComicSourceManager,
    data: HomeDataStreams,
    private val settings: AppSettingsStore,
    private val recommendations: DailyRecommendations,
    tagAssets: EhTagAssetLoader,
    implicit: ImplicitDataStore,
    internal val catalog: HomeModuleCatalog,
) : ViewModel() {
    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state.asStateFlow()
    internal val layout = HomeLayoutEditor(catalog, implicit, viewModelScope)
    internal val packages = HomePackageRuntime(manager, implicit, catalog.packages, layout.state, viewModelScope)
    internal val sourceMenu = HomeSourceSelection(manager, implicit, viewModelScope) { checkDaily(settledDisabled = it) }

    private val requiredData = layout.state
        .filter { it.saved != null || it.readFailed }
        .map { it.registry to it.saved }
        .distinctUntilChanged()
        .map { (registry, saved) -> saved?.let(registry::requiredData).orEmpty() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    internal val dailyEnabled = enabled(HomeData.DAILY)

    private val dailyCheck = Mutex()
    private var sourceSnapshot: List<ComicSource>? = null
    private var preparingDaily: Job? = null
    private var dailyJob: Job? = null
    private var feedKey: String? = null
    private var blockedWords: List<String> = emptyList()

    init {
        // Never wait for the dictionary on the dashboard's cache or first-render path.
        viewModelScope.launch {
            state.map { if (it.dailyCacheChecked) it.dailyLabels?.preload else null }.distinctUntilChanged()
                .collectLatest { variant ->
                    val translator = variant?.let {
                        tagAssets.peek(it) ?: tagAssets.prewarm(this, it).await().getOrNull()
                    }
                    _state.update { it.copy(translator = translator) }
                }
        }
        viewModelScope.launch { checkLocal { syncSources() } }
        observe(HomeData.RECENT, data.recent, emptyList()) { copy(recent = it) }
        observe(HomeData.HISTORY_COUNT, data.historyCount, 0) { copy(historyCount = it) }
        observe(HomeData.LOCAL_COUNT, data.localCount, 0) { copy(localCount = it) }
        observe(HomeData.IMAGE_COUNT, data.imageCount, 0) { copy(imageFavoriteCount = it) }
        observe(HomeData.FOLLOW_UNREAD, data.followUnread, 0) { copy(followUnreadCount = it) }
        viewModelScope.launch {
            dailyEnabled.collect { if (!it) stopDaily() }
        }
        viewModelScope.launch {
            settings.settings.collect { appSettings ->
                packages.updateBlockedWords(appSettings.blockedWords)
                _state.update { it.copy(themeMode = appSettings.themeMode) }
            }
        }
    }

    private fun enabled(data: HomeData) = requiredData.filterNotNull()
        .map { data in it }.distinctUntilChanged()

    private fun <T> observe(
        data: HomeData, values: Flow<T>, empty: T, publish: HomeUiState.(T) -> HomeUiState,
    ) = viewModelScope.launch {
        enabled(data).collectLatest { active ->
            if (active) {
                values.collect { value ->
                    currentCoroutineContext().ensureActive()
                    _state.update { it.publish(value) }
                }
            } else {
                _state.update { it.publish(empty) }
            }
        }
    }

    private fun stopDaily() {
        preparingDaily?.cancel()
        dailyJob?.cancel()
        dailyJob = null
        feedKey = null
        blockedWords = emptyList()
        _state.update {
            it.copy(
                daily = emptyList(), dailySelection = DailySelection.DEFAULT, dailyLoading = false,
                dailyCacheChecked = false, selectedDailyKey = null, dailySources = emptyMap(),
                dailyTags = emptyList(), dailyLabels = null, translator = null,
            )
        }
    }

    // A failed preload is retried by ON_RESUME. Only checkDaily owns the initial cache decision.
    private suspend inline fun <T> checkLocal(block: () -> T): T? = dailyCheck.withLock {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        } finally {
            preparingDaily = null
        }
    }

    // Called under dailyCheck. A replaced script has a new instance even at the same key/version.
    private suspend fun syncSources(): List<ComicSource> {
        sourceSnapshot?.let { if (manager.all() == it) return it }
        while (true) {
            val sources = withContext(Dispatchers.IO) { manager.initialize() }
            val (values, updates) = withContext(Dispatchers.Default) {
                sources.associate { it.key to it.name } to manager.availableUpdates().size
            }
            currentCoroutineContext().ensureActive()
            if (manager.all() != sources) continue
            val current = state.value
            if (!current.sourcesReady || current.installedSources != values || current.sourceUpdates != updates) {
                _state.update { it.copy(sourcesReady = true, installedSources = values, sourceUpdates = updates) }
            }
            return sources.also { sourceSnapshot = it }
        }
    }

    internal fun selectPoster(batch: Int, key: Pair<String, String>) {
        _state.update { state ->
            if (batch != state.dailyBatch || state.selectedDailyKey == key ||
                state.daily.none { it.sourceKey == key.first && it.id == key.second }
            ) state
            else state.copy(selectedDailyKey = key)
        }
    }

    fun selectDaily(selection: DailySelection) {
        viewModelScope.launch {
            settings.update { it.copy(dailyRecommendations = selection) }
            ensureActive()
            checkDaily()
        }
    }

    /** Serialize only the signature check. A same-day resume cannot displace a pending shuffle. */
    internal fun checkDaily(
        changeBatch: Boolean = false,
        day: LocalDate = LocalDate.now(),
        settledDisabled: Set<String>? = null,
    ): Job =
        viewModelScope.launch {
            val job = coroutineContext.job
            val requestedDaily = dailyEnabled.first()
            // A new menu session may open before the last dismissal finishes loading metadata.
            fun deferUntilClose() = settledDisabled == null && sourceMenu.deferRefreshIfActive()
            while (true) {
                val (feed, previous, snapshot) = checkLocal {
                    if (deferUntilClose()) return@launch
                    val disabled = settledDisabled ?: sourceMenu.readDisabled()
                    val sources = syncSources()
                    // A manager snapshot can be partial. Never normalize stored preferences against it.
                    val prefs = settings.current()
                    if (deferUntilClose()) return@launch
                    val language = effectiveLanguage(prefs.language)
                    val names = sources.associate { it.key to it.translate(it.name, language) }
                    val noneEnabled = names.isNotEmpty() && names.keys.all { it in disabled }
                    // The host still needs the catalog, but no login checks, labels or cache access.
                    if (!requestedDaily || HomeData.DAILY !in requiredData.value.orEmpty()) {
                        _state.update { it.copy(installedSources = names, allSourcesDisabled = noneEnabled) }
                        return@launch
                    }
                    preparingDaily = job
                    val selection = prefs.dailyRecommendations
                    val feed = withContext(Dispatchers.IO) { dailyFeed(sources, prefs, day, disabled) }
                    val current = state.value
                    val same = feedKey == feed.cacheKey && selection == current.dailySelection &&
                        blockedWords == prefs.blockedWords && names == current.dailySources
                    val labels = if (same) current.dailyLabels else withContext(Dispatchers.Default) {
                        DailyLabels(sources, language)
                    }
                    ensureActive()
                    if (deferUntilClose()) return@launch
                    if (manager.all() != sources) continue
                    // Keep the card underneath the menu still until the last write has settled.
                    if (!changeBatch && same && dailyJob?.isCancelled != true) {
                        _state.update { it.copy(installedSources = names, allSourcesDisabled = noneEnabled) }
                        return@launch
                    }

                    if (dailyJob !== job) dailyJob?.cancel()
                    dailyJob = job
                    feedKey = feed.cacheKey
                    blockedWords = prefs.blockedWords
                    val previous = if (same) current.daily else emptyList()
                    _state.update {
                        it.copy(
                            installedSources = names, allSourcesDisabled = noneEnabled,
                            dailySources = names, dailyLabels = labels,
                            dailyTags = labels?.tags.orEmpty(), dailySelection = selection,
                            dailyLoading = feed.sources.isNotEmpty(), daily = previous,
                        )
                    }
                    Triple(feed, previous, sources)
                } ?: run {
                    // A failed metadata check must not hide installed sources or finish another request.
                    if (dailyJob?.isActive != true || dailyJob === job) {
                        val names = manager.all().associate { it.key to it.name }
                        _state.update {
                            it.copy(
                                installedSources = names, sourcesReady = true, dailyLoading = false,
                                dailyCacheChecked = HomeData.DAILY in requiredData.value.orEmpty(),
                            )
                        }
                    }
                    return@launch
                }

                fun currentSources() = snapshot === sourceSnapshot && manager.all() == snapshot
                val books = try {
                    recommendations.load(feed, previous) {
                        if (!state.value.dailyCacheChecked) withContext(Dispatchers.Main.immediate) {
                            ensureActive()
                            if (dailyJob === job && currentSources()) {
                                _state.update { it.copy(dailyCacheChecked = true) }
                            }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    ensureActive()
                    previous
                }
                ensureActive()
                if (dailyJob !== job) return@launch
                // Retry a replaced script in this job so cancellation and join cover the entire refresh.
                if (!currentSources()) {
                    feedKey = null
                    continue
                }
                publishDaily(books, changeBatch)
                return@launch
            }
        }

    private fun publishDaily(books: List<Comic>, changeBatch: Boolean) {
        _state.update { old ->
            val selected = old.selectedDailyKey.takeUnless { changeBatch && books != old.daily }
            val target = books.firstOrNull { it.sourceKey == selected?.first && it.id == selected.second }
                ?: books.firstOrNull()
            old.copy(
                daily = books,
                dailyCacheChecked = true,
                dailyLoading = false,
                dailyBatch = if (books == old.daily) old.dailyBatch else old.dailyBatch + 1,
                selectedDailyKey = target?.let { it.sourceKey to it.id },
            )
        }
    }

    /** The dashboard resolves system mode to the palette currently on screen. */
    fun toggleTheme(dark: Boolean = state.value.themeMode == ThemeMode.DARK) {
        setThemeMode(if (dark) ThemeMode.LIGHT else ThemeMode.DARK)
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { settings.setThemeMode(mode) }
    }
}
