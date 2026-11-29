package com.example.c001apk.ui.publish

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

class PublishPriceTest {
    private fun json(value: String): JsonObject = JsonParser.parseString(value).asJsonObject
    private fun validate(price: String = "1234.50", id: String = "42", name: String = "12GB + 256GB 星河银") =
        PublishTargetPicker.validateFinalPrice(price, id, name)

    private fun rejected(result: PublishTargetPicker.Companion.DataValidation) {
        assertNull(result.wireValue)
        assertNotNull(result.error)
    }

    @Test fun serializesExactlyOfficialKeysWithNumericPriceAndLongConfigurationId() {
        val result = validate(id = Long.MAX_VALUE.toString())
        assertNull(result.error)
        val data = json(result.wireValue!!)
        assertEquals(setOf("final_price", "config_id", "config_name"), data.keySet())
        assertTrue(data.getAsJsonPrimitive("final_price").isNumber)
        assertTrue(data.getAsJsonPrimitive("config_id").isNumber)
        assertTrue(data.getAsJsonPrimitive("config_name").isString)
        assertEquals(BigDecimal("1234.5"), data.get("final_price").asBigDecimal)
        assertEquals(Long.MAX_VALUE, data.get("config_id").asLong)
        assertEquals("12GB + 256GB 星河银", data.get("config_name").asString)
        assertEquals("{\"final_price\":1234.5,\"config_id\":9223372036854775807,\"config_name\":\"12GB + 256GB 星河银\"}", result.wireValue)
    }

    @Test fun normalizesOfficialCurrencyPrefixesWhitespaceAndTrailingZerosWithoutExponent() {
        listOf(" ¥ 100.00 ", "￥100.0", "¥￥100", "100.", "0000100").forEach { price ->
            val data = json(validate(price, " 00042 ", "  国行 256GB 黑色  ").wireValue!!)
            assertEquals("100", data.get("final_price").asString)
            assertEquals(42L, data.get("config_id").asLong)
            assertEquals("国行 256GB 黑色", data.get("config_name").asString)
        }
        assertEquals("0.01", json(validate(".01").wireValue!!).get("final_price").asString)
        assertEquals("9999999.99", json(validate("9999999.99").wireValue!!).get("final_price").asString)
        assertEquals("0.01", json(validate("0000000.01").wireValue!!).get("final_price").asString)
    }

    @Test fun rejectsMissingZeroNegativeInvalidAndOverflowingPrices() {
        listOf("", " ", ".", "0", "0.00", "-1", "-0.01", "+1", "10000000", "00000001",
            "1.001", ".001", "1e2", "1E999999999", "NaN", "Infinity", "1,000", "1 00", "{}", "¥", "￥￥1",
            "999999999999999999999999999999999999999999999999").forEach { price ->
            val result = validate(price)
            assertNull(price, result.wireValue)
            assertNotNull(price, result.error)
        }
    }

    @Test fun requiresPositiveLongOfficialConfigurationIdAndExplicitNonblankName() {
        listOf("", " ", "0", "-1", "1.0", "1e2", "NaN", "true", "9223372036854775808",
            "999999999999999999999999999999999999").forEach { id ->
            val result = validate(id = id)
            assertNull(id, result.wireValue)
            assertNotNull(id, result.error)
        }
        listOf("", " ", "\t\n", "\u3000").forEach { name -> rejected(validate(name = name)) }
        assertNull(validate(id = "1", name = "配置名称 📱 红色/特别版").error)
    }

    @Test fun importsCurrentJsonAndCanonicalizesStringNumbersToNumericWireValues() {
        val result = PublishTargetPicker.validateFinalPriceJson(
            """{"final_price":"￥ 100.00","config_id":"00042","config_name":" 国行 星河银 "}""")
        assertNull(result.error)
        assertEquals("{\"final_price\":100,\"config_id\":42,\"config_name\":\"国行 星河银\"}", result.wireValue)
        assertEquals(result, PublishTargetPicker.validateFinalPriceJson(result.wireValue!!))
        assertEquals(validate(), PublishTargetPicker.validateFinalPriceJson(validate().wireValue!!))
    }

    @Test fun rejectsLegacyStaleMissingAndMalformedJsonFields() {
        listOf("", "100", "\"100\"", "[]", "null", "bad", "{}",
            """{"final_price":100}""",
            """{"final_price":100,"config_name":"国行"}""",
            """{"final_price":100,"config_id":42}""",
            """{"price":100,"config_id":42,"config_name":"国行"}""",
            """{"final_price":100,"config_id":42,"config_name":"国行","old_id":1}""",
            """{"final_price":100,"config_id":42,"config_name":" "}""",
            """{"final_price":null,"config_id":42,"config_name":"国行"}""",
            """{"final_price":true,"config_id":42,"config_name":"国行"}""",
            """{"final_price":{},"config_id":42,"config_name":"国行"}""",
            """{"final_price":100,"config_id":false,"config_name":"国行"}""",
            """{"final_price":100,"config_id":[],"config_name":"国行"}""",
            """{"final_price":100,"config_id":42,"config_name":42}""",
            """{"final_price":100,"config_id":42,"config_name":null}""",
            """{"final_price":-1,"config_id":42,"config_name":"国行"}""",
            """{"final_price":100.001,"config_id":42,"config_name":"国行"}""",
            """{"final_price":1e2,"config_id":42,"config_name":"国行"}""",
            """{"final_price":100,"config_id":0,"config_name":"国行"}""",
            """{"final_price":100,"config_id":-1,"config_name":"国行"}""",
            """{"final_price":100,"config_id":9223372036854775808,"config_name":"国行"}"""
        ).forEach { value ->
            val result = PublishTargetPicker.validateFinalPriceJson(value)
            assertNull(value, result.wireValue)
            assertNotNull(value, result.error)
        }
    }

    @Test fun destinationValidationRequiresValidDataCurrentSubtabAndNoStaleCategory() {
        val tab = PublishSubTab("6", "到手价")
        val target = PublishTarget("product_phone", "7", "手机", listOf(tab))
        val wire = validate().wireValue!!
        assertNull(PublishTargetPicker.destinationValidationError(PublishDestination(target, tab, wire)))
        listOf("", "1234.5", "{}", """{"final_price":100,"config_id":42,"config_name":""}""").forEach { data ->
            assertNotNull(PublishTargetPicker.destinationValidationError(PublishDestination(target, tab, data)))
        }
        assertNotNull(PublishTargetPicker.destinationValidationError(
            PublishDestination(target.copy(subTabs = emptyList()), tab, wire)))
        assertNotNull(PublishTargetPicker.destinationValidationError(
            PublishDestination(target, tab, wire, "旧分类")))
        assertNotNull(PublishTargetPicker.destinationValidationError(
            PublishDestination(PublishTarget("apk", "app:7", "应用"), tab, wire)))
    }

    @Test fun appliesSinglePlainTsubdataJsonWithoutFeedbackBracketFields() {
        val tab = PublishSubTab("6", "到手价")
        val target = PublishTarget("product_phone", "7", "手机", listOf(tab))
        val wire = validate().wireValue!!
        val form = mutableMapOf("tsubdata[value]" to "3", "tsubdata[category]" to "旧分类")
        PublishDestination(target, tab, wire).applyTo(form)
        assertEquals("6", form["tsubid"])
        assertEquals(wire, form["tsubdata"])
        assertEquals(false, form.containsKey("tsubdata[value]"))
        assertEquals(false, form.containsKey("tsubdata[category]"))
    }
}
