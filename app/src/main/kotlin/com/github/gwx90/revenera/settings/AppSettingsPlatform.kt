package com.github.gwx90.revenera.settings

import android.app.Activity
import android.os.Process
import com.github.gwx90.revenera.BuildConfig
import com.github.gwx90.revenera.feature.settings.SettingsPlatform
import com.github.gwx90.revenera.icons.AppIconController
import com.github.gwx90.revenera.privacy.authenticateDevice
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

@Module
@InstallIn(SingletonComponent::class)
internal interface SettingsBindings {
    @Binds fun platform(impl: AppSettingsPlatform): SettingsPlatform
}

internal class AppSettingsPlatform @Inject constructor(private val launcher: AppIconController) : SettingsPlatform {
    override val versionName: String = BuildConfig.VERSION_NAME
    override val versionCode = BuildConfig.VERSION_CODE.toLong()
    override val edition: String = BuildConfig.REVENERA_EDITION
    override val dragonIconSupported get() = launcher.dragonIconSupported
    override val icons get() = launcher.icons

    override suspend fun authenticate(activity: Activity) = authenticateDevice(activity)

    override suspend fun selectIcon(id: String) = withContext(Dispatchers.Main.immediate) {
        launcher.selectIcon(id)
    }

    override suspend fun redactedLogs(maxBytes: Int): String {
        if (maxBytes <= 0) return ""
        return runInterruptible(Dispatchers.IO) {
            val logcat = ProcessBuilder(
                "/system/bin/logcat", "-b", "main", "--pid=${Process.myPid()}", "-d", "-t", "500", "-v", "long",
                "ReVeneraNetwork:V", "ReVeneraJS:V", "DownloadJob:V", "DownloadService:V",
                "Library:V", "ShelfCleanup:V", "*:S",
            ).start()
            try {
                logcat.inputStream.use { readRedactedLogs(it, maxBytes) }
            } finally {
                logcat.destroy()
            }
        }
    }
}

// logcat -v long prefixes each entry once. Drop the whole entry, including multiline values and stack traces.
private val entryStart = Regex("""(?m)(?=^\[ \d\d-\d\d \d\d:\d\d:\d\d\.)""")
private val sensitive = Regex(
    """cookie|authorization|\bauth\b|\bbasic\b|bearer|token|webdav|password|passwd|\bpwd\b|secret|""" +
        """(?:api|current|access|private|push|server|signing|hmac)[ _-]?key|\bkey\b|p256dh|signature|""" +
        """registration|revenera_push|[a-f0-9]{64}|://|密码|密钥""",
    RegexOption.IGNORE_CASE,
)

internal fun readRedactedLogs(input: InputStream, maxBytes: Int): String {
    val bytes = input.readNBytes(maxBytes.coerceIn(0, 256 * 1024))
    // Discard a partial final UTF-8 code point. A replacement character could exceed the caller's byte budget.
    val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.IGNORE)
        .decode(ByteBuffer.wrap(bytes)).toString()
    return text.splitToSequence(entryStart).filterNot(sensitive::containsMatchIn).joinToString("")
}
