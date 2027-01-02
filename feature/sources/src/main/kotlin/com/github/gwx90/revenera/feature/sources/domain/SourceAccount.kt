package com.github.gwx90.revenera.feature.sources.domain

import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.jsengine.JsValues
import com.github.gwx90.revenera.core.network.RoomCookieJar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** The account surface a source declares through its own account object. */
data class SourceAccountConfig(
    val hasPasswordLogin: Boolean,
    val hasCookieLogin: Boolean,
    val hasWebViewLogin: Boolean,
    val cookieFields: List<String>,
    val loginWebsite: String?,
    val registerWebsite: String?,
)

fun ComicSource.accountConfig(): SourceAccountConfig? {
    val declared = metadata["account"] as? Map<*, *> ?: return null
    // cookieFields and the login website live in their nested login objects, as in the parser.
    val cookieFields = ((declared["loginWithCookies"] as? Map<*, *>)?.get("fields") as? List<*>)
        .orEmpty()
        .mapNotNull { (it as? String)?.takeIf(String::isNotBlank) }
    return SourceAccountConfig(
        hasPasswordLogin = capabilities["account.login"] == true,
        hasCookieLogin = capabilities["account.loginWithCookies"] == true && cookieFields.isNotEmpty(),
        hasWebViewLogin = capabilities["account.loginWithWebview"] == true,
        cookieFields = cookieFields,
        loginWebsite = ((declared["loginWithWebview"] as? Map<*, *>)?.get("url") as? String)
            ?.takeIf { it.isNotBlank() },
        registerWebsite = (declared["registerWebsite"] as? String)?.takeIf { it.isNotBlank() },
    )
}

data class LoginOutcome(val success: Boolean, val message: String?)

/** Sources report a failed login by throwing; a literal false is the other failure shape. */
fun loginOutcomeOf(value: Any?): LoginOutcome =
    if (value == false) LoginOutcome(false, "登录失败") else LoginOutcome(true, null)

suspend fun ComicSource.loginOutcome(account: String, password: String): LoginOutcome {
    var result: Any? = null
    return try {
        result = login(account, password)
        loginOutcomeOf(result)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        LoginOutcome(false, error.jsMessage("登录失败"))
    } finally {
        withContext(NonCancellable) { JsValues.releaseAll(result) }
    }
}

/** Re-runs the stored account and password, which is what an expired session needs. */
suspend fun ComicSource.reLoginOutcome(): LoginOutcome {
    val saved = loadData("account") as? List<*> ?: return LoginOutcome(false, "没有保存的账号")
    if (saved.size != 2 || saved.any { it == null }) return LoginOutcome(false, "没有保存的账号")
    return loginOutcome(saved[0].toString(), saved[1].toString())
}

/** QuickJS reports thrown errors as "Error: message"; the prefix is noise in the UI. */
private fun Throwable.jsMessage(fallback: String): String =
    (message ?: fallback).removePrefix("Error: ").ifBlank { fallback }

/**
 * Writes a finished WebView login back: cookies into the shared Room cookie jar,
 * localStorage into the source data, and the source's own success callback decides
 * whether the session counts as logged in.
 */
suspend fun ComicSource.completeWebViewLogin(
    cookieJar: RoomCookieJar,
    url: String,
    cookieHeader: String?,
    captureJson: String?,
): LoginOutcome {
    val capture = parseWebViewCapture(captureJson)
    if (!acceptsWebPage(url, capture.href) || (captureJson != null && capture.href == null)) {
        return LoginOutcome(false, "请返回登录站点完成验证")
    }
    var result: Any? = null
    return try {
        result = onWebViewLoginSuccess(capture.storage, url, cookieHeader, cookieJar)
        loginOutcomeOf(result)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        LoginOutcome(false, error.jsMessage("登录失败"))
    } finally {
        withContext(NonCancellable) { JsValues.releaseAll(result) }
    }
}