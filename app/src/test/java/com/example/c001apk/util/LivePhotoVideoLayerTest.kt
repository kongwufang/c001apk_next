package com.example.c001apk.util

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.media3.common.VideoSize
import com.example.c001apk.R
import com.example.c001apk.view.BadgedImageView
import com.google.android.material.shape.ShapeAppearanceModel
import net.mikaelzero.mojito.view.sketch.core.SketchImageView
import net.mikaelzero.mojito.view.sketch.core.zoom.ImageZoomer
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

    @Test fun fullscreenVideoTracksLiveZoomPanResetAndParentRelayout() {
        val image = zoomableImage()
        val zoomer = requireNotNull(image.zoomer)
        val layer = LivePhotoVideoLayer(image)
        layer.onVideoSizeChanged(VideoSize(1600, 900))
        layer.onRenderedFirstFrame()
        assertVideoMatchesDrawable(layer, image)
        val initial = layer.texture.getTransform(Matrix())
        // Real zoom API drives the same matrix callback used by double-tap animation,
        // pinch, and drag; no direct invocation of the layer's fitting method.
        val target = minOf(zoomer.maxZoomScale, zoomer.minZoomScale * 2f)
        assertTrue(target > zoomer.minZoomScale)
        assertTrue(zoomer.zoom(target, 140f, 210f, false))
        assertFalse(initial == layer.texture.getTransform(Matrix()))
        assertVideoMatchesDrawable(layer, image)
        assertTrue(zoomer.location(1100f, 450f, false))
        assertVideoMatchesDrawable(layer, image)
        layer.view.forceLayout()
        layer.view.layout(image.left, image.top, image.right, image.bottom)
        assertVideoMatchesDrawable(layer, image)
        assertTrue(zoomer.zoom(zoomer.minZoomScale, 360f, 500f, false))
        assertVideoMatchesDrawable(layer, image)
        assertTrue(layer.isRevealed)
        layer.release()
    }

    @Test fun fullscreenVideoStartsAtExistingPhotoZoomAndStillWaitsForDecodedFrame() {
        val image = zoomableImage()
        val zoomer = requireNotNull(image.zoomer)
        assertTrue(zoomer.zoom(minOf(zoomer.maxZoomScale, zoomer.minZoomScale * 2f),
            180f, 250f, false))
        val photoMatrix = Matrix().also { zoomer.getDrawMatrix(it) }
        val layer = LivePhotoVideoLayer(image)
        layer.onVideoSizeChanged(VideoSize(1600, 900))
        assertFalse(layer.isRevealed)
        assertVideoMatchesDrawable(layer, image)
        layer.onRenderedFirstFrame()
        assertTrue(layer.isRevealed)
        assertEquals(photoMatrix, Matrix().also { zoomer.getDrawMatrix(it) })
        layer.release()
    }

    @Test fun fullscreenVideoUsesDrawableCoordinatesAndRetainsRotationAndPixelAspect() {
        val image = zoomableImage()
        val zoomer = requireNotNull(image.zoomer)
        val layer = LivePhotoVideoLayer(image)
        // 540 * 1.5 / 1920 = .421875. Video is aspect-fitted INSIDE the
        // 1600x900 cover, then the exact photo matrix is applied to those pixels.
        layer.onVideoSizeChanged(VideoSize(540, 1920, 0, 1.5f))
        val fitted = RectF((1600f - 900f * .421875f) / 2f, 0f,
            (1600f + 900f * .421875f) / 2f, 900f)
        fun assertMappedVideo() {
            val expected = floatArrayOf(fitted.left, fitted.top, fitted.right, fitted.top,
                fitted.right, fitted.bottom, fitted.left, fitted.bottom)
            val draw = Matrix()
            zoomer.getDrawMatrix(draw)
            draw.mapPoints(expected)
            val actual = floatArrayOf(0f, 0f, layer.texture.width.toFloat(), 0f,
                layer.texture.width.toFloat(), layer.texture.height.toFloat(),
                0f, layer.texture.height.toFloat())
            layer.texture.getTransform(Matrix()).mapPoints(actual)
            assertArrayEquals(expected, actual, .01f)
        }
        assertMappedVideo()
        assertTrue(zoomer.rotateTo(90))
        assertMappedVideo()
        layer.release()
    }

    @Test fun releaseRemovesOnlyLayersListenersAndDoesNotChangeOrdinaryPhotoZoom() {
        val image = zoomableImage()
        val zoomer = requireNotNull(image.zoomer)
        var notifications = 0
        val existing = ImageZoomer.OnMatrixChangeListener { notifications++ }
        zoomer.addOnMatrixChangeListener(existing)
        val layer = LivePhotoVideoLayer(image)
        layer.onVideoSizeChanged(VideoSize(1600, 900))
        layer.release()
        layer.release() // Cleanup is safe more than once.
        val frozen = layer.texture.getTransform(Matrix())
        val bounds = layer.containerBounds()
        assertTrue(zoomer.zoom(minOf(zoomer.maxZoomScale, zoomer.minZoomScale * 2f),
            140f, 210f, false))
        assertTrue(notifications > 0)
        assertEquals(frozen, layer.texture.getTransform(Matrix()))
        image.layout(30, 40, 830, 1140)
        assertEquals(bounds, layer.containerBounds())
        assertTrue(image.isZoomEnabled)
        assertSame(zoomer, image.zoomer)
        zoomer.removeOnMatrixChangeListener(existing)
    }

    private fun zoomableImage() = SketchImageView(RuntimeEnvironment.getApplication()).apply {
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(8, 12, 16, 20)
        layout(10, 20, 754, 1052) // 720x1000 content viewport
        setImageDrawable(object : ColorDrawable(Color.BLUE) {
            override fun getIntrinsicWidth() = 1600
            override fun getIntrinsicHeight() = 900
        })
        isZoomEnabled = true
        assertTrue(requireNotNull(zoomer).isWorking)
    }

    private fun assertVideoMatchesDrawable(layer: LivePhotoVideoLayer, image: SketchImageView) {
        val actual = RectF(0f, 0f, layer.texture.width.toFloat(), layer.texture.height.toFloat())
        layer.texture.getTransform(Matrix()).mapRect(actual)
        val expected = RectF()
        requireNotNull(image.zoomer).getDrawRect(expected)
        assertEquals(expected.left, actual.left, .01f)
        assertEquals(expected.top, actual.top, .01f)
        assertEquals(expected.right, actual.right, .01f)
        assertEquals(expected.bottom, actual.bottom, .01f)
        assertEquals(Rect(image.paddingLeft, image.paddingTop,
            image.width - image.paddingRight, image.height - image.paddingBottom),
            Rect(layer.texture.left, layer.texture.top, layer.texture.right, layer.texture.bottom))
    }

    private fun layer() = LivePhotoVideoLayer(
        View(RuntimeEnvironment.getApplication()).apply { layout(10, 20, 730, 1020) }
    )
    private fun LivePhotoVideoLayer.globalTextureBounds() = with(texture) {
        Rect(view.left + left, view.top + top, view.left + right, view.top + bottom)
    }
    private fun LivePhotoVideoLayer.containerBounds() = with(view) { Rect(left, top, right, bottom) }
}
