package com.example.c001apk.view

import android.content.Context
import android.widget.FrameLayout
import android.widget.ImageView
import com.example.c001apk.R

/** Reuses the feed grid's image and badge painter; no separate detail badge style. */
internal class FeedPhotoPageView(context: Context) : FrameLayout(context) {
    val image = BadgedImageView(context).apply {
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        scaleType = ImageView.ScaleType.FIT_CENTER
        setBackgroundColor(context.getColor(R.color.cover))
    }

    init { addView(image) }

    fun bindSource(url: String?) {
        val label = FeedPhotoBadge.label(url)
        if (label == null) image.clearBadge() else image.setBadge(label)
    }

    fun clearBadge() = image.clearBadge()
}
