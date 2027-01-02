package com.github.gwx90.revenera.core.jsengine

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.ProgressBar
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.startup.AppInitializer
import androidx.test.core.app.ApplicationProvider
import com.github.gwx90.revenera.core.database.ReVeneraDatabase
import com.github.gwx90.revenera.core.datastore.AppSettingsStore
import com.github.gwx90.revenera.core.jsengine.di.JsEngineModule
import com.github.gwx90.revenera.core.network.CloudflareChallengeCoordinator
import com.github.gwx90.revenera.core.network.MemoryResponseCache
import com.github.gwx90.revenera.core.network.OkHttpClientProvider
import com.github.gwx90.revenera.core.network.ReVeneraHttpClient
import com.github.gwx90.revenera.core.network.RoomCookieJar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidJsUiBridgeTest {
    private val preferencesScope = CoroutineScope(Dispatchers.IO)
    private lateinit var database: ReVeneraDatabase
    private lateinit var dispatcher: JsMessageDispatcher
    private lateinit var runtime: QuickJsRuntime
    private val ui get() = dispatcher.uiBridge
    private val main = shadowOf(Looper.getMainLooper())

    @Before
    fun setup() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, ReVeneraDatabase::class.java)
            .allowMainThreadQueries().build()
        val http = ReVeneraHttpClient(
            object : OkHttpClientProvider {
                override suspend fun currentClient() = OkHttpClient()
            },
            MemoryResponseCache(),
            CloudflareChallengeCoordinator(),
        )
        dispatcher = JsEngineModule.provideJsMessageDispatcher(
            context, http, RoomCookieJar(database.cookieDao()), { error("Unexpected compute") }, MemoryImageCanvasBridge,
            AppSettingsStore(PreferenceDataStoreFactory.create(scope = preferencesScope) {
                context.cacheDir.resolve("js-ui-test.preferences_pb")
            }),
        )
        runtime = QuickJsRuntime(context, dispatcher)
    }

    @After
    fun close() {
        runtime.close()
        main.idle()
        dispatcher.close()
        preferencesScope.cancel()
        database.close()
        ReflectionHelpers.setStaticField(AppInitializer::class.java, "sInstance", null)
    }

    private suspend fun waitFor(condition: suspend () -> Boolean) = withTimeout(5000) {
        while (true) {
            main.idle()
            if (condition()) break
            delay(5)
        }
    }

    private fun latest(): AlertDialog {
        main.idle()
        return ShadowDialog.getLatestDialog() as AlertDialog
    }

    @Test
    fun noActivityReturnsNullAndReleasesLoadingWithoutCancelling() = runBlocking {
        assertNull(ui.showInputDialog(null, null, null))
        assertNull(ui.showSelectDialog(null, listOf("a"), null))
        assertNull(ui.showDialog(null, null, null))
        val callback = runtime.eval("globalThis.calls = 0; probe => { if (!probe) calls++ }") as JsCallbackRef
        assertTrue(ui.showLoading(runtime, callback) > 0)
        waitFor { runCatching { callback.invoke(true) }.isFailure }
        assertEquals(0L, runtime.eval("calls"))
    }

    @Test
    fun showsToastAndOnlyLaunchesWebLinks() {
        Robolectric.buildActivity(Activity::class.java).setup().use { host ->
            ui.showMessage("hello")
            ui.launchUrl("javascript:alert(1)")
            ui.launchUrl("file:///tmp/test")
            main.idle()
            assertEquals("hello", ShadowToast.getTextOfLatestToast())
            val activity = shadowOf(host.get())
            assertNull(activity.nextStartedActivity)
            ui.launchUrl("https://example.org/path")
            main.idle()
            val intent = requireNotNull(activity.nextStartedActivity)
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals("https://example.org/path", intent.dataString)
        }
    }

    @Test
    fun loadingDistinguishesBackProgrammaticCancelAndDetach() = runBlocking {
        Robolectric.buildActivity(Activity::class.java).setup().use {
            ui.showLoading(runtime, null)
            val locked = latest()
            @Suppress("DEPRECATION")
            locked.onBackPressed()
            assertTrue(locked.isShowing)
            val first = runtime.eval("globalThis.calls = 0; probe => { if (!probe) calls += 10 }") as JsCallbackRef
            val id = ui.showLoading(runtime, first)
            val active = latest()
            ui.cancelLoading(id)
            main.idle()
            assertFalse(active.isShowing)
            waitFor { runCatching { first.invoke(true) }.isFailure }
            val second = runtime.eval("() => ++calls") as JsCallbackRef
            ui.showLoading(runtime, second)
            latest().cancel()
            waitFor { runtime.eval("calls") == 1L }
            ui.detach(runtime)
            main.idle()
            assertFalse(locked.isShowing)
            assertEquals(1L, runtime.eval("calls"))
        }
    }

    @Test
    fun selectionReturnsIndexAndPauseDismissesPendingDialog() = runBlocking {
        Robolectric.buildActivity(Activity::class.java).setup().use { host ->
            val result = async(start = CoroutineStart.UNDISPATCHED) {
                ui.showSelectDialog("Pick", listOf("a", "b"), 1)
            }
            val list = latest().listView
            assertEquals(1, list.checkedItemPosition)
            list.performItemClick(list.getChildAt(0), 0, 0L)
            waitFor { result.isCompleted }
            assertEquals(0, result.await())
            val pending = async(start = CoroutineStart.UNDISPATCHED) { ui.showInputDialog(null, null, null) }
            val dialog = latest()
            host.pause()
            waitFor { pending.isCompleted }
            assertNull(pending.await())
            assertFalse(dialog.isShowing)
        }
    }

    private fun View.tree(): Sequence<View> = sequence {
        yield(this@tree)
        if (this@tree is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).tree())
    }

    @Test
    fun realJsLoadsByteAndUrlCaptchasAndReleasesAsyncValidators() = runBlocking {
        val png = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAIAAAADCAIAAAA2iEnWAAAAFUlEQVR4nGP4z8DAAMIM////h5L/AU7GCPiowcu0AAAAAElFTkSuQmCC",
        )
        Robolectric.buildActivity(Activity::class.java).setup().use {
            MockWebServer().use { server ->
                server.start()
                val url = server.url("/captcha")
                server.enqueue(MockResponse.Builder().body(Buffer().write(png)).build())
                for (image in listOf(png, url.toString())) {
                    val result = async {
                        runtime.call("img => UI.showInputDialog('Code', async () => ({f(){}}), img)", listOf(image))
                    }
                    waitFor { ShadowDialog.getLatestDialog()?.isShowing == true }
                    val dialog = latest()
                    val views = dialog.window!!.decorView.tree()
                    waitFor { views.filterIsInstance<ImageView>().any { it.drawable?.intrinsicWidth == 2 } }
                    views.filterIsInstance<EditText>().single().setText("42")
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                    waitFor { result.isCompleted }
                    assertEquals("42", result.await())
                    assertEquals(0, runtime.callbackCount())
                }
                assertEquals(1, server.requestCount)
            }
        }
    }

    @Test
    fun invalidInputStaysOpenAndActionAwaitsPromise() = runBlocking {
        Robolectric.buildActivity(Activity::class.java).setup().use {
            val validator = runtime.eval("s => s === 'ok' ? null : 'retry'") as JsCallbackRef
            val result = async(start = CoroutineStart.UNDISPATCHED) { ui.showInputDialog(null, validator, null) }
            val dialog = latest()
            val field = dialog.window!!.decorView.tree().filterIsInstance<EditText>().first()
            val submit = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            submit.performClick()
            waitFor { field.error?.toString() == "retry" }
            assertTrue(dialog.isShowing)
            field.setText("ok")
            submit.performClick()
            waitFor { result.isCompleted }
            assertEquals("ok", result.await())
            validator.release()

            runtime.eval("""
                UI.showDialog("Confirm", "Continue?", [{
                    text: "Go", callback: () => new Promise(resolve => globalThis.finishAction = resolve)
                }])
            """.trimIndent())
            waitFor { ShadowDialog.getLatestDialog()?.isShowing == true }
            val prompt = latest()
            prompt.window!!.decorView.tree().filterIsInstance<Button>().first { it.text == "Go" }.performClick()
            waitFor { runtime.eval("typeof finishAction") == "function" }
            assertTrue(prompt.isShowing)
            assertTrue(prompt.window!!.decorView.tree().any { it is ProgressBar })
            runtime.eval("finishAction({nested: [() => 42]})")
            waitFor { !prompt.isShowing && runtime.callbackCount() == 0 }
        }
    }
}
