@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.home.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.LocalSharedTransitionScope
import com.github.gwx90.revenera.core.designsystem.LocalSourceNames
import com.github.gwx90.revenera.core.designsystem.MotionPace
import com.github.gwx90.revenera.core.designsystem.ReVeneraFilterToggle
import com.github.gwx90.revenera.core.designsystem.ReVeneraLoadingIndicator
import com.github.gwx90.revenera.core.designsystem.ReVeneraSwitch
import com.github.gwx90.revenera.core.designsystem.ReVeneraTextField
import com.github.gwx90.revenera.core.designsystem.effectsSpec
import com.github.gwx90.revenera.core.designsystem.rememberSharedCoverState
import com.github.gwx90.revenera.core.designsystem.sharedComicCover
import com.github.gwx90.revenera.core.designsystem.sharedCoverKey
import com.github.gwx90.revenera.core.designsystem.sourceDisplayName
import com.github.gwx90.revenera.core.designsystem.spatialSpec
import com.github.gwx90.revenera.core.image.ComicImage
import com.github.gwx90.revenera.core.model.Comic
import com.github.gwx90.revenera.core.model.DailySelection
import com.github.gwx90.revenera.feature.details.ui.rememberComicImageLoader
import com.github.gwx90.revenera.feature.home.R

private const val MIDDLE = 20
private val PosterShape = RoundedCornerShape(28.dp)

@Composable
internal fun DailySection(
    state: HomeUiState,
    change: () -> Unit,
    select: (DailySelection) -> Unit,
    onSettled: (Int, Pair<String, String>) -> Unit,
    modifier: Modifier = Modifier,
    editing: Boolean = false,
    open: (Comic, String) -> Unit,
) {
    val installed = LocalSourceNames.current
    val labels = state.dailyLabels
    val names = remember(installed, state.dailySources, labels) {
        state.dailySources.mapValues { (key, fallback) ->
            val name = if (installed[key].isNullOrBlank()) fallback else sourceDisplayName(key, installed)
            labels?.sourceName(key, name) ?: name
        }
    }
    var filters by remember { mutableStateOf(false) }
    Column(
        modifier.fillMaxWidth().clip(PosterShape).background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .testTag("daily.card"),
    ) {
        DailyHeader(state.dailySelection.enabled, state.dailyLoading, change) { filters = true }
        if (state.dailySelection.enabled) DailyCarousel(
            books = state.daily, sources = names, batch = state.dailyBatch,
            tagLabel = { key, tag -> labels?.poster(tag, key, state.translator) ?: tag },
            selected = state.selectedDailyKey, loading = state.dailyLoading,
            editing = editing,
            onSettled = onSettled, open = open,
        )
    }
    if (filters && !editing) DailyFilters(state, names, { filters = false }) {
        filters = false
        select(it)
    }
}

