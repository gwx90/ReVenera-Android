package com.github.gwx90.revenera.feature.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Point
import android.graphics.PointF
import android.graphics.Rect
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionContext
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.davemorrissey.labs.subscaleview.decoder.ImageDecoder
import com.davemorrissey.labs.subscaleview.decoder.ImageRegionDecoder
import com.davemorrissey.labs.subscaleview.decoder.SkiaImageDecoder
import com.davemorrissey.labs.subscaleview.decoder.SkiaImageRegionDecoder
import com.github.gwx90.revenera.core.model.ReaderMode
import java.text.NumberFormat
import java.util.concurrent.Executor
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

private val tileExecutor = Dispatchers.IO.asExecutor()
private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

// SSIV holds its read lock outside decodeRegion. Drain the entire worker, including
// the EXIF reopen, before recycle() can take the corresponding write lock on main.
internal class TileTasks(
    private val page: PageLease,
    view: SubsamplingScaleImageView,
    decoder: LeasedRegionDecoder?,
    private val executor: Executor = tileExecutor,
) : Executor, AutoCloseable {
    private val running = PageLease {
        mainHandler.post {
            // SSIV may not have received the region init result yet.
            try { view.recycle() } finally { decoder?.recycle() }
        }
    }

    override fun execute(command: Runnable) {
        running.read(onClosed = {}) {
            executor.execute {
                // A queued task has no claim on the page until it actually starts.
                running.read(onClosed = {}) { page.read(onClosed = {}) { command.run() } }
            }
        }
    }

    override fun close() = running.close()
}

@Composable
internal fun NativeReaderCanvas(
    pages: ChapterPages,
    initial: Int,
    mode: ReaderMode,
    modifier: Modifier,
    layout: SpreadLayout = SpreadLayout(pages.count),
    thread: ChapterThread? = null,
    motion: ReaderMotion? = null,
    scrollSpeed: Float = 1f,
    visible: (Int) -> Unit,
) {
    val context = LocalContext.current
    val composition = rememberCompositionContext()
    val onVisible = rememberUpdatedState(visible)
    val list = remember(context, pages, mode, layout, thread, composition) {
        val axis = if (mode.vertical) RecyclerView.VERTICAL else RecyclerView.HORIZONTAL
        val manager = LinearLayoutManager(context, axis, mode.rtl)
        val snap = if (mode.isGallery) PagerSnapHelper() else null
        object : RecyclerView(context) {
            private var downY = 0f

            override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) downY = event.y
                if (mode.vertical && event.actionMasked == MotionEvent.ACTION_MOVE) {
                    // Let the comment grid scroll first. Pulling down at its top returns to the images.
                    val footer = findChildViewUnder(event.x, event.y) as? ComposeView
                    val direction = if (event.y < downY) 1 else -1
                    if (footer?.getChildAt(0)?.canScrollVertically(direction) == true) return false
                }
                return super.onInterceptTouchEvent(event)
            }
        }.apply {
            layoutManager = manager
            adapter = PageAdapter(pages, mode, layout, thread, composition)
            itemAnimator = null
            overScrollMode = View.OVER_SCROLL_NEVER
            snap?.attachToRecyclerView(this)
            manager.scrollToPositionWithOffset(initial - 1, 0)
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                private var last = initial - 1

                override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                    if (mode.isContinuous) {
                        for (i in 0 until childCount) (getChildAt(i) as? PageFrame)?.updateTiles()
                    }
                    val end = if (mode.vertical) !canScrollVertically(1)
                        else !canScrollHorizontally(if (mode.rtl) -1 else 1)
                    val first = manager.findFirstVisibleItemPosition()
                    val position = when {
                        snap != null -> snap.findSnapView(manager)?.let(manager::getPosition) ?: return
                        end && first > 0 -> layout.screens - 1
                        else -> first
                    }
                    if (position >= 0 && position != last) {
                        last = position
                        onVisible.value(position + 1)
                    }
                }
            })
        }
    }
    val report = LocalReaderScrolling.current
    LifecycleResumeEffect(list, report) {
        val vote = ScrollVote(list, report)
        val listener = object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(rv: RecyclerView, newState: Int) {
                vote.update(newState != RecyclerView.SCROLL_STATE_IDLE)
            }
        }
        list.addOnScrollListener(listener)
        vote.update(list.scrollState != RecyclerView.SCROLL_STATE_IDLE)
        onPauseOrDispose {
            list.removeOnScrollListener(listener)
            vote.update(false)
        }
    }
    key(list) {
        val scrolling = if (mode.isGallery) modifier else modifier.readerWheel(scrollSpeed) { pixels ->
            val distance = pixels.roundToInt()
            if (mode.vertical) list.scrollBy(0, distance)
            else list.scrollBy(if (mode.rtl) -distance else distance, 0)
        }
        AndroidView(factory = { list }, modifier = scrolling)
    }
    LaunchedEffect(list) {
        pages.jumps.collect { page ->
            list.stopScroll()
            (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(page - 1, 0)
        }
    }
    DisposableEffect(list) {
        if (mode.isContinuous) motion?.hit = { x, y ->
            list.findChildViewUnder(x * list.width, y * list.height)?.let { list.getChildAdapterPosition(it) + 1 }
        }
        onDispose {
            motion?.hit = null
            list.stopScroll()
            list.adapter = null
        }
    }
}

