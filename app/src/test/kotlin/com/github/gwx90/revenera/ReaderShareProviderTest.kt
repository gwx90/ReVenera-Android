package com.github.gwx90.revenera

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Looper
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33, 34], application = Application::class)
class ReaderShareProviderTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val directory = File(activity.cacheDir, "reader-share")
    private val authority = "${BuildConfig.APPLICATION_ID}.reader.share"

    @Test
    fun onlyPlainTextTargetsSingleTopActivity() {
        fun resolve(mime: String) = activity.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_SEND).setType(mime).setPackage(activity.packageName), 0,
        )
        val handler = resolve("text/plain").single().activityInfo
        assertEquals(MainActivity::class.java.name, handler.name)
        assertEquals(ActivityInfo.LAUNCH_SINGLE_TOP, handler.launchMode)
        assertTrue(resolve("image/jpeg").isEmpty())
    }

    @Test
    fun sharesOnlyOnePrivateReadOnlyPageAndRetainsItUntilExpiry() = runBlocking {
        val info = requireNotNull(activity.packageManager.resolveContentProvider(authority, android.content.pm.PackageManager.GET_META_DATA))
        assertFalse(info.exported)
        assertTrue(info.grantUriPermissions)
        val outside = File(activity.cacheDir, "reader-share-other/page.jpg")
        assertTrue(runCatching { FileProvider.getUriForFile(activity, authority, outside) }.isFailure)
        val job = async {
            ReaderShareProvider.share(activity, "image/jpeg") { it.write(byteArrayOf(4, 5)) }
        }
        withTimeout(5_000) {
            while (!job.isCompleted) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(10)
            }
        }
        job.await()
        val chooser = shadowOf(activity).nextStartedActivity
        val send = requireNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
        val uri = requireNotNull(send.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, send.flags)
        assertEquals(uri, send.clipData!!.getItemAt(0).uri)
        assertEquals(authority, uri.authority)
        assertEquals("pages", uri.pathSegments.first())
        val provider = ReaderShareProvider().apply {
            attachInfo(activity, info)
        }
        val fd = requireNotNull(provider.openFile(uri, "r"))
        android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).use { assertEquals(4, it.read()) }
        for (mode in listOf("w", "rw", "rwt")) {
            assertTrue(runCatching { provider.openFile(uri, mode) }.exceptionOrNull() is SecurityException)
        }
        assertTrue(runCatching { provider.delete(uri, null, null) }.exceptionOrNull() is SecurityException)
        ReaderShareProvider.prune(activity)
        val file = directory.listFiles()!!.single()
        assertTrue(file.setLastModified(1L))
        ReaderShareProvider.prune(activity)
        assertFalse(file.exists())
    }

    @Test
    fun failedAndCancelledWritesNeverPublishOrLeavePartialFiles() = runBlocking {
        val failure = runCatching {
            ReaderShareProvider.share(activity, "image/png") { it.write(7); throw IOException("full") }
        }
        assertTrue(failure.exceptionOrNull() is IOException)
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val job = async {
            ReaderShareProvider.share(activity, "image/png") {
                it.write(7)
                started.complete(Unit)
                awaitCancellation()
            }
        }
        withTimeout(3_000) { started.await(); job.cancelAndJoin() }
        assertTrue(directory.listFiles()!!.isEmpty())
        assertEquals(null, shadowOf(activity).nextStartedActivity)
    }
}
