package com.example.c001apk.view

import android.content.Context
import android.graphics.Rect
import android.view.ViewGroup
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
        // Convert through the common parent, not window coordinates: this also works
        // during the first layout before attachment and never includes target translation.
        val common = parent as? ViewGroup ?: return
        val end = Rect(0, 0, a.width, a.height)
        common.offsetDescendantRectToMyCoords(a, end)
        val origin = Rect(0, 0, width, height)
        common.offsetDescendantRectToMyCoords(this, origin)
        val x = end.left - origin.left
        val y = end.top - origin.top
        t.layout(x, y, x + a.width, y + a.height)
        placement?.invoke()
    }
}