private class PageAdapter(
    private val pages: ChapterPages,
    private val mode: ReaderMode,
    private val layout: SpreadLayout,
    private val thread: ChapterThread?,
    private val composition: CompositionContext,
) : RecyclerView.Adapter<PageAdapter.Holder>() {
    class Holder(view: View, val frames: List<PageFrame>) : RecyclerView.ViewHolder(view)

    override fun getItemCount() = layout.screens

    // Reuse only rows with the same number of columns. Zero is the chapter discussion.
    override fun getItemViewType(position: Int) = layout.images(position + 1).count()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val context = parent.context
        val frames = List(viewType) { column ->
            val gravity = when {
                viewType != 2 -> Gravity.NO_GRAVITY
                column == 0 -> Gravity.RIGHT or Gravity.CENTER_VERTICAL
                else -> Gravity.LEFT or Gravity.CENTER_VERTICAL
            }
            PageFrame(context).apply { alignment = gravity }
        }
        val row = when (viewType) {
            0 -> ComposeView(context).apply {
                // A cached comment row must not keep its BackHandler active off screen.
                setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
                setParentCompositionContext(composition)
                setContent { ChapterComments(checkNotNull(thread)) }
            }
            1 -> frames.single()
            else -> LinearLayout(context).apply {
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                frames.forEach { addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)) }
            }
        }
        row.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        return Holder(row, frames)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val images = layout.images(position + 1)
        holder.frames.forEachIndexed { column, frame ->
            frame.bind(pages, mode, if (layout.rtl) images.last - column else images.first + column)
        }
    }

    override fun onViewRecycled(holder: Holder) = holder.frames.forEach { it.release() }
}

internal fun leasedBitmapDecoder(lease: PageLease, delegate: ImageDecoder = SkiaImageDecoder(Bitmap.Config.ARGB_8888)) =
    ImageDecoder { context, uri -> lease.read { delegate.decode(context, uri) } }

internal class LeasedRegionDecoder(
    page: PageLease,
    private val delegate: ImageRegionDecoder = SkiaImageRegionDecoder(Bitmap.Config.ARGB_8888),
) : ImageRegionDecoder {
    private val session = DecoderSession(page)

    override fun init(context: Context, uri: Uri): Point =
        session.open({ delegate.init(context, uri) }, { delegate.recycle() })

    override fun decodeRegion(rect: Rect, sampleSize: Int) =
        session.read { delegate.decodeRegion(rect, sampleSize) }

    override fun isReady() = delegate.isReady
    override fun recycle() = session.close()
}

/** The row spans the page. Its tile decoder only spans the viewport, even for a very long strip. */
private class PageFrame(context: Context) : FrameLayout(context) {
    var alignment = Gravity.NO_GRAVITY
    private lateinit var pages: ChapterPages
    private lateinit var mode: ReaderMode
    private val numberFormat = NumberFormat.getIntegerInstance()
    private var page = 0
    private var binding: AutoCloseable? = null
    private var image: PageImage? = null
    private var tiles: SubsamplingScaleImageView? = null
    private var tasks: TileTasks? = null
    private val focus = PointF()
    private val label = TextView(context).apply {
        gravity = Gravity.CENTER
        setTextColor(android.graphics.Color.WHITE)
        setBackgroundColor(0x80000000.toInt())
        setOnClickListener { release(); attach() }
    }

