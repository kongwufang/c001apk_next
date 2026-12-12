package com.example.c001apk.adapter

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import com.example.c001apk.MyApplication
import com.example.c001apk.R
import com.example.c001apk.databinding.ItemProductConfigListBinding
import com.example.c001apk.logic.model.HomeFeedResponse
import com.example.c001apk.logic.network.LenientGson
import com.example.c001apk.ui.others.WebViewActivity
import com.example.c001apk.util.PrefManager
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34], application = Application::class)
class ProductConfigNavigationTest {
    private lateinit var controller: ActivityController<Activity>
    private lateinit var binding: ItemProductConfigListBinding
    private lateinit var originalPreference: android.content.SharedPreferences

    @Before fun setup() {
        val app = RuntimeEnvironment.getApplication()
        MyApplication.context = app
        originalPreference = app.getSharedPreferences("settings", 0)
        originalPreference.edit().clear().commit()
        controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val context = ContextThemeWrapper(controller.get(), R.style.Theme_C001apk)
        binding = ItemProductConfigListBinding.inflate(LayoutInflater.from(context))
    }
    @After fun teardown() {
        originalPreference.edit().clear().commit()
        controller.pause().stop().destroy()
    }

    @Test fun compareAndEveryVersionParametersStayInternalForEitherPreference() {
        // Deliberately use the same URL in the ordinary-link assertion below: origin, not host,
        // determines whether the external-browser preference applies.
        val listener = object : ItemListener {}
        val holder = AppAdapter.ProductConfigListViewHolder(binding, listener)
        val data = LenientGson.gson.fromJson("""{
          "title":"版本配置","subTitle":"配置对比","url":"$COMPARE",
          "configRows":[
            {"title":"12GB+256GB","price":"3999","url":"$PARAMS"},
            {"title":"16GB+512GB","price":"4499","url":"$PARAMS&variant=2"}
          ]} """, HomeFeedResponse.Data::class.java)
        for (external in listOf(true, false)) {
            PrefManager.isOpenLinkOutside = external
            holder.bind(data)
            assertTrue(binding.subTitle.performClick())
            assertInternal(COMPARE)
            for (index in 0 until binding.rowsLayout.childCount) {
                val row = binding.rowsLayout.getChildAt(index) as LinearLayout
                assertTrue(row.getChildAt(2).performClick())
                assertInternal(data.configRows!![index].url!!)
            }
            assertEquals(external, PrefManager.isOpenLinkOutside)
            assertNull(shadowOf(controller.get()).nextStartedActivity)
        }
    }

    @Test fun ordinaryClickOnSameTrustedUrlStillRespectsExternalBrowserPreference() {
        val listener = object : ItemListener {}
        val clickView = View(controller.get())
        PrefManager.isOpenLinkOutside = true
        listener.onOpenLink(clickView, COMPARE, "ordinary link")
        val external = shadowOf(controller.get()).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, external.action)
        assertEquals(COMPARE, external.dataString)
        assertNull(external.component)
        PrefManager.isOpenLinkOutside = false
        listener.onOpenLink(clickView, COMPARE, "ordinary link")
        assertInternal(COMPARE)
    }

    @Test fun absentInternalUrlsNeverLaunchAnExternalIntent() {
        val listener = object : ItemListener {}
        PrefManager.isOpenLinkOutside = true
        for (url in listOf(null, "", "  ")) listener.onOpenInternalWeb(View(controller.get()), url, null)
        assertNull(shadowOf(controller.get()).nextStartedActivity)
    }

    private fun assertInternal(expectedUrl: String) {
        val intent = shadowOf(controller.get()).nextStartedActivity
        assertNotNull(intent)
        assertEquals(WebViewActivity::class.java.name, intent.component?.className)
        assertEquals(expectedUrl, intent.getStringExtra("url"))
        assertNotEquals(Intent.ACTION_VIEW, intent.action)
    }
    companion object {
        const val COMPARE = "https://m.coolapk.com/mp/productSelector/configCompare?productId=5754&drawNav=1"
        const val PARAMS = "https://m.coolapk.com/mp/product/params?productId=5754&drawNav=1"
    }
}
