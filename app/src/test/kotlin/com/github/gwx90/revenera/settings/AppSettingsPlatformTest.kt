package com.github.gwx90.revenera.settings

import android.app.Application
import com.github.gwx90.revenera.BuildConfig
import com.github.gwx90.revenera.icons.AppIconController
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class AppSettingsPlatformTest {
    private val platform = AppSettingsPlatform(AppIconController(RuntimeEnvironment.getApplication()))

    @Test
    fun metadataAndUpdatePolicyBelongToTheInstalledFlavor() {
        assertEquals(BuildConfig.REVENERA_DRAGON_ICON, platform.dragonIconSupported)
        assertEquals(BuildConfig.VERSION_NAME, platform.versionName)
        assertEquals(BuildConfig.VERSION_CODE.toLong(), platform.versionCode)
        assertEquals(BuildConfig.FLAVOR, platform.edition)
        assertEquals(BuildConfig.APPLICATION_ID.removeSuffix(".dev").endsWith(".foss"), platform.skipUpdateCheck)
    }

    @Test
    fun emptyBudgetNeedsNoLogcatProcess() = runBlocking {
        assertEquals("", platform.redactedLogs(0))
    }

    @Test
    fun dropsCompleteSensitiveEntriesIncludingContinuationLinesButKeepsNeighbors() {
        val header = "[ 12-27 03:23:12.001  1234: 1235 D/ReVeneraJS ]\n"
        val secrets = listOf(
            "Cookie: sid=", "sEt-CooKie: session=", "Proxy-Authorization: ", "Basic ", "BEARER ",
            "access_token=", "WebDAV: [nas, user,\n", "password=", "https://nas.local/path/",
            "secret=", "auth=", "pushKey=", "api_key=", "p256dh=", "Authorization:\n\n",
        )
        val before = header + "加载源成功 sourceKey=demo authors=1\n\n"
        val after = header + "下载队列中断\n\n"
        val raw = before + secrets.joinToString("") { header + it + "private\n\n" } + after
        val output = readRedactedLogs(raw.byteInputStream(), raw.toByteArray().size)
        assertFalse("private" in output)
        assertEquals(before + after, output)
    }

    @Test
    fun bothInputAndOutputUseUtf8ByteBudgetsWithoutSplittingCodePoints() {
        val text = "A漫🌙B"
        val bytes = text.toByteArray()
        for (limit in 0..bytes.size) {
            val stream = bytes.inputStream()
            val result = readRedactedLogs(stream, limit)
            assertEquals(bytes.size - limit, stream.available())
            assertTrue(result.toByteArray().size <= limit)
            assertTrue(text.startsWith(result))
            if (limit in listOf(0, 1, 4, 8, 9)) assertEquals(limit, result.toByteArray().size)
        }
        val large = ByteArray(300 * 1024) { 'x'.code.toByte() }.inputStream()
        assertEquals(256 * 1024, readRedactedLogs(large, Int.MAX_VALUE).length)
        assertEquals(44 * 1024, large.available())
    }
}
