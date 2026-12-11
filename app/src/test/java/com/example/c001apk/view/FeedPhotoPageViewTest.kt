package com.example.c001apk.view

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import com.example.c001apk.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], application = Application::class)
class FeedPhotoPageViewTest {
    @Test fun badgeAnchorsBottomEndAndClearsWhenRecycledFromHdrToOrdinary() {
        val ctx = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_C001apk)
        val page = FeedPhotoPageView(ctx)
        page.bindSource("https://image.coolapk.com/feed/a-uhdr@1440x3168.jpg")
        page.measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY))
        page.layout(0, 0, 720, 960)
        assertEquals("HDR", page.badge.text.toString())
        assertEquals(View.VISIBLE, page.badge.visibility)
        assertEquals(Gravity.BOTTOM or Gravity.END, (page.badge.layoutParams as FrameLayout.LayoutParams).gravity)
        assertEquals(720, page.badge.right)
        assertEquals(960, page.badge.bottom)
        assertFalse(page.badge.isClickable)
        page.bindSource("https://image.coolapk.com/feed/b@1440x3168.jpg")
        assertEquals(View.GONE, page.badge.visibility)
        assertEquals("", page.badge.text.toString())
        assertNull(page.badge.contentDescription)
        // Reuse the same real page across every type, with an ordinary photo between
        // each pair: a label must neither disappear incorrectly nor bleed into the next page.
        val cases = listOf(
            "a@100x1000.gif" to "GIF/长图",
            "b@400x400.GIF.s.jpg" to "GIF",
            "c@100x1000.jpg" to "长图",
            "d@1000x100.jpg" to "宽图",
            "e-uhdr@1440x3168.jpg" to "HDR",
        )
        for ((source, expected) in cases) {
            page.bindSource("https://image.coolapk.com/$source")
            assertEquals(expected, page.badge.text.toString())
            assertEquals(View.VISIBLE, page.badge.visibility)
            assertEquals("图片性质：$expected", page.badge.contentDescription)
            page.bindSource("https://image.coolapk.com/ordinary@640x480.jpg")
            assertEquals(View.GONE, page.badge.visibility)
            assertEquals("", page.badge.text.toString())
            assertNull(page.badge.contentDescription)
        }
        page.clearBadge()
        assertEquals(View.GONE, page.badge.visibility)
    }
}
