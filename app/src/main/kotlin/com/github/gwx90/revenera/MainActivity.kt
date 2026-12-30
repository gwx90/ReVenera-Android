package com.github.gwx90.revenera

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color.TRANSPARENT
import android.graphics.drawable.AdaptiveIconDrawable
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.dp
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.savedstate.serialization.decodeFromSavedState
import androidx.savedstate.serialization.encodeToSavedState
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.designsystem.LocalHomeLogoBadge
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.core.designsystem.LocalSourceNames
import com.github.gwx90.revenera.core.designsystem.ReVeneraTheme
import com.github.gwx90.revenera.core.designsystem.ThemeReveal
import com.github.gwx90.revenera.core.designsystem.isDarkTheme
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.deeplink.parseGalleryLink
import com.github.gwx90.revenera.feature.library.download.DownloadQueue
import com.github.gwx90.revenera.feature.reader.LocalReaderScrolling
import com.github.gwx90.revenera.feature.reader.ReaderVolumeKeyBus
import com.github.gwx90.revenera.icons.AppIconController
import com.github.gwx90.revenera.icons.HomeIconBadge
import com.github.gwx90.revenera.icons.HomeIconOffer
import com.github.gwx90.revenera.privacy.PrivacyController
import com.github.gwx90.revenera.privacy.PrivacyState
import com.github.gwx90.revenera.push.OPEN_FOLLOW
import com.github.gwx90.revenera.settings.DisplayRefreshController
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject
    lateinit var appSettingsStore: AppSettingsStore

    @Inject
    lateinit var readerKeys: ReaderVolumeKeyBus

    @Inject
    lateinit var downloads: DownloadQueue

    @Inject
    lateinit var appIconController: AppIconController

    @Inject
    lateinit var comicSourceManager: ComicSourceManager

    private lateinit var privacy: PrivacyController

    // Activity's public callback inherits the class-level restriction on androidx.core.app.ComponentActivity.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        (privacy.state.value == PrivacyState.UNLOCKED && readerKeys.dispatch(event)) || super.dispatchKeyEvent(event)

    // ActivityResultRegistry also dispatches its document contracts through these platform callbacks.
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        super.startActivityForResult(intent, requestCode, options)
        privacy.beginExternalPickerExemption(intent, requestCode)
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (privacy.onActivityResult(requestCode, resultCode)) super.onActivityResult(requestCode, resultCode, data)
        else super.onActivityResult(requestCode, RESULT_CANCELED, null)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        privacy = PrivacyController(this, appSettingsStore.settings)
        appIconController.attach(this)
        val pending = pendingRoutes(savedInstanceState)
        val transparentBars = SystemBarStyle.auto(TRANSPARENT, TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = transparentBars, navigationBarStyle = transparentBars)
        var committed = false
        window.decorView.holdSplashUntil { committed }
        setContent {
            val appearance = privacy.appearance ?: return@setContent
            val darkTheme = isDarkTheme(
                themeMode = appearance.themeMode,
                systemIsDark = isSystemInDarkTheme(),
            )
            SideEffect {
                window.isNavigationBarContrastEnforced = false
                val insetsController = WindowCompat.getInsetsController(window, window.decorView)
                insetsController.isAppearanceLightStatusBars = !darkTheme
                insetsController.isAppearanceLightNavigationBars = !darkTheme
            }
            ReVeneraTheme(
                themeMode = appearance.themeMode,
                color = appearance.color,
                manualColor = appearance.manualColor,
                hapticFeedback = appearance.hapticFeedback,
            ) {
                val nav = rememberNavController()
                PrivacyGate(privacy, nav, pending, onReady = { committed = true }) {
                    val sourceNames by comicSourceManager.sourceNames.collectAsStateWithLifecycle()
                    CompositionLocalProvider(
                        LocalSourceNames provides sourceNames,
                        LocalHomeLogoBadge provides { appIconController.HomeIconBadge() },
                    ) {
                        appIconController.HomeIconOffer { onUnlock ->
                            ReVeneraAppShell(appearance, downloads, nav, onLogoEasterEgg = onUnlock)
                        }
                    }
                }
            }
        }
    }
}

internal fun View.holdSplashUntil(ready: () -> Boolean) {
    viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            if (!ready()) return false
            viewTreeObserver.removeOnPreDrawListener(this)
            return true
        }
    })
}

