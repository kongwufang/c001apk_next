package com.example.c001apk.ui.publish

import android.content.Context
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.TextView
import com.example.c001apk.R
import com.example.c001apk.util.dp
import com.google.android.material.radiobutton.MaterialRadioButton

/** User choice is separate from subtab-forced effective mode. No global preference. */
class FeedPhotoModeSelector(context: Context, initial: Int, private val onChanged: (Int) -> Unit) : LinearLayout(context) {
    private val label = TextView(context).apply { text = "图片展示方式" }
    private val group = RadioGroup(context).apply { orientation = HORIZONTAL }
    private val grid = MaterialRadioButton(context).apply { id = R.id.photoModeGrid; text = "九宫格" }
    private val large = MaterialRadioButton(context).apply { id = R.id.photoModeLarge; text = "大封面" }
    private var rendering = false
    var choice = FeedPhotoMode.normalize(initial)
        private set
    init {
        orientation = VERTICAL
        setPadding(0, 4.dp, 0, 4.dp)
        addView(label)
        group.addView(grid); group.addView(large); addView(group)
        group.setOnCheckedChangeListener { _, id ->
            if (!rendering) {
                choice = if (id == large.id) FeedPhotoMode.LARGE else FeedPhotoMode.GRID
                onChanged(choice)
            }
        }
        render(PublishDestination())
    }
    fun render(destination: PublishDestination) {
        rendering = true
        val forced = FeedPhotoMode.forcedLarge(destination)
        val supported = destination.target?.type != "apk"
        label.text = when {
            !supported -> "应用评论使用九宫格"
            forced -> "${destination.subTab?.title.orEmpty()}分区使用大封面"
            else -> "图片展示方式"
        }
        grid.isEnabled = supported && !forced
        large.isEnabled = supported && !forced
        group.check(if (FeedPhotoMode.effective(choice, destination) == FeedPhotoMode.LARGE) large.id else grid.id)
        rendering = false
    }
}
