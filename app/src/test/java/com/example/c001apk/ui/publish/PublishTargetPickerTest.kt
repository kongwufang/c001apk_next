package com.example.c001apk.ui.publish

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test
import retrofit2.Response

class PublishTargetPickerTest {
    private fun json(value: String): JsonObject = JsonParser.parseString(value).asJsonObject
    private fun check(value: String): JsonObject = PublishTargetPicker.checkedBody(Response.success(json(value)))

    @Test fun officialResultAcceptsAbsentNullOrOneStatusButNotZero() {
        listOf("{}", "{\"status\":null}", "{\"status\":1}", "{\"status\":\"1\"}").forEach { value ->
            val body = json(value)
            assertSame(body, PublishTargetPicker.checkedBody(Response.success(body)))
        }
        listOf("0", "-1", "2", "false", "\"bad\"").forEach { status ->
            assertThrows(Exception::class.java) { check("{\"status\":$status}") }
        }
    }

    @Test fun acceptsZeroFalseOrEmptyErrorButRejectsErrorsAndChallenges() {
        listOf("0", "false", "\"\"", "null").forEach { error -> check("{\"status\":1,\"error\":$error}") }
        listOf(
            "{\"status\":1,\"error\":5}",
            "{\"status\":1,\"errorCode\":-1}",
            "{\"status\":1,\"messageStatus\":\"err_request_captcha\"}",
            "{\"status\":1,\"message_status\":\"err_request_mobile\"}",
            "{\"status\":1,\"messageStatus\":\"err_request_captcha_v2\"}",
            "{\"status\":1,\"messageStatus\":\"err_tag_publish_limit_apply\"}"
        ).forEach { value -> assertThrows(Exception::class.java) { check(value) } }
        val error = Response.error<JsonObject>(403, "{}".toResponseBody("application/json".toMediaType()))
        assertThrows(Exception::class.java) { PublishTargetPicker.checkedBody(error) }
    }

    @Test fun detailEntityStatusIsNotResultStatusAndMissingDiscriminatorUsesKnownSeed() {
        val body = check("""{"status":1,"data":{"status":0,"subTab":[{"page_name":"6","title":"讨论"}]}}""")
        val seed = PublishTarget("tag", "00042", "Android")
        assertEquals(seed.copy(subTabs = listOf(PublishSubTab("6", "讨论"))),
            PublishTargetPicker.detailTarget(body, seed))
        val mismatched = json("""{"data":{"entityType":"product","id":"999"}}""")
        assertEquals(null, PublishTargetPicker.detailTarget(mismatched, seed))
    }

    @Test fun flattenOnlyOfficialContainersPreservingStringIdsAndAppTargetId() {
        val result = PublishTargetPicker.flattenTargets(json("""
            {"data":[
              {"entityType":"card","entities":[
                {"entityType":"topic","id":"00012345678901234567890","title":"Topic"},
                {"data":[{"entityType":"product","id":"00042","title":"Phone"}]}
              ]},
              {"entityType":"apk","id":"12","target_id":"app:0002","title":"App"},
              {"unrelated":{"entityType":"topic","id":"ignored"}},
              {"entityType":"topic","id":"00012345678901234567890","title":"Topic"},
              {"entityType":"feed","id":"ignored-feed"}
            ]}
        """))
        assertEquals(listOf("00012345678901234567890", "00042", "app:0002"), result.map { it.id })
        assertEquals(listOf("tag", "product_phone", "apk"), result.map { it.type })
    }
}
