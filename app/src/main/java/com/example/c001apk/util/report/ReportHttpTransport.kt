package com.example.c001apk.util.report

import com.example.c001apk.util.EndpointConfig
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.IOException
import java.io.StringReader
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.EventListener
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

internal enum class ReportOutcome { SENT, UNAUTHORIZED, RETRY }

/** Only a TLS/timeouts client is injected. All application/identity hooks are removed. */
internal class ReportHttpTransport(
    baseClient: OkHttpClient,
    private val endpoint: HttpUrl? = null,
) {
    init { require(endpoint == null || endpoint.isHttps) }
    private val client = baseClient.newBuilder().apply {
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
        addNetworkInterceptor { chain ->
            val request = chain.request()
            val headers = Headers.Builder()
                .add("Host", request.header("Host") ?: request.url.host)
                .add("session", request.header("session") ?: throw IOException("Missing report session"))
                .add("function", "szlmid_rotation")
                .add("Content-Type", "application/json")
                .add("Content-Length", request.body!!.contentLength().toString())
                .build()
            chain.proceed(request.newBuilder().headers(headers).build())
        }
    }.build()

    suspend fun send(event: RotationReport, session: ReportSession): ReportOutcome =
        suspendCancellableCoroutine { continuation ->
            val target = endpoint ?: EndpointConfig.current().report.toHttpUrl()
            val request = Request.Builder().url(target)
                .header("session", session.token)
                .header("function", "szlmid_rotation")
                .post(event.json().toString().toRequestBody("application/json".toMediaType())).build()
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resume(ReportOutcome.RETRY)
                }
                override fun onResponse(call: Call, response: Response) {
                    val outcome = response.use {
                        if (it.code == 401) return@use ReportOutcome.UNAUTHORIZED
                        if (it.code != 200) return@use ReportOutcome.RETRY
                        runCatching {
                            val body = it.body ?: return@runCatching ReportOutcome.RETRY
                            if (body.contentLength() > MAX_RESPONSE_BYTES) return@runCatching ReportOutcome.RETRY
                            val source = body.source()
                            source.request(MAX_RESPONSE_BYTES + 1)
                            if (source.buffer.size > MAX_RESPONSE_BYTES) return@runCatching ReportOutcome.RETRY
                            if (acknowledged(source.buffer.readUtf8())) ReportOutcome.SENT
                            else ReportOutcome.RETRY
                        }.getOrDefault(ReportOutcome.RETRY)
                    }
                    if (continuation.isActive) continuation.resume(outcome)
                }
            })
        }

    private fun acknowledged(body: String): Boolean = JsonReader(StringReader(body)).use { reader ->
        reader.isLenient = false
        reader.beginObject()
        val names = HashSet<String>()
        var zero = false
        while (reader.hasNext()) {
            val name = reader.nextName()
            require(names.add(name))
            if (name == "code") {
                require(reader.peek() == JsonToken.NUMBER)
                zero = reader.nextString().toBigDecimal().compareTo(java.math.BigDecimal.ZERO) == 0
            } else reader.skipValue()
        }
        reader.endObject()
        zero && reader.peek() == JsonToken.END_DOCUMENT
    }

    companion object {
        val URL: String get() = EndpointConfig.current().report
        const val MAX_RESPONSE_BYTES = 64 * 1024L
    }
}
