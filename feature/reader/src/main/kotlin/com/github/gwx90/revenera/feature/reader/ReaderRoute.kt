@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.reader

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.BatteryManager
import android.text.format.DateFormat
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.github.gwx90.revenera.core.designsystem.ExpressiveSlider
import com.github.gwx90.revenera.core.designsystem.LocalReduceMotion
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.MotionPace
import com.github.gwx90.revenera.core.designsystem.ReVeneraFavoriteIcon
import com.github.gwx90.revenera.core.designsystem.ReVeneraLoadingIndicator
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenu
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenuAction
import com.github.gwx90.revenera.core.designsystem.ReVeneraMenuOption
import com.github.gwx90.revenera.core.designsystem.effectsSpec
import com.github.gwx90.revenera.core.designsystem.spatialSpec
import com.github.gwx90.revenera.core.designsystem.steppedSliderState
import com.github.gwx90.revenera.core.model.ComicDetails
import com.github.gwx90.revenera.core.model.ReaderMode
import com.github.gwx90.revenera.feature.library.ui.RemovalFab
import com.github.gwx90.revenera.feature.reader.ReaderState.Reading
import java.io.OutputStream
import java.util.Date
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@Singleton
class ReaderVolumeKeyBus @Inject constructor() {
    internal var listener: ((Int) -> Unit)? = null
    private val pressed = mutableSetOf<Int>()

    fun dispatch(event: KeyEvent): Boolean {
        val step = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> -1
            KeyEvent.KEYCODE_VOLUME_DOWN -> 1
            else -> return false
        }
        if (event.action == KeyEvent.ACTION_UP) return pressed.remove(event.keyCode)
        if (event.action != KeyEvent.ACTION_DOWN) return false
        val turn = listener ?: return false
        pressed += event.keyCode
        if (event.repeatCount == 0) turn(step)
        return true
    }
}

private enum class Panel(val title: String) {
    CHAPTERS("章节目录"), SETTINGS("阅读设置"), COMMENTS("章节评论"),
}

typealias SharePage = suspend (String, suspend (OutputStream) -> Unit) -> Unit

// Only wrap user actions. Automatic pagination, navigation and retries share the same handlers.
@Composable
internal fun readerTap(action: () -> Unit): () -> Unit {
    val haptics = LocalReVeneraHaptics.current
    return { haptics.tap(); action() }
}