@Composable
internal fun DailyCarousel(
    books: List<Comic>, sources: Map<String, String>, batch: Int, selected: Pair<String, String>?,
    tagLabel: (String, String) -> String,
    loading: Boolean, editing: Boolean,
    origin: String = "home.daily", canOpen: Boolean = true,
    onSettled: (Int, Pair<String, String>) -> Unit, open: (Comic, String) -> Unit,
) {
    // Reserve the same space on a cache miss. Longer text may grow beyond the minimum.
    val height = 28.dp + maxOf(128.dp, with(LocalDensity.current) { 14.sp.toDp() * 8 })
    if (books.isEmpty()) {
        Box(Modifier.fillMaxWidth().heightIn(min = height).padding(14.dp), contentAlignment = Alignment.Center) {
            if (loading) ReVeneraLoadingIndicator(
                Modifier.semantics { contentDescription = "正在加载每日推荐" },
                contained = true,
            ) else Text("暂无推荐，试试调整筛选条件", style = MaterialTheme.typography.bodyMedium)
        }
        return
    }
    val haptics = LocalReVeneraHaptics.current
    val ids = remember(books) { books.map { it.sourceKey to it.id } }
    val count = books.size
    fun index(slot: Int) = if (count < 2) 0 else Math.floorMod(slot - MIDDLE, count)

    // No saved pager index: restore the selected book before the first return frame.
    val pager = remember(ids, batch) {
        val start = if (count < 2) 0 else MIDDLE + ids.indexOf(selected).coerceAtLeast(0)
        PagerState(currentPage = start) { if (count < 2) 1 else MIDDLE * 2 + 1 }
    }
    val settled by rememberUpdatedState(onSettled)
    val currentKey by rememberUpdatedState(selected)
    val feedback by rememberUpdatedState(haptics)
    LaunchedEffect(pager, editing) {
        if (editing) {
            pager.scrollToPage(pager.currentPage)
            return@LaunchedEffect
        }
        var last = ids[index(pager.currentPage)]
        snapshotFlow { if (pager.isScrollInProgress) null else pager.currentPage }.collect { slot ->
            if (slot == null) return@collect
            val target = if (count == 1) 0 else MIDDLE + (slot - MIDDLE) % count
            // A rebase emits another settled slot for the same book. Report only the final slot.
            if (slot != target) {
                pager.scrollToPage(target)
                return@collect
            }
            val key = ids[index(slot)]
            if (key != last) feedback.select()
            last = key
            if (key != currentKey) settled(batch, key)
        }
    }
    key(pager) {
        HorizontalPager(
            state = pager,
            modifier = Modifier.semantics {
                if (count > 1) stateDescription = "第 ${index(pager.currentPage) + 1} 本，共 $count 本"
            },
            userScrollEnabled = !editing && count > 1,
            pageSpacing = 12.dp,
            flingBehavior = PagerDefaults.flingBehavior(pager, snapAnimationSpec = spatialSpec()),
        ) { slot ->
            val i = index(slot)
            val book = books[i]
            val active = slot == pager.currentPage
            val coverKey = if (active) sharedCoverKey(origin, book.sourceKey, book.id) else ""
            FeaturedBook(book, sourceDisplayName(book.sourceKey, sources), coverKey, height, i, count,
                canOpen, tagLabel = { tagLabel(book.sourceKey, it) }) {
                if (active && !pager.isScrollInProgress) {
                    haptics.tap()
                    if (ids[i] != currentKey) settled(batch, ids[i])
                    open(book, coverKey)
                }
            }
        }
    }
}

@Composable
private fun DailyHeader(
    enabled: Boolean, loading: Boolean, change: () -> Unit, filter: () -> Unit,
) {
    val haptics = LocalReVeneraHaptics.current
    val primary = MaterialTheme.colorScheme.primary
    Row(
        Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.padding(end = 8.dp).size(20.dp)
            .background(primary, MaterialShapes.Sunny.toShape()))
        Text(stringResource(R.string.home_daily), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (enabled) IconButton(
            shapes = IconButtonDefaults.shapes(),
            onClick = { haptics.tap(); change() }, enabled = !loading,
            modifier = Modifier.semantics { contentDescription = "换一批" },
        ) {
            Crossfade(loading, animationSpec = effectsSpec(MotionPace.FAST), label = "换批") { busy ->
                if (busy) ReVeneraLoadingIndicator(Modifier.size(21.dp))
                else Icon(Icons.Filled.Refresh, null, Modifier.size(21.dp))
            }
        }
        IconButton(shapes = IconButtonDefaults.shapes(), onClick = { haptics.tap(); filter() }) {
            Icon(painterResource(R.drawable.ic_filter_list), "筛选", Modifier.size(21.dp).semantics {
                if (!enabled) stateDescription = "推荐已关闭"
            })
        }
    }
}

