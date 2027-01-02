package com.github.gwx90.revenera.feature.reader

import android.os.Build
import android.view.View
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.ReVeneraLoadingIndicator
import com.github.gwx90.revenera.core.model.QuickCollectImageMode
import java.io.IOException
import kotlin.math.abs
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import me.saket.telephoto.subsamplingimage.SubSamplingImage
import me.saket.telephoto.subsamplingimage.SubSamplingImageErrorReporter
import me.saket.telephoto.subsamplingimage.SubSamplingImageSource
import me.saket.telephoto.subsamplingimage.internal.ImageRegionDecoder
import me.saket.telephoto.subsamplingimage.rememberSubSamplingImageState
import me.saket.telephoto.zoomable.DoubleClickToZoomListener
import me.saket.telephoto.zoomable.DynamicZoomSpec
import me.saket.telephoto.zoomable.OverzoomEffect
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.rememberZoomableState
import me.saket.telephoto.zoomable.zoomable
import okio.Path.Companion.toOkioPath

@Composable
internal fun ReaderViewport(state: ReaderState.Reading, vm: ReaderViewModel, toggleHud: () -> Unit) {
    val config = state.config
    val mode = config.mode
    val pages = state.pages
    // Force a predictable coordinate system. Reading direction is part of the book configuration.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        key(pages, mode, state.canvas, state.layout, config.script) {
            val latest by rememberUpdatedState(state)
            val haptics by rememberUpdatedState(LocalReVeneraHaptics.current)
            val showControls by rememberUpdatedState(toggleHud)
            val motion = remember { ReaderMotion(mode) { haptics.select() } }
            val native = state.canvas == ReaderCanvas.NATIVE_RECYCLER_SUBSAMPLING
            val visible: (Int) -> Unit = { vm.visible(state, it) }
            val touch = if (state.footer) Modifier else Modifier.nestedScroll(motion).readerGestures(
                    config, native, motion,
                    tap = { if (it == 0) showControls() else vm.turn(it) },
                    longPress = { haptics.longPress() },
                    cross = { delta ->
                        state.book.adjacent(state.chapter, delta)?.let { vm.select(it, resumeChapter = false) }
                    },
                    collect = { x, y ->
                        val current = latest
                        val target = if (mode.isGallery) current.layout.at(current.screen, x) else motion.hit?.invoke(x, y)
                        if (target != null && target in 1..current.pages.count) {
                            motion.selectOnce()
                            vm.favorite(target)
                        }
                    },
                )
            BoxWithConstraints(
                Modifier.fillMaxSize().then(touch),
                contentAlignment = Alignment.Center,
            ) {
                val bounds = if (mode.isContinuous && mode.vertical && config.limitWidth) {
                    Modifier.widthIn(max = maxHeight * .7f)
                } else Modifier
                val modifier = bounds.fillMaxSize()
                when (state.canvas) {
                    ReaderCanvas.NATIVE_RECYCLER_SUBSAMPLING ->
                        NativeReaderCanvas(pages, state.screen, mode, modifier, state.layout, state.thread, motion, config.scrollSpeed, visible)
                    ReaderCanvas.COMPOSE_TELEPHOTO ->
                        TelephotoCanvas(state, motion, modifier, visible)
                }
            }
            PullIndicator(motion, mode)
        }
    }
}

@Composable
private fun TelephotoCanvas(
    state: ReaderState.Reading,
    motion: ReaderMotion,
    modifier: Modifier,
    visible: (Int) -> Unit,
) {
    val mode = state.config.mode
    val config = state.config
    val pages = state.pages
    val initial = state.screen
    val layout = state.layout
    if (mode.isGallery) {
        // The VM owns the original-page anchor. A restored pager index can belong to another rotation.
        val pager = remember { PagerState(currentPage = initial - 1, pageCount = { layout.screens }) }
        ScrollRate(pager)
        LaunchedEffect(pager) { snapshotFlow { pager.settledPage }.drop(1).collect { visible(it + 1) } }
        LaunchedEffect(pager, config.animate) {
            pages.jumps.collectLatest {
                if (config.animate && abs(pager.currentPage - (it - 1)) == 1) pager.animateScrollToPage(it - 1)
                else pager.scrollToPage(it - 1)
            }
        }
        if (mode.vertical) {
            VerticalPager(pager, modifier, overscrollEffect = null) { Spread(state, it + 1, motion) }
        } else {
            HorizontalPager(pager, modifier, reverseLayout = mode.rtl, overscrollEffect = null) {
                Spread(state, it + 1, motion)
            }
        }
    } else {
        val list = remember { LazyListState(initial - 1) }
        ScrollRate(list)
        DisposableEffect(list) {
            motion.hit = { x, y ->
                val info = list.layoutInfo
                val at = (if (mode.vertical) y else if (mode.rtl) 1f - x else x) * info.viewportEndOffset
                info.visibleItemsInfo.find { at >= it.offset && at < it.offset + it.size }?.let { it.index + 1 }
            }
            onDispose { motion.hit = null }
        }
        LaunchedEffect(list) {
            snapshotFlow {
                if (!list.canScrollForward && list.canScrollBackward) pages.count
                else list.firstVisibleItemIndex + 1
            }.drop(1).collect(visible)
        }
        LaunchedEffect(list) { pages.jumps.collectLatest { list.scrollToItem(it - 1) } }
        val scrolling = modifier.readerWheel(config.scrollSpeed) { list.dispatchRawDelta(it) }
        if (mode.vertical) {
            LazyColumn(scrolling, list, overscrollEffect = null) {
                items(pages.count) { TelephotoPage(pages, it + 1, config, motion) }
            }
        } else {
            LazyRow(scrolling, list, reverseLayout = mode.rtl, overscrollEffect = null) {
                items(pages.count) { TelephotoPage(pages, it + 1, config, motion) }
            }
        }
    }
}

