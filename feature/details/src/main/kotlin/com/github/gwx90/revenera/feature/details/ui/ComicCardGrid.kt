@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.details.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.compose.AsyncImage
import com.github.gwx90.revenera.core.designsystem.ComicGridSpec
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.OpenComic
import com.github.gwx90.revenera.core.designsystem.ReVeneraLoadingIndicator
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenu
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenuOption
import com.github.gwx90.revenera.core.designsystem.ReVeneraRadii
import com.github.gwx90.revenera.core.designsystem.ReVeneraSourceBadge
import com.github.gwx90.revenera.core.designsystem.ReVeneraTagButton
import com.github.gwx90.revenera.core.designsystem.pressFeedback
import com.github.gwx90.revenera.core.designsystem.sharedComicCover
import com.github.gwx90.revenera.core.designsystem.sharedCoverKey
import com.github.gwx90.revenera.core.image.ComicImage
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.feature.details.data.OptionGroup
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ComicImageLoaderEntryPoint {
    fun imageLoader(): ImageLoader
}

/** The app wide Coil loader, which knows the ComicImage fetcher and disk cache. */
@Composable
fun rememberComicImageLoader(): ImageLoader {
    val context = LocalContext.current
    return remember(context) {
        EntryPointAccessors.fromApplication(
            context.applicationContext,
            ComicImageLoaderEntryPoint::class.java,
        ).imageLoader()
    }
}

@Composable
fun ComicCover(
    url: String,
    sourceKey: String,
    comicId: String,
    modifier: Modifier = Modifier,
    thumbnail: Boolean = true,
    cornerRadius: Dp = ReVeneraRadii.DetailedComicCover,
) {
    AsyncImage(
        model = ComicImage(url = url, sourceKey = sourceKey, comicId = comicId, thumbnail = thumbnail),
        contentDescription = null,
        imageLoader = rememberComicImageLoader(),
        contentScale = ContentScale.Crop,
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    )
}

/** Keep each dropdown anchored to its chip in either a Row or a FlowRow. */
@Composable
fun ComicOptionChips(
    groups: List<OptionGroup>,
    selection: List<String>,
    onSelect: (Int, String) -> Unit,
    highlightSelection: Boolean = false,
    translate: (String) -> String = { it },
) {
    groups.forEachIndexed { index, group ->
        if (group.options.size <= 1) return@forEachIndexed
        val value = selection.getOrNull(index)
        var open by remember(group, value) { mutableStateOf(false) }
        Box {
            val label = group.options[value] ?: group.label
            ReVeneraTagButton(
                label = translate(label), onClick = { open = true }, emphasized = highlightSelection,
                trailingIcon = {
                    Icon(Icons.Filled.KeyboardArrowDown, null, Modifier.size(ButtonDefaults.ExtraSmallIconSize))
                },
            )
            ReVeneraMenu(expanded = open, onDismissRequest = { open = false }) {
                group.options.forEach { (key, name) ->
                    ReVeneraMenuOption(
                        text = translate(name),
                        selected = key == value,
                        onClick = {
                            open = false
                            onSelect(index, key)
                        },
                    )
                }
            }
        }
    }
}

@Composable
fun ComicGridFooter(loadingMore: Boolean, hasMore: Boolean, onLoadMore: () -> Unit) {
    val haptics = LocalReVeneraHaptics.current
    Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
        when {
            loadingMore -> ReVeneraLoadingIndicator(Modifier.width(24.dp))
            hasMore -> TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); onLoadMore() }) { Text("加载更多") }
            else -> Text(
                "没有更多了",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun <K> MutableMap<K, Int>.nextOccurrence(key: K): Int =
    getOrDefault(key, 0).also { this[key] = it + 1 }

/** Only another copy of the same book advances its occurrence. Unrelated inserts leave keys intact. */
fun List<Comic>.sharedCoverKeys(origin: String): List<String> {
    val counts = mutableMapOf<Pair<String, String>, Int>()
    return map { comic ->
        sharedCoverKey(origin, comic.sourceKey, comic.id, counts.nextOccurrence(comic.sourceKey to comic.id))
    }
}

/**
 * Responsive comic grid shared by explore and search: cover, source badge and
 * title, sized through the design system grid spec.
 */
@Composable
fun ComicCardGrid(
    comics: List<Comic>,
    origin: String,
    modifier: Modifier = Modifier,
    columns: Int = 2,
    contentPadding: PaddingValues = PaddingValues(12.dp),
    footer: (@Composable () -> Unit)? = null,
    onClick: OpenComic,
) {
    val keys = remember(origin, comics) { comics.sharedCoverKeys(origin) }
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns.coerceAtLeast(1)),
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        itemsIndexed(comics, key = { i, _ -> keys[i] }) { i, comic ->
            ComicCard(comic, keys[i], onClick)
        }
        if (footer != null) {
            item(span = { GridItemSpan(maxLineSpan) }) { footer() }
        }
    }
}

