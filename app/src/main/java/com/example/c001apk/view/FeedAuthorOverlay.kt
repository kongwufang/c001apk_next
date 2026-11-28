package com.example.c001apk.view

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout

/** A real view above both the list and AppBar: no Toolbar/inset clip in the flight path. */
class FeedAuthorOverlay @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {
    private var anchor: View? = null
    private var target: View? = null
    private var placement: (() -> Unit)? = null

    fun follow(anchor: View, target: View, placement: () -> Unit) {
        this.anchor = anchor
        this.target = target
        this.placement = placement
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val a = anchor ?: return
        val t = target ?: return
        if (a.width > 0 && a.height > 0) {
            t.measure(MeasureSpec.makeMeasureSpec(a.width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(a.height, MeasureSpec.EXACTLY))
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val a = anchor ?: return
        val t = target ?: return
        if (a.width <= 0 || a.height <= 0) return
        // The anchor may only have received its first layout earlier in this pass.
        if (t.measuredWidth != a.width || t.measuredHeight != a.height) {
            t.measure(MeasureSpec.makeMeasureSpec(a.width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(a.height, MeasureSpec.EXACTLY))
        }
        val origin = IntArray(2)
        val end = IntArray(2)
        getLocationInWindow(origin)
        a.getLocationInWindow(end)
        val x = end[0] - origin[0]
        val y = end[1] - origin[1]
        t.layout(x, y, x + a.width, y + a.height)
        placement?.invoke()
    }
}
