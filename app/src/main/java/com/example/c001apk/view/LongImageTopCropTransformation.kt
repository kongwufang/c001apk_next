package com.example.c001apk.view

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool
import com.bumptech.glide.load.resource.bitmap.BitmapTransformation
import java.security.MessageDigest

/** Trim only the bottom of very tall still images, before fitting the result in the page. */
class LongImageTopCropTransformation : BitmapTransformation() {
    override fun transform(pool: BitmapPool, toTransform: Bitmap, outWidth: Int, outHeight: Int): Bitmap {
        val height = croppedHeight(toTransform.width, toTransform.height)
        if (height == toTransform.height) return toTransform
        val result = pool.get(toTransform.width, height, toTransform.config ?: Bitmap.Config.ARGB_8888)
        result.setHasAlpha(toTransform.hasAlpha())
        val bounds = Rect(0, 0, toTransform.width, height)
        Canvas(result).drawBitmap(toTransform, bounds, bounds, Paint(Paint.FILTER_BITMAP_FLAG))
        return result
    }

    override fun updateDiskCacheKey(messageDigest: MessageDigest) {
        messageDigest.update(ID.toByteArray(CHARSET))
    }

    override fun equals(other: Any?) = other is LongImageTopCropTransformation
    override fun hashCode() = ID.hashCode()

    companion object {
        private const val ID = "com.example.c001apk.LongImageTopCropTransformation.9_22.v1"
        internal fun croppedHeight(width: Int, height: Int): Int =
            minOf(height, (width.toLong() * 22 / 9).coerceIn(1, Int.MAX_VALUE.toLong()).toInt())
    }
}
