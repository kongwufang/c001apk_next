package com.example.c001apk.logic.network

import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

/**
 * Retrofit's API method returns a lazy Call. Materialize request() while holding the account
 * gate so the capturing Call.Factory cannot silently adopt a subsequent account generation.
 * This fixture has no application identity, credentials, PrefManager, or executed HTTP calls.
 */
class LazyRecommendationIdentityTest {
    private data class FakeIdentity(val generation: Long)

    private class Fixture : AutoCloseable {
        private val server = MockWebServer()
        private val client = OkHttpClient()
        val accountGate = Any()
        var generation = 1L
        val captures = mutableListOf<Long>()
        val api: ApiService

        init {
            server.start()
            api = Retrofit.Builder()
                .baseUrl(server.url("/"))
                .callFactory(Call.Factory { request ->
                    synchronized(accountGate) {
                        val identity = FakeIdentity(generation)
                        captures += identity.generation
                        client.newCall(request.newBuilder()
                            .tag(FakeIdentity::class.java, identity)
                            .build())
                    }
                })
                .addConverterFactory(GsonConverterFactory.create(LenientGson.gson))
                .build()
                .create(ApiService::class.java)
        }

        val requestCount: Int get() = server.requestCount

        override fun close() {
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
            server.shutdown()
        }
    }

    @Test
    fun creatingRetrofitCallInsideGateAloneDoesNotCaptureOriginalGeneration() {
        Fixture().use { fixture ->
            val call = synchronized(fixture.accountGate) {
                fixture.api.preRecommend("fixture-feed")
            }
            assertTrue("The service method must still be lazy", fixture.captures.isEmpty())
            synchronized(fixture.accountGate) { fixture.generation = 2L }

            val request = call.request()
            assertEquals(listOf(2L), fixture.captures)
            assertEquals(2L, request.tag(FakeIdentity::class.java)!!.generation)
            assertEquals(0, fixture.requestCount)
        }
    }

    @Test
    fun materializingRequestInsideGatePinsIdentityBeforeSubsequentAccountSwitch() {
        Fixture().use { fixture ->
            val call = synchronized(fixture.accountGate) {
                fixture.api.preRecommend("fixture-feed").also { it.request() }
            }
            assertEquals(listOf(1L), fixture.captures)
            assertEquals("Materialization must not execute the POST", 0, fixture.requestCount)
            synchronized(fixture.accountGate) { fixture.generation = 2L }

            // Re-reading the same Call uses its already materialized raw call, not a new identity.
            val request = call.request()
            assertEquals(listOf(1L), fixture.captures)
            assertEquals(1L, request.tag(FakeIdentity::class.java)!!.generation)
            assertEquals("POST", request.method)
            assertEquals("/v6/feed/preRecommend", request.url.encodedPath)
            assertEquals(0, fixture.requestCount)
        }
    }
}
