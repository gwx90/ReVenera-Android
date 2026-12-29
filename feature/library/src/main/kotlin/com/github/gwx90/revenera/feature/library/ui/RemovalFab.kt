package com.github.gwx90.revenera.feature.library.ui

import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.LocalReduceMotion
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first

@Composable
fun rememberRemovalTimeout(): Long {
    val manager = LocalContext.current.getSystemService(AccessibilityManager::class.java)
    var accessible by remember(manager) { mutableStateOf(manager?.isEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.AccessibilityStateChangeListener { accessible = it }
        manager?.addAccessibilityStateChangeListener(listener)
        onDispose { manager?.removeAccessibilityStateChangeListener(listener) }
    }
    return if (accessible) 30_000L else 15_000L
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RemovalFab(controller: RemovalController, modifier: Modifier = Modifier) {
    val haptics = LocalReVeneraHaptics.current
    val countdown by controller.countdown.collectAsStateWithLifecycle()
    val error by controller.error.collectAsStateWithLifecycle()
    val host = remember { SnackbarHostState() }
    LaunchedEffect(error) {
        error?.let {
            host.showSnackbar(it)
            controller.error.compareAndSet(it, null)
        }
    }
    Column(modifier, horizontalAlignment = Alignment.End) {
        SnackbarHost(host)
        countdown?.let { top ->
            val remaining by produceState(top.duration, top) {
                do {
                    value = (top.duration - (System.nanoTime() - top.started) / 1_000_000).coerceAtLeast(0)
                    delay(100)
                } while (value > 0)
            }
            BadgedBox(badge = { Badge { Text(top.count.toString()) } }) {
                ExtendedFloatingActionButton(onClick = { haptics.tap(); controller.undo() }) {
                    Text("撤销", Modifier.padding(end = 8.dp), style = MaterialTheme.typography.labelLargeEmphasized)
                    Box(contentAlignment = Alignment.Center) {
                        val line = with(LocalDensity.current) { Stroke(2.dp.toPx()) }
                        CircularWavyProgressIndicator(
                            progress = { remaining.toFloat() / top.duration },
                            modifier = Modifier.size(30.dp),
                            stroke = line, trackStroke = line,
                            waveSpeed = if (LocalReduceMotion.current) 0.dp else 20.dp,
                        )
                        Text(((remaining + 999) / 1000).toString())
                    }
                }
            }
        }
    }
}

/** Retire the old receipt channel on a list change or user scroll, even if they come back. */
@Composable
fun rememberUndoAnchor(grid: LazyGridState, firstKey: String?, vararg identity: Any?): UndoAnchor? {
    var receipts by remember(grid, *identity) { mutableStateOf(MutableSharedFlow<String>(extraBufferCapacity = 1)) }
    val current by rememberUpdatedState(firstKey)
    LaunchedEffect(grid, *identity) {
        snapshotFlow { grid.isScrollInProgress }.collect { scrolling ->
            if (scrolling) receipts = MutableSharedFlow(extraBufferCapacity = 1)
        }
    }
    LaunchedEffect(receipts) {
        receipts.collectLatest { restored ->
            // Room-backed lists can deliver the unmasked row on a later frame.
            val previous = current
            val first = snapshotFlow { current }.first { it == restored || it != previous }
            if (first == restored && !grid.isScrollInProgress) grid.requestScrollToItem(0)
        }
    }
    val atTop by remember(grid) { derivedStateOf { !grid.canScrollBackward && !grid.isScrollInProgress } }
    return remember(atTop, firstKey, receipts) {
        if (atTop && firstKey != null) UndoAnchor(firstKey, receipts) else null
    }
}
