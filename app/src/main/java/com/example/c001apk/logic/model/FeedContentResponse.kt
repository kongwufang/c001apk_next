package com.example.c001apk.logic.model

import com.google.gson.annotations.JsonAdapter

data class FeedContentResponse(
    val status: Int?,
    val error: Int?,
    val message: String?,
    val messageStatus: Int?,
    @field:JsonAdapter(DataObjectAdapter::class)
    val data: HomeFeedResponse.Data?
)
