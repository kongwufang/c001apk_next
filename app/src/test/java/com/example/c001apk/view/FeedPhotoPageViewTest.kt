package com.example.c001apk.view

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.ImageView
import com.example.c001apk.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FeedPhotoPageViewTest {
    @Test fun allPhotoTypesReuseTheFeedBadgePainterAndClearForOrdinaryPhotos() {
        val ctx = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_C001apk)
        val page = FeedPhotoPageView(ctx)
        val reference = BadgedImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(ctx.getColor(R.color.cover))
        }
        measureAndLayout(page)
        measureAndLayout(reference)
        assertEquals(1, page.childCount) // No duplicate TextView or separate badge style.
        assertSame(page.image, page.getChildAt(0))
        val cases = listOf(
            "a@100x1000.gif" to "GIF/长图",
            "b@400x400.GIF.s.jpg" to "GIF",
            "c@100x1000.jpg" to "长图",
            "d@1000x100.jpg" to "宽图",
            "e-uhdr@1440x3168.jpg" to "HDR",
        )
        for ((source, expected) in cases) {
            page.bindSource("https://image.coolapk.com/$source")
            reference.setBadge(expected)
            assertEquals(expected, page.image.badgeText)
            // Exact same image class/painter preserves the existing feed badge's colors,
            // typeface, padding, corners and bottom-right inset rather than approximating it.
            val actual = render(page)
            val original = render(reference)
            assertTrue("Painter differs for $expected", actual.sameAs(original))
            actual.recycle(); original.recycle()
            page.bindSource("https://image.coolapk.com/ordinary@640x480.jpg")
            assertNull(page.image.badgeText)
            reference.clearBadge()
            val plain = render(page)
            val plainReference = render(reference)
            assertTrue(plain.sameAs(plainReference))
            plain.recycle(); plainReference.recycle()
        }
        page.bindSource("https://image.coolapk.com/e-uhdr@1440x3168.jpg")
        page.clearBadge()
        assertNull(page.image.badgeText)
    }

    private fun measureAndLayout(view: View) {
        view.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 360, 480)
    }

    private fun render(view: View) = Bitmap.createBitmap(360, 480, Bitmap.Config.ARGB_8888).also {
        view.draw(Canvas(it))
    }
}
