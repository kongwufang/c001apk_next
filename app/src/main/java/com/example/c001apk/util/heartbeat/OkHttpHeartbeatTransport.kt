package com.example.c001apk.util.heartbeat

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.EventListener
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.logging.HttpLoggingInterceptor
import com.example.c001apk.util.report.ReportSession

/**
 * Registration alone uses the host's full identity request and cookie policy.
 * Supply a fresh heartbeatClient configured with the host's TLS policy/timeouts;
 * its application state, interceptors, cookies, logging, cache, and redirects are removed.
 */
class OkHttpHeartbeatTransport(
    private val registerRequest: () -> Request,
    registerClient: OkHttpClient,
    heartbeatClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build(),
    private val requestReportSession: () -> Boolean = { false },
    private val onReportSession: (ReportSession) -> Unit = {},
) : HeartbeatTransport {
    private val registrationClient = registerClient.newBuilder().apply {
        // BODY logging would expose the token minted by registration.
        interceptors().removeAll { it is HttpLoggingInterceptor }
        networkInterceptors().removeAll { it is HttpLoggingInterceptor }
    }
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    private val tokenClient = heartbeatClient.newBuilder().apply {
        interceptors().clear()
        networkInterceptors().clear()
        cookieJar(CookieJar.NO_COOKIES)
        authenticator(Authenticator.NONE)
        proxyAuthenticator(Authenticator.NONE)
        eventListener(EventListener.NONE)
        cache(null)
        followRedirects(false)
        followSslRedirects(false)
        retryOnConnectionFailure(false)
        // BridgeInterceptor injects UA, gzip, and Connection after application
        // interceptors. Replace headers at the final network boundary instead.
        addNetworkInterceptor { chain ->
            val request = chain.request()
            val token = request.header("requestid") ?: throw IOException("Missing heartbeat token")
            val headers = Headers.Builder()
                .add("Host", request.header("Host") ?: request.url.host)
                .add("requestid", token)
            if (request.header("X-Request-Session") == "true") headers.add("X-Request-Session", "true")
            chain.proceed(request.newBuilder().headers(headers.build()).build())
        }
    }.build()

    override suspend fun register(): Registration {
        // Never let an endpoint from a prior session receive registration headers.
        val request = registerRequest().newBuilder()
            .url(HeartbeatProtocol.REGISTER_URL)
            .get()
            .removeHeader("requestid")
            .removeHeader("X-Request-Session")
            .apply { if (wantsSession()) header("X-Request-Session", "true") }
            .build()
        if (request.header("X-Client-Network") !in setOf("cellular", "non_cellular")) {
            throw HeartbeatProtocolException("Missing registration network classification")
        }
        return exchange(registrationClient, request) { response, body ->
            if (!response.isSuccessful) throw IOException("Registration HTTP ${response.code}")
            HeartbeatProtocol.parseRegistration(body).also { deliverSession(body) }
        }
    }

    override suspend fun beat(endpoint: HttpUrl, requestId: String): HeartbeatReply {
        HeartbeatProtocol.requireEndpoint(endpoint)
        HeartbeatProtocol.requireRequestId(requestId)
        val request = Request.Builder().url(endpoint).get().header("requestid", requestId)
            .apply { if (wantsSession()) header("X-Request-Session", "true") }.build()
        return exchange(tokenClient, request) { response, body ->
            if (!response.isSuccessful && response.code != 409) {
                throw IOException("Heartbeat HTTP ${response.code}")
            }
            val reply = HeartbeatProtocol.parseHeartbeat(body)
            if (response.code == 409 && reply.code != 409) {
                throw HeartbeatProtocolException("Invalid registration challenge")
            }
            if (reply.code == 0) deliverSession(body)
            reply
        }
    }

    private fun wantsSession(): Boolean = runCatching(requestReportSession).getOrDefault(false)

    private fun deliverSession(body: String) {
        HeartbeatProtocol.parseReportSession(body)?.let { session ->
            // Broker only publishes memory state and schedules its own worker; no report IO here.
            runCatching { onReportSession(session) }
        }
    }

    private suspend fun <T> exchange(
        client: OkHttpClient,
        request: Request,
        parse: (Response, String) -> T,
    ): T = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                // Network exception text can contain URLs; expose a safe message only.
                continuation.resumeWithException(IOException("Heartbeat network request failed"))
            }

            override fun onResponse(call: Call, response: Response) {
                if (!continuation.isActive) {
                    response.close()
                    return
                }
                try {
                    val result = response.use {
                        val body = it.body ?: throw HeartbeatProtocolException("Missing heartbeat body")
                        if (body.contentLength() > HeartbeatProtocol.MAX_BODY_BYTES) {
                            throw HeartbeatProtocolException("Heartbeat response too large")
                        }
                        val source = body.source()
                        source.request(HeartbeatProtocol.MAX_BODY_BYTES.toLong() + 1)
                        if (source.buffer.size > HeartbeatProtocol.MAX_BODY_BYTES) {
                            throw HeartbeatProtocolException("Heartbeat response too large")
                        }
                        parse(it, source.buffer.readUtf8())
                    }
                    continuation.resume(result)
                } catch (e: Exception) {
                    val safe = if (e is HeartbeatProtocolException) e else IOException("Heartbeat response failed")
                    continuation.resumeWithException(safe)
                }
            }
        })
    }
}
