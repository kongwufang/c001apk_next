package com.example.c001apk.util

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Test

class RatingPostTest {
    private val sample = """
    {"id":75708548,"message":"【性价比】24+1T才4k\n【续航】充电快，但续航很差","star":5,
     "rating_score":10,"rating_score_old":10,"is_owner":1,"filter_rating":0,
     "v4_rating_message":"{\"性价比\":\"24+1T才4k\",\"续航\":\"充电快，但续航很差\"}",
     "rating_item_info":[
      {"name":"续航","v4_score":4,"star_desc":["很差","较差","一般","较好","非常好"]},
      {"name":"影像","v4_score":6,"star_desc":["很差","较差","一般","较好","非常好"]},
      {"name":"性能","v4_score":10,"star_desc":["很弱","较弱","一般","较强","非常强"]},
      {"name":"性价比","v4_score":10,"star_desc":["很低","较低","一般","较高","非常高"]}],
     "targetRow":{"id":4063,"title":"一加13","logo":"http://image.coolapk.com/a.png","star_average_score":"8.4","star_total_count":16925,"subTitle":"50.2万热度","productTypeName":"数码"}}
    """.trimIndent()

    @Test fun parsesOfficialRatingV4FieldsAndFiveDescriptions() {
        val r = requireNotNull(RatingPost.from(JsonParser.parseString(sample).asJsonObject))
        assertTrue(r.isOwner); assertFalse(r.scored)
        assertEquals(10f, r.score); assertEquals(5f, r.star)
        assertEquals(listOf("续航", "影像", "性能", "性价比"), r.items.map { it.name })
        assertEquals(listOf(2, 3, 5, 5), r.items.map { it.star })
        assertEquals("较差", r.items[0].description)
        assertEquals("一般", r.items[1].description)
        assertEquals("非常强", r.items[2].description)
        assertEquals("非常高", r.items[3].description)
        assertEquals("一加13", r.target?.title)
        assertEquals("8.4", r.target?.score)
        assertEquals(16925, r.target?.total)
        assertEquals(listOf("性价比", "续航"), r.sections.map { it.label })
    }

    @Test fun fallsBackToBracketParagraphsWhenV4MessageIsAbsent() {
        val raw = JsonParser.parseString(sample).asJsonObject.apply { remove("v4_rating_message") }
        val r = requireNotNull(RatingPost.from(raw, "【点评】最后的绝唱\n【续航】续航较差"))
        assertEquals(listOf("点评", "续航"), r.sections.map { it.label })
        assertEquals("最后的绝唱", r.sections.first().body)
    }

    @Test fun legacyMissingV4FieldsStillRendersACompactFallback() {
        val raw = JsonParser.parseString("""{"star":4,"rating_score":8.4}""").asJsonObject
        val r = requireNotNull(RatingPost.from(raw, "【点评】不错"))
        assertEquals(4.5f, r.star); assertFalse(r.isOwner)
        assertEquals("不错", r.sections.single().body)
    }
}
