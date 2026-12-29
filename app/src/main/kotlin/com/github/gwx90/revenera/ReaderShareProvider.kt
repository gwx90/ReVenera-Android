package com.github.gwx90.revenera

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File
import java.io.OutputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class ReaderShareProvider : FileProvider() {
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r") throw SecurityException("分享的图片只允许读取")
        return super.openFile(uri, mode)
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw SecurityException("分享的图片只允许读取")

    companion object {
        private const val LIFETIME_MS = 24 * 60 * 60 * 1000L

        private fun directory(context: Context) = File(context.cacheDir, "reader-share")

        /** Call on startup or let the next share remove old copies. */
        suspend fun prune(context: Context): Unit = withContext(Dispatchers.IO) {
            val cutoff = System.currentTimeMillis() - LIFETIME_MS
            directory(context).listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() }
        }

        /** Write the selected page once. No URI is granted until the private copy is complete. */
        suspend fun share(activity: Activity, mimeType: String, write: suspend (OutputStream) -> Unit) =
            withContext(Dispatchers.IO) {
                require(mimeType.startsWith("image/")) { "仅支持分享图片" }
                val ext = requireNotNull(MimeTypeMap.getSingleton().getExtensionFromMimeType(mimeType)) { "不支持此图片格式" }
                prune(activity)
                val dir = directory(activity)
                check(dir.mkdirs() || dir.isDirectory) { "无法创建分享目录" }
                val file = File(dir, "${UUID.randomUUID()}.$ext")
                var launched = false
                try {
                    file.outputStream().use { write(it) }
                    check(file.length() > 0) { "分享的图片为空" }
                    val uri = getUriForFile(activity, "${BuildConfig.APPLICATION_ID}.reader.share", file)
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = mimeType
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newRawUri("page", uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    withContext(Dispatchers.Main.immediate) {
                        currentCoroutineContext().ensureActive()
                        activity.startActivity(Intent.createChooser(send, null))
                        launched = true
                    }
                } finally {
                    // The receiving app may open the URI after the chooser returns.
                    if (!launched) file.delete()
                }
            }
    }
}
