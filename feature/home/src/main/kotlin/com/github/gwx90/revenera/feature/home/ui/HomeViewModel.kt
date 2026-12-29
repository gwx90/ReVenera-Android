package com.github.gwx90.revenera.feature.home.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.gwx90.revenera.core.common.text.EhTagAssetLoader
import com.github.gwx90.revenera.core.common.text.EhTagTranslator
import com.github.gwx90.revenera.core.database.dao.ImageFavoriteDao
import com.github.gwx90.revenera.core.database.dao.LocalComicDao
import com.github.gwx90.revenera.core.database.repository.HistoryRepository
import com.github.gwx90.revenera.core.database.repository.LocalFavoritesRepository
import com.github.gwx90.revenera.core.datastore.AppSettings
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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
    val loading: Boolean = true,
    val recent: List<HistoryRecord> = emptyList(),
    val historyCount: Int = 0,
    val localCount: Int = 0,
    val imageFavoriteCount: Int = 0,
    val followUnreadCount: Int = 0,
    val sourceNames: List<String> = emptyList(),
    val sourceUpdates: Int = 0,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
) {
    val lastRead: HistoryRecord? get() = recent.firstOrNull()
    val ready: Boolean get() = !loading && sourcesReady && dailyCacheChecked
    val sourceCount: Int get() = sourceNames.size
}

/** Dashboard: continue reading, live counts and the theme switch. */
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val manager: ComicSourceManager,
    private val history: HistoryRepository,
    private val favorites: LocalFavoritesRepository,
    private val settings: AppSettingsStore,
    private val recommendations: DailyRecommendations,
    local: LocalComicDao,
    images: ImageFavoriteDao,
    tagAssets: EhTagAssetLoader,
) : ViewModel() {
    private val _state = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = _state.asStateFlow()

    private data class SourceSnapshot(val sources: List<ComicSource>, val names: Map<String, String>)

    private val dailyCheck = Mutex()
    private var sourceSnapshot: SourceSnapshot? = null
    private var dailyJob: Job? = null
    private var feedKey: String? = null
    private var blockedWords: List<String> = emptyList()

    init {
        // Never wait for the dictionary on the dashboard's cache or first-render path.
        viewModelScope.launch {
            state.map { if (it.ready) it.dailyLabels?.preload else null }.distinctUntilChanged()
                .collectLatest { variant ->
                    val translator = variant?.let {
                        tagAssets.peek(it) ?: tagAssets.prewarm(this, it).await().getOrNull()
                    }
                    _state.update { it.copy(translator = translator) }
                }
        }
        viewModelScope.launch { checkLocal { syncSources() } }
        viewModelScope.launch {
            combine(history.observeRecent(3), history.observeCount()) { recent, count ->
                recent to count
            }.collect { (recent, count) ->
                _state.update { it.copy(loading = false, recent = recent, historyCount = count) }
            }
        }
        viewModelScope.launch {
            combine(
                local.observeCount(),
                images.observeCount(),
                favorites.observeUnreadCount(settings.settings.map { it.followUpdatesFolder }),
                ::Triple,
            ).collect { (localCount, imageCount, unread) ->
                _state.update {
                    it.copy(localCount = localCount, imageFavoriteCount = imageCount, followUnreadCount = unread)
                }
            }
        }
        viewModelScope.launch {
            settings.settings.collect { appSettings ->
                _state.update { it.copy(themeMode = appSettings.themeMode) }
            }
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
        }
    }

    // Called under dailyCheck. A replaced script has a new instance even at the same key/version.
    private suspend fun syncSources(): SourceSnapshot {
        sourceSnapshot?.let { if (manager.all() == it.sources) return it }
        while (true) {
            val sources = withContext(Dispatchers.IO) { manager.initialize() }
            val (names, updates) = withContext(Dispatchers.Default) {
                sources.associate { it.key to it.name } to manager.availableUpdates().size
            }
            currentCoroutineContext().ensureActive()
            if (manager.all() != sources) continue
            val values = names.values.toList()
            val current = state.value
            if (!current.sourcesReady || current.sourceNames != values || current.sourceUpdates != updates) {
                _state.update { it.copy(sourcesReady = true, sourceNames = values, sourceUpdates = updates) }
            }
            return SourceSnapshot(sources, names).also { sourceSnapshot = it }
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
            checkDaily()
        }
    }

    private suspend fun dailySettings(installed: Set<String>): AppSettings {
        val prefs = settings.current()
        val saved = prefs.dailyRecommendations
        val valid = saved.sources.filter { it in installed }
        if (valid == saved.sources) return prefs

        // An empty selection means all installed sources. Preserve a newer edit made during refresh.
        settings.update { current ->
            if (current.dailyRecommendations == saved) current.copy(dailyRecommendations = saved.copy(sources = valid))
            else current
        }
        return settings.current()
    }

    /** Serialize only the signature check. A same-day resume cannot displace a pending shuffle. */
    internal fun checkDaily(changeBatch: Boolean = false, day: LocalDate = LocalDate.now()): Job =
        viewModelScope.launch {
            val job = coroutineContext.job
            while (true) {
                val (feed, previous, snapshot) = checkLocal {
                    val installed = syncSources()
                    val sources = installed.sources
                    val prefs = dailySettings(installed.names.keys)
                    val language = effectiveLanguage(prefs.language)
                    val names = sources.associate { it.key to it.translate(it.name, language) }
                    val selection = prefs.dailyRecommendations
                    val feed = withContext(Dispatchers.IO) { dailyFeed(sources, prefs, day) }
                    val current = state.value
                    val same = feedKey == feed.cacheKey && selection == current.dailySelection &&
                        blockedWords == prefs.blockedWords && names == current.dailySources
                    val labels = if (same) current.dailyLabels else withContext(Dispatchers.Default) {
                        DailyLabels(sources, language)
                    }
                    ensureActive()
                    if (manager.all() != sources) continue
                    if (!changeBatch && same && dailyJob?.isCancelled != true) return@launch

                    if (dailyJob !== job) dailyJob?.cancel()
                    dailyJob = job
                    feedKey = feed.cacheKey
                    blockedWords = prefs.blockedWords
                    val previous = if (same) current.daily else emptyList()
                    _state.update {
                        it.copy(
                            dailySources = names, sourceNames = names.values.toList(), dailyLabels = labels,
                            dailyTags = labels?.tags.orEmpty(), dailySelection = selection,
                            dailyLoading = selection.enabled, daily = previous,
                        )
                    }
                    Triple(feed, previous, installed)
                } ?: run {
                    // A failed metadata check must not hide installed sources or finish another request.
                    if (dailyJob?.isActive != true || dailyJob === job) {
                        val names = manager.all().map { it.name }
                        _state.update {
                            it.copy(sourceNames = names, sourcesReady = true, dailyCacheChecked = true, dailyLoading = false)
                        }
                    }
                    return@launch
                }

                fun currentSources() = snapshot === sourceSnapshot && manager.all() == snapshot.sources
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
