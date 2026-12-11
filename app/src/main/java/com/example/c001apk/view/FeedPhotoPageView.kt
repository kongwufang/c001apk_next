package com.example.c001apk.view

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import com.example.c001apk.R
import com.example.c001apk.util.dp
import com.google.android.material.color.MaterialColors

/** One image and its non-interactive nature label. Kept per page to avoid cross-page badges. */
internal class FeedPhotoPageView(context: Context) : FrameLayout(context) {
    val image = ImageView(context).apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        scaleType = ImageView.ScaleType.FIT_CENTER
        setBackgroundColor(context.getColor(R.color.cover))
    }
    val badge = TextView(context).apply {
        id = R.id.photoNatureBadge
        textSize = 11f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        includeFontPadding = false
        setPadding(4.dp, 1.dp, 4.dp, 1.dp)
        isClickable = false
        isFocusable = false
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(MaterialColors.getColor(this@FeedPhotoPageView,
                com.google.android.material.R.attr.colorPrimary, Color.DKGRAY))
            alpha = 178
            val corner = 2.dp.toFloat()
            cornerRadii = floatArrayOf(corner, corner, 0f, 0f, corner, corner, 0f, 0f)
        }
        visibility = GONE
    }

    init {
        addView(image)
        addView(badge, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END))
    }

    fun bindSource(url: String?) {
        val label = FeedPhotoBadge.label(url)
        badge.text = label.orEmpty()
        badge.contentDescription = label?.let { "图片性质：$it" }
        badge.isVisible = label != null
    }

    fun clearBadge() = bindSource(null)
}
