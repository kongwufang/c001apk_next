package com.example.c001apk.ui.publish

import org.junit.Assert.*
import org.junit.Test

class FeedPhotoModeTest {
    @Test fun protocolAndRenderingDoNotConfuseArticleAndLargeCover() {
        val form = mutableMapOf("publish_status" to "1", "message" to "keep", "type" to "feed")
        FeedPhotoMode.applyTo(form, 2, PublishDestination())
        assertEquals("2", form["is_html_article"])
        assertEquals("1", form["publish_status"])
        assertEquals("keep", form["message"])
        assertTrue(FeedPhotoMode.usesLargeCover(2, "feed"))
        assertTrue(FeedPhotoMode.usesLargeCover(0, "feedDetailV14"))
        assertFalse(FeedPhotoMode.usesLargeCover(1, "feedDetailV14"))
        assertFalse(FeedPhotoMode.usesLargeCover(null, "feed"))
        assertEquals(0, FeedPhotoMode.normalize(1))
        assertEquals(2, FeedPhotoMode.normalize(2)) // editing an existing mode2 must preserve it
    }

    @Test fun forcedSubtabDoesNotLeakWhenDestinationChanges() {
        val target = PublishTarget("product_phone", "1", "test")
        for (id in listOf("3", "4")) {
            assertEquals(2, FeedPhotoMode.effective(0, PublishDestination(target, PublishSubTab(id, "test"))))
        }
        assertEquals(0, FeedPhotoMode.effective(0, PublishDestination(target, PublishSubTab("2", "跑分"))))
        assertEquals(0, FeedPhotoMode.effective(0, PublishDestination()))
        assertEquals(2, FeedPhotoMode.effective(2, PublishDestination()))
        assertEquals(0, FeedPhotoMode.effective(2, PublishDestination(PublishTarget("apk", "a", "App"))))
    }

    @Test fun aspectParsingIsBoundedAndStableForAllPages() {
        assertEquals(1f, FeedPhotoMode.aspectRatio(emptyList()), 0f)
        assertEquals(1f, FeedPhotoMode.aspectRatio(listOf("invalid", "http://x/@0x5.png")), 0f)
        assertEquals(.75f, FeedPhotoMode.aspectRatio(listOf("https://x/a@100x1000.jpg")), 0f)
        assertEquals(7f / 3f, FeedPhotoMode.aspectRatio(listOf("https://x/a@1000x100.jpg.s.jpg")), .0001f)
        assertEquals(1f, FeedPhotoMode.aspectRatio(listOf("https://x/a@800x400.jpg", "https://x/b@600x600.png?x=1")), 0f)
    }
}
