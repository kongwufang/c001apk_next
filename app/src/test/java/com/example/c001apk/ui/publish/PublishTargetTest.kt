package com.example.c001apk.ui.publish

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PublishTargetTest {
    private fun json(value: String): JsonObject = JsonParser.parseString(value).asJsonObject

    @Test
    fun parsesTopicAndProductIdsAndSubTabs() {
        val target = PublishTarget.fromJson(json("""
            {"entityType":"topic","id":123,"title":"Android","subTab":[
              {"page_name":"5","title":"跑分","category":["安兔兔","Geekbench","安兔兔",null,{}]},
              {"page_name":"2","title":"讨论"},
              {"page_name":"","title":"无效"}, null
            ]}
        """))!!
        assertEquals("tag", target.type)
        assertEquals("123", target.id)
        assertEquals("Android", target.title)
        assertEquals(listOf(
            PublishSubTab("5", "跑分", listOf("安兔兔", "Geekbench")),
            PublishSubTab("2", "讨论"),
        ), target.subTabs)
        assertEquals(PublishTarget("product_phone", "456", "Phone"),
            PublishTarget.fromJson(json("""{"entityType":"product","id":"456","title":"Phone"}""")))
    }

    @Test
    fun appUsesOfficialTargetIdNotPackageOrEntityId() {
        assertEquals(PublishTarget("apk", "official-target", "App"),
            PublishTarget.fromJson(json("""{
                "entityType":"apk","id":"123","apkname":"com.example.app",
                "target_id":"official-target","targetId":"alias","title":"App"
            }""")))
        assertEquals(PublishTarget("apk", "1000944376", "像素蛋糕"),
            PublishTarget.fromJson(json("""{
                "entityType":"apk","target_id":"1000944376","shorttitle":"像素蛋糕"
            }""")))
        assertEquals("alias", PublishTarget.fromJson(json("""{
            "entityType":"apk","targetId":"alias","title":"App"
        }"""))?.id)
        assertNull(PublishTarget.fromJson(json("""{
            "entityType":"apk","id":"123","apkname":"com.example.app"
        }""")))
    }

    @Test
    fun rejectsUnsupportedOrMissingIdentityAndToleratesMalformedOptionalFields() {
        assertNull(PublishTarget.fromJson(json("""{"entityType":"feed","id":"1"}""")))
        assertNull(PublishTarget.fromJson(json("""{"entityType":"topic","id":" "}""")))
        assertNull(PublishTarget.fromJson(json("""{"entityType":"product","id":{}}""")))
        assertNull(PublishTarget.fromJson(json("""{"entityType":null,"id":"1"}""")))
        assertEquals(PublishTarget("tag", "1", "1"),
            PublishTarget.fromJson(json("""{"entityType":"topic","id":"1","title":[],"subTab":{}}""")))
        assertEquals(PublishSubTab("2", "2"),
            PublishSubTab.fromJson(json("""{"page_name":2,"category":"bad"}""")))
    }

    @Test
    fun emptyDestinationClearsEveryStaleTargetFieldButPreservesArticleAndMessage() {
        val form = staleForm()
        PublishDestination().applyTo(form)
        assertEquals(mapOf("type" to "feed", "message" to "#inline# body", "is_html_article" to "1",
            "other" to "keep"), form)
    }

    @Test
    fun appChangesTypeToCommentAndDoesNotSerializeSubTabs() {
        val form = staleForm()
        PublishDestination(PublishTarget("apk", "app-target", "App"),
            PublishSubTab("5", "stale"), "old value", "old category").applyTo(form)
        assertEquals("comment", form["type"])
        assertEquals("apk", form["targetType"])
        assertEquals("app-target", form["targetId"])
        assertFalse(form.keys.any { it.startsWith("tsub") })
        assertEquals("1", form["is_html_article"])
        assertEquals("#inline# body", form["message"])
    }

    @Test
    fun structuredSubTabFiveUsesValueAndCategoryNotFlatData() {
        val form = staleForm()
        PublishDestination(PublishTarget("product_phone", "p1", "Phone"),
            PublishSubTab("5", "跑分", listOf("安兔兔")), "12345", "安兔兔").applyTo(form)
        assertEquals("feed", form["type"])
        assertEquals("product_phone", form["targetType"])
        assertEquals("p1", form["targetId"])
        assertEquals("5", form["tsubid"])
        assertEquals("12345", form["tsubdata[value]"])
        assertEquals("安兔兔", form["tsubdata[category]"])
        assertFalse(form.containsKey("tsubdata"))
        assertEquals("1", form["is_html_article"])
    }

    @Test
    fun ordinarySubTabUsesFlatDataAndClearsPreviousStructuredFields() {
        val form = staleForm()
        PublishDestination(PublishTarget("tag", "t1", "Topic"),
            PublishSubTab("2", "讨论"), "text", "stale category").applyTo(form)
        assertEquals("2", form["tsubid"])
        assertEquals("text", form["tsubdata"])
        assertFalse(form.containsKey("tsubdata[value]"))
        assertFalse(form.containsKey("tsubdata[category]"))
        PublishDestination(PublishTarget("tag", "t2", "Other")).applyTo(form)
        assertEquals("t2", form["targetId"])
        assertFalse(form.keys.any { it.startsWith("tsub") })
    }

    @Test
    fun invalidExplicitTargetIsRejectedBeforeMutatingForm() {
        for (target in listOf(PublishTarget("feed", "1", "Invalid"), PublishTarget("tag", " ", "Blank"))) {
            val form = staleForm()
            val original = form.toMap()
            assertThrows(IllegalArgumentException::class.java) {
                PublishDestination(target).applyTo(form)
            }
            assertEquals(original, form)
        }
    }

    @Test
    fun knownSubTabsRejectStaleAssociationBeforeMutatingForm() {
        val tab = PublishSubTab("2", "讨论")
        val target = PublishTarget("tag", "current", "Current", listOf(tab))
        val form = staleForm()
        val original = form.toMap()
        assertThrows(IllegalArgumentException::class.java) {
            PublishDestination(target, PublishSubTab("5", "Previous target tab")).applyTo(form)
        }
        assertEquals(original, form)
        PublishDestination(target, tab).applyTo(form)
        assertEquals("current", form["targetId"])
        assertEquals("2", form["tsubid"])
        assertFalse(form.containsKey("tsubdata[value]"))
        assertFalse(form.containsKey("tsubdata[category]"))
    }

    @Test
    fun switchingFromAppToUnsectionedTopicRemovesAllStaleSubTabFields() {
        val form = staleForm()
        PublishDestination(PublishTarget("tag", "new-topic", "New")).applyTo(form)
        assertEquals(mapOf("type" to "feed", "message" to "#inline# body", "is_html_article" to "1",
            "other" to "keep", "targetType" to "tag", "targetId" to "new-topic"), form)
    }

    @Test
    fun independentDestinationsDoNotChangeEachOtherOrInlineTopics() {
        val feed = PublishDestination(PublishTarget("tag", "1", "Feed topic"))
        val article = PublishDestination(PublishTarget("product_phone", "2", "Article phone"))
        val feedForm = mutableMapOf("message" to "#inline#", "is_html_article" to "0")
        val articleForm = mutableMapOf("message" to "<p>Article</p>", "is_html_article" to "1")
        feed.applyTo(feedForm)
        article.applyTo(articleForm)
        PublishDestination().applyTo(feedForm)
        assertFalse(feedForm.containsKey("targetId"))
        assertEquals("2", articleForm["targetId"])
        assertEquals("1", articleForm["is_html_article"])
        assertEquals("#inline#", feedForm["message"])
        assertEquals("1", feed.target?.id)
    }

    @Test
    fun insertsNormalizedTopicWithTypingSpaceAndCursor() {
        assertEquals("#Android# " to 10, PublishTopics.insertText("", 0, 0, " ##Android## "))
        assertEquals("left #Topic# right" to 13,
            PublishTopics.insertText("leftright", 4, 4, "Topic"))
        assertEquals("left #Topic# right" to 13,
            PublishTopics.insertText("left right", 5, 5, "Topic"))
    }

    @Test
    fun replacesSelectionInEitherDirectionAndPreservesExistingWhitespace() {
        assertEquals("a #New# c" to 7, PublishTopics.insertText("a old c", 2, 5, "New"))
        assertEquals(PublishTopics.insertText("a old c", 2, 5, "New"),
            PublishTopics.insertText("a old c", 5, 2, "#New#"))
        assertEquals("a\n#New#\nc" to 7, PublishTopics.insertText("a\n\nc", 2, 2, "New"))
    }

    @Test
    fun limitCountsDistinctTopicsInResultNotOriginalBodyOrOccurrences() {
        val body = "#A# #A# #B# #C#"
        assertTrue(PublishTopics.insertText(body, body.length, body.length, "A").first.endsWith("#A# "))
        assertThrows(IllegalArgumentException::class.java) {
            PublishTopics.insertText(body, body.length, body.length, "D")
        }
        assertEquals("#D# #B# #C#" to 3,
            PublishTopics.insertText("#A# #B# #C#", 0, 3, "D"))
    }

    @Test
    fun officialTopicPatternDoesNotCountSpacesOrAtMentionsAsTopics() {
        val body = "#A# #B# #not a topic# #not@topic#"
        assertTrue(PublishTopics.insertText(body, body.length, body.length, "C").first.endsWith("#C# "))
        val error = assertThrows(IllegalArgumentException::class.java) {
            PublishTopics.insertText("#A# #B# #C#", 0, 0, "D")
        }
        assertEquals("最多添加三个不同的话题", error.message)
    }

    @Test
    fun invalidTitlesAndSelectionsAreRejected() {
        for (title in listOf("", " ### ", "a#b", "a\nb", "a\rb", "a b", "a@b")) {
            assertThrows(IllegalArgumentException::class.java) { PublishTopics.insertText("", 0, 0, title) }
        }
        assertThrows(IllegalArgumentException::class.java) { PublishTopics.insertText("x", -1, 0, "A") }
        assertThrows(IllegalArgumentException::class.java) { PublishTopics.insertText("x", 0, 2, "A") }
    }

    private fun staleForm() = mutableMapOf(
        "type" to "comment", "message" to "#inline# body", "is_html_article" to "1", "other" to "keep",
        "targetType" to "apk", "targetId" to "old", "tsubid" to "5", "tsubdata" to "old",
        "tsubdata[value]" to "old", "tsubdata[category]" to "old",
    )
}