/** The host owns the window mode. Canvases only report changes while resumed. */
val LocalReaderScrolling = compositionLocalOf<(Boolean) -> Unit> { {} }

internal class ScrollVote(private val view: View, private val report: (Boolean) -> Unit) {
    private val idle = if (Build.VERSION.SDK_INT >= 35) view.requestedFrameRate else 0f
    private var moving = false

    fun update(scrolling: Boolean) {
        if (moving == scrolling) return
        moving = scrolling
        if (Build.VERSION.SDK_INT >= 35) view.requestedFrameRate = if (moving) 120f else idle
        report(moving)
    }
}

@Composable
internal fun ScrollRate(state: ScrollableState) {
    val view = LocalView.current
    val report = LocalReaderScrolling.current
    val scope = rememberCoroutineScope()
    LifecycleResumeEffect(view, state, report) {
        val vote = ScrollVote(view, report)
        val job = scope.launch { snapshotFlow { state.isScrollInProgress }.collect(vote::update) }
        onPauseOrDispose {
            job.cancel()
            vote.update(false)
        }
    }
}

@Composable
private fun Spread(state: ReaderState.Reading, screen: Int, motion: ReaderMotion) {
    val pages = state.layout.images(screen)
    if (pages.isEmpty()) {
        ChapterComments(checkNotNull(state.thread))
        return
    }
    val count = pages.count()
    Row(Modifier.fillMaxSize()) {
        repeat(count) { slot ->
            val page = if (state.layout.rtl) pages.last - slot else pages.first + slot
            key(page) {
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    TelephotoPage(state.pages, page, state.config, motion, if (count == 2) slot else null)
                }
            }
        }
    }
}

private val doubleClick = DoubleClickToZoomListener { state, centroid ->
    if ((state.zoomFraction ?: 0f) > .001f) state.resetZoom()
    else state.zoomBy(ReaderStateMachine.ZOOM, centroid)
}

// Telephoto 0.19 closes its source and decoder in separate disposal callbacks. Either may
// precede the return of a tile borrowed from its pool, including during cancellation.
internal class LeasedTileSource(
    lease: PageLease,
    private val file: SubSamplingImageSource,
) : SubSamplingImageSource by file {
    private val session = DecoderSession(lease)

    override suspend fun decoder() = ImageRegionDecoder.Factory { params ->
        val decoder = session.open(
            create = { file.decoder().create(params) },
            recycle = { delegate -> file.use { delegate.close() } },
        )
        object : ImageRegionDecoder by decoder {
            override suspend fun decodeRegion(region: IntRect, sampleSize: Int) =
                session.read { decoder.decodeRegion(region, sampleSize) }

            override fun close() = session.close()
        }
    }

    override fun close() = session.close()
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TelephotoPage(pages: ChapterPages, page: Int, config: ReaderConfig, motion: ReaderMotion, half: Int? = null) {
    var retry by remember { mutableIntStateOf(0) }
    var image by remember(pages, page, retry) { mutableStateOf<PageImage?>(null) }
    var failed by remember(pages, page, retry) { mutableStateOf(false) }
    DisposableEffect(pages, page, retry) {
        val binding = pages.bind(page) {
            image = it
            failed = it == null
        }
        onDispose { binding.close() }
    }
    val mode = config.mode
    val aspect = image?.aspect ?: .7f
    val bounds = when {
        half != null && image != null -> Modifier.aspectRatio(aspect)
        mode.isGallery -> Modifier.fillMaxSize()
        mode.vertical -> Modifier.fillMaxWidth().aspectRatio(aspect)
        else -> Modifier.fillMaxHeight().aspectRatio(aspect, matchHeightConstraintsFirst = true)
    }
    val alignment = when (half) {
        0 -> Alignment.CenterEnd
        1 -> Alignment.CenterStart
        else -> Alignment.Center
    }
    Box(if (half == null) bounds else Modifier.fillMaxSize(), contentAlignment = alignment) {
        val loaded = image
        when {
            failed -> Button(
                shapes = ButtonDefaults.shapes(), onClick = readerTap { retry++ },
                modifier = Modifier.pointerInput(motion) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        motion.retryPress = true
                    }
                },
            ) { Text("重试第 $page 页") }
            loaded == null -> ReVeneraLoadingIndicator()
            else -> {
                val zoom = rememberZoomableState(zoomSpec = DynamicZoomSpec { input ->
                    val fit = input.scaledContentBounds.size.maxDimension / input.unscaledContentSize.maxDimension
                    ZoomSpec(maxZoomFactor = fit * mode.zoomLimit, overzoomEffect = OverzoomEffect.Disabled)
                })
                val modifier = (if (half != null) bounds else Modifier.fillMaxSize()).zoomable(
                    state = zoom,
                    onDoubleClick = if (config.doubleTap && config.quickCollect != QuickCollectImageMode.DOUBLE_TAP) doubleClick else null,
                )
                val description = "第 $page 页"
                val file = loaded.file
                if (file != null) {
                    val source = remember(loaded) {
                        LeasedTileSource(loaded.lease, SubSamplingImageSource.file(file.toOkioPath()))
                    }
                    val reporter = remember(loaded) {
                        object : SubSamplingImageErrorReporter {
                            override fun onImageLoadingFailed(e: IOException, imageSource: SubSamplingImageSource) {
                                failed = true
                            }
                        }
                    }
                    val state = rememberSubSamplingImageState(source, zoom, errorReporter = reporter)
                    SubSamplingImage(state, description, modifier)
                } else {
                    Image(checkNotNull(loaded.bitmap).asImageBitmap(), description, modifier)
                }
            }
        }
    }
}
