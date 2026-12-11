package com.example.c001apk.view

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.view.View
import androidx.viewpager2.widget.ViewPager2
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPoolAdapter
import com.bumptech.glide.load.resource.bitmap.BitmapResource
import com.example.c001apk.MyApplication
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FeedLargeCoverViewTest {
    @Before fun setup() { MyApplication.context = RuntimeEnvironment.getApplication() }

    @Test fun layoutUsesSmallestAspectAcrossPagesAndBoundsExtremeRatios() {
        val view = view()
        view.bind("feed", listOf("file:///wide@2000x100.jpg", "file:///tall@100x2000.jpg"))
        measure(view, 900)
        assertEquals(1200, view.measuredHeight) // minimum ratio .75, not unbounded long-image height
        view.setCurrentItem(1)
        measure(view, 900)
        assertEquals(1200, view.measuredHeight)
        view.bind("wide", listOf("file:///wide@9999x1.jpg"))
        measure(view, 700)
        assertEquals(300, view.measuredHeight)
        view.bind("unknown", listOf("file:///unknown.jpg"))
        measure(view, 700)
        assertEquals(700, view.measuredHeight)
        view.clear()
        measure(view, 700)
        assertEquals(0, view.measuredHeight)
        assertEquals(View.GONE, view.visibility)
    }

    @Test fun fullRebindRetainsPageButNewFeedAndRecycleResetIt() {
        val view = view()
        val urls = listOf("file:///one.jpg", "file:///two.jpg", "file:///three.jpg")
        view.bind("same", urls)
        view.setCurrentItem(2)
        assertEquals(2, view.currentItem)
        view.bind("same", urls.toList())
        assertEquals(2, view.currentItem)
        view.bind("same", urls.take(2))
        assertEquals(1, view.currentItem)
        view.bind("other", urls)
        assertEquals(0, view.currentItem)
        view.setCurrentItem(2)
        view.clear()
        view.bind("other", urls)
        assertEquals(0, view.currentItem)
        assertFalse((view.getChildAt(0) as ViewPager2).isSaveEnabled)
    }

    @Test fun longStillCropsBottomAt22Over9WithoutStretchingOrCroppingNormalImages() {
        assertEquals(220, LongImageTopCropTransformation.croppedHeight(90, 1000))
        assertEquals(100, LongImageTopCropTransformation.croppedHeight(90, 100))
        assertEquals(Int.MAX_VALUE, LongImageTopCropTransformation.croppedHeight(Int.MAX_VALUE, Int.MAX_VALUE))
        val bitmap = Bitmap.createBitmap(9, 40, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.RED)
        for (x in 0 until 9) for (y in 22 until 40) bitmap.setPixel(x, y, Color.BLUE)
        val resource = BitmapResource.obtain(bitmap, BitmapPoolAdapter())!!
        val cropped = LongImageTopCropTransformation().transform(
            RuntimeEnvironment.getApplication(), resource, 9, 22).get()
        assertEquals(9, cropped.width)
        assertEquals(22, cropped.height)
        assertEquals(Color.RED, cropped.getPixel(4, 21))
    }

    private fun view() = FeedLargeCoverView(RuntimeEnvironment.getApplication())
    private fun measure(view: View, width: Int) = view.measure(
        View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
}
