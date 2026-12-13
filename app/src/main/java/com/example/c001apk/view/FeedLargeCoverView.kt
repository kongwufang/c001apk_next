package com.example.c001apk.view

import android.content.Context
import android.graphics.Color
import android.util.AttributeSet
import android.graphics.Rect
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import kotlin.math.abs
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.bumptech.glide.Glide
import com.example.c001apk.R
import com.example.c001apk.ui.publish.FeedPhotoMode
import com.example.c001apk.util.ImageUtil
import com.example.c001apk.util.LivePhoto
import com.example.c001apk.util.LivePhotoInline
import com.example.c001apk.util.PrefManager
import com.example.c001apk.util.dp
import com.example.c001apk.util.thumbImageUrl

/** Detail-only photo pages. All pages share one stable, bounded aspect ratio. */
class FeedLargeCoverView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {
    private val pager = ViewPager2(context)
    private val indicator = TextView(context).apply {
        setTextColor(Color.WHITE)
        textSize = 12f
        setPadding(6.dp, 2.dp, 6.dp, 2.dp)
        setBackgroundResource(R.drawable.bg_video_duration)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val pages = Pages()
    private var feedId: String? = null
    private var urls: List<String> = emptyList()
    private var ratio = 1f
    private var viewerOpen = false
    private var scrolling = false
    private var liveImage: ImageView? = null
    private val visibleBounds = Rect()
    private val scrollListener = ViewTreeObserver.OnScrollChangedListener { updateLivePhoto() }
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f

    val currentItem: Int get() = pager.currentItem

    init {
        pager.adapter = pages
        // A recycled outer holder must never inherit ViewPager2's saved position for another feed.
        pager.isSaveEnabled = false
        addView(pager, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(indicator, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END).apply { setMargins(8.dp, 8.dp, 8.dp, 8.dp) })
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                updateIndicator()
                updateLivePhoto()
            }
            override fun onPageScrollStateChanged(state: Int) {
                scrolling = state != ViewPager2.SCROLL_STATE_IDLE
                updateLivePhoto()
            }
        })
        visibility = GONE
    }

    fun bind(feedId: String?, images: List<String>) {
        val next = images.filter { it.isNotBlank() }.toList()
        // Full content/like/favourite rebinds should not jump back to the first photo.
        val sameFeed = feedId != null && this.feedId == feedId
        val selected = if (sameFeed) currentItem.coerceAtMost((next.size - 1).coerceAtLeast(0)) else 0
        val changed = !sameFeed || urls != next
        if (changed) {
            stopLivePhotos()
            // Invalidate old attached pages before setCurrentItem dispatches selection callbacks.
            pages.holders.toList().forEach { it.clear() }
            viewerOpen = false
            this.feedId = feedId
            urls = next
            ratio = FeedPhotoMode.aspectRatio(next)
            pages.notifyDataSetChanged()
            pager.setCurrentItem(selected, false)
        }
        isVisible = next.isNotEmpty()
        updateIndicator()
        requestLayout()
        post { updateLivePhoto() }
    }

    /** Clears data and pending media work when the detail holder changes renderer or is recycled. */
    fun clear() {
        stopLivePhotos()
        feedId = null
        viewerOpen = false
        scrolling = false
        urls = emptyList()
        ratio = 1f
        pages.holders.toList().forEach { it.clear() }
        pages.notifyDataSetChanged()
        pager.setCurrentItem(0, false)
        updateIndicator()
        visibility = GONE
    }

    fun setCurrentItem(position: Int) {
        if (position in urls.indices) pager.setCurrentItem(position, false)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = if (urls.isEmpty()) 0 else
            ((width - paddingLeft - paddingRight) / ratio).toInt() + paddingTop + paddingBottom
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnScrollChangedListener(scrollListener)
        post { updateLivePhoto() }
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnScrollChangedListener(scrollListener)
        stopLivePhotos()
        super.onDetachedFromWindow()
    }

    // The feed itself may live inside a horizontal ViewPager2. Reserve only gestures our
    // pager can consume; release vertical drags and outward edge swipes to the ancestors.
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                parent?.requestDisallowInterceptTouchEvent(urls.size > 1)
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                val dy = event.y - downY
                if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                    val direction = if (dx > 0) -1 else 1
                    parent?.requestDisallowInterceptTouchEvent(
                        abs(dx) > abs(dy) && pager.canScrollHorizontally(direction))
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                parent?.requestDisallowInterceptTouchEvent(false)
        }
        return super.dispatchTouchEvent(event)
    }

    private fun updateIndicator() {
        indicator.isVisible = urls.size > 1
        indicator.text = if (urls.isEmpty()) "" else "${currentItem + 1}/${urls.size}"
    }

    private fun imageAt(position: Int): ImageView? = pages.holders.firstOrNull {
        it.boundPosition == position && it.image.isAttachedToWindow
    }?.image

    private fun stopLivePhotos() {
        liveImage = null
        pages.holders.forEach { LivePhotoInline.unbind(it.image) }
    }

    private fun updateLivePhoto() {
        val image = if (isAttachedToWindow && isShown && getGlobalVisibleRect(visibleBounds) &&
            !viewerOpen && !scrolling && PrefManager.showLivePhoto)
            imageAt(currentItem) else null
        val url = urls.getOrNull(currentItem)
        if (liveImage === image) return
        stopLivePhotos()
        if (image != null && LivePhoto.isLive(url) && url != null) {
            liveImage = image
            LivePhotoInline.bind(image, url, handleLongPress = false)
        }
    }

    private fun openViewer(image: ImageView, position: Int) {
        val snapshot = urls
        val id = feedId
        fun stillBound() = urls === snapshot && feedId == id
        ImageUtil.startBigImgView(image, snapshot.map { it.thumbImageUrl }, position,
            imageAt = { if (stillBound()) imageAt(it) else null },
            visibleImages = { if (stillBound()) pages.holders.map { it.image } else emptyList() },
            onViewerOpened = {
                if (stillBound()) { viewerOpen = true; stopLivePhotos() }
            },
            onPageSelected = { if (stillBound()) setCurrentItem(it) },
            onViewerClosed = {
                if (stillBound()) { viewerOpen = false; updateLivePhoto() }
            },
        )
    }

    private inner class Page(val page: FeedPhotoPageView) : RecyclerView.ViewHolder(page) {
        val image: ImageView get() = page.image
        var boundPosition = RecyclerView.NO_POSITION
        fun clear() {
            LivePhotoInline.unbind(image)
            if (liveImage === image) liveImage = null
            Glide.with(image).clear(image)
            image.setImageDrawable(null)
            image.setOnClickListener(null)
            image.setOnLongClickListener(null)
            image.isVisible = true
            page.clearBadge()
            boundPosition = RecyclerView.NO_POSITION
        }
    }

    private inner class Pages : RecyclerView.Adapter<Page>() {
        val holders = mutableSetOf<Page>()
        override fun getItemCount() = urls.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Page =
            Page(FeedPhotoPageView(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            })

        override fun onBindViewHolder(holder: Page, position: Int) {
            holder.clear()
            holders.add(holder)
            holder.boundPosition = position
            holder.page.bindSource(urls[position])
            holder.image.contentDescription = buildString {
                append("${position + 1}/${urls.size}")
                holder.page.image.badgeText?.let { append("，图片性质：$it") }
            }
            ImageUtil.showLargeCover(holder.image, urls[position].thumbImageUrl)
            holder.image.setOnClickListener {
                val index = holder.bindingAdapterPosition
                if (index in urls.indices) openViewer(holder.image, index)
            }
            holder.image.setOnLongClickListener {
                val index = holder.bindingAdapterPosition
                if (index !in urls.indices) false else {
                    ImageUtil.showImageMenu(holder.image, urls, index)
                    true
                }
            }
            holder.image.post { updateLivePhoto() }
        }

        override fun onViewAttachedToWindow(holder: Page) {
            holders.add(holder)
            holder.image.post { updateLivePhoto() }
        }

        override fun onViewDetachedFromWindow(holder: Page) {
            LivePhotoInline.unbind(holder.image)
            if (liveImage === holder.image) liveImage = null
        }

        override fun onViewRecycled(holder: Page) {
            holder.clear()
            holders.remove(holder)
        }
    }
}
