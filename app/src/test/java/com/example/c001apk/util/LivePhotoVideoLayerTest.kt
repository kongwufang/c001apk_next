package com.example.c001apk.util

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.media3.common.VideoSize
import com.example.c001apk.R
import com.example.c001apk.view.BadgedImageView
import com.google.android.material.shape.ShapeAppearanceModel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LivePhotoVideoLayerTest {
    @Test fun firstFrameBeforeSizeDoesNotExposeStretchedVideo() {
        val layer = layer()
        assertFalse(layer.isRevealed)
        layer.onRenderedFirstFrame()
        layer.onVideoSizeChanged(VideoSize.UNKNOWN)
        assertFalse(layer.isRevealed)
        layer.onVideoSizeChanged(VideoSize(1600, 900))
        assertEquals(Rect(10, 317, 730, 722), layer.globalTextureBounds())
        assertEquals(Rect(10, 20, 730, 1020), layer.containerBounds())
        assertTrue(layer.isRevealed)
        layer.release()
    }

    @Test fun fittedPortraitWaitsForFirstFrameAndUsesPixelAspectRatio() {
        val layer = layer()
        layer.onVideoSizeChanged(VideoSize(540, 1920, 0, 1.5f))
        assertEquals(Rect(159, 20, 581, 1020), layer.globalTextureBounds())
        assertFalse(layer.isRevealed)
        layer.onRenderedFirstFrame()
        assertTrue(layer.isRevealed)
        layer.release()
    }

    @Test fun gridCenterCropStaysInsidePaddedSquareAndScalesContentNotTheView() {
        val image = ImageView(RuntimeEnvironment.getApplication()).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setPadding(1, 1, 1, 1)
            layout(10, 20, 232, 242)
        }
        val layer = LivePhotoVideoLayer(image)
        layer.onVideoSizeChanged(VideoSize(1600, 900))
        layer.onRenderedFirstFrame()
        assertEquals(Rect(10, 20, 232, 242), layer.containerBounds())
        assertEquals(Rect(11, 21, 231, 241), layer.globalTextureBounds())
        val m = FloatArray(9)
        layer.texture.getTransform(Matrix()).getValues(m)
        assertEquals(16f / 9f, m[Matrix.MSCALE_X], .0001f)
        assertEquals(1f, m[Matrix.MSCALE_Y], .0001f)
        assertEquals(-(220f * (16f / 9f - 1f)) / 2, m[Matrix.MTRANS_X], .001f)
        // A parent-triggered layout must not replace the fitting with default FrameLayout sizing.
        layer.view.forceLayout()
        layer.view.layout(10, 20, 232, 242)
        assertEquals(Rect(11, 21, 231, 241), layer.globalTextureBounds())
        layer.texture.getTransform(Matrix()).getValues(m)
        assertEquals(16f / 9f, m[Matrix.MSCALE_X], .0001f)
        image.layout(15, 25, 315, 325)
        assertEquals(Rect(15, 25, 315, 325), layer.containerBounds())
        assertEquals(Rect(16, 26, 314, 324), layer.globalTextureBounds())
        layer.onVideoSizeChanged(VideoSize(900, 1600))
        layer.texture.getTransform(Matrix()).getValues(m)
        assertEquals(1f, m[Matrix.MSCALE_X], .0001f)
        assertEquals(16f / 9f, m[Matrix.MSCALE_Y], .0001f)
        layer.release()
    }

    @Test fun fitCoverAndFullscreenRemainLetterboxedRatherThanCropped() {
        val image = ImageView(RuntimeEnvironment.getApplication()).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layout(10, 20, 730, 1020)
        }
        val layer = LivePhotoVideoLayer(image)
        layer.onVideoSizeChanged(VideoSize(1600, 900))
        assertEquals(Rect(10, 317, 730, 722), layer.globalTextureBounds())
        assertTrue(layer.texture.getTransform(Matrix()).isIdentity)
        layer.view.measure(View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY))
        layer.view.forceLayout()
        layer.view.layout(10, 20, 730, 1020)
        assertEquals(Rect(10, 317, 730, 722), layer.globalTextureBounds())
        layer.release()
    }

    @Test fun roundedViewportClipsAllVideoPixelsAndUsesExistingBadgeAboveIt() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_C001apk)
        val image = BadgedImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            shapeAppearanceModel = ShapeAppearanceModel.builder().setAllCornerSizes(20f).build()
            setPadding(1, 1, 1, 1)
            layout(0, 0, 220, 220)
            setBadge("实况")
        }
        val layer = LivePhotoVideoLayer(image)
        layer.onVideoSizeChanged(VideoSize(1600, 900))
        layer.onRenderedFirstFrame()
        // Synthetic decoded content checks the exact clipping/drawing path, not ExoPlayer.
        val content = View(context).apply { setBackgroundColor(Color.RED) }
        layer.view.addView(content, FrameLayout.LayoutParams(220, 220))
        layer.view.measure(View.MeasureSpec.makeMeasureSpec(220, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(220, View.MeasureSpec.EXACTLY))
        layer.view.layout(0, 0, 220, 220)
        content.layout(0, 0, 220, 220)
        val output = Bitmap.createBitmap(220, 220, Bitmap.Config.ARGB_8888)
        layer.view.draw(Canvas(output))
        assertEquals(Color.TRANSPARENT, output.getPixel(0, 0))
        assertEquals(Color.TRANSPARENT, output.getPixel(1, 1))
        assertEquals(Color.RED, output.getPixel(110, 110))
        // Compare the right-bottom badge area with the shared painter over the same red fill.
        val expected = Bitmap.createBitmap(220, 220, Bitmap.Config.ARGB_8888)
        val expectedCanvas = Canvas(expected)
        expectedCanvas.drawColor(Color.RED)
        image.drawBadge(expectedCanvas)
        for (y in 180 until 210) for (x in 150 until 210) {
            assertEquals("Badge obscured at $x,$y", expected.getPixel(x, y), output.getPixel(x, y))
        }
        output.recycle(); expected.recycle(); layer.release()
    }

    private fun layer() = LivePhotoVideoLayer(
        View(RuntimeEnvironment.getApplication()).apply { layout(10, 20, 730, 1020) }
    )
    private fun LivePhotoVideoLayer.globalTextureBounds() = with(texture) {
        Rect(view.left + left, view.top + top, view.left + right, view.top + bottom)
    }
    private fun LivePhotoVideoLayer.containerBounds() = with(view) { Rect(left, top, right, bottom) }
}
