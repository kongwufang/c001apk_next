package com.example.c001apk.ui.feed

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView
import com.example.c001apk.MyApplication
import com.example.c001apk.R
import com.example.c001apk.adapter.ItemListener
import com.example.c001apk.logic.model.FeedArticleContentBean
import com.example.c001apk.logic.model.HomeFeedResponse
import com.example.c001apk.logic.network.LenientGson
import com.google.android.material.button.MaterialButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 31], application = Application::class)
class FeedRecommendAdapterTest {
    private lateinit var parent: FrameLayout
    private val listener = object : ItemListener {
        override val showAuthorFollow: Boolean get() = false
    }

    @Before
    fun setUp() {
        val application = RuntimeEnvironment.getApplication()
        MyApplication.context = application
        parent = FrameLayout(ContextThemeWrapper(application, R.style.Theme_C001apk))
    }

    @Test
    fun feedContentRebindsVisibilityAndOnlyDispatchesAnEligibleExplicitClick() {
        val action = RecommendAction()
        val adapter = feedAdapter(action)
        assertEquals(1, adapter.itemCount)
        assertEquals(0, adapter.getItemViewType(0))
        val holder = createHolder(adapter, 0)
        assertTrue(holder is FeedDataAdapter.FeedViewHolder)

        assertFullRebindAndClickContract(adapter, holder, 0, action)
    }

    @Test
    fun articleRendersHeaderBodyAndTypeFiveFooterWithTheSameClickContract() {
        val action = RecommendAction()
        val adapter = articleAdapter(action, listOf(articleText()))
        assertEquals(3, adapter.itemCount)
        assertEquals(listOf(4, 1, 5), (0 until adapter.itemCount).map(adapter::getItemViewType))
        val header = createHolder(adapter, 0)
        val body = createHolder(adapter, 1)
        val footer = createHolder(adapter, 2)
        assertTrue(header is FeedDataAdapter.ArticleHeaderViewHolder)
        assertTrue(body is FeedDataAdapter.TextViewHolder)
        assertTrue(footer is FeedDataAdapter.ArticleActionViewHolder)
        adapter.onBindViewHolder(header, 0)
        adapter.onBindViewHolder(body, 1)
        assertEquals("Article body", (body as FeedDataAdapter.TextViewHolder).binding.textView.text.toString())
        assertEquals("Rendering the article must not request a recommendation", 0, action.clicks)

        assertFullRebindAndClickContract(adapter, footer, 2, action)
        assertEquals("7", (footer as FeedDataAdapter.ArticleActionViewHolder).binding.like.text.toString())
    }

    @Test
    fun recommendStateNotificationRebindsTheFeedContentWithoutDispatchingAnAction() {
        val action = RecommendAction()
        assertPayloadRebindContract(feedAdapter(action), 0, action)
    }

    @Test
    fun articlePreviewWithoutBodyStillHasATypeFiveFooterThatReceivesStateChanges() {
        val action = RecommendAction()
        val adapter = articleAdapter(action, emptyList())
        assertEquals(2, adapter.itemCount)
        assertEquals(4, adapter.getItemViewType(0))
        assertEquals(5, adapter.getItemViewType(1))

        assertPayloadRebindContract(adapter, 1, action)
    }

    private fun assertFullRebindAndClickContract(
        adapter: FeedDataAdapter,
        holder: RecyclerView.ViewHolder,
        position: Int,
        action: RecommendAction,
    ) {
        adapter.onBindViewHolder(holder, position)
        val button = recommendButton(holder)
        assertEquals(parent.context.getString(R.string.feed_recommend_headline), button.text.toString())
        assertEquals(View.GONE, button.visibility)
        assertEquals(0, action.clicks)
        // performClick also exercises the guard programmatically while the button is hidden.
        button.performClick()
        assertEquals(0, action.clicks)

        action.allowed = true
        adapter.onBindViewHolder(holder, position)
        assertEquals(View.VISIBLE, button.visibility)
        assertEquals("Binding an eligible button must not invoke its action", 0, action.clicks)
        button.performClick()
        assertEquals(1, action.clicks)

        adapter.onBindViewHolder(holder, position)
        assertEquals("Rebinding must not invoke the action", 1, action.clicks)
        action.allowed = false
        assertEquals(View.VISIBLE, button.visibility)
        button.performClick()
        assertEquals("A stale visible button must recheck current eligibility", 1, action.clicks)

        adapter.onBindViewHolder(holder, position)
        assertEquals(View.GONE, button.visibility)
        button.performClick()
        assertEquals(1, action.clicks)

        action.allowed = true
        adapter.onBindViewHolder(holder, position)
        assertEquals(View.VISIBLE, button.visibility)
        assertEquals(1, action.clicks)
        button.performClick()
        assertEquals("Repeated binds must not accumulate click callbacks", 2, action.clicks)
    }

