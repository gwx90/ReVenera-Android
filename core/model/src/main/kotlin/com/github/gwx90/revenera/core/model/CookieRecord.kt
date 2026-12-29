package com.github.gwx90.revenera.core.model

/** Persistent cookie row backing the OkHttp CookieJar. */
data class CookieRecord(
    val name: String,
    val value: String,
    val domain: String,
    val path: String = "/",
    /** Epoch milliseconds; null is a session cookie. */
    val expiresEpochMs: Long? = null,
    val secure: Boolean = false,
    val httpOnly: Boolean = false,
) {
    fun isExpired(nowEpochMs: Long): Boolean =
        expiresEpochMs != null && expiresEpochMs <= nowEpochMs

    val isSessionCookie: Boolean get() = expiresEpochMs == null
}
