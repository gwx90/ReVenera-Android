package com.github.gwx90.revenera.core.network

import android.content.Context
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ProtocolException
import java.net.Proxy
import java.net.ProxySelector
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asExecutor
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import org.chromium.net.CronetEngine
import org.chromium.net.CronetException
import org.chromium.net.CronetProvider
import org.chromium.net.UrlRequest
import org.chromium.net.UrlResponseInfo
import org.chromium.net.apihelpers.UploadDataProviders

enum class HttpTransportRoute { CRONET_H3, OKHTTP5 }

fun NetworkConfig.transportRoute(cronetAvailable: Boolean): HttpTransportRoute =
    if (cronetAvailable && proxy.trim().lowercase() in setOf("direct", "system") &&
        (!enableDnsOverrides || dnsOverrides.isEmpty()) && sni && !ignoreBadCertificate
    ) HttpTransportRoute.CRONET_H3 else HttpTransportRoute.OKHTTP5

// Never select a platform, Play Services, or Java fallback provider.
internal fun embeddedEngine(context: Context): CronetEngine? = try {
    CronetProvider.getAllProviders(context)
        .firstOrNull { it.name == CronetProvider.PROVIDER_NAME_APP_PACKAGED && it.isEnabled }
        ?.createBuilder()?.enableQuic(true)?.enableHttp2(true)?.enableBrotli(true)?.build()
} catch (_: LinkageError) {
    null
} catch (_: RuntimeException) {
    null
}

/** The facade retains the upload array so Cronet never buffers an OkHttp body a second time. */
internal class TransportOptions(val body: ByteArray?, val followRedirects: Boolean, val signal: Job)

/** Application interceptor after the UA policy, before OkHttp's content decoding.
 * Each redirect starts a fresh exchange so cookies and credentials are scoped to its origin. */
internal class CronetTransport(
    private val jar: CookieJar,
    private val direct: Boolean,
    private val cleartextPermitted: (String) -> Boolean = ::defaultCleartextPermitted,
    private val exchange: (Request, Int) -> Response,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        var request = chain.request()
        val options = request.tag(TransportOptions::class.java)
        if (!request.url.isHttps || (options == null && request.body != null)) return chain.proceed(request)
        val requestJar = request.tag(CookieJar::class.java) ?: jar
        repeat(21) {
            if (chain.call().isCanceled()) throw InterruptedIOException("请求已取消")
            // Embedded Cronet inherits Android's proxy. Explicit direct must bypass it.
            if (direct && ProxySelector.getDefault()?.select(request.url.toUri())?.any { it != Proxy.NO_PROXY } == true) {
                return chain.proceed(request)
            }
            val outbound = if (request.header("Cookie") != null) request else {
                val values = requestJar.loadForRequest(request.url)
                if (values.isEmpty()) request else request.newBuilder()
                    .header("Cookie", values.joinToString("; ") { it.name + "=" + it.value }).build()
            }
            val response = exchange(outbound.forExchange(), chain.readTimeoutMillis())
            val cookies = Cookie.parseAll(request.url, response.headers)
            if (cookies.isNotEmpty()) requestJar.saveFromResponse(request.url, cookies)
            if (options?.followRedirects == false || !response.isRedirect) return response
            val rawTarget = response.header("Location")?.let(request.url::resolve) ?: return response
            response.close()
            val upgraded = rawTarget.upgradeBlockedCleartext(cleartextPermitted)
            // Leave an exact downgrade to OkHttp's platform policy instead of replaying the same HTTPS request.
            val target = if (!rawTarget.isHttps && upgraded == request.url) rawTarget else upgraded
            val next = request.newBuilder().url(target)
            if (request.url.host != target.host || request.url.port != target.port || !target.isHttps) {
                next.removeHeader("Authorization").removeHeader("Cookie").removeHeader("Proxy-Authorization")
            }
            if (response.code !in 307..308 && request.method != "HEAD") {
                next.get().removeHeader("Content-Type").removeHeader("Content-Length")
            }
            request = next.build()
            if (!target.isHttps) return chain.proceed(request)
        }
        throw ProtocolException("重定向次数过多")
    }
}

