package com.github.gwx90.revenera.feature.favorites.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.gwx90.revenera.core.common.text.EhTagAssetLoader
import com.github.gwx90.revenera.core.common.text.OpenCcConverter
import com.github.gwx90.revenera.core.datastore.ImplicitDataStore
import com.github.gwx90.revenera.core.model.ImageFavoriteItem
import com.github.gwx90.revenera.feature.library.ui.UndoAnchor
import dagger.Lazy
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

@HiltViewModel
internal class ImageFavoriteViewModel @Inject constructor(
    private val store: ImageFavoriteStore,
    private val preferences: ImplicitDataStore,
    converter: Lazy<OpenCcConverter>,
    val media: ImageFavoriteMedia,
    val tagLoader: EhTagAssetLoader,
) : ViewModel() {
    val removal = store.removal
    val query = MutableStateFlow("")
    val drill = MutableStateFlow<ImageBar?>(null)
    private val events = Channel<String>(Channel.BUFFERED)
    val messages = events.receiveAsFlow()

    private val filter = combine(preferences.data, query, drill) { settings, text, bar ->
        ImageFilter(
            ImageOrder.entries.find { it.code == settings.imageFavoritesSort } ?: ImageOrder.Title,
            settings.imageFavoritesNumberFilter, settings.imageFavoritesTimeFilter, text, bar,
        )
    }
    val state = combine(store.groups, removal.hidden, filter) { groups, hidden, options ->
        options to options.apply(groups, hidden, System.currentTimeMillis()) { converter.get().normalizeSearch(it) }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun remember(filter: ImageFilter) = viewModelScope.launch {
        preferences.update {
            it.copy(
                imageFavoritesSort = filter.order.code,
                imageFavoritesTimeFilter = filter.range,
                imageFavoritesNumberFilter = filter.minimum,
            )
        }
    }

    fun remove(items: List<ImageFavoriteItem>, timeout: Long, anchor: UndoAnchor? = null) = store.stageRemoval(items, timeout, anchor = anchor)

    fun save(title: String, item: ImageFavoriteItem) = viewModelScope.launch {
        try {
            media.save(title, item)
            events.send("原图已保存到相册")
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            events.send("无法保存原图，请检查图片来源及可用空间")
        }
    }
}
