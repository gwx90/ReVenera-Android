package com.github.gwx90.revenera.privacy

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Looper
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.lifecycleScope
import androidx.navigation.compose.rememberNavController
import com.github.gwx90.revenera.PrivacyGate
import com.github.gwx90.revenera.core.datastore.AppSettings
import com.github.gwx90.revenera.core.designsystem.ReVeneraTheme
import com.github.gwx90.revenera.feature.settings.AuthResult
import com.github.gwx90.revenera.holdSplashUntil
import com.github.gwx90.revenera.icons.AppIconController
import com.github.gwx90.revenera.push.InviteScanActivity
import com.github.gwx90.revenera.push.InviteScanner
import com.github.gwx90.revenera.settings.AppSettingsPlatform
import java.time.Duration
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBiometricPrompt
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33, 34], application = Application::class)
class PrivacyControllerTest {
    class Host : ComponentActivity() {
        var screenshots = true
        override fun setRecentsScreenshotEnabled(enabled: Boolean) { screenshots = enabled }
    }

    private val host by lazy { Robolectric.buildActivity(Host::class.java).setup() }
    private val activity get() = host.get()
    private fun drain() = shadowOf(Looper.getMainLooper()).idle()

    @After fun finish() {
        host.pause().stop().destroy()
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64))
    }

    @Test
    fun failedReadReleasesSplashToThemedMaskAndOnlyRetryCanUnlock() {
        ShadowChoreographer.setPaused(true)
        val decor = activity.window.decorView
        val main = shadowOf(Looper.getMainLooper())
        main.idleFor(Duration.ofMillis(64))
        var committed = false
        var content = false
        var attempts = 0
        val controller = PrivacyController(activity, flow {
            if (++attempts == 1) throw java.io.IOException()
            emit(AppSettings(initialPage = 3))
        })
        decor.holdSplashUntil { committed }
        assertTrue(decor.viewTreeObserver.dispatchOnPreDraw())
        activity.setContent {
            val appearance = controller.appearance ?: return@setContent
            ReVeneraTheme(themeMode = appearance.themeMode) {
                activity.PrivacyGate(
                    controller, rememberNavController(), remember { mutableListOf() },
                    onReady = { committed = true },
                ) { SideEffect { content = true } }
            }
        }
        main.idleFor(Duration.ofMillis(100))
        assertTrue(committed)
        assertFalse(decor.viewTreeObserver.dispatchOnPreDraw())
        committed = false
        assertFalse(decor.viewTreeObserver.dispatchOnPreDraw())
        assertFalse(content)
        assertFalse(activity.screenshots)
        assertEquals(PrivacyState.READ_FAILED, controller.state.value)
        host.pause().stop()
        main.idleFor(Duration.ofMillis(64))
        host.restart().start().resume()
        main.idleFor(Duration.ofMillis(64))
        assertEquals(1, attempts)
        controller.retry()
        assertEquals(PrivacyState.UNLOCKED, controller.state.value)
        Snapshot.sendApplyNotifications()
        main.idleFor(Duration.ofMillis(128))
        assertEquals(3, controller.appearance?.initialPage)
        assertTrue(content)
    }

    @Test
    fun scannerBackgroundMismatchedAndLateResultsEndTheExemption() {
        var prompts = 0
        val controller = PrivacyController(activity, flowOf(AppSettings(authorizationRequired = true))) {
            prompts++
            AuthResult.SUCCESS
        }
        drain()
        fun leave() {
            controller.beginExternalPickerExemption(InviteScanner.createIntent(activity, Unit), 17)
            host.pause().stop().restart().start()
            assertEquals(PrivacyState.UNLOCKED, controller.state.value)
        }
        leave()
        assertTrue(controller.onActivityResult(17, InviteScanActivity.SCANNED))
        host.resume()
        assertEquals(1, prompts)
        for ((request, result) in listOf(17 to InviteScanActivity.BACKGROUNDED, 18 to InviteScanActivity.SCANNED)) {
            leave()
            assertFalse(controller.onActivityResult(request, result))
            assertEquals(PrivacyState.LOCKED, controller.state.value)
            assertFalse(controller.onActivityResult(17, InviteScanActivity.SCANNED))
            host.resume()
        }
        assertEquals(3, prompts)
    }

    @Test
    fun stalledSettingsFailClosedAndRetryReadsAgain() {
        var attempts = 0
        val controller = PrivacyController(activity, flow {
            if (++attempts == 1) awaitCancellation()
            emit(AppSettings())
        })
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(6))
        assertEquals(PrivacyState.READ_FAILED, controller.state.value)
        assertFalse(activity.screenshots)
        controller.retry()
        drain()
        assertEquals(2, attempts)
        assertEquals(PrivacyState.UNLOCKED, controller.state.value)
    }

    @Test
    fun scanActivityIsPrivateAndDoesNotForceOrientation() {
        val intent = InviteScanner.createIntent(activity, Unit)
        val component = requireNotNull(intent.component)
        val info = activity.packageManager.getActivityInfo(component, 0)
        assertFalse(info.exported)
        assertEquals(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, info.screenOrientation)
        assertEquals("com.github.gwx90.revenera.push.InviteScanActivity", component.className)
    }

    @Test
    fun firstFrameWaitsForRealSettingsAndEnablingAfterSettingsAuthDoesNotPromptTwice() {
        val settings = MutableSharedFlow<AppSettings>(replay = 1)
        val controller = PrivacyController(activity, settings) { error("unexpected prompt") }
        drain()
        assertEquals(PrivacyState.PENDING, controller.state.value)
        assertFalse(activity.screenshots)
        settings.tryEmit(AppSettings())
        drain()
        assertEquals(PrivacyState.UNLOCKED, controller.state.value)
        assertTrue(activity.screenshots)
        settings.tryEmit(AppSettings(authorizationRequired = true))
        drain()
        assertFalse(activity.screenshots)
        assertEquals(PrivacyState.UNLOCKED, controller.state.value)
        settings.tryEmit(AppSettings())
        drain()
        assertTrue(activity.screenshots)
    }

    @Test
    fun delayedLockSettingKeepsContentHiddenWhenSystemAuthenticationIsUnavailable() {
        val settings = MutableSharedFlow<AppSettings>(replay = 1)
        var attempts = 0
        val controller = PrivacyController(activity, settings) {
            when (++attempts) {
                1 -> AuthResult.UNAVAILABLE
                2 -> throw SecurityException("Authentication disabled by policy")
                else -> AuthResult.SUCCESS
            }
        }
        drain()
        assertEquals(0, attempts)
        assertEquals(PrivacyState.PENDING, controller.state.value)
        settings.tryEmit(AppSettings(authorizationRequired = true))
        drain()
        assertEquals(PrivacyState.UNAVAILABLE, controller.state.value)
        controller.retry()
        drain()
        assertEquals(PrivacyState.UNAVAILABLE, controller.state.value)
        assertFalse(activity.screenshots)
        controller.retry()
        drain()
        assertEquals(PrivacyState.UNLOCKED, controller.state.value)
        assertEquals(3, attempts)
    }

    @Test
    fun delayedSuccessFromAnEarlierForegroundCannotUnlockTheNewSession() {
        val calls = mutableListOf<Continuation<AuthResult>>()
        val controller = PrivacyController(activity, flowOf(AppSettings(authorizationRequired = true))) { suspendCoroutine { calls.add(it) } }
        drain()
        assertEquals(PrivacyState.AUTHENTICATING, controller.state.value)
        assertFalse(activity.screenshots)
        controller.retry()
        assertEquals(1, calls.size)
        host.pause().stop()
        assertEquals(PrivacyState.LOCKED, controller.state.value)
        host.restart().start().resume()
        assertEquals(2, calls.size)
        calls.first().resume(AuthResult.SUCCESS)
        drain()
        assertEquals(PrivacyState.AUTHENTICATING, controller.state.value)
        calls.last().resume(AuthResult.SUCCESS)
        drain()
        assertEquals(PrivacyState.UNLOCKED, controller.state.value)
        assertFalse(activity.screenshots)
        host.pause()
        assertEquals(PrivacyState.LOCKED, controller.state.value)
        host.resume()
        calls.last().resume(AuthResult.CANCELLED)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun lockedAppDeliversSelectedDocumentToTheOriginalSheet() {
        val controller = PrivacyController(activity, flowOf(AppSettings(authorizationRequired = true))) { AuthResult.SUCCESS }
        var delivered: Uri? = null
        lateinit var select: () -> Unit
        activity.setContent {
            activity.PrivacyGate(controller, rememberNavController(), remember { mutableListOf() }) {
                ModalBottomSheet(onDismissRequest = {}) {
                    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
                        delivered = it
                    }
                    SideEffect { select = { launcher.launch(arrayOf("application/json")) } }
                    Text("google-services.json")
                }
            }
        }
        val looper = shadowOf(Looper.getMainLooper())
        looper.idleFor(Duration.ofMillis(250))
        select()
        val request = shadowOf(activity).nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, request.intent.action)
        controller.beginExternalPickerExemption(request.intent, request.requestCode)
        host.pause()
        looper.idleFor(Duration.ofMillis(100))
        host.stop().restart().start()
        val selected = Uri.parse("content://documents/google-services.json")
        controller.onActivityResult(request.requestCode)
        activity.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK, Intent().setData(selected))
        assertEquals(selected, delivered)
        host.resume()
        drain()
        assertEquals(PrivacyState.UNLOCKED, controller.state.value)
    }

    @Test
    fun pickerExemptsExactlyOneMatchingReturnAndNeverAnotherActivity() {
        var prompts = 0
        val controller = PrivacyController(activity, flowOf(AppSettings(authorizationRequired = true))) {
            prompts++
            AuthResult.SUCCESS
        }
        drain()
        fun roundTrip(intent: Intent?, exempt: Boolean) {
            if (intent != null) controller.beginExternalPickerExemption(intent, 42)
            val expected = if (exempt) PrivacyState.UNLOCKED else PrivacyState.LOCKED
            host.pause()
            assertEquals(expected, controller.state.value)
            host.stop()
            assertEquals(expected, controller.state.value)
            assertFalse(activity.screenshots)
            host.restart().start()
            if (intent != null) controller.onActivityResult(42)
            host.resume()
            drain()
            assertEquals(PrivacyState.UNLOCKED, controller.state.value)
        }
        listOf(
            Intent.ACTION_OPEN_DOCUMENT, Intent.ACTION_OPEN_DOCUMENT_TREE, Intent.ACTION_CREATE_DOCUMENT,
            Intent.ACTION_GET_CONTENT, MediaStore.ACTION_PICK_IMAGES,
        ).forEach { roundTrip(Intent(it), exempt = true) }
        assertEquals(1, prompts)
        roundTrip(null, exempt = false)
        assertEquals(2, prompts)
        roundTrip(Intent(Intent.ACTION_VIEW), exempt = false)
        assertEquals(3, prompts)
    }

    @Test
    fun onlyTheAppsOwnInviteScannerGetsOneExemption() {
        var prompts = 0
        val controller = PrivacyController(activity, flowOf(AppSettings(authorizationRequired = true))) {
            prompts++
            AuthResult.SUCCESS
        }
        drain()
        val scan = InviteScanner.createIntent(activity, Unit)
        controller.beginExternalPickerExemption(scan, 13)
        host.pause().stop()
        assertEquals(PrivacyState.UNLOCKED, controller.state.value)
        assertFalse(activity.screenshots)
        host.restart().start()
        controller.onActivityResult(13)
        host.resume()
        assertEquals(1, prompts)
        for (other in listOf(
            Intent(scan).setClassName("other.package", requireNotNull(scan.component).className),
            Intent(scan).setClassName(activity, "other.Activity"),
        )) {
            controller.beginExternalPickerExemption(other, 13)
            host.pause()
            assertEquals(PrivacyState.LOCKED, controller.state.value)
            controller.onActivityResult(13)
            host.resume()
        }
        assertEquals(3, prompts)
    }

    @Test
    fun missingOrDifferentPickerResultRelocksAndLateResultCannotUnlock() {
        lateinit var prompt: Continuation<AuthResult>
        val controller = PrivacyController(activity, flowOf(AppSettings(authorizationRequired = true))) { suspendCoroutine { prompt = it } }
        drain()
        for (result in listOf(null, 99)) {
            prompt.resume(AuthResult.SUCCESS)
            drain()
            assertEquals(PrivacyState.UNLOCKED, controller.state.value)
            controller.beginExternalPickerExemption(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 42)
            host.pause().stop().restart().start()
            if (result != null) controller.onActivityResult(result)
            host.resume()
            assertEquals(PrivacyState.AUTHENTICATING, controller.state.value)
            controller.onActivityResult(42)
            assertEquals(PrivacyState.AUTHENTICATING, controller.state.value)
        }
        prompt.resume(AuthResult.CANCELLED)
        drain()
        assertEquals(PrivacyState.LOCKED, controller.state.value)
    }

    @Test
    fun systemPromptUsesCredentialsAndBiometricsAndOnlyFinalSuccessUnlocks() {
        val controller = PrivacyController(activity, flowOf(AppSettings(authorizationRequired = true)))
        drain()
        val methods = BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL
        assertEquals(methods, requireNotNull(ShadowBiometricPrompt.getCurrentPrompt()).allowedAuthenticators)
        ShadowBiometricPrompt.failCurrentSessionOnce()
        drain()
        assertEquals(PrivacyState.AUTHENTICATING, controller.state.value)
        ShadowBiometricPrompt.authenticateCurrentSessionWithError(BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, "cancel")
        drain()
        assertEquals(PrivacyState.LOCKED, controller.state.value)
        controller.retry()
        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        drain()
        assertEquals(PrivacyState.UNLOCKED, controller.state.value)
    }

    @Test
    fun settingsBindingMapsTerminalErrorsAndCancelsWhenLeaving() {
        val platform = AppSettingsPlatform(AppIconController(activity.application))
        val results = mutableListOf<AuthResult>()
        fun open() = activity.lifecycleScope.launch { results.add(platform.authenticate(activity)) }
        open()
        ShadowBiometricPrompt.authenticateCurrentSessionWithError(BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE, "busy")
        drain()
        open()
        ShadowBiometricPrompt.authenticateCurrentSessionWithError(BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT, "lockout")
        drain()
        val pending = open()
        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        pending.cancel()
        drain()
        assertEquals(listOf(AuthResult.UNAVAILABLE, AuthResult.FAILED), results)
    }
}
