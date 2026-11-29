package com.example.c001apk.ui.publish

import com.example.c001apk.logic.network.ApiService
import com.google.gson.JsonObject
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

/** Wire contracts only: no application interceptors, credentials, or remote services. */
class PublishRequestContractTest {
    private lateinit var server: MockWebServer
    private lateinit var targets: PublishTargetApi
    private lateinit var publisher: ApiService

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val retrofit = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build())
            .addConverterFactory(GsonConverterFactory.create())
            .build()
        targets = retrofit.create(PublishTargetApi::class.java)
        publisher = retrofit.create(ApiService::class.java)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun recommendedTopicsProductsAndAppsUsePageRouterAndEncodedRouteQuery() = runTest {
        val routes = listOf(
            "/topic/hotTagList?hotType=total&recommend=1",
            "/product/categoryDetailList?type=category&id=0",
            "/apk/apkStatList?type=today&column=commentnum",
        )
        routes.forEachIndexed { index, route ->
            enqueueJson("""{"status":1,"data":[]}""")
            val response = when (index) {
                0 -> targets.topics(2)
                1 -> targets.products(2)
                else -> targets.apps(2)
            }
            assertSuccess(response)
            val request = takeRequest("GET", "/v6/page/dataList")
            assertQuery(request, mapOf("page" to "2", "url" to route))
            // The route's own '&' and '?' must stay inside one url parameter.
            assertEquals(2, request.requestUrl!!.querySize)
            assertEquals(0L, request.bodySize)
        }
        assertEquals(3, server.requestCount)
    }

    @Test
    fun recentAndDetailEndpointsUseTheirOwnPathsAndIdentityQueries() = runTest {
        enqueueJson("""{"status":1,"data":[]}""")
        assertSuccess(targets.recent(3))
        assertQuery(takeRequest("GET", "/v6/member/recentFeedTargetList"), mapOf("page" to "3"))

        enqueueJson("""{"status":1,"data":{"id":"topic-fixture","title":"话题 + &"}}""")
        assertSuccess(targets.topicDetail("话题 + &"))
        assertQuery(takeRequest("GET", "/v6/topic/newTagDetail"), mapOf("tag" to "话题 + &"))

        enqueueJson("""{"status":1,"data":{"id":"product-fixture"}}""")
        assertSuccess(targets.productDetail("product-fixture"))
        assertQuery(takeRequest("GET", "/v6/product/detail"), mapOf("id" to "product-fixture"))
    }

    @Test
    fun searchPreservesSourceTypeTextAndPaginationCursors() = runTest {
        for (type in listOf("feedTopic", "product", "localApkGame")) {
            enqueueJson("""{"status":1,"data":[]}""")
            assertSuccess(targets.search(type, "测试 + & app", 4, "first+fixture", "last&fixture"))
            assertQuery(takeRequest("GET", "/v6/search"), mapOf(
                "type" to type,
                "searchValue" to "测试 + & app",
                "page" to "4",
                "firstItem" to "first+fixture",
                "lastItem" to "last&fixture",
            ))
        }
    }

    @Test
    fun topicPermissionIsPostFormWithTagsAndDefaultFeedType() = runTest {
        enqueueJson("""{"status":1,"data":{}}""")
        assertSuccess(targets.checkTopic("话题 + &"))
        val request = takeRequest("POST", "/v6/topic/checkPublishLimit")
        assertNull(request.requestUrl!!.query)
        assertEquals(mapOf("tags" to "话题 + &", "feedType" to "feed"), formFields(request))
    }

    @Test
    fun subTabPermissionIsGetWithTargetIdentityAndSubTabMetadata() = runTest {
        for (type in listOf("feed_tag", "product_phone")) {
            enqueueJson("""{"status":1,"data":{}}""")
            assertSuccess(targets.checkSubTab(type, "target+fixture", "5", "反馈 + &"))
            val request = takeRequest("GET", "/v6/feed/checkSubTabPublishLimit")
            assertQuery(request, mapOf(
                "targetType" to type,
                "targetId" to "target+fixture",
                "subTabId" to "5",
                "subTabTitle" to "反馈 + &",
            ))
            assertEquals(0L, request.bodySize)
        }
    }

    @Test
    fun topicPublishUsesFeedAndPlainSubDataThroughExistingFieldMap() {
        val tab = PublishSubTab("1", "续航")
        val form = articleForm()
        PublishDestination(PublishTarget("tag", "topic-fixture", "话题", listOf(tab)), tab, "9.5")
            .applyTo(form)

        assertEquals(articleFields() + mapOf(
            "type" to "feed", "targetType" to "tag", "targetId" to "topic-fixture",
            "tsubid" to "1", "tsubdata" to "9.5",
        ), publish(form))
    }

    @Test
    fun productPublishUsesFeedAndBracketedSubDataThroughExistingFieldMap() {
        val tab = PublishSubTab("5", "反馈", listOf("系统 + &"))
        val form = articleForm()
        PublishDestination(
            PublishTarget("product_phone", "product-fixture", "产品", listOf(tab)),
            tab, "3", "系统 + &",
        ).applyTo(form)

        assertEquals(articleFields() + mapOf(
            "type" to "feed", "targetType" to "product_phone", "targetId" to "product-fixture",
            "tsubid" to "5", "tsubdata[value]" to "3", "tsubdata[category]" to "系统 + &",
        ), publish(form))
    }

    @Test
    fun apkPublishUsesOfficialTargetIdAndCommentWithoutStaleSubData() {
        val form = articleForm().apply {
            putAll(mapOf(
                "tsubid" to "5", "tsubdata" to "stale",
                "tsubdata[value]" to "stale", "tsubdata[category]" to "stale",
            ))
        }
        val target = PublishTarget.fromJson(JsonObject().apply {
            addProperty("entityType", "apk")
            addProperty("id", "entity-id-not-for-publishing")
            addProperty("apkname", "com.example.fixture")
            addProperty("target_id", "official-app-target-fixture")
            addProperty("title", "应用")
        })!!
        PublishDestination(target).applyTo(form)

        assertEquals(articleFields() + mapOf(
            "type" to "comment", "targetType" to "apk", "targetId" to "official-app-target-fixture",
        ), publish(form))
    }

    @Test
    fun changingTargetThenRemovingItClearsStaleDestinationFieldsOnTheWire() {
        val form = articleForm()
        val feedback = PublishSubTab("5", "反馈", listOf("系统"))
        PublishDestination(PublishTarget("tag", "old-topic", "旧话题", listOf(feedback)),
            feedback, "3", "系统").applyTo(form)
        val initial = publish(form)
        assertEquals("5", initial["tsubid"])
        assertEquals("3", initial["tsubdata[value]"])
        assertEquals("系统", initial["tsubdata[category]"])
        assertFalse(initial.containsKey("tsubdata"))

        val battery = PublishSubTab("1", "续航")
        PublishDestination(PublishTarget("product_phone", "new-product", "新产品", listOf(battery)),
            battery, "10.0").applyTo(form)
        assertEquals(articleFields() + mapOf(
            "type" to "feed", "targetType" to "product_phone", "targetId" to "new-product",
            "tsubid" to "1", "tsubdata" to "10.0",
        ), publish(form))

        PublishDestination(PublishTarget("apk", "app-fixture", "应用")).applyTo(form)
        assertEquals(articleFields() + mapOf(
            "type" to "comment", "targetType" to "apk", "targetId" to "app-fixture",
        ), publish(form))

        PublishDestination().applyTo(form)
        // Removal also restores feed after an app comment and retains article content.
        assertEquals(articleFields() + mapOf("type" to "feed"), publish(form))
        assertEquals(4, server.requestCount)
    }

    private fun enqueueJson(body: String) {
        server.enqueue(MockResponse().setResponseCode(200)
            .setHeader("Content-Type", "application/json; charset=utf-8").setBody(body))
    }

    private fun assertSuccess(response: Response<JsonObject>) {
        assertTrue(response.isSuccessful)
        assertNotNull(response.body())
        assertEquals(1, response.body()!!.get("status").asInt)
    }

    private fun takeRequest(method: String, path: String): RecordedRequest {
        val request = server.takeRequest(5, TimeUnit.SECONDS)
        assertNotNull("Expected a request to the local fake server", request)
        return request!!.also {
            assertEquals(method, it.method)
            assertEquals(path, it.requestUrl!!.encodedPath)
            assertEquals(server.url("/").host, it.requestUrl!!.host)
            assertEquals(server.port, it.requestUrl!!.port)
            assertNull(it.getHeader("Authorization"))
            assertNull(it.getHeader("Cookie"))
            assertNull(it.getHeader("X-App-Token"))
        }
    }

    private fun assertQuery(request: RecordedRequest, expected: Map<String, String>) {
        val url = request.requestUrl!!
        assertEquals(expected.keys, url.queryParameterNames)
        expected.forEach { (key, value) ->
            assertEquals(listOf(value), url.queryParameterValues(key))
        }
    }

    private fun formFields(request: RecordedRequest): Map<String, String> {
        assertEquals("application/x-www-form-urlencoded", request.getHeader("Content-Type"))
        val pairs = request.body.readUtf8().split('&').map { field ->
            val parts = field.split('=', limit = 2)
            assertEquals("Every form field must have a value", 2, parts.size)
            URLDecoder.decode(parts[0], "UTF-8") to URLDecoder.decode(parts[1], "UTF-8")
        }
        assertEquals("No duplicate form fields", pairs.size, pairs.map { it.first }.toSet().size)
        return pairs.toMap()
    }

    private fun articleFields() = mapOf(
        "message" to "<p>#内联话题# fixture + & = 正文</p>",
        "is_html_article" to "1",
    )

    private fun articleForm() = HashMap(articleFields())

    private fun publish(form: HashMap<String, String>): Map<String, String> {
        enqueueJson("""{"status":1,"data":{"id":"created-fixture","pic":""}}""")
        val response = publisher.postCreateFeed(form).execute()
        assertTrue(response.isSuccessful)
        assertEquals("created-fixture", response.body()?.data?.id)
        val request = takeRequest("POST", "/v6/feed/createFeed")
        assertNull(request.requestUrl!!.query)
        return formFields(request)
    }
}
