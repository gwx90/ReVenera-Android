@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.github.gwx90.revenera.feature.sources.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.github.gwx90.revenera.core.designsystem.LocalReVeneraHaptics
import com.github.gwx90.revenera.feature.sources.domain.WEBVIEW_CAPTURE_EXPRESSION
import com.github.gwx90.revenera.feature.sources.domain.isSameOrigin
import com.github.gwx90.revenera.feature.sources.domain.parseWebViewCapture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * WebView login: the source decides when the page counts as logged in, then the
 * cookie header and localStorage are handed back for persisting.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebViewLoginDialog(
    url: String,
    onDismiss: () -> Unit,
    isLogged: suspend (url: String, title: String) -> Boolean,
    onCaptured: (url: String, cookieHeader: String?, localStorageJson: String?) -> Unit,
) {
    val haptics = LocalReVeneraHaptics.current
    val scope = rememberCoroutineScope()
    val check = rememberUpdatedState(isLogged)
    val captured = rememberUpdatedState(onCaptured)
    var finished by remember(url) { mutableStateOf(false) }
    var webView by remember { mutableStateOf<WebView?>(null) }

    val validate: (WebView, String?, String?) -> Unit = { view, pageUrl, title ->
        if (!finished && pageUrl != null && isSameOrigin(url, pageUrl)) {
            scope.launch {
                val logged = try {
                    check.value(pageUrl, title.orEmpty())
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    false
                }
                // The page must still be on the URL the source approved, both now and
                // when the cookies are read, so credentials never mix across origins.
                if (logged && !finished && isSameOrigin(pageUrl, view.url)) {
                    val cookies = CookieManager.getInstance().getCookie(pageUrl)
                    view.evaluateJavascript(WEBVIEW_CAPTURE_EXPRESSION) { json ->
                        if (!finished && isSameOrigin(pageUrl, parseWebViewCapture(json).href)) {
                            finished = true
                            captured.value(pageUrl, cookies, json)
                        }
                    }
                }
            }
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "浏览器登录",
                        style = MaterialTheme.typography.titleMediumEmphasized,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptics.tap(); onDismiss() }) { Text("关闭") }
                }
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { context ->
                        WebView(context).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            webViewClient = object : WebViewClient() {
                                override fun onRenderProcessGone(
                                    view: WebView,
                                    detail: RenderProcessGoneDetail,
                                ): Boolean = true

                                override fun onPageFinished(view: WebView, pageUrl: String) {
                                    validate(view, pageUrl, view.title)
                                }
                            }
                            webChromeClient = object : WebChromeClient() {
                                override fun onReceivedTitle(view: WebView, title: String?) {
                                    validate(view, view.url, title)
                                }
                            }
                            loadUrl(url)
                            webView = this
                        }
                    },
                )
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webView?.destroy()
            webView = null
        }
    }
}