@Composable
private fun FeaturedBook(
    book: Comic, source: String, sharedKey: String, height: Dp, page: Int, count: Int,
    canOpen: Boolean,
    tagLabel: (String) -> String, onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val author = book.subtitle?.trim().orEmpty()
    val byline = if (author.isEmpty() || author == source) source else "$author  ·  $source"
    val shared = rememberSharedCoverState(sharedKey)
    val scope = LocalSharedTransitionScope.current
    fun inFlight() = shared?.isMatchFound == true && scope?.isTransitionActive == true
    val target = if (inFlight()) 0f else 1f
    val fade = if (shared == null) null else animateFloatAsState(
        target, if (target == 0f) snap() else effectsSpec(), label = "精选信息",
    )
    Row(
        Modifier.fillMaxWidth().heightIn(min = height)
            .clickable(enabled = canOpen, role = Role.Button, onClickLabel = "打开详情", onClick = onClick)
            .semantics {
                contentDescription = book.title
                stateDescription = byline
            }.padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(92.dp, 128.dp), contentAlignment = Alignment.Center) {
            val mark = if (sharedKey.isNotEmpty()) Modifier.testTag("daily.cover") else Modifier
            Box(mark.fillMaxWidth().aspectRatio(3f / 4f).clip(PosterShape)) {
                Box(Modifier.sharedComicCover(shared, PosterShape).fillMaxSize().background(colors.primaryContainer)) {
                    if (book.cover.isNotBlank()) AsyncImage(
                        model = ComicImage(book.cover, book.sourceKey, book.id, thumbnail = true),
                        imageLoader = rememberComicImageLoader(), contentDescription = null,
                        contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        Column(
            Modifier.weight(1f).heightIn(min = height - 28.dp).clearAndSetSemantics {}.graphicsLayer {
                // Matching may begin after composition, before the first return frame.
                alpha = if (inFlight()) 0f else fade?.value ?: 1f
            },
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            val typography = MaterialTheme.typography
            Text(book.title, style = typography.titleLargeEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(byline, style = typography.labelMedium, color = colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (book.tags.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                book.tags.take(2).forEach { tag ->
                    Surface(Modifier.weight(1f, fill = false), shape = CircleShape, color = colors.secondaryContainer) {
                        Text(tagLabel(tag), Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = typography.labelSmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            FlowRow(
                Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("查看详情", style = typography.labelLargeEmphasized, color = colors.primary)
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(16.dp), tint = colors.primary)
                }
                if (count > 1) Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    repeat(count) { i ->
                        val color = if (i == page) colors.primary else colors.outlineVariant
                        Spacer(Modifier.size(if (i == page) 10.dp else 4.dp, 4.dp).background(color, CircleShape))
                    }
                }
            }
        }
    }
}

private fun List<String>.toggle(value: String) = if (value in this) this - value else this + value

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DailyFilters(
    state: HomeUiState, names: Map<String, String>, dismiss: () -> Unit, select: (DailySelection) -> Unit,
) {
    val haptics = LocalReVeneraHaptics.current
    var draft by remember(state.dailySelection) { mutableStateOf(state.dailySelection) }
    var custom by remember { mutableStateOf("") }
    ModalBottomSheet(onDismissRequest = dismiss) {
        Column(Modifier.padding(horizontal = 20.dp).imePadding().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.home_daily), style = MaterialTheme.typography.titleLargeEmphasized)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("启用推荐", Modifier.weight(1f))
                ReVeneraSwitch(checked = draft.enabled, onCheckedChange = {
                    draft = draft.copy(enabled = it)
                })
            }
            TextButton(shapes = ButtonDefaults.shapes(), enabled = draft.sources.isNotEmpty(), onClick = {
                haptics.tap()
                draft = draft.copy(sources = emptyList())
            }) { Text("使用全部漫画源") }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                state.dailySources.keys.forEach { key ->
                    ReVeneraFilterToggle(
                        checked = key in draft.sources,
                        onCheckedChange = { draft = draft.copy(sources = draft.sources.toggle(key)) },
                        label = sourceDisplayName(key, names),
                    )
                }
            }
            Text("标签 · 不选则使用发现页")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                (draft.tags + state.dailyTags).distinct().forEach { tag ->
                    ReVeneraFilterToggle(
                        checked = tag in draft.tags,
                        onCheckedChange = { draft = draft.copy(tags = draft.tags.toggle(tag)) },
                        label = state.dailyLabels?.filter(tag, draft.sources, state.translator) ?: tag,
                    )
                }
            }
            ReVeneraTextField(value = custom, onValueChange = { custom = it }, label = { Text("自定义标签") }, singleLine = true,
                trailingIcon = {
                    TextButton(shapes = ButtonDefaults.shapes(), enabled = custom.isNotBlank(), onClick = {
                        haptics.tap()
                        draft = draft.copy(tags = (draft.tags + custom.trim()).distinct())
                        custom = ""
                    }) { Text("添加") }
                })
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.End) {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); dismiss() }) { Text("取消") }
                Button(shapes = ButtonDefaults.shapes(), onClick = {
                    haptics.tap()
                    select(if (custom.isBlank()) draft else draft.copy(tags = (draft.tags + custom.trim()).distinct()))
                }) { Text("应用") }
            }
        }
    }
}
