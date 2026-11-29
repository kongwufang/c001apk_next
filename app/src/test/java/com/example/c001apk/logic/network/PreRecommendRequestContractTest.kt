package com.example.c001apk.logic.network

import com.example.c001apk.logic.model.PreRecommendResponse
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

/** Loopback fixtures only: no application interceptors, cookies, tokens or real service. */
class PreRecommendRequestContractTest {
    private lateinit var server: MockWebServer
    private lateinit var api: ApiService

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build())
            .addConverterFactory(GsonConverterFactory.create(LenientGson.gson))
            .build()
            .create(ApiService::class.java)
    }

    @After fun tearDown() { server.shutdown() }

    private fun request(body: String, code: Int = 200): retrofit2.Response<PreRecommendResponse> {
        server.enqueue(MockResponse().setResponseCode(code)
            .setHeader("Content-Type", "application/json; charset=utf-8").setBody(body))
        return api.preRecommend("fixture + & id").execute()
    }

    @Test fun postsOnlyAnEncodedIdFormToDedicatedEndpointWithoutCredentials() {
        val response = request("""{"status":1,"data":"推荐成功"}""")
        assertTrue(response.isSuccessful)
        assertTrue(response.body()!!.isSuccess())
        assertEquals("推荐成功", response.body()!!.data)
        val wire = server.takeRequest(5, TimeUnit.SECONDS)!!
        assertEquals("POST", wire.method)
        assertEquals("/v6/feed/preRecommend", wire.requestUrl!!.encodedPath)
        assertNull(wire.requestUrl!!.query)
        assertTrue(wire.getHeader("Content-Type")!!.startsWith("application/x-www-form-urlencoded"))
        val fields = wire.body.readUtf8().split('&').associate {
            val parts = it.split('=', limit = 2)
            URLDecoder.decode(parts[0], "UTF-8") to URLDecoder.decode(parts[1], "UTF-8")
        }
        assertEquals(mapOf("id" to "fixture + & id"), fields)
        assertNull(wire.getHeader("Cookie"))
        assertNull(wire.getHeader("Authorization"))
        assertNull(wire.getHeader("X-App-Token"))
        assertEquals(1, server.requestCount)
    }

    @Test fun numericAndStringMessageStatusParseWithoutLosingChallengeStrings() {
        val numeric = request("""{"status":1,"messageStatus":1,"data":"已提交"}""").body()!!
        assertEquals("1", numeric.messageStatus)
        assertTrue(numeric.isSuccess())
        val string = request("""{"messageStatus":"0","data":"已提交"}""").body()!!
        assertEquals("0", string.messageStatus)
        assertTrue(string.isSuccess())
        val absentStatus = request("""{"data":"已提交"}""").body()!!
        assertTrue(absentStatus.isSuccess())
    }

    @Test fun challengeErrorAndUnknownEnvelopesNeverBecomeLocalSuccess() {
        for (body in listOf(
            """{"status":0,"data":"not success"}""",
            """{"status":-1,"message":"失败","data":"not success"}""",
            """{"status":1,"error":403,"data":"not success"}""",
            """{"status":1,"messageStatus":"err_request_captcha","data":"challenge"}""",
            """{"status":1,"messageStatus":"err_request_captcha_v2","data":"challenge"}""",
            """{"status":1,"messageStatus":"err_request_mobile","data":"challenge"}""",
            """{"status":1,"messageStatus":"unknown_state","data":"not success"}""",
            """{"message":"请登录"}""",
            """{}""",
        )) {
            val response = request(body)
            assertTrue(response.isSuccessful)
            assertNotNull(response.body())
            assertFalse(body, response.body()!!.isSuccess())
        }
    }

    @Test fun httpFailureHasNoSuccessfulBodyEvenIfErrorBodyLooksSuccessful() {
        val response = request("""{"status":1,"data":"not success"}""", code = 403)
        assertFalse(response.isSuccessful)
        assertNull(response.body())
    }
}