@Composable
fun ReaderRoute(
    sourceKey: String,
    comicId: String,
    ep: Int,
    page: Int,
    chapterGroup: Int?,
    onBack: () -> Unit,
    viewModel: ReaderViewModel = hiltViewModel(),
    resume: Boolean = false,
    favoriteEid: String? = null,
    detailEid: String? = null,
    initialDetails: ComicDetails? = null,
    share: SharePage? = null,
) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val context = LocalContext.current
    LaunchedEffect(viewModel, landscape) { viewModel.rotate(landscape) }
    LaunchedEffect(viewModel) {
        viewModel.start(sourceKey, comicId, ep, page, chapterGroup, resume, favoriteEid, detailEid, initialDetails)
        viewModel.messages.collect { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    var hud by rememberSaveable { mutableStateOf(false) }
    var panel by rememberSaveable { mutableStateOf<Panel?>(null) }
    val drawer = panel != null
    var orientation by rememberSaveable { mutableIntStateOf(0) }
    val active = state as? Reading
    val activity = LocalActivity.current
    val volume = active?.config?.volume == true && !drawer
    LifecycleResumeEffect(viewModel, volume) {
        val listener = viewModel::turn
        if (volume) viewModel.volumeKeys.listener = listener
        onPauseOrDispose {
            if (viewModel.volumeKeys.listener === listener) viewModel.volumeKeys.listener = null
            viewModel.stopAuto()
        }
    }
    if (activity != null) {
        DisposableEffect(activity) {
            val original = activity.requestedOrientation
            val colorMode = activity.window.colorMode
            activity.window.colorMode = ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT
            val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
            val behavior = controller.systemBarsBehavior
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            onDispose {
                controller.show(WindowInsetsCompat.Type.systemBars())
                controller.systemBarsBehavior = behavior
                activity.window.colorMode = colorMode
                activity.requestedOrientation = original
            }
        }
        LaunchedEffect(activity, orientation) {
            activity.requestedOrientation = when (orientation) {
                1 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                2 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
        LaunchedEffect(activity, hud, drawer, active?.config?.statusBar) {
            val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
            if (hud || drawer || active == null) {
                controller.show(WindowInsetsCompat.Type.systemBars())
            } else {
                controller.hide(WindowInsetsCompat.Type.navigationBars())
                if (active.config.statusBar) controller.show(WindowInsetsCompat.Type.statusBars())
                else controller.hide(WindowInsetsCompat.Type.statusBars())
            }
        }
    }
    // Only the top overlay intercepts back. The NavHost owns the route preview underneath.
    val reduceMotion = LocalReduceMotion.current
    var backProgress by remember { mutableFloatStateOf(0f) }
    PredictiveBackHandler(enabled = active != null && !drawer && (hud || active.footer)) { events ->
        try {
            events.collect { if (!reduceMotion) backProgress = it.progress }
            if (active?.footer == true) {
                viewModel.turn(-1)
                backProgress = 0f
            } else hud = false
        } catch (cancelled: CancellationException) {
            backProgress = 0f
            throw cancelled
        }
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
        when (val s = state) {
            ReaderState.Loading -> ReVeneraLoadingIndicator(contained = true)
            is ReaderState.Error -> Column(
                Modifier.safeDrawingPadding().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(s.message, color = MaterialTheme.colorScheme.onSurface)
                Button(shapes = ButtonDefaults.shapes(), onClick = readerTap { viewModel.retry() }) { Text("重试") }
                TextButton(shapes = ButtonDefaults.shapes(), onClick = readerTap(onBack)) { Text("返回") }
            }
            is Reading -> {
                ReaderViewport(s, viewModel, toggleHud = readerTap {
                    backProgress = 0f
                    hud = !hud
                })
                val controls = remember { MutableTransitionState(false) }
                controls.targetState = hud && !s.footer
                val shown = controls.currentState || controls.targetState
                var barHeight by remember { mutableIntStateOf(0) }
                val fade = effectsSpec<Float>()
                AnimatedVisibility(controls, enter = fadeIn(fade), exit = fadeOut(fade), label = "ReaderHud") {
                    val spring = spatialSpec<Float>()
                    val offset by transition.animateFloat({ spring }, "HudOffset") {
                        if (it == EnterExitState.Visible) 0f else 1f
                    }
                    Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - backProgress }) {
                        HudGlow(Modifier.align(Alignment.BottomCenter))
                        ReaderControls(
                            s, viewModel, onBack, { panel = it }, share, orientation,
                            Modifier.graphicsLayer { translationY = -size.height * offset },
                            onBarHeight = { barHeight = it },
                        ) {
                            orientation = (orientation + 1) % 3
                        }
                    }
                }
                if (!shown && !s.footer) {
                    Row(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth().safeDrawingPadding().padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Box { if (s.config.pageNumber) Badge("${s.page} / ${s.pages.count}") }
                        if (s.config.clock) ClockAndBattery()
                    }
                }
                if (!s.footer && !drawer) {
                    key(s.pages) {
                        PageFavoriteOverlay(viewModel.favoriteEvents, Modifier.align(BiasAlignment(0f, -.28f)))
                    }
                }
                RemovalFab(
                    viewModel.actions.removal,
                    Modifier.align(Alignment.BottomEnd).safeDrawingPadding()
                        .padding(end = 20.dp, bottom = if (shown) 22.dp else 48.dp)
                        .offset { IntOffset(0, if (shown) -barHeight else 0) },
                )
                val close = { panel = null }
                SidePanel(panel, close) { open ->
                    when (open) {
                        Panel.SETTINGS -> ReaderSettings(viewModel.settings, comicId, sourceKey, close)
                        Panel.COMMENTS -> s.thread?.let { ChapterComments(it, close) }
                        Panel.CHAPTERS -> ChapterList(s, close) {
                            close()
                            hud = false
                            viewModel.select(ReaderStateMachine.Target(it))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PageFavoriteOverlay(events: SharedFlow<PageFavoriteEvent>, modifier: Modifier = Modifier) {
    if (LocalReduceMotion.current) return
    val owner = LocalLifecycleOwner.current
    val fade = effectsSpec<Float>(MotionPace.FAST)
    val phase = remember { Animatable(0f) }
    var current by remember { mutableStateOf<PageFavoriteEvent?>(null) }
    LaunchedEffect(events, owner) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            events.collectLatest { event ->
                try {
                    phase.snapTo(0f)
                    current = event
                    phase.animateTo(1f, fade)
                    delay(180)
                    phase.animateTo(2f, fade)
                } finally {
                    current = null
                }
            }
        }
    }
    val event = current ?: return
    key(event.id) {
        // Mount at rest, then trigger the shared burst only for successful additions.
        var filled by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { filled = event.added }
        Box(
            modifier.size(80.dp).graphicsLayer {
                val t = phase.value
                alpha = if (t < 1f) t else 2f - t
                translationY = (1f - t) * 12.dp.toPx()
            }.background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                ReVeneraFavoriteIcon(filled, iconSize = 44.dp, contentDescription = null)
            }
        }
    }
}

private val ReaderMode.label get() = when (this) {
    ReaderMode.GALLERY_LEFT_TO_RIGHT -> "向右分页"
    ReaderMode.GALLERY_RIGHT_TO_LEFT -> "向左分页"
    ReaderMode.GALLERY_TOP_TO_BOTTOM -> "向下分页"
    ReaderMode.CONTINUOUS_TOP_TO_BOTTOM -> "向下连续"
    ReaderMode.CONTINUOUS_LEFT_TO_RIGHT -> "向右连续"
    ReaderMode.CONTINUOUS_RIGHT_TO_LEFT -> "向左连续"
}

@Composable
private fun ReaderControls(
    s: Reading,
    vm: ReaderViewModel,
    back: () -> Unit,
    drawer: (Panel) -> Unit,
    share: SharePage?,
    orientation: Int,
    modifier: Modifier,
    onBarHeight: (Int) -> Unit,
    rotate: () -> Unit,
) {
    var modes by remember { mutableStateOf(false) }
    var interval by remember { mutableStateOf(false) }
    val bar = Modifier.widthIn(max = 760.dp).fillMaxWidth()
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Surface(bar.then(modifier), RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 3.dp) {
            Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(readerTap(back), shapes = IconButtonDefaults.shapes()) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回") }
                Column(Modifier.weight(1f)) {
                    Text(s.history.title, style = MaterialTheme.typography.titleMediumEmphasized,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(s.chapter.title, style = MaterialTheme.typography.labelMediumEmphasized, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
                if (s.config.comments && s.thread != null) {
                    TextButton(
                        shapes = ButtonDefaults.shapes(),
                        onClick = readerTap { drawer(Panel.COMMENTS) },
                    ) { Text(Panel.COMMENTS.title) }
                }
                IconButton(readerTap { drawer(Panel.SETTINGS) }, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.Default.Settings, Panel.SETTINGS.title)
                }
                IconButton(readerTap { drawer(Panel.CHAPTERS) }, shapes = IconButtonDefaults.shapes()) {
                    Icon(Icons.Default.Menu, Panel.CHAPTERS.title)
                }
            }
        }
        Column(
            bar.onSizeChanged { onBarHeight(it.height) }.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    key(s.pages) { ReaderPageSlider(s.page, s.pages.count, s.config.mode.rtl, vm::seek) }
                }
            }
            // The native toolbar is single-row. Wrap related groups, never individual words.
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val action = Modifier.widthIn(max = (maxWidth - 16.dp) / 3)
                val padding = PaddingValues(horizontal = 6.dp)
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    HorizontalFloatingToolbar(expanded = true, contentPadding = padding) {
                        key(s.pages) { PageMenu(s, vm, share, action) }
                        Box {
                            ToolbarButton(s.config.mode.label, action) { modes = true }
                            ReVeneraMenu(modes, { modes = false }) {
                                ReaderMode.entries.forEach { mode ->
                                    ReVeneraMenuOption(
                                        text = mode.label, selected = mode == s.config.mode,
                                        onClick = { modes = false; vm.mode(mode) },
                                    )
                                }
                            }
                        }
                        ToolbarButton(when (orientation) { 1 -> "竖屏"; 2 -> "横屏"; else -> "自动旋转" }, action,
                            onClick = rotate)
                    }
                    HorizontalFloatingToolbar(expanded = true, contentPadding = padding) {
                        val native = s.canvas == ReaderCanvas.NATIVE_RECYCLER_SUBSAMPLING
                        ToolbarButton(if (native) "原生画布" else "标准画布", action) {
                            vm.canvas(if (native) ReaderCanvas.COMPOSE_TELEPHOTO else ReaderCanvas.NATIVE_RECYCLER_SUBSAMPLING)
                        }
                        ToolbarButton(if (s.auto) "暂停翻页" else "自动翻页", action) {
                            if (s.auto) vm.stopAuto() else interval = true
                        }
                    }
                }
            }
        }
    }
    if (interval) {
        val seconds = remember { steppedSliderState(s.config.seconds, 1..20) }
        AlertDialog(
            onDismissRequest = { interval = false },
            title = { Text("每 ${seconds.value.roundToInt()} 秒翻页") },
            text = { ExpressiveSlider(seconds, "自动翻页间隔（秒）") },
            confirmButton = {
                TextButton(
                    shapes = ButtonDefaults.shapes(),
                    onClick = readerTap { interval = false; vm.auto(seconds.value.roundToInt()) },
                ) { Text("开始") }
            },
            dismissButton = {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = readerTap { interval = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun ToolbarButton(text: String, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = readerTap(onClick), shapes = ButtonDefaults.shapes(), modifier = modifier.padding(horizontal = 2.dp),
        enabled = enabled, contentPadding = PaddingValues(horizontal = 10.dp),
    ) {
        Text(text, maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelLargeEmphasized,
            autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 14.sp))
    }
}

@Composable
internal fun ReaderPageSlider(page: Int, count: Int, rtl: Boolean, seek: (Int) -> Unit) {
    val target = remember(page, count) { steppedSliderState(page, 1..count) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
            ExpressiveSlider(target, "阅读页码", Modifier.weight(1f), onValueChangeFinished = seek)
        }
        Text("${target.value.roundToInt()} / $count", Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun ChapterList(s: Reading, close: () -> Unit, select: (Chapter) -> Unit) {
    val haptics = LocalReVeneraHaptics.current
    var reversed by rememberSaveable { mutableStateOf(s.config.reverseChapters) }
    val chapters = remember(s.book, reversed) {
        if (reversed) s.book.chapters.asReversed() else s.book.chapters
    }
    Column(Modifier.padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(Panel.CHAPTERS.title, Modifier.weight(1f), style = MaterialTheme.typography.titleLargeEmphasized)
            TextButton(
                shapes = ButtonDefaults.shapes(),
                onClick = { haptics.select(); reversed = !reversed },
            ) { Text(if (reversed) "正序" else "倒序") }
            TextButton(shapes = ButtonDefaults.shapes(), onClick = readerTap(close)) { Text("关闭") }
        }
        key(reversed) {
            val list = rememberLazyListState(chapters.indexOf(s.chapter).coerceAtLeast(0))
            LazyColumn(state = list) {
                itemsIndexed(chapters, key = { _, it -> it.readKey }) { i, chapter ->
                    if (chapter.groupName != null && chapters.getOrNull(i - 1)?.group != chapter.group) {
                        Text(chapter.groupName, Modifier.padding(12.dp), style = MaterialTheme.typography.titleMediumEmphasized)
                    }
                    val current = chapter == s.chapter
                    val read = chapter.readKey in s.history.readEpisodes
                    val colors = MaterialTheme.colorScheme
                    Surface(
                        onClick = {
                            if (!current) haptics.select()
                            select(chapter)
                        },
                        shape = MaterialTheme.shapes.large,
                        color = if (current) colors.primaryContainer else Color.Transparent,
                        contentColor = when {
                            current -> colors.onPrimaryContainer
                            read -> colors.onSurfaceVariant
                            else -> colors.onSurface
                        },
                    ) {
                        Text(chapter.title + when { current -> " · 正在读"; read -> " · 已读"; else -> "" },
                            Modifier.fillMaxWidth().padding(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun SidePanel(panel: Panel?, close: () -> Unit, content: @Composable (Panel) -> Unit) {
    AnimatedVisibility(
        visible = panel != null,
        enter = EnterTransition.None,
        exit = ExitTransition.None,
        label = "ReaderPanel",
    ) {
        // Keep the open panel and the last gesture position until the exit transition finishes.
        val open = remember { panel } ?: return@AnimatedVisibility
        val reduce = LocalReduceMotion.current
        var back by remember { mutableFloatStateOf(0f) }
        PredictiveBackHandler(enabled = panel != null) { events ->
            try {
                events.collect { if (!reduce) back = it.progress }
                close()
            } catch (cancelled: CancellationException) {
                back = 0f
                throw cancelled
            }
        }
        val pace = if (panel == null) MotionPace.FAST else MotionPace.DEFAULT
        val spatial = spatialSpec<Float>(pace)
        val effects = effectsSpec<Float>(pace)
        val shown by transition.animateFloat({ spatial }, "ReaderPanelPosition") {
            if (it == EnterExitState.Visible) 1f else 0f
        }
        val scrim by transition.animateFloat({ effects }, "ReaderPanelScrim") {
            if (it == EnterExitState.Visible) 1f else 0f
        }
        Box(Modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.CenterRight) {
            Box(Modifier.fillMaxSize().drawBehind {
                drawRect(Color.Black, alpha = .55f * scrim * (1f - back))
            }.clickable(interactionSource = null, indication = null, onClick = readerTap(close)))
            Surface(
                Modifier.safeDrawingPadding().padding(vertical = 12.dp)
                    .fillMaxHeight().widthIn(max = 400.dp).fillMaxWidth()
                    .graphicsLayer { translationX = size.width * (1f - shown.coerceIn(0f, 1f) * (1f - back)) }
                    .semantics { paneTitle = open.title },
                shape = RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp),
            ) {
                content(open)
            }
        }
    }
}

@Composable
private fun PageMenu(s: Reading, vm: ReaderViewModel, share: SharePage?, modifier: Modifier) {
    val pages = s.layout.images(s.screen)
    var open by remember(pages) { mutableStateOf(false) }
    var page by remember(pages, s.page) { mutableIntStateOf(s.page) }
    var busy by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    fun export(send: SharePage?) {
        val item = s.item(page)
        open = false
        busy = true
        scope.launch {
            try {
                vm.actions.export(s.history.title, item, send)
                if (send == null) Toast.makeText(context, "图片已保存", Toast.LENGTH_SHORT).show()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Toast.makeText(context, error.message ?: "图片导出失败", Toast.LENGTH_SHORT).show()
            } finally {
                busy = false
            }
        }
    }
    Box {
        ToolbarButton("单页操作", modifier, enabled = !busy) { open = true }
        ReVeneraMenu(open, { open = false }) {
            if (pages.count() > 1) {
                pages.forEach { number ->
                    ReVeneraMenuOption("第 $number 页", page == number, { page = number })
                }
            }
            ReVeneraMenuAction("收藏 / 取消收藏", onClick = { open = false; vm.favorite(page) })
            ReVeneraMenuAction("保存到相册", onClick = { export(null) })
            if (share != null) ReVeneraMenuAction("分享图片", onClick = { export(share) })
        }
    }
}

// Limit the offscreen effect to the small patch behind the controls, never the wide-gamut page.
@Composable
private fun HudGlow(modifier: Modifier) {
    if (!LocalView.current.isHardwareAccelerated) return
    val color = MaterialTheme.colorScheme.primary
    val shader = remember(color) {
        RuntimeShader("""
            uniform float width;
            layout(color) uniform half4 tint;
            half4 main(float2 point) {
                float x = point.x / width - 0.5;
                return tint * half(0.24 * max(0.0, 1.0 - 4.0*x*x));
            }
        """.trimIndent()).apply { setColorUniform("tint", color.toArgb()) }
    }
    val brush = remember(shader) { ShaderBrush(shader) }
    val blur = remember { RenderEffect.createBlurEffect(18f, 18f, Shader.TileMode.DECAL).asComposeRenderEffect() }
    Canvas(modifier.widthIn(max = 760.dp).fillMaxWidth().height(80.dp).graphicsLayer { renderEffect = blur }) {
        shader.setFloatUniform("width", size.width)
        drawRect(brush)
    }
}

@Composable
private fun Badge(label: String, color: Color = Color.White) {
    Text(label, Modifier.background(Color.Black.copy(alpha = .65f), RoundedCornerShape(16.dp))
        .padding(horizontal = 10.dp, vertical = 5.dp), color, style = MaterialTheme.typography.labelMedium)
}

@Composable
private fun ClockAndBattery() {
    val context = LocalContext.current
    var time by remember { mutableStateOf("") }
    var battery by remember { mutableIntStateOf(-1) }
    var charging by remember { mutableStateOf(false) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                time = DateFormat.getTimeFormat(context).format(Date())
                if (intent.action == Intent.ACTION_BATTERY_CHANGED) {
                    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                    battery = if (scale > 0 && level >= 0) level * 100 / scale else -1
                    charging = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
                }
            }
        }
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED).apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        val sticky = ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiver.onReceive(context, sticky ?: Intent(Intent.ACTION_TIME_TICK))
        onDispose { context.unregisterReceiver(receiver) }
    }
    val suffix = if (battery >= 0) "  $battery%" else ""
    Badge(time + suffix + if (charging) " ⚡" else "", if (battery in 0..11) Color(0xFFFF6666) else Color.White)
}
