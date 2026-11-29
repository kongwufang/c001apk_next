package com.example.c001apk.ui.feed

import com.example.c001apk.logic.model.HomeFeedResponse

/** 只解释服务器资格字段；不增加「仅自己/仅他人」等归属条件。 */
object FeedRecommendPolicy {
    fun shouldShow(
        data: HomeFeedResponse.Data?,
        loggedIn: Boolean,
        offline: Boolean = false,
    ): Boolean {
        if (!loggedIn || offline || data == null) return false
        val recommend = data.recommend ?: return false
        val isHeadline = data.isHeadline ?: return false
        return data.preRecommendSelf == 0 && data.isPreRecommended == 0 &&
            recommend <= 0 && isHeadline != 1
    }
}
