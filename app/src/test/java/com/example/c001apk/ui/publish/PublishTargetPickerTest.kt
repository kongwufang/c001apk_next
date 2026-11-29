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

    @Test fun recommendedSourcesUseOfficialPageRouterRatherThanInventingEndpoints() {
        for (name in listOf("topics", "products", "apps")) {
            val method = PublishTargetApi::class.java.declaredMethods.first { it.name == name }
            assertEquals("/v6/page/dataList", method.getAnnotation(retrofit2.http.GET::class.java).value)
            org.junit.Assert.assertTrue(method.parameterAnnotations.flatten().any {
                it is retrofit2.http.Query && it.value == "url"
            })
        }
    }

    @Test fun permissionRequiresEmptyDataNotJustSuccessfulEnvelope() {
        listOf("{}", "{\"status\":1,\"data\":null}", "{\"status\":1,\"data\":\"\"}").forEach {
            PublishTargetPicker.checkedPermission(Response.success(json(it)))
        }
        listOf("\"当前话题禁止发布\"", "\" \"", "false", "0", "{}", "[]").forEach {
            assertThrows(Exception::class.java) {
                PublishTargetPicker.checkedPermission(Response.success(json("{\"status\":1,\"data\":$it}")))
            }
        }
    }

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

    @Test fun batteryUsesInclusiveOfficialBoundsAndPlainHalfHourFloatWireValue() {
        assertEquals("2.0", PublishTargetPicker.validateBatteryData("2").wireValue)
        assertEquals("17.0", PublishTargetPicker.validateBatteryData("17").wireValue)
        assertEquals("9.5", PublishTargetPicker.validateBatteryData("9.6").wireValue)
        assertEquals("10.0", PublishTargetPicker.validateBatteryData("10.25").wireValue) // rint ties to even
        listOf("", "0", "1.99", "17.01", "-3", "NaN", "Infinity", "1e1", "{}", "999999999999999999999").forEach {
            assertEquals(it, null, PublishTargetPicker.validateBatteryData(it).wireValue)
        }
        val rules = """{"min":"1.5","max":"20"}"""
        assertEquals("1.5", PublishTargetPicker.validateBatteryData("1.5", rules).wireValue)
        assertEquals("20.0", PublishTargetPicker.validateBatteryData("20", rules).wireValue)
        assertEquals(PublishTargetPicker.batteryBounds(), PublishTargetPicker.batteryBounds("""{"min":"bad","max":"-1"}"""))
        assertEquals(PublishTargetPicker.batteryBounds(), PublishTargetPicker.batteryBounds("not json"))
    }

    @Test fun benchmarkRequiresOnePositiveClassAndGeekBenchPair() {
        fun validate(vararg values: Pair<String, String>) = PublishTargetPicker.validateBenchmarkData(mapOf(*values))
        assertEquals(null, validate().wireValue)
        assertEquals(null, validate("antutu_score" to "0").wireValue)
        assertEquals(null, validate("geek_bench_single_score" to "900").wireValue)
        assertEquals(null, validate("geek_bench_multi_score" to "2000").wireValue)
        assertEquals(null, validate("antutu_score" to "500000", "geek_bench_single_score" to "900").wireValue)
        val pair = validate("geek_bench_single_score" to "900", "geek_bench_multi_score" to "15000")
        assertEquals(null, pair.error)
        assertEquals("900", json(pair.wireValue!!).get("geek_bench_single_score").asString)
        val result = json(validate("antutu_score" to "500000").wireValue!!)
        assertEquals(setOf("antutu_score"), result.keySet())
        assertEquals(500000, result.get("antutu_score").asInt)
        assertEquals(false, result.has("3d_mark_score"))
    }

    @Test fun benchmarkBoundsAreInclusiveAndRejectInvalidOrOversizedNumbers() {
        listOf("500000", "5000000").forEach {
            assertEquals(null, PublishTargetPicker.validateBenchmarkData(mapOf("antutu_score" to it)).error)
        }
        listOf("2000", "12000").forEach {
            assertEquals(null, PublishTargetPicker.validateBenchmarkData(mapOf("3d_mark_score" to it)).error)
        }
        listOf("499999", "5000001", "-1", "NaN", "Infinity", "1e6", "999999999999999999999", "1.1234567", "500000.5", "2147483648").forEach {
            assertEquals(it, null, PublishTargetPicker.validateBenchmarkData(mapOf("antutu_score" to it)).wireValue)
        }
        listOf("{}", "[]", "bad", """{"unknown":900}""", """{"antutu_score":true}""", """{"antutu_score":null}""",
            """{"antutu_score":{}}""").forEach {
            assertEquals(it, null, PublishTargetPicker.validateBenchmarkJson(it).wireValue)
        }
    }

    @Test fun benchmarkMetadataUsesMinMaxThenDefaultThenBuiltinWithMalformedFallback() {
        val rules = """{"antutu_score":{"name":"定制跑分","min":"100","max":"200"},
            "3d_mark_score":{"default_min":"10","default_max":"20"}}"""
        assertEquals("定制跑分", PublishTargetPicker.benchmarkRules(rules).first().label)
        listOf("100", "200").forEach {
            assertEquals(null, PublishTargetPicker.validateBenchmarkData(mapOf("antutu_score" to it), rules).error)
        }
        assertEquals(null, PublishTargetPicker.validateBenchmarkData(mapOf("antutu_score" to "201"), rules).wireValue)
        assertEquals(null, PublishTargetPicker.validateBenchmarkData(mapOf("3d_mark_score" to "10"), rules).error)
        val malformed = """{"antutu_score":{"min":"bad","default_min":"100","max":"","default_max":"6000000"}}"""
        assertEquals("500000", PublishTargetPicker.benchmarkRules(malformed).first().minimum.toString())
        assertEquals("6000000", PublishTargetPicker.benchmarkRules(malformed).first().maximum.toString())
        assertEquals(PublishTargetPicker.benchmarkRules(), PublishTargetPicker.benchmarkRules("bad"))
    }

    @Test fun destinationValidationSupportsSpecialDataAndChecksCurrentMetadata() {
        val battery = PublishSubTab("1", "续航")
        val benchmark = PublishSubTab("2", "跑分")
        val feedback = PublishSubTab("5", "反馈", listOf("系统"))
        val target = PublishTarget("product_phone", "42", "Phone", listOf(battery, benchmark, feedback))
        val wire = PublishTargetPicker.validateBenchmarkData(mapOf("antutu_score" to "500000")).wireValue!!
        assertEquals(null, PublishTargetPicker.destinationValidationError(PublishDestination(target, battery, "9.5")))
        assertEquals(null, PublishTargetPicker.destinationValidationError(PublishDestination(target, benchmark, wire)))
        assertEquals(null, PublishTargetPicker.destinationValidationError(PublishDestination(target, feedback, "3", "系统")))
        listOf("", "0", "6", "1.0", "01", "-1").forEach {
            assertEquals(false, PublishTargetPicker.validFeedbackLevel(it))
        }
        (1..5).forEach { assertEquals(true, PublishTargetPicker.validFeedbackLevel(it.toString())) }
        val changedTarget = target.copy(subTabs = listOf(battery.copy(ruleJson = """{"max":"8"}""")))
        assertEquals(false, PublishTargetPicker.destinationValidationError(PublishDestination(changedTarget, battery, "9.5")) == null)
        assertEquals(false, PublishTargetPicker.destinationValidationError(PublishDestination(target, battery, "9.5", "系统")) == null)
        assertEquals(false, PublishTargetPicker.destinationValidationError(PublishDestination(target, feedback, "3", "失效分类")) == null)
        val form = mutableMapOf<String, String>()
        PublishDestination(target, benchmark, wire).applyTo(form)
        assertEquals(wire, form["tsubdata"])
        assertEquals(false, form.containsKey("tsubdata[value]"))
        PublishDestination(target, battery, "9.5").applyTo(form)
        assertEquals("9.5", form["tsubdata"])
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