/** One titled block of a section grid, optionally with a "more" action. */
data class ComicSectionSpec(
    val title: String,
    val comics: List<Comic>,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null,
    // Keep the original title for shared cover keys even when two translations coincide.
    val displayTitle: String = title,
)

/** Explore can repeat a section title, including an empty one. */
internal fun List<ComicSectionSpec>.sectionOrigins(tabId: String): List<String> {
    val counts = mutableMapOf<String, Int>()
    return map { section ->
        sharedCoverKey("explore", tabId, section.title, counts.nextOccurrence(section.title))
    }
}

@Composable
fun ComicTabs(selected: Int, content: @Composable () -> Unit) {
    PrimaryScrollableTabRow(
        selectedTabIndex = selected,
        edgePadding = 0.dp,
        containerColor = Color.Transparent,
        divider = {},
        indicator = {
            TabRowDefaults.PrimaryIndicator(
                modifier = Modifier.tabIndicatorOffset(selected, matchContentSize = true),
                shape = CircleShape,
            )
        },
        tabs = content,
    )
}

internal val ComicCoverShape = RoundedCornerShape(ReVeneraRadii.DetailedComicCover)

@Composable
fun ComicCard(comic: Comic, sharedKey: String, onClick: OpenComic, modifier: Modifier = Modifier) {
    val haptics = LocalReVeneraHaptics.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .pressFeedback(pressedScale = 0.96f)
            .clickable {
                haptics.tap()
                onClick(comic.sourceKey, comic.id, comic.title, comic.cover, sharedKey)
            },
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(0.7f)) {
            ComicCover(
                url = comic.cover,
                sourceKey = comic.sourceKey,
                comicId = comic.id,
                modifier = Modifier.sharedComicCover(sharedKey, ComicCoverShape).fillMaxSize(),
            )
        }
        Text(
            text = comic.title,
            style = MaterialTheme.typography.bodyMediumEmphasized,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp),
        )
        ReVeneraSourceBadge(
            sourceKey = comic.sourceKey,
            modifier = Modifier.padding(start = 2.dp, top = 4.dp, end = 2.dp),
        )
        comic.subtitle?.takeIf { it.isNotBlank() }?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 2.dp, end = 2.dp),
            )
        }
    }
}

/** Column count for a compact/full width container, keeping the design system spec. */
fun comicGridColumns(width: Dp, scale: Float = 1f): Int =
    ComicGridSpec.brief(width, scale).columns

/** Several titled comic sections inside one scrolling grid, used by explore pages. */
@Composable
fun ComicSectionsGrid(
    sections: List<ComicSectionSpec>,
    tabId: String,
    modifier: Modifier = Modifier,
    columns: Int = 2,
    contentPadding: PaddingValues = PaddingValues(12.dp),
    footer: (@Composable () -> Unit)? = null,
    onClick: OpenComic,
) {
    val haptics = LocalReVeneraHaptics.current
    val origins = remember(tabId, sections) { sections.sectionOrigins(tabId) }
    val keys = remember(origins, sections) {
        sections.mapIndexed { i, section -> section.comics.sharedCoverKeys(origins[i]) }
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns.coerceAtLeast(1)),
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        sections.forEachIndexed { sectionIndex, section ->
            if (section.displayTitle.isNotBlank()) {
                item(key = origins[sectionIndex], span = { GridItemSpan(maxLineSpan) }) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = section.displayTitle,
                            style = MaterialTheme.typography.titleMediumEmphasized,
                            modifier = Modifier
                                .weight(1f)
                                .padding(top = 4.dp),
                        )
                        if (section.onAction != null) {
                            TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); section.onAction() }) {
                                Text(section.actionLabel ?: "更多")
                            }
                        }
                    }
                }
            }
            val sectionKeys = keys[sectionIndex]
            itemsIndexed(section.comics, key = { i, _ -> sectionKeys[i] }) { i, comic ->
                ComicCard(comic, sectionKeys[i], onClick)
            }
        }
        if (footer != null) {
            item(span = { GridItemSpan(maxLineSpan) }) { footer() }
        }
    }
}