    init {
        addView(label)
    }

    // The tile view renders only. Leave scroll and scale gestures to RecyclerView and the parent layer.
    override fun onInterceptTouchEvent(event: MotionEvent) = !label.isClickable

    fun bind(pages: ChapterPages, mode: ReaderMode, number: Int) {
        release()
        this.pages = pages
        this.mode = mode
        page = number
        if (isAttachedToWindow) attach()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attach()
    }

    override fun onDetachedFromWindow() {
        release()
        super.onDetachedFromWindow()
    }

    fun release() {
        binding?.close()
        binding = null
    }

    private fun attach() {
        if (binding != null || page == 0) return
        label.text = numberFormat.format(page)
        label.isClickable = false
        label.visibility = VISIBLE
        binding = pages.bind(page, releaseView = {
            tasks?.close()
            tasks = null
            tiles?.let {
                it.setOnImageEventListener(null)
                removeView(it)
            }
            tiles = null
            image = null
        }) { loaded ->
            if (loaded == null) {
                retry()
                return@bind
            }
            image = loaded
            val view = SubsamplingScaleImageView(context)
            tiles = view
            view.setOnImageEventListener(object : SubsamplingScaleImageView.DefaultOnImageEventListener() {
                override fun onImageLoadError(e: Exception) {
                    if (tiles === view) retry()
                }
                override fun onTileLoadError(e: Exception) = onImageLoadError(e)
            })
            view.setMaxTileSize(1024)
            val lease = loaded.lease
            val decoder = loaded.file?.let { LeasedRegionDecoder(lease) }
            tasks = TileTasks(lease, view, decoder).also { view.setExecutor(it) }
            val source = loaded.file?.let { file ->
                view.setRegionDecoderFactory { checkNotNull(decoder) }
                view.setBitmapDecoderFactory { leasedBitmapDecoder(lease) }
                ImageSource.uri(Uri.fromFile(file))
            } ?: ImageSource.cachedBitmap(checkNotNull(loaded.bitmap))
            view.setImage(source)
            addView(view, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, alignment))
            label.visibility = GONE
        }
    }

    private fun retry() {
        label.text = "载入失败，点按重试"
        label.visibility = VISIBLE
        label.isClickable = true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (mode.isGallery) {
            // Fit narrow images against the gutter without shifting or clipping the cell.
            if (alignment != Gravity.NO_GRAVITY) {
                val width = MeasureSpec.getSize(widthMeasureSpec)
                val height = MeasureSpec.getSize(heightMeasureSpec)
                image?.let { loaded ->
                    tiles?.layoutParams?.width = (height * loaded.aspect).roundToInt().coerceIn(1, maxOf(1, width))
                }
            }
            return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
        val list = parent as? RecyclerView ?: return super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val w = list.measuredWidth.coerceAtLeast(1)
        val h = list.measuredHeight.coerceAtLeast(1)
        val ratio = image?.aspect
        val rowWidth = if (ratio != null && !mode.vertical) (h * ratio).roundToInt().coerceAtLeast(1) else w
        val rowHeight = if (ratio != null && mode.vertical) (w / ratio).roundToInt().coerceAtLeast(1) else h
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(minOf(w, rowWidth), MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(minOf(h, rowHeight), MeasureSpec.EXACTLY),
        )
        setMeasuredDimension(rowWidth, rowHeight)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        updateTiles()
    }

    fun updateTiles() {
        if (mode.isGallery) return
        val loaded = image ?: return
        val view = tiles ?: return
        val scale = if (mode.vertical) width.toFloat() / loaded.width else height.toFloat() / loaded.height
        val x = (-left).coerceIn(0, (width - view.width).coerceAtLeast(0))
        val y = (-top).coerceIn(0, (height - view.height).coerceAtLeast(0))
        if (view.scale == scale && view.translationX == x.toFloat() && view.translationY == y.toFloat()) return
        view.translationX = x.toFloat()
        view.translationY = y.toFloat()
        // Keep centerInside for a small base layer. Only visible tiles zoom to the strip width.
        view.setMaxScale(maxOf(scale, 2.5f))
        focus.set((x + view.width * .5f) / scale, (y + view.height * .5f) / scale)
        view.setScaleAndCenter(scale, focus)
    }
}
