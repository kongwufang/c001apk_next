package com.example.c001apk.ui.feed.reply.emoji

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.viewpager2.widget.ViewPager2
import com.example.c001apk.util.emoji.EmojiPackUpdater
import com.google.android.material.button.MaterialButton
import com.example.c001apk.BuildConfig
import com.example.c001apk.R
import com.example.c001apk.util.dp
import com.example.c001apk.util.emoji.EmojiPackStore
import com.google.android.material.color.MaterialColors

/**
 * Binds the emoji panel to the installed pack.
 *
 * The tab strip is rebuilt whenever the pack changes, so a first download or a background update
 * appears without recreating the screen. Tabs are: 最近 plus one tab per pack group.
 */
internal class EmojiPanelBinder(
    private val activity: Activity,
    private val pager: ViewPager2,
    private val indicator: LinearLayout,
    private val onClickEmoji: (String) -> Unit,
    private val onCountStart: () -> Unit,
    private val onCountStop: () -> Unit,
    private val onClearRecent: (() -> Unit)? = null,
) {
    private val tabs = ArrayList<List<List<String>>>()
    private val adapter = EmojiPagerAdapter(tabs, onClickEmoji, onCountStart, onCountStop)
    private var recent: List<String> = emptyList()
    private val emptyState = (pager.parent as View).findViewById<View>(R.id.emojiEmptyState)
    private val emptyMessage = emptyState.findViewById<TextView>(R.id.emojiEmptyMessage)
    private val downloadButton = emptyState.findViewById<MaterialButton>(R.id.emojiDownloadNow)

    fun bind() {
        downloadButton.setOnClickListener { EmojiPackUpdater.downloadNow() }
        pager.adapter = adapter
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                super.onPageSelected(position)
                select(position)
            }
        })
        render()
    }

    fun updateRecent(codes: List<String>) {
        recent = codes
        tabs.getOrNull(0)?.let {
            tabs[0] = EmojiPanels.pages(codes.filter(EmojiPackStore::contains))
            adapter.notifyItemChanged(0)
        }
    }

    fun refresh() = render()

    /** Only a missing pack shows recovery UI; an empty recent tab is not a missing library. */
    fun updateDownloadState(state: EmojiPackUpdater.State) {
        val missing = EmojiPackStore.version() == 0
        emptyState.isVisible = missing
        pager.visibility = if (missing) View.INVISIBLE else View.VISIBLE
        indicator.isVisible = !missing
        if (!missing) return
        emptyMessage.text = when (state) {
            is EmojiPackUpdater.State.Checking -> activity.getString(R.string.emoji_pack_checking)
            is EmojiPackUpdater.State.Downloading -> activity.getString(R.string.emoji_pack_downloading, state.percent)
            is EmojiPackUpdater.State.Failed -> activity.getString(R.string.emoji_pack_failed)
            else -> activity.getString(R.string.emoji_pack_missing_waiting)
        }
        val downloading = state is EmojiPackUpdater.State.Downloading
        downloadButton.isEnabled = !downloading
        downloadButton.setText(if (downloading) R.string.emoji_pack_downloading_action else R.string.emoji_pack_download_now)
    }

    private fun render() {
        val titles = EmojiPanels.titles()
        tabs.clear()
        tabs.addAll(EmojiPanels.tabs(recent))
        buildIndicator(titles)
        adapter.notifyDataSetChanged()
        val page = pager.currentItem.coerceIn(0, titles.lastIndex)
        pager.setCurrentItem(page, false)
        select(page)
        updateDownloadState(EmojiPackUpdater.state.value)
    }

    private fun buildIndicator(titles: List<String>) {
        indicator.removeAllViews()
        titles.forEachIndexed { index, title ->
            indicator.addView(TextView(activity).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT)
                    .apply { weight = 1f }
                gravity = Gravity.CENTER
                text = title
                background = activity.getDrawable(R.drawable.selector_bg_trans)
                setOnClickListener { pager.setCurrentItem(index, false) }
                if (index == 0 && BuildConfig.DEBUG && onClearRecent != null) {
                    setOnLongClickListener {
                        onClearRecent.invoke()
                        true
                    }
                }
            })
            if (index != titles.lastIndex) {
                indicator.addView(View(activity).apply {
                    layoutParams = LinearLayout.LayoutParams(1.dp, LinearLayout.LayoutParams.MATCH_PARENT)
                    setBackgroundColor(
                        MaterialColors.getColor(
                            activity,
                            com.google.android.material.R.attr.colorSurfaceVariant,
                            0
                        )
                    )
                })
            }
        }
    }

    private fun select(position: Int) {
        for (index in 0 until indicator.childCount) {
            val child = indicator.getChildAt(index)
            if (child is TextView) {
                val selected = index / 2 == position
                child.background = activity.getDrawable(
                    if (selected) R.drawable.selector_emoji_indicator_selected
                    else R.drawable.selector_emoji_indicator
                )
                child.setTextColor(
                    MaterialColors.getColor(
                        activity,
                        if (selected) com.google.android.material.R.attr.colorOnPrimary
                        else androidx.appcompat.R.attr.colorControlNormal,
                        0
                    )
                )
            }
        }
    }
}
