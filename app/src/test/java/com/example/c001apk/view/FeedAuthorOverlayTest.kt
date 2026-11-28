package com.example.c001apk.view

import android.app.Application
import android.view.View
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class FeedAuthorOverlayTest {
    @Test fun authorKeepsToolbarSlotButCanTravelBelowItsClippingAncestors() {
        val context = RuntimeEnvironment.getApplication()
        val root = FrameLayout(context)
        val toolbar = FrameLayout(context)
        val anchor = View(context)
        toolbar.addView(anchor, FrameLayout.LayoutParams(180, 40).apply {
            leftMargin = 72; topMargin = 8
        })
        root.addView(toolbar, FrameLayout.LayoutParams(360, 56).apply { topMargin = 24 })
        val overlay = FeedAuthorOverlay(context).apply { clipChildren = false; clipToPadding = false }
        val author = View(context)
        overlay.addView(author, FrameLayout.LayoutParams(180, 40))
        root.addView(overlay, FrameLayout.LayoutParams(360, 640))
        overlay.follow(anchor, author) {}
        root.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 360, 640)
        assertEquals(72, author.left)
        assertEquals(32, author.top)
        assertEquals(180, author.width)
        assertEquals(40, author.height)
        assertFalse(author.parent === toolbar)
        for (progress in listOf(0f, .25f, .5f, .75f, 1f)) {
            author.translationX = (1f - progress) * -56f
            author.translationY = (1f - progress) * 72f
            assertEquals(16f + 56f * progress, author.x, .01f)
            assertEquals(104f - 72f * progress, author.y, .01f)
        }
    }
}