    private fun assertPayloadRebindContract(
        adapter: FeedDataAdapter,
        position: Int,
        action: RecommendAction,
    ) {
        val holder = createHolder(adapter, position)
        adapter.onBindViewHolder(holder, position)
        val button = recommendButton(holder)
        assertEquals(View.GONE, button.visibility)
        val changes = mutableListOf<Change>()
        val observer = object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
                changes += Change(positionStart, itemCount, payload)
            }
        }
        adapter.registerAdapterDataObserver(observer)
        try {
            for (allowed in listOf(true, false)) {
                action.allowed = allowed
                changes.clear()
                adapter.notifyRecommendChanged()
                assertEquals("Only the recommendation-bearing row should be invalidated", 1, changes.size)
                val change = changes.single()
                assertEquals(position, change.position)
                assertEquals(1, change.count)
                assertNotNull("Recommendation state should use a payload rebind", change.payload)
                val clicksBeforeBind = action.clicks
                adapter.onBindViewHolder(holder, position, mutableListOf<Any>(change.payload!!))
                assertEquals(if (allowed) View.VISIBLE else View.GONE, button.visibility)
                assertEquals("State notifications and payload binds are not user actions", clicksBeforeBind, action.clicks)
                button.performClick()
                assertEquals(clicksBeforeBind + if (allowed) 1 else 0, action.clicks)
            }
        } finally {
            adapter.unregisterAdapterDataObserver(observer)
        }
    }

    private fun createHolder(adapter: FeedDataAdapter, position: Int): RecyclerView.ViewHolder =
        adapter.onCreateViewHolder(parent, adapter.getItemViewType(position))

    private fun recommendButton(holder: RecyclerView.ViewHolder): MaterialButton =
        when (holder) {
            is FeedDataAdapter.FeedViewHolder -> holder.binding.recommendFeed
            is FeedDataAdapter.ArticleActionViewHolder -> holder.binding.recommendFeed
            else -> error("Expected a feed content or article action holder")
        }

    private fun feedAdapter(action: RecommendAction) = FeedDataAdapter(
        listener = listener,
        feedDataList = listOf(feed()),
        articleList = null,
        header = null,
        canRecommend = { action.allowed },
        onRecommend = { action.clicks++ },
    )

    private fun articleAdapter(action: RecommendAction, body: List<FeedArticleContentBean.Data>) =
        FeedDataAdapter(
            listener = listener,
            feedDataList = null,
            articleList = body,
            header = feed(isArticle = true),
            canRecommend = { action.allowed },
            onRecommend = { action.clicks++ },
        )

    // No remote images, media or links: this fixture only exercises real local view binding.
    private fun feed(isArticle: Boolean = false): HomeFeedResponse.Data = LenientGson.gson.fromJson(
        """
        {
          "entityType": "feed", "feedType": "feed", "id": "123", "uid": "456",
          "username": "Author", "message": "Feed body", "message_title": "Article title",
          "dateline": 1700000000, "likenum": "7", "replynum": "2",
          "favnum": "3", "forwardnum": "4", "picArr": [], "relationRows": [],
          "is_html_article": ${if (isArticle) 1 else 0},
          "userInfo": {"username": "Author"},
          "userAction": {"like": 0, "followAuthor": 0, "collect": 0, "favorite": 0}
        }
        """.trimIndent(),
        HomeFeedResponse.Data::class.java,
    )

    private fun articleText(): FeedArticleContentBean.Data = LenientGson.gson.fromJson(
        """{"type":"text","message":"Article body"}""",
        FeedArticleContentBean.Data::class.java,
    )

    private class RecommendAction(var allowed: Boolean = false, var clicks: Int = 0)
    private data class Change(val position: Int, val count: Int, val payload: Any?)
}
