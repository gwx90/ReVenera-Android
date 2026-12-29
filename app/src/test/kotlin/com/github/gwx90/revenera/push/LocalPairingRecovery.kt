package com.github.gwx90.revenera.push

import android.app.Application
import android.net.Uri
import com.github.gwx90.revenera.core.network.push.PushStore
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import java.io.File
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue

// A replacement relay must require explicit local recovery before it can accept an invitation.
internal fun verifyLocalRecovery(app: Application, document: Uri?, offline: Boolean, registered: () -> Boolean) {
    val store = PushStore(app)
    val gateway = FollowGateway(store, PushChannel(app, store))
    val file = File(app.noBackupFilesDir, "revenera_push.json")
    val oldId = "a".repeat(22)
    val config = if (document == null) """"unifiedPush":{"instance":"old","active":true}"""
        else """"project":"private-app","androidClient":{"fid":"${"b".repeat(22)}"}"""
    val transport = if (document == null) """"transport":"poll"""" else """"transport":"fcm","project":"private-app""""
    val server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val requests = ConcurrentLinkedQueue<String>()
    try {
        val pin = server.configureTls()
        server.createContext("/") { request ->
            requests.add(request.requestURI.path)
            val reply = """{$transport,"secret":"${"cd".repeat(32)}"}""".encodeToByteArray()
            request.sendResponseHeaders(200, reply.size.toLong())
            request.responseBody.use { it.write(reply) }
        }
        server.start()
        val origin = "https://127.0.0.1:${server.address.port}"
        // A stopped loopback listener fails immediately. Otherwise the same address serves a new certificate.
        val oldOrigin = if (offline) {
            ServerSocket(0, 1, server.address.address).use { "https://127.0.0.1:${it.localPort}" }
        } else origin
        val initial = """{"generation":1,"installation":"$oldId","endpoint":"$oldOrigin","pin":"${"0".repeat(64)}",
            "secret":"${"ab".repeat(32)}","events":["${"1".repeat(32)}"],$config}"""
        file.writeText(initial)
        val invite = gateway.parseInvite("""{"v":1,"endpoint":"$origin","pin":"$pin","code":"${"a".repeat(64)}"}""")
        val failure = if (offline) ConnectException::class.java else SSLHandshakeException::class.java
        assertThrows(failure) { runBlocking { gateway.unsubscribe(oldId, forget = true) } }
        assertThrows(IllegalStateException::class.java) { runBlocking { invite.confirm(document) } }
        assertThrows(IllegalStateException::class.java) { runBlocking { gateway.forgetLocal("stale") } }
        assertTrue(registered())
        assertTrue(initial == file.readText())
        assertTrue(requests.isEmpty())
        runBlocking {
            val previous = store.snapshot()
            gateway.forgetLocal(oldId)
            assertFalse(registered())
            assertNull(gateway.connection.first().installation)
            assertEquals(setOf("generation"), clientJson.parseToJsonElement(file.readText()).jsonObject.keys)
            assertTrue(requests.isEmpty())
            val fresh = invite.confirm(document)
            assertTrue(fresh != oldId)
            assertNull(store.updateClient(previous, previous.client))
            assertEquals(fresh, gateway.connection.first().installation)
            assertEquals(listOf("/v2/pair"), requests.toList())
        }
    } finally {
        server.stop(0)
    }
}

internal fun HttpsServer.configureTls(): String {
    val file = File(File("build/tmp").apply { mkdirs() }, "relay-${UUID.randomUUID()}.p12")
    val password = UUID.randomUUID().toString()
    val keys = KeyStore.getInstance("PKCS12")
    try {
        val tool = ProcessBuilder(
            File(System.getProperty("java.home"), "bin/keytool").path, "-genkeypair", "-alias", "relay",
            "-keyalg", "EC", "-storetype", "PKCS12", "-keystore", file.absolutePath,
            "-storepass", password, "-dname", "CN=relay",
        ).start()
        check(tool.waitFor(15, TimeUnit.SECONDS) && tool.exitValue() == 0)
        file.inputStream().use { keys.load(it, password.toCharArray()) }
    } finally {
        file.delete()
    }
    val manager = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
    manager.init(keys, password.toCharArray())
    httpsConfigurator = HttpsConfigurator(SSLContext.getInstance("TLS").apply { init(manager.keyManagers, null, null) })
    return MessageDigest.getInstance("SHA-256").digest(keys.getCertificate("relay").encoded).toHexString()
}
