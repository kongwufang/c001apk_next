package com.example.c001apk.util

import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.media3.common.VideoSize
import com.example.c001apk.view.BadgedImageView
import com.google.android.material.imageview.ShapeableImageView
import com.google.android.material.shape.ShapeAppearancePathProvider
import net.mikaelzero.mojito.view.sketch.core.SketchImageView
import net.mikaelzero.mojito.view.sketch.core.zoom.ImageZoomer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A bounded playback layer follows the cover's scale type and keeps its badge above video. */
internal class LivePhotoVideoLayer(private val image: View) {
    val texture = TextureView(image.context).apply {
        isOpaque = false
        // Keep the surface alive, but do not expose an unfitted first video frame.
        setLayerPaint(Paint().apply { alpha = 0 })
    }
    val view: FrameLayout = object : FrameLayout(image.context) {
        private val shape = Path()
        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            // Overlay parents can schedule another layout after addView. Never let the
            // default FrameLayout layout stretch a previously fitted TextureView again.
            videoSize?.let { fit(it) } ?: texture.layout(0, 0, width, height)
        }
        override fun dispatchDraw(canvas: Canvas) {
            val save = canvas.save()
            canvas.clipRect(0, 0, width, height)
            (image as? ShapeableImageView)?.let { source ->
                shape.rewind()
                ShapeAppearancePathProvider.getInstance().calculatePath(source.shapeAppearanceModel,
                    1f, RectF(source.paddingLeft.toFloat(), source.paddingTop.toFloat(),
                        (width - source.paddingRight).toFloat(), (height - source.paddingBottom).toFloat()), shape)
                canvas.clipPath(shape)
            }
            super.dispatchDraw(canvas)
            canvas.restoreToCount(save)
            // Parent overlays draw above the source image, so draw the SAME badge painter last.
            if (isRevealed) (image as? BadgedImageView)?.drawBadge(canvas)
        }
    }.apply {
        clipChildren = true
        clipToPadding = true
        isClickable = false
        isFocusable = false
        addView(texture)
        layout(image.left, image.top, image.right, image.bottom)
    }

    // Observe, never replace, Sketch's gesture handling or its other matrix listeners.
    private val zoomer = (image as? SketchImageView)?.zoomer
    private val matrixListener = ImageZoomer.OnMatrixChangeListener {
        videoSize?.let { fit(it) }
    }
    private var hasFittedBounds = false
    private var hasFirstFrame = false
    private var videoSize: VideoSize? = null
    var isRevealed = false
        private set
    private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        view.layout(image.left, image.top, image.right, image.bottom)
        videoSize?.let { fit(it) }
    }

    init {
        image.addOnLayoutChangeListener(layoutListener)
        zoomer?.addOnMatrixChangeListener(matrixListener)
    }

    fun onVideoSizeChanged(size: VideoSize) {
        videoSize = size
        fit(size)
    }

    private fun fit(size: VideoSize) {
        if (size.width <= 0 || size.height <= 0 || image.width <= 0 || image.height <= 0) return
        val ratio = size.width * size.pixelWidthHeightRatio.toDouble() / size.height
        if (!ratio.isFinite() || ratio <= 0) return
        val scaleType = (image as? ImageView)?.scaleType ?: ImageView.ScaleType.FIT_CENTER
        val left = image.paddingLeft
        val top = image.paddingTop
        val width = image.width - left - image.paddingRight
        val height = image.height - top - image.paddingBottom
        if (width <= 0 || height <= 0) return
        val matrix = Matrix()
        if (fitZoomedVideo(matrix, ratio, width, height)) {
            // Keep the surface inside the viewport even when the CONTENT zooms/pans
            // outside it. TextureView.setTransform, not a sibling/view property scale,
            // must transform the decoded pixels as well as the source image.
            texture.layout(left, top, left + width, top + height)
        } else if (scaleType == ImageView.ScaleType.CENTER_CROP) {
            // Never resize the TextureView beyond the source bounds. Crop its content inside
            // the fixed viewport; otherwise a grid's videos overlap neighbouring cells.
            texture.layout(left, top, left + width, top + height)
            val cropWidth = max(width.toDouble(), height * ratio)
            val cropHeight = max(height.toDouble(), width / ratio)
            matrix.setScale((cropWidth / width).toFloat(), (cropHeight / height).toFloat(),
                width / 2f, height / 2f)
        } else if (scaleType == ImageView.ScaleType.FIT_XY) {
            texture.layout(left, top, left + width, top + height)
        } else {
            val fittedWidth = min(width.toDouble(), height * ratio).roundToInt().coerceAtLeast(1)
            val fittedHeight = min(height.toDouble(), width / ratio).roundToInt().coerceAtLeast(1)
            val x = when (scaleType) {
                ImageView.ScaleType.FIT_START -> left
                ImageView.ScaleType.FIT_END -> left + width - fittedWidth
                else -> left + (width - fittedWidth) / 2
            }
            val y = when (scaleType) {
                ImageView.ScaleType.FIT_START -> top
                ImageView.ScaleType.FIT_END -> top + height - fittedHeight
                else -> top + (height - fittedHeight) / 2
            }
            texture.layout(x, y, x + fittedWidth, y + fittedHeight)
        }
        texture.setTransform(matrix)
        hasFittedBounds = true
        revealIfReady()
    }

    private fun fitZoomedVideo(matrix: Matrix, ratio: Double, width: Int, height: Int): Boolean {
        val source = zoomer ?: return false
        if (!source.isWorking) return false
        val drawable = source.drawableSize
        if (drawable.width <= 0 || drawable.height <= 0) return false
        // getDrawMatrix maps drawable pixels to the padded image content viewport;
        // getDrawRect is its axis-aligned bounds (insufficient for rotated images).
        // TextureView starts by stretching decoded content to its own width/height,
        // so first map that rectangle to an aspect-correct rect in drawable space.
        val fittedWidth = min(drawable.width.toDouble(), drawable.height * ratio).toFloat()
        val fittedHeight = min(drawable.height.toDouble(), drawable.width / ratio).toFloat()
        matrix.setScale(fittedWidth / width, fittedHeight / height)
        matrix.postTranslate((drawable.width - fittedWidth) / 2f,
            (drawable.height - fittedHeight) / 2f)
        val drawMatrix = Matrix()
        source.getDrawMatrix(drawMatrix)
        matrix.postConcat(drawMatrix)
        return true
    }

    fun onRenderedFirstFrame() {
        hasFirstFrame = true
        revealIfReady()
    }

    fun release() {
        image.removeOnLayoutChangeListener(layoutListener)
        zoomer?.removeOnMatrixChangeListener(matrixListener)
    }

    private fun revealIfReady() {
        if (!isRevealed && hasFittedBounds && hasFirstFrame) {
            isRevealed = true
            texture.setLayerPaint(null)
            view.invalidate()
        }
    }
}