@Composable
internal fun LauncherArtwork(resource: Int, modifier: Modifier, tint: Color? = LocalContentColor.current) {
    val resources = LocalResources.current
    val drawable = remember(LocalConfiguration.current, resource, tint) {
        val icon = ResourcesCompat.getDrawable(resources, resource, null) as AdaptiveIconDrawable
        if (tint == null) icon else (icon.monochrome ?: icon.foreground).mutate().apply {
            setTint(tint.toArgb())
        }
    }
    Canvas(modifier) {
        // A detached adaptive layer spans 108dp around the 72dp mask. The full icon scales itself.
        val inset = if (tint == null) 0 else (size.minDimension / 4).toInt()
        drawable.setBounds(-inset, -inset, size.width.toInt() + inset, size.height.toInt() + inset)
        drawIntoCanvas { drawable.draw(it.nativeCanvas) }
    }
}

// Keep the controller and saved destination state across a lock, but remove all interactive
// content (including dialogs) until the real policy has loaded and authentication has succeeded.
@Composable
internal fun ComponentActivity.PrivacyGate(
    privacy: PrivacyController,
    nav: NavHostController,
    pending: MutableList<IncomingRoute>,
    onReady: () -> Unit = {},
    content: @Composable () -> Unit,
) {
    val state by privacy.state.collectAsState()
    val unlocked = state == PrivacyState.UNLOCKED
    val saved = rememberSaveableStateHolder()
    val entry by nav.currentBackStackEntryAsState()
    val resumed = lifecycle.currentStateAsState().value == Lifecycle.State.RESUMED
    val ready = unlocked && resumed && entry != null
    // A departing destination's callback can only update its own retired state.
    var scrolling by remember(entry, ready) { mutableStateOf(false) }
    val report = remember(entry, ready) { { moving: Boolean -> scrolling = moving } }
    ThemeReveal(locked = !unlocked, modifier = Modifier.fillMaxSize()) {
        if (unlocked) {
            CompositionLocalProvider(LocalReaderScrolling provides report) {
                saved.SaveableStateProvider("shell", content)
            }
        } else PrivacyMask(state, privacy::retry)
    }
    val highRefresh = ready && (entry?.destination?.hasRoute<ReaderRootRoute>() == false || scrolling)
    LifecycleResumeEffect(highRefresh) {
        DisplayRefreshController.apply(this@PrivacyGate, highRefresh)
        onPauseOrDispose { DisplayRefreshController.apply(this@PrivacyGate, false) }
    }
    val hasPending = pending.isNotEmpty()
    SideEffect {
        if (state != PrivacyState.PENDING) onReady()
        if (ready && hasPending && privacy.state.value == PrivacyState.UNLOCKED) nav.consumePendingRoutes(pending)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PrivacyMask(state: PrivacyState, retry: () -> Unit) {
    BackHandler { }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        if (state == PrivacyState.PENDING) return@Surface
        Column(
            Modifier.safeDrawingPadding().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
        ) {
            Text("ReVenera", style = MaterialTheme.typography.headlineMedium)
            Text(when (state) {
                PrivacyState.READ_FAILED -> "无法读取应用设置，请重试"
                PrivacyState.AUTHENTICATING -> "正在验证身份…"
                PrivacyState.UNAVAILABLE -> "请先在系统设置中启用屏幕锁定或生物识别"
                PrivacyState.FAILED -> "验证失败，请重试"
                else -> "应用已锁定"
            })
            if (state != PrivacyState.AUTHENTICATING) {
                val haptics = LocalReVeneraHaptics.current
                Button(shapes = ButtonDefaults.shapes(), onClick = {
                    haptics.tap()
                    retry()
                }) {
                    Text(if (state == PrivacyState.READ_FAILED) "重新读取" else "重新解锁")
                }
            }
        }
    }
}

// Only unhandled deliveries survive recreation, even if settings have not loaded yet.
internal fun ComponentActivity.pendingRoutes(savedState: Bundle?): MutableList<IncomingRoute> {
    val key = "pendingRoutes"
    val pending = mutableStateListOf<IncomingRoute>()
    fun accept(intent: Intent) {
        when (intent.action) {
            OPEN_FOLLOW -> pending.add(FollowRoute)
            Intent.ACTION_VIEW -> parseGalleryLink(intent.data)?.let { link ->
                pending.add(ComicDetailsRoute(link.sourceKey, link.comicId))
            }
            Intent.ACTION_SEND -> if (intent.type == "text/plain") {
                val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim()
                if (!text.isNullOrEmpty()) pending.add(SearchRoute(sharedText = text))
            }
        }
    }
    if (savedState == null) accept(intent)
    else savedStateRegistry.consumeRestoredStateForKey(key)?.let {
        pending.addAll(decodeFromSavedState<List<IncomingRoute>>(it))
    }
    savedStateRegistry.registerSavedStateProvider(key) { encodeToSavedState(pending.toList()) }
    addOnNewIntentListener(::accept)
    return pending
}
