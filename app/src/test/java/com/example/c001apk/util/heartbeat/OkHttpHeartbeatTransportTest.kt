package com.example.c001apk.util.heartbeat

import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.security.KeyStore
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.logging.HttpLoggingInterceptor
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Local TLS sockets only; no real registration host is contacted. */
class OkHttpHeartbeatTransportTest {
    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private lateinit var tlsContext: SSLContext
    private lateinit var trustManager: X509TrustManager

    @Before fun setUp() {
        val store = KeyStore.getInstance("PKCS12").apply {
            load(ByteArrayInputStream(Base64.getDecoder().decode(TEST_PKCS12)), PASSWORD.toCharArray())
        }
        val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(store, PASSWORD.toCharArray())
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
        trustManager = trust.trustManagers.filterIsInstance<X509TrustManager>().single()
        tlsContext = SSLContext.getInstance("TLS").apply { init(keys.keyManagers, arrayOf(trustManager), null) }
        server = MockWebServer().apply { useHttps(tlsContext.socketFactory, false); start() }
        client = OkHttpClient.Builder()
            .sslSocketFactory(tlsContext.socketFactory, trustManager)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> = listOf(InetAddress.getByName("127.0.0.1"))
            })
            .proxy(Proxy.NO_PROXY)
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .callTimeout(4, TimeUnit.SECONDS)
            .build()
    }

    @After fun tearDown() {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
        server.shutdown()
    }

    private fun endpoint(): HttpUrl = server.url("/beat?region=west").newBuilder().host("heartbeat.other.test").build()

    private fun identityRequest() = Request.Builder()
        .url("https://discarded.invalid/old")
        .header("User-Agent", "legacy-full-UA")
        .header("X-App-userrandomid", "identity-random")
        .header("X-Client-SSaid", "identity-ssaid")
        .header("X-Client-Network", "cellular")
        .header("X-Client-Version", "1.0")
        .header("X-Client-Code", "10001")
        .header("X-Install-Time", "1")
        .header("X-Update-Time", "2")
        .header("X-Install-Source", "installer")
        .header("X-Install-Origin", "initiator")
        .header("X-App-Signature", "signature")
        .header("requestid", "must-not-reuse")
        .build()

    private fun registrationBody() = """{"code":0,"time":1800000000,"endpoint":"${endpoint()}","requestid":"registered-secret","interval":30,"retry_count":3,"retry_interval":5}"""

    private fun transport(heartbeatClient: OkHttpClient = client, registerClient: OkHttpClient = client) =
        OkHttpHeartbeatTransport(::identityRequest, registerClient, heartbeatClient)

    private fun wire(): RecordedRequest = server.takeRequest(3, TimeUnit.SECONDS) ?: error("No local request")

    @Test fun arbitraryEndpointReceivesOnlyTokenAndRequiredHostDespiteContaminatedClient() = runBlocking {
        val logs = mutableListOf<String>()
        var cookieLoads = 0
        var cookieSaves = 0
        var events = 0
        val contaminated = client.newBuilder()
            .cookieJar(object : CookieJar {
                override fun loadForRequest(url: HttpUrl): List<Cookie> {
                    cookieLoads++
                    return listOf(Cookie.Builder().name("shared").value("identity").hostOnlyDomain(url.host).build())
                }
                override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) { cookieSaves++ }
            })
            .addInterceptor { chain -> chain.proceed(chain.request().newBuilder()
                .header("Authorization", "Bearer full-identity")
                .header("User-Agent", "sensitive-UA")
                .header("X-Client-SSaid", "sensitive-ssaid").build()) }
            .addInterceptor(HttpLoggingInterceptor { logs += it }.apply { level = HttpLoggingInterceptor.Level.BODY })
            .addNetworkInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("Cookie", "shared=identity").build()) }
            .eventListener(object : EventListener() {
                override fun requestHeadersEnd(call: Call, request: Request) { events++ }
            })
            .build()
        server.enqueue(MockResponse().setHeader("Set-Cookie", "never=store; Path=/")
            .setBody("""{"code":0,"requestid":"next-secret"}"""))
        val reply = transport(contaminated).beat(endpoint(), "current-secret")
        assertEquals("next-secret", reply.requestId)
        val request = wire()
        assertEquals("GET", request.method)
        assertEquals("/beat?region=west", request.path)
        assertEquals("current-secret", request.getHeader("requestid"))
        val names = request.headers.names().map { it.lowercase() }.toSet()
        assertEquals(setOf("requestid"), names.filterNot { it == "host" || it.startsWith(":") }.toSet())
        assertTrue((request.getHeader("Host") ?: request.getHeader(":authority"))!!
            .startsWith("heartbeat.other.test:"))
        assertNull(request.getHeader("User-Agent"))
        assertNull(request.getHeader("Accept-Encoding"))
        assertNull(request.getHeader("Cookie"))
        assertNull(request.getHeader("Connection"))
        assertEquals(0L, request.bodySize)
        assertEquals(0, cookieLoads)
        assertEquals(0, cookieSaves)
        assertEquals(0, events)
        assertTrue(logs.isEmpty())
        assertFalse(reply.toString().contains("next-secret"))
    }

    @Test fun http11AlsoContainsOnlyHostAndRequestId() = runBlocking {
        val http11 = client.newBuilder().protocols(listOf(okhttp3.Protocol.HTTP_1_1)).build()
        server.enqueue(MockResponse().setBody("""{"code":0,"requestid":"next"}"""))
        transport(http11).beat(endpoint(), "current")
        val request = wire()
        assertEquals(setOf("host", "requestid"), request.headers.names().map { it.lowercase() }.toSet())
        assertEquals("current", request.getHeader("requestid"))
        assertEquals(0L, request.bodySize)
    }

    @Test fun demandedSessionAddsOnlyOptInHeaderAndDeliversReusableBearer() = runBlocking {
        var received: com.example.c001apk.util.report.ReportSession? = null
        val transport = OkHttpHeartbeatTransport(::identityRequest, client, client,
            requestReportSession = { true }, onReportSession = { received = it })
        server.enqueue(MockResponse().setBody("""{"code":0,"requestid":"next","session":"r1.secret","session_expires_at":1800086400,"time":1800000000}"""))
        assertEquals("next", transport.beat(endpoint(), "current").requestId)
        val request = wire()
        assertEquals("true", request.getHeader("X-Request-Session"))
        assertEquals(setOf("requestid", "x-request-session"), request.headers.names()
            .map { it.lowercase() }.filterNot { it == "host" || it.startsWith(":") }.toSet())
        assertEquals("r1.secret", received!!.token)
        assertEquals(86_400L, received!!.ttlSeconds)
        assertFalse(received.toString().contains("r1.secret"))
    }

    @Test fun invalidOptionalSessionNeverInvalidatesValidRotatingHeartbeat() = runBlocking {
        var deliveries = 0
        val transport = OkHttpHeartbeatTransport(::identityRequest, client, client,
            requestReportSession = { true }, onReportSession = { deliveries++ })
        for (extra in listOf(
            """"session":{},"session_expires_at":1800086400,"time":1800000000""",
            """"session":"secret","session_expires_at":"1800086400","time":1800000000""",
            """"session":"secret","session_expires_at":1800000000,"time":1800000000""",
            """"session":"secret","time":1800000000""",
            """"session":"secret","session_expires_at":1800086400""",
        )) {
            server.enqueue(MockResponse().setBody("""{"code":0,"requestid":"next",$extra}"""))
            assertEquals("next", transport.beat(endpoint(), "current").requestId)
            wire()
        }
        assertEquals(0, deliveries)
    }

    @Test fun registrationSupportsDemandAndBrokerExceptionCannotRejectHeartbeat() = runBlocking {
        val registerClient = client.newBuilder().addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().url(server.url("/register")).build())
        }.build()
        var delivered = 0
        val transport = OkHttpHeartbeatTransport(::identityRequest, registerClient, client,
            requestReportSession = { true }, onReportSession = { delivered++; error("broker failed") })
        val extra = """, "session":"secret","session_expires_at":1800086400"""
        server.enqueue(MockResponse().setBody(registrationBody().dropLast(1) + extra + "}"))
        assertEquals("registered-secret", transport.register().requestId)
        assertEquals("true", wire().getHeader("X-Request-Session"))
        assertEquals(1, delivered)
        server.enqueue(MockResponse().setBody("""{"code":0,"requestid":"next","session":"secret","session_expires_at":1800086400,"time":1800000000}"""))
        assertEquals("next", transport.beat(endpoint(), "current").requestId)
        wire()
        assertEquals(2, delivered)
    }

    @Test fun reportTransportStripsIdentityAndLoggingAndRequiresHttp200CodeZero() = runBlocking {
        val logs = mutableListOf<String>()
        val dirty = client.newBuilder()
            .addInterceptor(HttpLoggingInterceptor { logs += it }.apply { level = HttpLoggingInterceptor.Level.BODY })
            .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("Authorization", "identity").build()) }
            .addNetworkInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("Cookie", "identity").build()) }
            .build()
        val http = com.example.c001apk.util.report.ReportHttpTransport(dirty, endpoint())
        val event = com.example.c001apk.util.report.RotationReport.create("success", "new-sensitive-id", null, 100)
        val session = com.example.c001apk.util.report.ReportSession("report-secret", 200, 100)
        server.enqueue(MockResponse().setBody("""{"code":0}"""))
        assertEquals(com.example.c001apk.util.report.ReportOutcome.SENT, http.send(event, session))
        val request = wire()
        assertEquals("POST", request.method)
        assertEquals("report-secret", request.getHeader("session"))
        assertEquals("szlmid_rotation", request.getHeader("function"))
        assertEquals("application/json", request.getHeader("Content-Type"))
        assertEquals(setOf("session", "function", "content-type", "content-length"), request.headers.names()
            .map { it.lowercase() }.filterNot { it == "host" || it.startsWith(":") }.toSet())
        assertTrue(request.body.readUtf8().contains("new-sensitive-id"))
        assertTrue(logs.isEmpty())
        for (response in listOf(
            MockResponse().setResponseCode(201).setBody("""{"code":0}"""),
            MockResponse().setBody("""{"code":1}"""),
            MockResponse().setBody("""{"code":"0"}"""),
            MockResponse().setChunkedBody("x".repeat(65537), 4096),
            MockResponse().setResponseCode(302).setHeader("Location", endpoint()),
        )) {
            server.enqueue(response)
            assertEquals(com.example.c001apk.util.report.ReportOutcome.RETRY, http.send(event, session))
            wire()
        }
        server.enqueue(MockResponse().setResponseCode(401))
        assertEquals(com.example.c001apk.util.report.ReportOutcome.UNAUTHORIZED, http.send(event, session))
        wire()
        assertEquals(7, server.requestCount)
        assertTrue(logs.isEmpty())
    }

    @Test fun registrationIsAlwaysFixedHttpsAndKeepsFullIdentityIncludingNetwork() = runBlocking {
        var captured: Request? = null
        val registerClient = client.newBuilder().addInterceptor { chain ->
            captured = chain.request()
            // Route the fixed production URL to this TLS fixture after recording it.
            chain.proceed(chain.request().newBuilder().url(server.url(chain.request().url.encodedPath)).build())
        }.build()
        server.enqueue(MockResponse().setBody(registrationBody()))
        val registration = transport(registerClient = registerClient).register()
        assertEquals(HeartbeatProtocol.REGISTER_URL, captured!!.url.toString())
        assertNull(captured!!.header("requestid"))
        val sent = wire()
        assertEquals("/service/c001apk/heartbeat_registration_endpoint/", sent.path)
        for ((name, value) in identityRequest().headers) {
            if (!name.equals("requestid", ignoreCase = true)) assertEquals(name, value, sent.getHeader(name))
        }
        assertEquals(endpoint(), registration.endpoint)
        assertEquals("registered-secret", registration.requestId)
        assertEquals(1, server.requestCount)
    }

    @Test fun registrationBodyLoggingIsRemovedSoTheInitialTokenIsNotLogged() = runBlocking {
        val logs = mutableListOf<String>()
        val registerClient = client.newBuilder()
            .addInterceptor(HttpLoggingInterceptor { logs += it }.apply { level = HttpLoggingInterceptor.Level.BODY })
            .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().url(server.url("/register")).build()) }
            .build()
        server.enqueue(MockResponse().setBody(registrationBody()))
        transport(registerClient = registerClient).register()
        wire()
        assertTrue(logs.isEmpty())
    }

    @Test fun invalidRegistrationNetworkClassificationFailsBeforeAnyRequest() = runBlocking {
        val transport = OkHttpHeartbeatTransport(
            { identityRequest().newBuilder().header("X-Client-Network", "wifi").build() }, client, client)
        assertThrows(HeartbeatProtocolException::class.java) { runBlocking { transport.register() } }
        assertEquals(0, server.requestCount)
    }

    @Test fun heartbeatDoesNotFollowRedirectOrForwardTokenToItsDestination() = runBlocking {
        val destination = MockWebServer().apply { useHttps(tlsContext.socketFactory, false); start() }
        try {
            val redirect = destination.url("/token-target").newBuilder().host("redirect.other.test").build()
            destination.enqueue(MockResponse().setBody("""{"code":0,"requestid":"stolen"}"""))
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", redirect))
            assertThrows(IOException::class.java) { runBlocking { transport().beat(endpoint(), "secret") } }
            wire()
            assertEquals(1, server.requestCount)
            assertEquals(0, destination.requestCount)
        } finally { destination.shutdown() }
    }

    @Test fun registrationRedirectCannotForwardTheFullIdentity() = runBlocking {
        val registerClient = client.newBuilder().addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().url(server.url("/register")).build())
        }.build()
        server.enqueue(MockResponse().setResponseCode(307).setHeader("Location", endpoint()))
        assertThrows(IOException::class.java) { runBlocking { transport(registerClient = registerClient).register() } }
        assertEquals("/register", wire().path)
        assertEquals(1, server.requestCount)
    }

    @Test fun http409CanRequestFreshRegistrationWithoutAnotherToken() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(409)
            .setBody("""{"code":409,"commands":[{"id":"expired","type":"register"}]}"""))
        val reply = transport().beat(endpoint(), "expired-secret")
        assertNull(reply.requestId)
        assertEquals(HeartbeatCommandType.REGISTER, reply.commands.single().type)
        assertEquals("expired-secret", wire().getHeader("requestid"))
    }

    @Test fun malformedJsonHttpErrorsAndOversizedBodiesAllFailAsRequests() = runBlocking {
        for (response in listOf(
            MockResponse().setBody("{broken-json-secret"),
            MockResponse().setBody("""{"code":0,"requestid":"next","retry_interval":-1}"""),
            MockResponse().setResponseCode(503).setBody("""{"code":0,"requestid":"next"}"""),
            MockResponse().setBody(" ".repeat(HeartbeatProtocol.MAX_BODY_BYTES + 1)),
            MockResponse().setChunkedBody(" ".repeat(HeartbeatProtocol.MAX_BODY_BYTES + 1), 4096),
        )) {
            server.enqueue(response)
            val failure = assertThrows(IOException::class.java) { runBlocking { transport().beat(endpoint(), "secret") } }
            // Coroutine stack-trace recovery may attach a same-type exception as cause.
            // Inspect the whole chain for leaked request/response data rather than its shape.
            var error: Throwable? = failure
            var depth = 0
            while (error != null && depth++ < 8) {
                assertFalse(error.toString().contains("secret"))
                assertFalse(error.toString().contains("broken-json"))
                assertFalse(error.toString().contains(endpoint().host))
                error = error.cause
            }
            wire()
        }
    }

    @Test fun engineRetriesMalformedHttpBodiesWithTheSameToken() = runBlocking {
        val http = transport()
        val registration = Registration(endpoint(), "first", 1_800_000_000, 0, 2, 0)
        val fixture = object : HeartbeatTransport {
            override suspend fun register(): Registration = registration
            override suspend fun beat(endpoint: HttpUrl, requestId: String) = http.beat(endpoint, requestId)
        }
        server.enqueue(MockResponse().setBody("not json"))
        server.enqueue(MockResponse().setBody("""{"code":0,"requestid":"discard","interval":-1}"""))
        server.enqueue(MockResponse().setBody("""{"code":0,"requestid":"next","commands":[{"id":"off","type":"offline"}]}"""))
        assertEquals(HeartbeatRunResult.OFFLINE, HeartbeatEngine(fixture, {}).runForeground())
        assertEquals(listOf("first", "first", "first"), List(3) { wire().getHeader("requestid") })
    }

    @Test fun cancellationCancelsTheAsyncSocketCallAndDoesNotRetryIt() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val transport = transport()
        val foreground = async { transport.beat(endpoint(), "secret") }
        val request = withContext(Dispatchers.IO) { wire() }
        assertNotNull(request)
        withTimeout(1000) { foreground.cancelAndJoin() }
        assertTrue(foreground.isCancelled)
        assertEquals(1, server.requestCount)
    }

    @Test fun engineForegroundCancellationReleasesItsActiveHttpCall() = runBlocking {
        val began = CompletableDeferred<Unit>()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val http = transport()
        val fixture = object : HeartbeatTransport {
            override suspend fun register() = Registration(endpoint(), "first", 1_800_000_000, 0)
            override suspend fun beat(endpoint: HttpUrl, requestId: String): HeartbeatReply {
                began.complete(Unit)
                return http.beat(endpoint, requestId)
            }
        }
        val foreground = async { HeartbeatEngine(fixture, {}).runForeground() }
        began.await()
        withContext(Dispatchers.IO) { wire() }
        withTimeout(1000) { foreground.cancelAndJoin() }
        assertEquals(1, server.requestCount)
    }

    companion object {
        private const val PASSWORD = "heartbeat-fixture"
        // Test-only P-256 key/certificate, SANs for loopback fixture hosts, valid 2026-2036.
        private const val TEST_PKCS12 =
            "MIID/wIBAzCCA7sGCSqGSIb3DQEHAaCCA6wEggOoMIIDpDCCAW0GCSqGSIb3DQEHAaCCAV4EggFaMIIBVjCCAVIGCyqGSIb3DQEMCgECoIHMMIHJMBwGCiqGSIb3DQEMAQMwDgQI5fndd31duVECAgfQBIGoQXqe3swGqNoArfMX1zZDYFpuguhXpnj2/lX+4xmCYqnRFkDmAjqsJIjV+lF29bcn6wLyBujxlL6Nw075+xluEzkyK7Zwa6ADghmBhT8UqSst+koiN4ZQEBHyorTeEBogAUKtltmPgQ5LCS8K6mhdAK0rRqhBsmDaMOrpNF2dSxrIM22M9eIqWq+2HoNGVxH196RABcEql9YXj+NPxqgnV0B7THjLAJp9MXQwEwYJKoZIhvcNAQkVMQYEBAEAAAAwXQYJKwYBBAGCNxEBMVAeTgBNAGkAYwByAG8AcwBvAGYAdAAgAFMAbwBmAHQAdwBhAHIAZQAgAEsAZQB5ACAAUwB0AG8AcgBhAGcAZQAgAFAAcgBvAHYAaQBkAGUAcjCCAi8GCSqGSIb3DQEHBqCCAiAwggIcAgEAMIICFQYJKoZIhvcNAQcBMBwGCiqGSIb3DQEMAQMwDgQIIPlFJvi2YcQCAgfQgIIB6GTLVk0r3Wp8RE46/XaStJzwA0cJAT3Ezhh4AdgjhDd/jNxtnQl76jRyEw/i9+a1MYfiUGP/X7AEo23Eb2CcbMwBj7kfGPAEIRgYQLtTTCKVMp0XdKM3yEFLfbZHBHBE6TAgqHHta8U+MkVU3hT5NdgElj0qLx7N/kb07r28VKHfGDz/zoDQX9wa8WhIWzbVMeHACzNarbaXYFTnvTc3ZFpAsuRxCJO6e+PlnL5XnjLscNvxHcNgRxh4aRHgOjdhn2QUBUUAv4SXkiumeyVWWBNMwuHlRZzaLi0Lv3HHlsYBFGo/s7xYxdfO28ev9WS79TEHHfB+PGLampzBm5ZVNhiZXDb2Ni1TvWA1CfXbHkxIuyInFu0V1M8gzweRKAe+M5vPWXOJNBzMneKx17gSbH5NMbS1SBk7xvLtUwu0kKEc/OD9as+A5raD2wrN5fm/blxEmrlOGm0iaB5KrBNIhdn9n5KfvVByNHaP4EzUirY8jxAlGN1oadxZK/viJY0ssKbLIMAN4nFZNQpfezPvd4P5ooPJ+DludyFHMDs8gF0X3RKetbc4xCZ0puUgSslERl+/yLXHhAiMtH66hoYin5TkNNcMfRUUL9K7uojyf16lYZ12jCndtfamFSRYruYq7nO2U9W3/f41MDswHzAHBgUrDgMCGgQUGF4AWER8zNGIDzsrlPfeD5FadqUEFJTlddpX5nzmXlnagTdL+t9xH6DPAgIH0A=="
    }
}
