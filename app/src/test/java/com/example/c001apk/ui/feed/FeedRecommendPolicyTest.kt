package com.example.c001apk.ui.feed

import com.example.c001apk.logic.model.HomeFeedResponse
import com.example.c001apk.logic.network.LenientGson
import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedRecommendPolicyTest {
    private fun data(
        self: Int? = 0,
        preRecommended: Int? = 0,
        recommend: Int? = 0,
        headline: Int? = 0,
        uid: String = "other-author",
    ): HomeFeedResponse.Data = LenientGson.gson.fromJson(JsonObject().apply {
        addProperty("entityType", "feed")
        addProperty("id", "fixture-feed")
        addProperty("uid", uid)
        self?.let { addProperty("pre_recommend_self", it) }
        preRecommended?.let { addProperty("is_pre_recommended", it) }
        recommend?.let { addProperty("recommend", it) }
        headline?.let { addProperty("is_headline", it) }
    }, HomeFeedResponse.Data::class.java)

    @Test fun everyMissingFlagConservativelyHides() {
        assertFalse(FeedRecommendPolicy.shouldShow(null, true))
        assertFalse(FeedRecommendPolicy.shouldShow(data(self = null), true))
        assertFalse(FeedRecommendPolicy.shouldShow(data(preRecommended = null), true))
        assertFalse(FeedRecommendPolicy.shouldShow(data(recommend = null), true))
        assertFalse(FeedRecommendPolicy.shouldShow(data(headline = null), true))
        val missing = data(null, null, null, null)
        assertNull(missing.preRecommendSelf)
        assertNull(missing.isPreRecommended)
        assertNull(missing.recommend)
        assertNull(missing.isHeadline)
        assertFalse(FeedRecommendPolicy.shouldShow(missing, true))
    }

    @Test fun loginAndOnlineAreBothRequired() {
        assertTrue(FeedRecommendPolicy.shouldShow(data(), true))
        assertFalse(FeedRecommendPolicy.shouldShow(data(), false))
        assertFalse(FeedRecommendPolicy.shouldShow(data(), true, offline = true))
    }

    @Test fun noAuthorOwnershipConditionForOwnOrOtherFeed() {
        assertTrue(FeedRecommendPolicy.shouldShow(data(uid = "current-user"), true))
        assertTrue(FeedRecommendPolicy.shouldShow(data(uid = "other-user"), true))
    }

    @Test fun selfAndPreRecommendedFlagsMustEqualExactlyZero() {
        for (flag in listOf(Int.MIN_VALUE, -1, 1, 2, Int.MAX_VALUE)) {
            assertFalse(FeedRecommendPolicy.shouldShow(data(self = flag), true))
            assertFalse(FeedRecommendPolicy.shouldShow(data(preRecommended = flag), true))
        }
    }

    @Test fun recommendIsNonPositiveButHeadlineIsAnythingExceptOne() {
        for (value in listOf(Int.MIN_VALUE, -1, 0)) {
            assertTrue(FeedRecommendPolicy.shouldShow(data(recommend = value), true))
        }
        for (value in listOf(1, 2, Int.MAX_VALUE)) {
            assertFalse(FeedRecommendPolicy.shouldShow(data(recommend = value), true))
        }
        for (value in listOf(Int.MIN_VALUE, -1, 0, 2, Int.MAX_VALUE)) {
            assertTrue(FeedRecommendPolicy.shouldShow(data(headline = value), true))
        }
        assertFalse(FeedRecommendPolicy.shouldShow(data(headline = 1), true))
    }

    @Test fun officialHeadlinedGetterDoesNotChangeActualWireKey() {
        val parsed = LenientGson.gson.fromJson(
            """{"entityType":"feed","pre_recommend_self":0,"is_pre_recommended":0,"recommend":0,"is_headline":2,"isHeadlined":1}""",
            HomeFeedResponse.Data::class.java,
        )
        assertEquals(2, parsed.isHeadline)
        assertTrue(FeedRecommendPolicy.shouldShow(parsed, true))
    }
}
