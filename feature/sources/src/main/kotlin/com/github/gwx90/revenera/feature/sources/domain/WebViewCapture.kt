package com.github.gwx90.revenera.feature.sources.domain

import java.net.URI
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What a finished WebView login page reports: its final URL and its localStorage. */
data class WebViewCapture(val href: String?, val storage: Map<String, String>)

/** Collects the URL and localStorage in one round trip so both describe the same page. */
const val WEBVIEW_CAPTURE_EXPRESSION: String =
    "JSON.stringify({href: window.location.href, " +
        "storage: Object.fromEntries(Object.entries(window.localStorage))})"

/**
 * Decodes the capture reply. evaluateJavascript hands back a JSON string literal,
 * so a quoted payload is unwrapped before it is read as the capture object.
 */
fun parseWebViewCapture(json: String?): WebViewCapture {
    if (json.isNullOrBlank()) return WebViewCapture(null, emptyMap())
    val parsed = runCatching { Json.parseToJsonElement(json) }.getOrNull() ?: return WebViewCapture(null, emptyMap())
    val root = if (parsed is JsonPrimitive && parsed.isString) {
        runCatching { Json.parseToJsonElement(parsed.content) }.getOrNull()
    } else {
        parsed
    } as? JsonObject ?: return WebViewCapture(null, emptyMap())
    val href = (root["href"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
    val storage = (root["storage"] as? JsonObject)
        .orEmpty()
        .mapNotNull { (key, value) -> (value as? JsonPrimitive)?.content?.let { key to it } }
        .toMap()
    return WebViewCapture(href, storage)
}

/** True when both URLs share scheme, host and effective port, so credentials cannot mix. */
fun isSameOrigin(expected: String, actual: String?): Boolean {
    val origin = originOf(expected) ?: return false
    return origin == originOf(actual)
}

private fun originOf(url: String?): String? {
    if (url.isNullOrBlank()) return null
    val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase() ?: return null
    val host = uri.host?.lowercase() ?: return null
    val port = when {
        uri.port >= 0 -> uri.port
        scheme == "https" -> 443
        scheme == "http" -> 80
        else -> -1
    }
    return scheme + "://" + host + ":" + port
}
