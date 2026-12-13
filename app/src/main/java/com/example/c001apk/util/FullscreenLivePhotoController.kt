package com.example.c001apk.util

import android.view.View

/**
 * Main-thread coordinator for indexed Mojito pages. [stop] must unbind the page's session,
 * not just pause it: preloaded pages can remain attached after selection moves elsewhere.
 */
internal class FullscreenLivePhotoController(
    initialPosition: Int,
    urls: List<String>,
    private val enabled: () -> Boolean,
    private val start: (Int, View, String) -> Unit,
    private val stop: (View) -> Unit,
) {
    private val urls = urls.toList()
    private val pages = mutableMapOf<Int, Page>()
    private var selected = initialPosition
    private var visit = 0L
    private var isScrolling = false
    private var suspended = false
    private var closed = false

    private inner class Page(val index: Int, val view: View) :
        View.OnAttachStateChangeListener, View.OnLayoutChangeListener {
        var generation = 0L
        var startedVisit = -1L
        var pending: Runnable? = null

        override fun onViewAttachedToWindow(v: View) { schedule(this) }

        override fun onViewDetachedFromWindow(v: View) {
            if (!closed && pages[index] === this) cancel(this)
        }

        override fun onLayoutChange(
            v: View, left: Int, top: Int, right: Int, bottom: Int,
            oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
        ) { schedule(this) }
    }

    /** Called only when this indexed page's image is ready, including cached images. */
    fun ready(index: Int, view: View) {
        if (closed || index !in urls.indices) return
        val previous = pages[index]
        if (previous != null && previous.view === view) {
            schedule(previous)
            return
        }
        if (previous != null) release(previous)
        // A recycled View must never remain owned by two page indices.
        pages.values.firstOrNull { it.view === view }?.let { release(it) }
        val page = Page(index, view)
        pages[index] = page
        view.addOnAttachStateChangeListener(page)
        view.addOnLayoutChangeListener(page)
        schedule(page)
    }

    /** A stale callback from a destroyed/replaced page cannot remove its replacement. */
    fun unavailable(index: Int, view: View) {
        val page = pages[index] ?: return
        if (page.view === view) release(page)
    }

    fun currentView(index: Int): View? = pages[index]?.view

    fun select(index: Int) {
        if (closed || index !in urls.indices) return
        if (selected != index) {
            pages[selected]?.let { cancel(it) }
            selected = index
            visit++
            suspended = false
        }
        pages[index]?.let { schedule(it) }
    }

    fun scrolling(isScrolling: Boolean) {
        if (closed || this.isScrolling == isScrolling) return
        this.isScrolling = isScrolling
        pages[selected]?.let { if (isScrolling) cancel(it) else schedule(it) }
    }

    /** Long-press/drag cancellation is sticky until another selection or explicit replay. */
    fun suspendCurrent() {
        if (closed) return
        suspended = true
        pages[selected]?.let { cancel(it) }
    }

    /** Menu replay never starts an offscreen page, and still respects the live-photo setting. */
    fun replay(index: Int) {
        if (closed || index != selected || index !in urls.indices) return
        visit++
        suspended = false
        pages[index]?.let { cancel(it); schedule(it) }
    }

    fun close() {
        if (closed) return
        closed = true
        pages.values.toList().forEach { release(it) }
    }

    private fun eligible(page: Page): Boolean =
        !closed && pages[page.index] === page && selected == page.index &&
            !isScrolling && !suspended && page.startedVisit != visit &&
            LivePhoto.isLive(urls[page.index]) && enabled() &&
            page.view.isAttachedToWindow && page.view.width > 0 && page.view.height > 0

    private fun schedule(page: Page) {
        if (page.pending != null || !eligible(page)) return
        val generation = page.generation
        val scheduledVisit = visit
        val task = Runnable {
            if (page.generation != generation) return@Runnable
            page.pending = null
            if (visit != scheduledVisit || !eligible(page)) return@Runnable
            // Completion is deliberately not tracked: this visit has already autoplayed.
            page.startedVisit = scheduledVisit
            start(page.index, page.view, urls[page.index])
        }
        page.pending = task
        if (!page.view.post(task)) page.pending = null
    }

    private fun cancel(page: Page) {
        page.generation++
        page.pending?.let { page.view.removeCallbacks(it) }
        page.pending = null
        // Also required before a pending start has run, to invalidate any older inline session.
        stop(page.view)
    }

    private fun release(page: Page) {
        pages.remove(page.index)
        page.view.removeOnAttachStateChangeListener(page)
        page.view.removeOnLayoutChangeListener(page)
        cancel(page)
    }
}
