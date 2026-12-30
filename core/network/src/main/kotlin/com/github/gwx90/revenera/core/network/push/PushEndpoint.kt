package com.github.gwx90.revenera.core.network.push

import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val numericLabel = Regex("(?i)([0-9]+|0x[0-9a-f]+)")
private val localSuffixes = listOf(".localhost", ".local", ".internal", ".home.arpa", ".lan")

// A self-hosted relay may be on a LAN. Only the distributor has a public-address requirement.
internal fun relayOrigin(value: String): HttpUrl = httpsUrl(value, originOnly = true)

/** Reject ambiguous numeric hosts before an HTTP client can canonicalize them. */
private fun httpsUrl(value: String, originOnly: Boolean = false): HttpUrl {
    require(value.length in 1..4096 && '\\' !in value && '#' !in value)
    val uri = try {
        URI(value)
    } catch (_: java.net.URISyntaxException) {
        throw IllegalArgumentException("Invalid push URL")
    }
    val host = requireNotNull(uri.host)
    require(uri.scheme == "https" && uri.rawUserInfo == null && '%' !in host)
    require(!uri.rawAuthority.endsWith(':') && (uri.port == -1 || uri.port in 1..65535))
    if (originOnly) require(uri.port > 0 && uri.rawPath.isEmpty() && uri.rawQuery == null)
    val url = requireNotNull(value.toHttpUrlOrNull())
    if (host.startsWith('[')) {
        // Mapped IPv6 literals are folded to IPv4 by both InetAddress and OkHttp.
        require(':' in url.host)
    } else {
        require(host.length <= 253 && !host.endsWith('.'))
        val parts = host.split('.')
        if (parts.all { numericLabel.matches(it) }) {
            require(parts.size == 4 && parts.all { part ->
                val number = part.toIntOrNull()
                number != null && number in 0..255 && number.toString() == part
            })
        }
    }
    return url
}

/** Reject unusable endpoints before overwriting a working registration. */
fun validatePushEndpoint(url: String, p256dh: String?, auth: String?) {
    checkPushEndpoint(url)
    require((p256dh == null) == (auth == null))
    if (p256dh != null && auth != null) require(p256dh.length in 1..128 && auth.length in 1..64)
}

/**
 * The phone sends the URL as data to the paired relay. Its DNS may return proxy Fake-IP addresses.
 * The Go relay checks public DNS answers at registration and on each delivery, then pins
 * DialContext to those checked addresses without following redirects.
 */
internal fun checkPushEndpoint(value: String) {
    val host = httpsUrl(value).host // OkHttp normalizes domain names to lowercase.
    if (':' in host || host.all { it == '.' || it.isDigit() }) {
        require(InetAddress.getByName(host).isPublicAddress()) { "Non-public push endpoint" }
    } else {
        require('.' in host && !numericLabel.matches(host.substringAfterLast('.')))
        require(host != "home.arpa" && localSuffixes.none(host::endsWith)) { "Local push endpoint" }
    }
}

private fun InetAddress.isPublicAddress(): Boolean {
    val bytes = address
    val a = bytes[0].toInt() and 255
    val b = bytes[1].toInt() and 255
    val c = bytes[2].toInt() and 255
    if (this is Inet6Address) {
        // Global unicast only, excluding special-use, documentation and 6to4 prefixes.
        return a in 0x20..0x3f &&
            !(a == 0x20 && b == 1 && (c < 2 || (c == 0x0d && bytes[3] == 0xb8.toByte()))) &&
            !(a == 0x20 && b == 2) && !(a == 0x3f && b == 0xff && c < 0x10)
    }
    return when (a) {
        0, 10, 127, in 224..255 -> false
        100 -> b !in 64..127
        169 -> b != 254
        172 -> b !in 16..31
        192 -> b != 168 && !(b == 0 && (c == 0 || c == 2)) && !(b == 88 && c == 99)
        198 -> b !in 18..19 && !(b == 51 && c == 100)
        203 -> b != 0 || c != 113
        else -> true
    }
}
