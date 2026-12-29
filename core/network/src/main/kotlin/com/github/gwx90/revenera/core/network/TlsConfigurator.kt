package com.github.gwx90.revenera.core.network

import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient

object ReVeneraTlsConfigurator {
    fun apply(builder: OkHttpClient.Builder, config: NetworkConfig) {
        if (config.ignoreBadCertificate && BuildConfig.DEBUG) {
            val trustManager = TrustAllManager
            val factory = sslSocketFactory(trustManager)
            builder.sslSocketFactory(
                if (config.sni) factory else NoSniSslSocketFactory(factory),
                trustManager,
            )
            builder.hostnameVerifier(HostnameVerifier { _, _ -> true })
        } else if (!config.sni) {
            val trustManager = systemTrustManager()
            builder.sslSocketFactory(NoSniSslSocketFactory(sslSocketFactory(trustManager)), trustManager)
        }
    }

    private fun sslSocketFactory(trustManager: X509TrustManager): SSLSocketFactory =
        SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustManager), null)
        }.socketFactory

    private fun systemTrustManager(): X509TrustManager {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        return factory.trustManagers.filterIsInstance<X509TrustManager>().singleOrNull()
            ?: error("No system X509TrustManager available")
    }

    private object TrustAllManager : X509TrustManager {
        override fun checkClientTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String) = Unit
        override fun checkServerTrusted(chain: Array<java.security.cert.X509Certificate>, authType: String) = Unit
        override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> = emptyArray()
    }

    /** Removes SNI names from sockets immediately before OkHttp starts a handshake. */
    private class NoSniSslSocketFactory(private val delegate: SSLSocketFactory) : SSLSocketFactory() {
        private fun configured(socket: Socket): Socket {
            if (socket is SSLSocket) {
                val parameters: SSLParameters = socket.sslParameters
                parameters.serverNames = emptyList()
                socket.sslParameters = parameters
            }
            return socket
        }

        override fun createSocket(): Socket = configured(delegate.createSocket())
        override fun createSocket(host: String, port: Int): Socket = configured(delegate.createSocket(host, port))
        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            configured(delegate.createSocket(host, port, localHost, localPort))
        override fun createSocket(host: InetAddress, port: Int): Socket =
            configured(delegate.createSocket(host, port))
        override fun createSocket(
            address: InetAddress,
            port: Int,
            localAddress: InetAddress,
            localPort: Int,
        ): Socket = configured(delegate.createSocket(address, port, localAddress, localPort))

        override fun createSocket(socket: Socket, host: String, port: Int, autoClose: Boolean): Socket =
            configured(delegate.createSocket(socket, host, port, autoClose))

        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites
    }
}
