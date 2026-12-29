package com.github.gwx90.revenera.core.jsengine

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.ImageDecoder
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.net.toUri
import com.github.gwx90.revenera.core.network.ForegroundActivity
import com.github.gwx90.revenera.core.network.ReVeneraHttpClient
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class AndroidJsUiBridge(context: Context, private val http: ReVeneraHttpClient) : JsUiBridge {
    private val foreground = ForegroundActivity.get(context)
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val nextId = AtomicLong()
    private class Loading(val owner: QuickJsRuntime, val dialog: AlertDialog, val callback: JsCallbackRef?)

    // Queue even main-thread calls so cancel/detach cannot overtake a pending show.
    private val loading = mutableMapOf<Long, Loading>()

    override fun showMessage(message: String?) {
        if (message.isNullOrEmpty()) return
        main.launch {
            val activity = foreground.current() ?: return@launch
            Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
        }
    }

    override fun launchUrl(url: String?) {
        val target = url?.toHttpUrlOrNull() ?: return
        main.launch {
            val activity = foreground.current() ?: return@launch
            runCatching {
                activity.startActivity(Intent(Intent.ACTION_VIEW, target.toString().toUri()))
            }
        }
    }

    override fun showLoading(owner: QuickJsRuntime, onCancel: JsCallbackRef?): Long {
        val id = nextId.incrementAndGet()
        main.launch {
            val activity = foreground.current()
            if (activity == null) {
                onCancel?.let { releaseLoading(it, false) }
                return@launch
            }
            try {
                val dialog = AlertDialog.Builder(activity)
                    .setView(ProgressBar(activity))
                    .setCancelable(onCancel != null)
                    .setOnCancelListener { finishLoading(id, true) }
                    .setOnDismissListener { finishLoading(id) }
                    .create()
                loading[id] = Loading(owner, dialog, onCancel)
                mount(activity, dialog)
            } catch (_: RuntimeException) {
                if (id in loading) finishLoading(id)
                else onCancel?.let { releaseLoading(it, false) }
            }
        }
        return id
    }

    override fun cancelLoading(id: Long) {
        main.launch { finishLoading(id) }
    }

    override fun detach(owner: QuickJsRuntime) {
        main.launch {
            loading.filterValues { it.owner === owner }.keys.forEach { finishLoading(it) }
        }
    }

    private fun finishLoading(id: Long, userCancelled: Boolean = false) {
        val entry = loading.remove(id) ?: return
        unmount(entry.dialog)
        entry.callback?.let { releaseLoading(it, userCancelled) }
    }

    private fun releaseLoading(callback: JsCallbackRef, userCancelled: Boolean) {
        main.launch(Dispatchers.Default) {
            try {
                if (userCancelled) runCatching { callback.call() }
            } finally {
                runCatching { callback.release() }
            }
        }
    }

    private suspend fun JsCallbackRef.call(vararg args: Any?): String? {
        val result = invoke(*args)
        return try {
            result as? String
        } finally {
            JsValues.releaseAll(result)
        }
    }

    private fun mount(activity: Activity, dialog: AlertDialog) {
        dialog.setOwnerActivity(activity)
        foreground.watch(dialog)
        dialog.show()
    }

    private fun unmount(dialog: AlertDialog) {
        foreground.unwatch(dialog)
        runCatching { dialog.dismiss() }
    }

    private suspend fun <T> present(
        build: CoroutineScope.(Activity, CompletableDeferred<T?>) -> AlertDialog,
    ): T? = withContext(Dispatchers.Main.immediate) {
        val activity = foreground.current() ?: return@withContext null
        val answer = CompletableDeferred<T?>()
        val dialog = build(activity, answer)
        dialog.setOnDismissListener { answer.complete(null) }
        try {
            if (runCatching { mount(activity, dialog) }.isFailure) return@withContext null
            answer.await()
        } finally {
            coroutineContext.cancelChildren()
            unmount(dialog)
        }
    }

    override suspend fun showDialog(title: String?, content: String?, actions: List<*>?) =
        present<Unit> { activity, answer ->
            val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            content?.let { column.addView(TextView(activity).apply { text = it }) }
            val buttons = actions.orEmpty().filterIsInstance<Map<*, *>>()
            var busy = false
            val dialog = AlertDialog.Builder(activity).setTitle(title)
                .setView(ScrollView(activity).apply { addView(column) }).create()
            for (action in buttons) {
                val style = if (action["style"] == "filled") {
                    android.R.attr.buttonStyle
                } else {
                    android.R.attr.borderlessButtonStyle
                }
                val button = Button(activity, null, style)
                button.text = action["text"]?.toString()
                if (action["style"] == "danger") button.setTextColor(Color.RED)
                button.setOnClickListener {
                    if (busy) return@setOnClickListener
                    busy = true
                    val index = column.indexOfChild(button)
                    column.removeViewAt(index)
                    column.addView(ProgressBar(activity), index)
                    dialog.setCancelable(false)
                    launch {
                        runCatching { (action["callback"] as? JsCallbackRef)?.call() }
                            .onSuccess { answer.complete(null) }
                            .onFailure { answer.completeExceptionally(it) }
                    }
                }
                column.addView(button)
            }
            if (buttons.isEmpty()) {
                dialog.setButton(AlertDialog.BUTTON_POSITIVE, activity.getString(android.R.string.ok)) { _, _ -> }
            }
            dialog
        }

    override suspend fun showInputDialog(title: String?, validator: JsCallbackRef?, image: Any?) =
        present<String> { activity, answer ->
            val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            if (image is String || image is ByteArray) {
                val captcha = ImageView(activity).apply { adjustViewBounds = true }
                column.addView(captcha)
                launch {
                    val bitmap = withContext(Dispatchers.IO) {
                        runCatching {
                            val bytes = when (image) {
                                is ByteArray -> image
                                else -> http.request("GET", image as String, cacheTimeSeconds = 0).bodyBytes
                            }
                            ImageDecoder.decodeBitmap(ImageDecoder.createSource(bytes)) { decoder, info, _ ->
                                val longest = maxOf(info.size.width, info.size.height)
                                if (longest > 1024) decoder.setTargetSampleSize(1 + (longest - 1) / 1024)
                            }
                        }.getOrNull()
                    }
                    captcha.setImageBitmap(bitmap)
                }
            }
            val input = EditText(activity).apply { setSingleLine() }
            column.addView(input)
            val dialog = AlertDialog.Builder(activity).setTitle(title).setView(column)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, null).create()
            dialog.setOnShowListener {
                val submit = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                submit.setOnClickListener {
                    val value = input.text.toString()
                    submit.isEnabled = false
                    input.isEnabled = false
                    launch {
                        val error = try {
                            validator?.call(value)
                        } catch (failure: Exception) {
                            answer.completeExceptionally(failure)
                            return@launch
                        }
                        if (error == null) answer.complete(value)
                        else {
                            submit.isEnabled = true
                            input.isEnabled = true
                            input.error = error
                        }
                    }
                }
            }
            dialog
        }

    override suspend fun showSelectDialog(title: String?, options: List<*>?, initialIndex: Int?) =
        present<Int> { activity, answer ->
            val items = options.orEmpty().map { it.toString() }.toTypedArray()
            AlertDialog.Builder(activity).setTitle(title)
                .setSingleChoiceItems(items, initialIndex?.takeIf { it in items.indices } ?: -1) { _, index ->
                    answer.complete(index)
                }
                .setNegativeButton(android.R.string.cancel, null).create()
        }
}