private val managedHeaders = setOf("content-length", "host", "transfer-encoding", "accept-encoding", "connection")

internal fun CronetEngine.exchange(request: Request, timeoutMs: Int): Response {
    val options = request.tag(TransportOptions::class.java)
    val executor = Dispatchers.Default.asExecutor()
    val callback = Exchange(request)
    val builder = newUrlRequestBuilder(request.url.toString(), callback, executor)
        .setHttpMethod(request.method).disableCache()
    for ((name, value) in request.headers) {
        // Cronet advertises and decodes Brotli/gzip itself.
        if (name.lowercase() !in managedHeaders) builder.addHeader(name, value)
    }
    request.body?.let { body ->
        if (request.header("Content-Type") == null) {
            builder.addHeader("Content-Type", body.contentType()?.toString() ?: "application/octet-stream")
        }
        val bytes = options?.body ?: ByteArray(0)
        builder.setUploadDataProvider(UploadDataProviders.create(bytes), executor)
    }
    return builder.build().awaitResponse(callback.result, timeoutMs, options?.signal)
}

internal fun UrlRequest.awaitResponse(result: CompletableFuture<Response>, timeoutMs: Int, signal: Job?): Response {
    start()
    // Register after start: cancel on an unstarted UrlRequest is a no-op.
    val listener = signal?.invokeOnCompletion { cause ->
        if (cause != null) {
            cancel()
            result.completeExceptionally(cause)
        }
    }
    return try {
        if (timeoutMs == 0) result.get() else result.get(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
    } catch (e: ExecutionException) {
        throw IOException("网络请求失败", e.cause)
    } catch (_: TimeoutException) {
        cancel()
        throw java.net.SocketTimeoutException("等待服务器响应超时")
    } catch (_: InterruptedException) {
        cancel()
        Thread.currentThread().interrupt()
        throw InterruptedIOException("网络请求已中断")
    } finally {
        listener?.dispose()
    }
}

private class Exchange(private val original: Request) : UrlRequest.Callback() {
    val result = CompletableFuture<Response>()
    private val data = Buffer()

    override fun onRedirectReceived(request: UrlRequest, info: UrlResponseInfo, newLocationUrl: String) {
        finish(info)
        request.cancel()
    }

    override fun onResponseStarted(request: UrlRequest, info: UrlResponseInfo) {
        request.read(ByteBuffer.allocateDirect(64 * 1024))
    }

    override fun onReadCompleted(request: UrlRequest, info: UrlResponseInfo, buffer: ByteBuffer) {
        buffer.flip()
        data.write(buffer)
        buffer.clear()
        request.read(buffer)
    }

    override fun onSucceeded(request: UrlRequest, info: UrlResponseInfo) = finish(info)

    private fun finish(info: UrlResponseInfo) {
        val headers = Headers.Builder()
        for ((name, value) in info.allHeadersAsList) {
            if (!name.equals("content-encoding", true) && !name.equals("content-length", true)) {
                headers.addUnsafeNonAscii(name, value)
            }
        }
        val protocol = when {
            info.negotiatedProtocol.startsWith("h3") -> Protocol.QUIC
            info.negotiatedProtocol == "h2" -> Protocol.HTTP_2
            else -> Protocol.HTTP_1_1
        }
        val fields = headers.build()
        result.complete(Response.Builder().request(original).protocol(protocol).code(info.httpStatusCode)
            .message(info.httpStatusText).headers(fields)
            .body(data.asResponseBody(fields["Content-Type"]?.toMediaTypeOrNull(), data.size)).build())
    }

    override fun onCanceled(request: UrlRequest, info: UrlResponseInfo?) {
        result.completeExceptionally(InterruptedIOException("网络请求已取消"))
    }

    override fun onFailed(request: UrlRequest, info: UrlResponseInfo?, error: CronetException) {
        result.completeExceptionally(error)
    }
}
