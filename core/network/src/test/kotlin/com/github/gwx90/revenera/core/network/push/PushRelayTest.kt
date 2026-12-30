package com.github.gwx90.revenera.core.network.push

import com.github.gwx90.revenera.core.model.DynamicEntry
import com.github.gwx90.revenera.core.model.DynamicResult
import com.github.gwx90.revenera.core.model.FollowCapabilities
import com.github.gwx90.revenera.core.model.FollowScript
import com.github.gwx90.revenera.core.model.FollowSource
import com.github.gwx90.revenera.core.model.FollowSubscription
import com.github.gwx90.revenera.core.model.FollowTestResult
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.security.KeyStore
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PushRelayTest {
    private val server = MockWebServer()
    private val code = "ab".repeat(32)
    private val secret = "cd".repeat(32)
    private val endpoint get() = "https://127.0.0.1:" + server.port

    @Before fun start() {
        server.useHttps(tls.socketFactory)
        server.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After fun close() = server.close()

    private fun invite(host: String = endpoint, hash: String = pin) =
        """{"v":1,"endpoint":"$host","pin":"$hash","code":"$code"}"""

    private fun receive(): RecordedRequest = checkNotNull(server.takeRequest(2, TimeUnit.SECONDS))

    private fun pair(fcm: Boolean = false): PushRelay {
        val transport = if (fcm) """"fcm","project":"test-project"""" else """"poll""""
        server.enqueue(MockResponse.Builder().body("""{"secret":"$secret","transport":$transport}""").build())
        val invitation = PushInvitation.parse(invite())
        val relay = runBlocking { PushRelay.pair(invitation) }
        val request = receive()
        assertEquals("POST", request.method)
        assertEquals("/v2/pair", request.target)
        assertNull(request.headers["Authorization"])
        assertEquals("""{"code":"$code"}""", request.body!!.utf8())
        assertThrows(IllegalArgumentException::class.java) { runBlocking { PushRelay.pair(invitation) } }
        assertFalse(invitation.toString().contains(code))
        assertFalse(relay.toString().contains(secret))
        return relay
    }

    @Test fun negotiateDynamicSourcesOnlyWhenAdvertised() {
        val relay = pair()
        val legacy = FollowCapabilities(FollowSource.entries.map { it.key }.toSet(), false)
        for (status in listOf(404, 405, 501, 200)) {
            server.enqueue(MockResponse.Builder().code(status).body("""{"dynamicSourcesV1":true}""").build())
            assertEquals(legacy, runBlocking { relay.capabilities() })
            val request = receive()
            assertEquals("/v2/capabilities", request.target)
            assertEquals("Bearer $secret", request.headers["Authorization"])
            assertEquals("{}", request.body!!.utf8())
        }
        server.enqueue(MockResponse.Builder().body("""{"builtIns":["jm"],"dynamicSourcesV1":true}""").build())
        assertEquals(FollowCapabilities(setOf("jm"), true), runBlocking { relay.capabilities() })
        server.enqueue(MockResponse.Builder().code(403).build())
        assertThrows(RelayHttpException::class.java) { runBlocking { relay.capabilities() } }
    }

    @Test fun privateFcmRegistersEmptySourcesWithoutCredentials() = verifyEmptySources(fcm = true)
    @Test fun selfHostedRegistersEmptySourcesWithoutCredentials() = verifyEmptySources(fcm = false)

    private fun verifyEmptySources(fcm: Boolean) {
        val relay = pair(fcm)
        val registration = if (fcm) "d".repeat(22) else relay.installation
        val digest = "a".repeat(64)
        val source = DynamicEntry(FollowScript("sample_07", "1.1.9", digest), emptyList())
        val caps = """{"builtIns":["jm"],"dynamicSourcesV1":true,"sourceRegistrationV1":true}"""
        server.enqueue(MockResponse.Builder().body(caps).build())
        assertTrue(runBlocking { relay.capabilities() }.sourceRegistrationV1)
        receive()
        val reply = """{"revision":1,"accepted":["sample_07"],"issues":{},"changes":{}}"""
        server.enqueue(MockResponse.Builder().body(reply).build())
        assertEquals(setOf("sample_07"), runBlocking { relay.syncDynamic(registration, 1, listOf(source)) }.accepted)
        assertEquals(parseObject("""{"registration":"$registration","revision":1,"entries":[
            {"key":"sample_07","version":"1.1.9","sha256":"$digest","ids":[]}]}"""), parseObject(receive().body!!.utf8()))
        for (bad in listOf(source.copy(token = "private"), source.copy(cookie = "sid=x"))) {
            assertThrows(IllegalArgumentException::class.java) { runBlocking { relay.syncDynamic(registration, 2, listOf(bad)) } }
        }
        assertEquals(3, server.requestCount)
        server.enqueue(MockResponse.Builder().body("{}").build())
        runBlocking { relay.sync(mapOf(FollowSource.JM to FollowSubscription(emptyList())), registration) }
        assertEquals(parseObject("""{"registration":"$registration","sources":{"jm":{"ids":[],"token":""}}}"""),
            parseObject(receive().body!!.utf8()))
    }

    @Test fun dynamicSnapshotUsesFidAndOnlyExplicitCredentials() {
        val relay = pair(fcm = true)
        val fid = "d".repeat(22)
        val digest = "a".repeat(64)
        val book = DynamicEntry(FollowScript("baozi", "1.1.6", digest), listOf("xyz"))
        val other = book.copy(script = book.script.copy(key = "custom"), token = "private", cookie = "sid=x")
        val reply = """{"revision":2,"accepted":["baozi"],"issues":{"custom":"source_untrusted"},"changes":{"baozi":{"xyz":100}}}"""
        server.enqueue(MockResponse.Builder().body(reply).build())
        val result = runBlocking { relay.syncDynamic(fid, 2, listOf(book, other)) }
        assertEquals(DynamicResult(2, setOf("baozi"), mapOf("baozi" to mapOf("xyz" to 100L)),
            mapOf("custom" to "source_untrusted")), result)
        val sent = receive()
        assertEquals("/v2/dynamic-sync", sent.target)
        assertEquals("Bearer $secret", sent.headers["Authorization"])
        assertEquals(parseObject("""{"registration":"$fid","revision":2,"entries":[
            {"key":"baozi","version":"1.1.6","sha256":"$digest","ids":["xyz"]},
            {"key":"custom","version":"1.1.6","sha256":"$digest","ids":["xyz"],"token":"private","cookie":"sid=x"}]}"""),
            parseObject(sent.body!!.utf8()))
        assertFalse(other.toString().contains("private"))
        for (invalid in listOf(listOf(book, book), listOf(book.copy(ids = listOf("../"))),
            listOf(book.copy(cookie = "x\r\n")), listOf(book.copy(script = book.script.copy(scriptDigest = "a"))))) {
            assertThrows(IllegalArgumentException::class.java) { runBlocking { relay.syncDynamic(fid, 2, invalid) } }
        }
        assertEquals(2, server.requestCount)
        for (bad in listOf(reply.replace(":2,", ":1,"), reply.replace("xyz", "unknown"))) {
            server.enqueue(MockResponse.Builder().body(bad).build())
            assertThrows(IllegalArgumentException::class.java) { runBlocking { relay.syncDynamic(fid, 2, listOf(book, other)) } }
        }
        server.enqueue(MockResponse.Builder().code(409).build())
        assertThrows(RelayHttpException::class.java) { runBlocking { relay.syncDynamic(fid, 1, emptyList()) } }
    }

    @Test fun invalidInvitationsNeverReachTheServer() {
        val invalid = listOf(
            invite("http://host:443"), invite("https://host"), invite("https://host:65536"),
            invite("https://host:0"), invite("https://user@host:443"), invite("https://host:443/../"),
            invite("https://host:443?foo"), invite("https://256.0.1.1:443"), invite(hash = "0".repeat(63)),
            invite().replace(code, "z".repeat(64)), invite().replace("\"v\":1", "\"v\":2"),
            invite() + " ".repeat(1024), "[]", "{",
        )
        invalid.forEach { raw ->
            assertThrows(IllegalArgumentException::class.java) { PushInvitation.parse(raw) }
        }
        val expired = PushInvitation.parse(invite(), Instant.now().minusSeconds(301))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { PushRelay.pair(expired) } }
        assertEquals(0, server.requestCount)
    }

    @Test fun certificateMustMatchBeforeHttpAndCannotBeReplacedBySpki() {
        for (wrong in listOf("0".repeat(64), spki)) {
            val invitation = PushInvitation.parse(invite(hash = wrong))
            assertThrows(SSLException::class.java) { runBlocking { PushRelay.pair(invitation) } }
        }
        val stale = PushRelay(endpoint, spki, secret, "x".repeat(22), null)
        assertThrows(SSLException::class.java) { runBlocking { stale.sync(emptyMap()) } }
        assertThrows(SSLException::class.java) { runBlocking { stale.updateEndpoint("https://1.1.1.1") } }
        assertEquals(0, server.requestCount)
    }

    @Test fun serverRejectsExpiredInvitationWithoutLeakingPayload() {
        server.enqueue(MockResponse.Builder().code(403).body(code).build())
        val e = assertThrows(RelayHttpException::class.java) {
            runBlocking { PushRelay.pair(PushInvitation.parse(invite())) }
        }
        assertEquals(403, e.status)
        assertFalse(e.toString().contains(code))
    }

    @Test fun pollSyncHasExactlyTwoKeysAndOnlyAuthorizedSourceData() {
        val relay = pair()
        assertTrue(relay.installation.matches(Regex("[A-Za-z0-9_-]{22}")))
        server.enqueue(MockResponse.Builder().body("""{"active":true}""").build())
        val sources = mapOf(
            FollowSource.JM to FollowSubscription(listOf("12")),
            FollowSource.EHENTAI to FollowSubscription(listOf("19/abcde12345")),
        )
        assertEquals("true", runBlocking { relay.sync(sources) }.getValue("active").toString())
        val request = receive()
        assertEquals("POST", request.method)
        assertEquals("/v2/sync", request.target)
        assertEquals("Bearer $secret", request.headers["Authorization"])
        val json = parseObject(request.body!!.utf8())
        assertEquals(setOf("registration", "sources"), json.keys)
        assertEquals(relay.installation, json.string("registration"))
        assertEquals(
            parseObject("""{"jm":{"ids":["12"],"token":""},"ehentai":{"ids":["19/abcde12345"],"token":""}}"""),
            json.getValue("sources").jsonObject,
        )
    }

    @Test fun fcmRequiresActualFirebaseIdAndDoesNotRegisterAPushEndpoint() {
        val relay = pair(fcm = true)
        val fid = "a".repeat(22)
        assertEquals("test-project", relay.project)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { relay.sync(emptyMap()) } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { relay.sync(emptyMap(), fid.drop(1)) } }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { relay.updateEndpoint("https://1.1.1.1") } }
        server.enqueue(MockResponse.Builder().body("{}").build())
        runBlocking { relay.sync(emptyMap(), fid) }
        assertEquals("""{"registration":"$fid","sources":{}}""", receive().body!!.utf8())
    }

    @Test fun testNotificationUsesAuthenticatedPostAndExactStatus() {
        val relay = pair()
        for ((code, body, expected) in listOf(
            Triple(202, "{}", FollowTestResult.SENT),
            Triple(409, """{"reason":"rate_limited"}""", FollowTestResult.RATE_LIMITED),
            Triple(409, """{"reason":"unavailable"}""", FollowTestResult.UNAVAILABLE),
            Triple(409, "{}", FollowTestResult.UNAVAILABLE),
            Triple(409, "", FollowTestResult.UNAVAILABLE),
            Triple(409, " ".repeat(1025) + """{"reason":"rate_limited"}""", FollowTestResult.UNAVAILABLE),
            Triple(502, "upstream", FollowTestResult.UPSTREAM_FAILED),
        )) {
            server.enqueue(MockResponse.Builder().code(code).body(body).build())
            assertEquals(expected, runBlocking { relay.sendTest() })
            val request = receive()
            assertEquals("/v1/test", request.target)
            assertEquals("POST", request.method)
            assertEquals("Bearer $secret", request.headers["Authorization"])
            assertEquals("{}", request.body!!.utf8())
        }
        for (code in listOf(200, 403, 500)) {
            server.enqueue(MockResponse.Builder().code(code).body(secret).build())
            val error = assertThrows(RelayHttpException::class.java) { runBlocking { relay.sendTest() } }
            assertEquals(code, error.status)
            assertFalse(error.toString().contains(secret))
        }
    }

    @Test fun vapidIsOptionalAndMustBeCanonicalUncompressedBase64Url() {
        assertNull(pair().vapid)
        val public = java.security.KeyPairGenerator.getInstance("EC").apply {
            initialize(java.security.spec.ECGenParameterSpec("secp256r1"))
        }.generateKeyPair().public.encoded.takeLast(65).toByteArray()
        val key = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(public)
        fun redeem(value: String): PushRelay {
            val body = """{"secret":"$secret","transport":"poll","vapid":"$value"}"""
            server.enqueue(MockResponse.Builder().body(body).build())
            return runBlocking { PushRelay.pair(PushInvitation.parse(invite())) }
        }
        assertEquals(key, redeem(key).vapid)
        for (bad in listOf("A".repeat(87), key + "=", key.dropLast(1), key.dropLast(1) + "!")) {
            assertThrows(IllegalArgumentException::class.java) { redeem(bad) }
        }
    }

    @Test fun syncBoundsAllFiveSourcesBeforeSending() {
        val relay = pair()
        val ids = (1..500).map { it.toString() }
        val full = mapOf(FollowSource.JM to FollowSubscription(ids))
        val picacg = listOf("a".repeat(24))
        for (bad in listOf(
            full + (FollowSource.COPY to FollowSubscription(listOf("another"))),
            mapOf(FollowSource.JM to FollowSubscription(listOf("JM10"))),
            mapOf(FollowSource.YAMIBO to FollowSubscription(listOf("10"), "unexpected")),
            mapOf(FollowSource.PICACG to FollowSubscription(picacg)),
            mapOf(FollowSource.COPY to FollowSubscription(listOf("x"), "X".repeat(4097))),
            mapOf(FollowSource.COPY to FollowSubscription(emptyList(), "no-sources")),
        )) {
            assertThrows(IllegalArgumentException::class.java) { runBlocking { relay.sync(bad) } }
        }
        assertEquals(1, server.requestCount)
        server.enqueue(MockResponse.Builder().body("{}").build())
        runBlocking { relay.sync(full) }
        assertEquals(2, server.requestCount)
    }

    @Test fun endpointChangesAreSeparateFromSyncAndOnlyUnsupportedCodesFallBack() {
        val relay = pair()
        val url = "https://1.1.1.1/push/42"
        for (remove in listOf(false, true)) {
            server.enqueue(MockResponse.Builder().code(200).body("{}").build())
            val status = runBlocking {
                if (remove) relay.updateEndpoint(url, remove = true)
                else relay.updateEndpoint(url, p256dh = "public", auth = "salt")
            }
            assertEquals(EndpointSupport.SUPPORTED, status)
            val request = receive()
            assertEquals("/v2/push-endpoint", request.target)
            assertEquals(if (remove) "DELETE" else "POST", request.method)
            assertEquals("Bearer $secret", request.headers["Authorization"])
            val json = parseObject(request.body!!.utf8())
            assertEquals(relay.installation, json.string("registration"))
            assertEquals(url, json.string("endpoint"))
            if (remove) assertEquals(2, json.size) else {
                assertEquals("public", json.string("p256dh"))
                assertEquals("salt", json.string("auth"))
            }
        }
        for (status in listOf(404, 405, 501)) {
            server.enqueue(MockResponse.Builder().code(status).body("unsupported").build())
            assertEquals(EndpointSupport.POLL_ONLY, runBlocking { relay.updateEndpoint(url) })
            assertEquals("/v2/push-endpoint", receive().target)
            server.enqueue(MockResponse.Builder().body("{}").build())
            runBlocking { relay.sync(emptyMap()) }
            assertEquals("/v2/sync", receive().target)
        }
        for (status in listOf(401, 403, 429, 500, 307)) {
            server.enqueue(MockResponse.Builder().code(status).addHeader("Location", "/wrong").build())
            val e = assertThrows(RelayHttpException::class.java) { runBlocking { relay.updateEndpoint(url) } }
            assertEquals(status, e.status)
            assertEquals("/v2/push-endpoint", receive().target)
        }
        assertEquals(14, server.requestCount)
    }

    @Test fun blocksUnsafeLiteralsBeforeSubmittingEndpoint() {
        val relay = pair()
        for (host in listOf(
            "localhost.invalid@1.1.1.1", "10.1.2.3", "127.0.0.1", "127.1", "2130706433", "0x7f000001",
            "0177.0.0.1", "169.254.169.254", "172.17.0.1", "192.168.0.1", "0.0.0.0", "100.64.1.1",
            "192.0.2.1", "198.18.0.1", "203.0.113.1", "224.1.1.1", "255.255.255.255",
            "[::]", "[::1]", "[::ffff:1.1.1.1]", "[::ffff:7f00:1]", "[fe80::1]", "[fc00::1]",
            "[ff02::1]", "[2001:db8::1]", "[2002:7f00:1::]",
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { relay.updateEndpoint("https://$host/push") }
            }
        }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { relay.updateEndpoint("http://1.1.1.1") } }
        checkPushEndpoint("https://[2606:4700:4700::1111]/push")
        assertEquals(1, server.requestCount)
    }

    @Test fun rejectsLocalDistributorNamesBeforeSubmission() {
        val relay = pair()
        for (host in listOf(
            "localhost", "sub.localhost", "box.local", "svc.internal", "gw.home.arpa", "nas.lan",
            "intranet", "home.arpa", "Box.LoCaL", "push.0x7f",
        )) {
            assertThrows(host, IllegalArgumentException::class.java) {
                runBlocking { relay.updateEndpoint("https://$host/push") }
            }
        }
        assertEquals(1, server.requestCount)
    }

    @Test fun submitsDistributorDomainsWithoutLocalDns() {
        val relay = pair()
        for (url in listOf(
            "https://updates.push.services.mozilla.com/wpush/v2/test",
            "https://ntfy.sh/up123",
            "https://push.invalid/test",
        )) {
            server.enqueue(MockResponse.Builder().body("{}").build())
            assertEquals(EndpointSupport.SUPPORTED, runBlocking { relay.updateEndpoint(url) })
            val request = receive()
            assertEquals("/v2/push-endpoint", request.target)
            assertEquals(url, parseObject(request.body!!.utf8()).string("endpoint"))
        }
    }

    @Test fun oversizedOrMalformedReplyFailsWithoutExposingPayload() {
        val relay = pair()
        server.enqueue(MockResponse.Builder().chunkedBody(" ".repeat(131073), 512).build())
        assertThrows(IOException::class.java) { runBlocking { relay.sync(emptyMap()) } }
        server.enqueue(MockResponse.Builder().body("""{"test":"$secret",}""").build())
        val e = assertThrows(IllegalArgumentException::class.java) { runBlocking { relay.sync(emptyMap()) } }
        assertFalse(e.stackTraceToString().contains(secret))
    }

    @Test fun cancellationInterruptsBlockedResponse() {
        val relay = pair()
        for (path in listOf("/v2/sync", "/v1/test")) {
            server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.Stall).build())
            runBlocking {
                val waiting = async(Dispatchers.IO) {
                    if (path == "/v1/test") relay.sendTest() else relay.sync(emptyMap())
                    Unit
                }
                assertEquals(path, receive().target)
                withTimeout(3000) { waiting.cancelAndJoin() }
                assertTrue(waiting.isCancelled)
            }
        }
    }

    private companion object {
        // A throwaway, self-signed certificate without a DNS SAN, like the original relay.
        val keys: KeyStore = KeyStore.getInstance("PKCS12")
        val tls: SSLContext = SSLContext.getInstance("TLS")
        val pin: String
        val spki: String

        init {
            val directory = File("build/tmp").apply { mkdirs() }
            val path = File(directory, UUID.randomUUID().toString() + ".p12")
            val pass = UUID.randomUUID().toString()
            try {
                val process = ProcessBuilder(
                    File(System.getProperty("java.home"), "bin/keytool").path, "-genkeypair", "-alias", "relay",
                    "-keyalg", "EC", "-storetype", "PKCS12", "-keystore", path.absolutePath,
                    "-storepass", pass, "-dname", "CN=ReVenera",
                ).redirectErrorStream(true).start()
                check(process.waitFor(15, TimeUnit.SECONDS) && process.exitValue() == 0)
                path.inputStream().use { keys.load(it, pass.toCharArray()) }
            } finally {
                path.delete()
            }
            val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            managers.init(keys, pass.toCharArray())
            tls.init(managers.keyManagers, null, null)
            val cert = keys.getCertificate("relay")
            pin = MessageDigest.getInstance("SHA-256").digest(cert.encoded).toHexString()
            spki = MessageDigest.getInstance("SHA-256").digest(cert.publicKey.encoded).toHexString()
        }
    }
}
