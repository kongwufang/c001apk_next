package com.example.c001apk.ui.feed

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import com.example.c001apk.MyApplication
import com.example.c001apk.R
import com.example.c001apk.adapter.ItemListener
import com.example.c001apk.logic.model.HomeFeedResponse
import com.example.c001apk.logic.network.LenientGson
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class FeedLargeCoverAdapterTest {
    @Test fun detailModeAndTemplatesSelectExactlyOneRendererAndRecycleClearsPages() {
        val application = RuntimeEnvironment.getApplication()
        MyApplication.context = application
        val parent = FrameLayout(ContextThemeWrapper(application, R.style.Theme_C001apk))
        val adapter = FeedDataAdapter(object : ItemListener {
            override val showAuthorFollow: Boolean get() = false
        }, null, null)
        val holder = adapter.onCreateViewHolder(parent, 0) as FeedDataAdapter.FeedViewHolder
        for ((mode, template) in listOf(2 to "feed", 0 to "feedDetailV13", 0 to "feedDetailV14")) {
            holder.bind(feed(mode, template))
            assertEquals(View.VISIBLE, holder.binding.largeCover.visibility)
            assertEquals(View.GONE, holder.binding.multiImage.visibility)
            assertEquals(0, holder.binding.multiImage.childCount)
            holder.binding.largeCover.setCurrentItem(1)
            holder.bind(feed(mode, template))
            assertEquals(1, holder.binding.largeCover.currentItem)
        }
        holder.bind(feed(0, "feed"))
        assertEquals(View.GONE, holder.binding.largeCover.visibility)
        assertEquals(View.VISIBLE, holder.binding.multiImage.visibility)
        assertEquals(2, holder.binding.multiImage.childCount)
        holder.bind(feed(1, "feedDetailV14"))
        assertEquals(View.GONE, holder.binding.largeCover.visibility) // article is never mode 2
        holder.bind(feed(2, "feed"))
        adapter.onViewRecycled(holder)
        assertEquals(View.GONE, holder.binding.largeCover.visibility)
        assertEquals(View.GONE, holder.binding.multiImage.visibility)
        assertEquals(0, holder.binding.multiImage.childCount)
        holder.bind(null)
        assertEquals(View.GONE, holder.binding.largeCover.visibility)
        assertEquals(View.GONE, holder.binding.multiImage.visibility)
    }

    private fun feed(mode: Int, template: String): HomeFeedResponse.Data = LenientGson.gson.fromJson(
        """{
          "entityType":"feed", "entityTemplate":"$template", "feedType":"feed",
          "id":"123", "uid":"456", "message":"Body", "dateline":1700000000,
          "is_html_article":$mode, "picArr":["file:///one@100x100.jpg","file:///two@100x100.jpg"],
          "relationRows":[], "userInfo":{"username":"Author"},
          "userAction":{"like":0,"followAuthor":0,"collect":0,"favorite":0}
        }""", HomeFeedResponse.Data::class.java)
}
