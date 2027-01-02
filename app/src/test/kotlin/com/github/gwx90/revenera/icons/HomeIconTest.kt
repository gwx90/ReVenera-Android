package com.github.gwx90.revenera.icons

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.hardware.biometrics.BiometricPrompt
import android.os.Looper
import android.os.VibratorManager
import android.view.View
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.view.WindowCompat
import androidx.core.view.allViews
import androidx.lifecycle.lifecycleScope
import com.github.gwx90.revenera.NavigationApplicationShadow
import com.github.gwx90.revenera.BuildConfig
import com.github.gwx90.revenera.MainActivity
import com.github.gwx90.revenera.ReVeneraApplication
import com.github.gwx90.revenera.core.database.di.DatabaseModule
import com.github.gwx90.revenera.core.database.entity.HistoryEntity
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.model.ThemeMode
import java.time.Duration
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBiometricPrompt
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowVibrator

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34], qualifiers = "w400dp-h800dp-port",
    application = ReVeneraApplication::class, shadows = [NavigationApplicationShadow::class],
)
class HomeIconTest {
    // Drive vsync explicitly from the first pre-draw, including the system splash gate.
    init { ShadowChoreographer.setPaused(true) }

    private val host = Robolectric.buildActivity(MainActivity::class.java).setup()
    private val activity = host.get()
    private val controller = activity.appIconController
    private val home = activity.window.decorView
    private val dialog get() = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }

    private fun advance(ms: Long = 32) {
        val main = shadowOf(Looper.getMainLooper())
        for (elapsed in 0L until ms step 16) {
            Snapshot.sendApplyNotifications()
            main.idleFor(Duration.ofMillis(minOf(16L, ms - elapsed)))
        }
    }

    @Before fun awaitHome() {
        // The privacy deadline uses the main looper's virtual clock. Wait for
        // the real DataStore first so pumping frames cannot outrun its I/O.
        runBlocking {
            withTimeout(5_000) {
                val snapshot = async { activity.appSettingsStore.current() }
                val main = shadowOf(Looper.getMainLooper())
                while (!snapshot.isCompleted) {
                    main.idle()
                    delay(2)
                }
                snapshot.await()
            }
        }
        home.node("本地")
        advance(500)
    }

    @After fun finish() {
        host.close()
        advance(64)
    }

    private fun <T : Any> await(label: String, lookup: () -> T?): T {
        repeat(200) {
            advance()
            lookup()?.let { return it }
            Thread.sleep(2) // DataStore runs off the virtual UI clock.
        }
        error("Missing $label")
    }

    private fun View.node(label: String): SemanticsNode = await(label) {
        val root = allViews.filterIsInstance<RootForTest>().firstOrNull()
        root?.measureAndLayoutForTest()
        root?.semanticsOwner?.getAllSemanticsNodes(true)?.firstOrNull {
            label in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() ||
                it.config.getOrNull(SemanticsProperties.Text).orEmpty().any { text -> text.text == label }
        }
    }

    private fun SemanticsNode.tap() = assertTrue(config[SemanticsActions.OnClick].action!!.invoke())

    private fun openSheet(): View {
        val logo = home.node("ReVenera")
        repeat(7) { logo.tap() }
        assertEquals("7 / 8", home.node("ReVenera").config[SemanticsProperties.StateDescription])
        assertNull(dialog)
        logo.tap()
        advance(500)
        return checkNotNull(dialog).window!!.decorView
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun activeBadgeAndOfferFollowTheInstalledArtwork() {
        val logo = home.node("ReVenera")
        val enabled = BuildConfig.REVENERA_DRAGON_ICON
        assertEquals(enabled, SemanticsActions.OnClick in logo.config)
        assertTrue(logo.config.getOrNull(SemanticsProperties.Text).isNullOrEmpty())
        fun badge(): Bitmap {
            val bounds = home.node("ReVenera").boundsInRoot
            val root = home.allViews.filterIsInstance<RootForTest>().single() as View
            return Bitmap.createBitmap(bounds.width.toInt(), bounds.height.toInt(), Bitmap.Config.ARGB_8888).also {
                val canvas = Canvas(it)
                canvas.translate(-bounds.left, -bounds.top)
                root.draw(canvas)
            }
        }
        // Use the same sampling interval for the control and the actual alias change.
        // Startup can redraw this region even without a selection (including classic-only builds).
        val write = await("首页徽标稳定") {
            val before = badge()
            advance(100)
            before.takeIf { it.sameAs(badge()) }
        }
        assertEquals("write", controller.icons.value.single { it.selected }.id)
        controller.selectIcon("classic")
        advance(100)
        assertEquals("classic", controller.icons.value.single { it.selected }.id)
        assertEquals(enabled, !write.sameAs(badge()))
        advance(500)
        val classic = badge()
        assertEquals(enabled, !write.sameAs(classic))
        assertEquals(enabled, runCatching { Class.forName("com.github.gwx90.revenera.icons.DragonSheetKt") }.isSuccess)
        if (!enabled) {
            assertNull(controller.unlockDragon())
            assertNull(dialog)
            return
        }

        repeat(7) { logo.tap() }
        advance(1700)
        home.node("ReVenera").tap()
        assertEquals("1 / 8", home.node("ReVenera").config[SemanticsProperties.StateDescription])
        assertEquals(2, controller.icons.value.size)
        assertNull(dialog)
        advance(1700)
        val sheet = openSheet()
        sheet.node("彩色图标")
        sheet.node("主题图标")
        sheet.node("白龙娘 · AI 辅助改编 · 仅限非商业使用")
        sheet.node("角色原设 · ZipZipPipe").tap()
        val source = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, source.action)
        assertEquals("https://www.bilibili.com/opus/1238613841710940181", source.dataString)
        sheet.node("先不换").tap()
        advance(500)
        assertNull(dialog)
        assertTrue(classic.sameAs(badge()))

        openSheet().node("使用白龙娘").tap()
        advance(500)
        assertEquals("dragon", controller.icons.value.single { it.selected }.id)
        val selected = badge()
        assertFalse(classic.sameAs(selected))
        assertFalse(write.sameAs(selected))
        openSheet().node("恢复默认图标").tap()
        advance(500)
        assertEquals("write", controller.icons.value.single { it.selected }.id)
        assertTrue(write.sameAs(badge()))
    }

    @Implements(ComicSourceManager::class, isInAndroidSdk = false)
    class SourceNamesShadow {
        val names = MutableStateFlow(emptyMap<String, String>())
        @Implementation fun getSourceNames(): StateFlow<Map<String, String>> = names
    }

    @Test
    @Config(shadows = [SourceNamesShadow::class])
    fun historyBadgeTracksSourceNamesOnlyWhileStarted() {
        val names = Shadow.extract<SourceNamesShadow>(activity.comicSourceManager).names
        val db = DatabaseModule.provideDatabase(activity)
        try {
            runBlocking { db.historyDao().upsert(HistoryEntity("1", "demo", "测试", cover = "", updatedAt = 1L)) }
        } finally {
            db.close()
        }
        home.node("历史").tap()
        home.node("demo")
        names.value = mapOf("demo" to "测试源")
        home.node("测试源")
        host.pause().stop()
        advance()
        assertEquals(0, names.subscriptionCount.value)
        names.value = mapOf("demo" to "新名称")
        host.restart().start().resume()
        home.node("新名称")
        names.value = emptyMap()
        home.node("demo")
    }

    @Test
    @Suppress("DEPRECATION") // API 34 still exposes the actual system bar colors.
    fun themeChangesRestoreTransparentNavigationAndReadableBarIcons() {
        val window = activity.window
        val bars = WindowCompat.getInsetsController(window, home)
        assertFalse(window.isNavigationBarContrastEnforced)
        for (mode in listOf(ThemeMode.DARK, ThemeMode.LIGHT)) {
            window.isNavigationBarContrastEnforced = true
            val update = activity.lifecycleScope.launch { activity.appSettingsStore.setThemeMode(mode) }
            await("系统栏切换到 $mode") {
                update.takeIf { it.isCompleted && !it.isCancelled && !window.isNavigationBarContrastEnforced }
            }
            assertEquals(Color.TRANSPARENT, window.statusBarColor)
            assertEquals(Color.TRANSPARENT, window.navigationBarColor)
            assertEquals(mode == ThemeMode.LIGHT, bars.isAppearanceLightStatusBars)
            assertEquals(mode == ThemeMode.LIGHT, bars.isAppearanceLightNavigationBars)
        }
    }

    private fun checkFeedback(enabled: Boolean, button: SemanticsNode) {
        val vibrator = shadowOf(checkNotNull(activity.getSystemService(VibratorManager::class.java)).defaultVibrator)
        ShadowVibrator.reset()
        vibrator.setHasVibrator(true)
        button.tap()
        advance(64)
        assertEquals(enabled, vibrator.vibrationAttributesFromLastVibration != null)
    }

    private fun configureAppearance(haptics: Boolean, lock: Boolean = false) {
        val update = activity.lifecycleScope.launch {
            activity.appSettingsStore.update { it.copy(hapticFeedback = haptics, authorizationRequired = lock) }
        }
        await("触感与隐私设置") { update.takeIf { it.isCompleted && !it.isCancelled } }
        advance(64)
    }

    @Test
    fun privacyRetryFollowsHapticSetting() {
        configureAppearance(haptics = true, lock = true)
        host.pause().stop().restart().start().resume()
        for (enabled in listOf(true, false)) {
            home.node("正在验证身份…")
            ShadowBiometricPrompt.authenticateCurrentSessionWithError(BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, "cancel")
            if (!enabled) configureAppearance(haptics = false, lock = true)
            checkFeedback(enabled, home.node("重新解锁"))
        }
        home.node("正在验证身份…")
        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        home.node("本地")
    }

    @Test
    fun sheetDismissFollowsHapticSetting() {
        if (!BuildConfig.REVENERA_DRAGON_ICON) {
            assertFalse(SemanticsActions.OnClick in home.node("ReVenera").config)
            return
        }
        checkFeedback(true, openSheet().node("先不换"))
        assertNull(dialog)
        openSheet().node("使用白龙娘").tap()
        advance(500)
        configureAppearance(haptics = false)
        checkFeedback(false, openSheet().node("关闭"))
        assertNull(dialog)
        assertEquals("dragon", controller.icons.value.single { it.selected }.id)
    }

    @Test
    fun lockingDropsTheOfferEvenAfterAuthentication() {
        configureAppearance(haptics = true, lock = true)
        if (BuildConfig.REVENERA_DRAGON_ICON) openSheet().node("使用白龙娘")
        host.pause()
        home.node("应用已锁定")
        assertNull(dialog)
        host.stop().restart().start().resume()
        home.node("正在验证身份…")
        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        home.node("本地")
        assertEquals(BuildConfig.REVENERA_DRAGON_ICON, SemanticsActions.OnClick in home.node("ReVenera").config)
        assertNull(dialog)
        assertEquals("write", controller.icons.value.single { it.selected }.id)
    }
}
