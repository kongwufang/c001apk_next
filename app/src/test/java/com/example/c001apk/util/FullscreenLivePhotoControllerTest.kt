package com.example.c001apk.util

import android.app.Activity
import android.app.Application
import android.content.Context
import android.view.View
import android.widget.FrameLayout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class FullscreenLivePhotoControllerTest {
    private lateinit var activityController: ActivityController<Activity>
    private lateinit var host: FrameLayout
    private lateinit var playback: Playback
    private val controllers = mutableListOf<FullscreenLivePhotoController>()

    @Before fun setup() {
        activityController = Robolectric.buildActivity(Activity::class.java).setup().visible()
        host = FrameLayout(activityController.get())
        activityController.get().setContentView(host)
        host.layout(0, 0, 600, 800)
        playback = mock(Playback::class.java)
    }

    @After fun teardown() {
        controllers.forEach { it.close() }
        activityController.pause().stop().destroy()
    }

    @Test fun preloadedWrongPageWaitsForSelectionAndSettlingThenStartsOnlyOnce() {
        val controller = controller(initial = 0)
        val page = page()
        controller.ready(1, page)
        page.runPosts()
        verifyNoInteractions(playback)
        assertEquals(0, page.postCount)

        controller.scrolling(true)
        controller.select(1)
        controller.ready(1, page)
        page.runPosts()
        verifyNoInteractions(playback)

        controller.scrolling(false)
        controller.ready(1, page)
        controller.select(1)
        assertEquals(1, page.postCount)
        page.runPosts()
        verify(playback).start(1, page, LIVE_B)
        // Completed playback leaves no callback here; none of these events may restart it.
        controller.ready(1, page)
        controller.scrolling(false)
        controller.select(1)
        page.runPosts()
        verify(playback, times(1)).start(1, page, LIVE_B)
        assertEquals(1, page.postCount)
    }

    @Test fun selectionBeforeReadyWaitsForAttachmentAndLayout() {
        val controller = controller(initial = 0)
        controller.select(1)
        val page = PostedView(activityController.get())
        controller.ready(1, page)
        assertEquals(0, page.postCount)
        host.addView(page, FrameLayout.LayoutParams(300, 400))
        assertTrue(page.isAttachedToWindow)
        assertEquals(0, page.postCount)

        page.layout(0, 0, 300, 400)
        assertEquals(1, page.postCount)
        controller.ready(1, page)
        assertEquals(1, page.postCount)
        page.runPosts()
        verify(playback).start(1, page, LIVE_B)
    }

    @Test fun revisitingCachedPagesUsesIndicesEvenForDuplicateUrls() {
        val controller = controller(urls = listOf(LIVE_A, LIVE_A))
        val first = page()
        val second = page()
        controller.ready(0, first)
        controller.ready(1, second)
        first.runPosts()
        verify(playback).start(0, first, LIVE_A)
        verify(playback, never()).start(1, second, LIVE_A)

        controller.select(1)
        verify(playback).stop(first)
        second.runPosts()
        verify(playback).start(1, second, LIVE_A)
        controller.select(0)
        verify(playback).stop(second)
        first.runPosts()
        verify(playback, times(2)).start(0, first, LIVE_A)
        controller.ready(0, first)
        first.runPosts()
        verify(playback, times(2)).start(0, first, LIVE_A)
    }

    @Test fun fastSwipeAndCloseUnbindPendingPagesAndRejectAlreadyDispatchedTasks() {
        val controller = controller()
        val first = page()
        val second = page()
        controller.ready(0, first)
        controller.ready(1, second)
        val staleFirst = first.takePosts().single()
        controller.select(1)
        verify(playback).stop(first)
        val staleSecond = second.takePosts().single()
        controller.close()
        assertNull(controller.currentView(0))
        assertNull(controller.currentView(1))
        assertEquals(0, first.attachListenerCount)
        assertEquals(0, first.layoutListenerCount)
        assertEquals(0, second.attachListenerCount)
        assertEquals(0, second.layoutListenerCount)

        // Simulate callbacks already dispatched by the UI thread when removal happens.
        staleFirst.run()
        staleSecond.run()
        verify(playback, never()).start(0, first, LIVE_A)
        verify(playback, never()).start(1, second, LIVE_B)
        verify(playback).stop(second)
        clearInvocations(playback)
        controller.close()
        controller.ready(0, first)
        controller.select(0)
        controller.replay(0)
        controller.scrolling(false)
        controller.suspendCurrent()
        verifyNoInteractions(playback)
        assertEquals(0, first.attachListenerCount)
    }

    @Test fun cancelledTaskCannotStealNewVisitOrRestartWhileScrolling() {
        val controller = controller()
        val first = page()
        val second = page()
        controller.ready(0, first)
        controller.ready(1, second)
        val oldVisit = first.takePosts().single()
        controller.select(1)
        controller.select(0)
        oldVisit.run()
        controller.ready(0, first)
        assertEquals(2, first.postCount) // The new visit already has one pending post.
        first.runPosts()
        verify(playback, times(1)).start(0, first, LIVE_A)
        second.runPosts()
        verify(playback, never()).start(1, second, LIVE_B)

        controller.scrolling(true)
        controller.scrolling(false)
        first.runPosts()
        verify(playback, times(1)).start(0, first, LIVE_A)
    }

    @Test fun scrollingCancelsPendingStartAndSettlingRetriesExactlyOnce() {
        val controller = controller()
        val page = page()
        controller.ready(0, page)
        val beforeScroll = page.takePosts().single()
        controller.scrolling(true)
        verify(playback).stop(page)
        beforeScroll.run()
        verify(playback, never()).start(0, page, LIVE_A)
        controller.scrolling(false)
        controller.scrolling(false)
        assertEquals(2, page.postCount)
        page.runPosts()
        verify(playback).start(0, page, LIVE_A)
    }

    @Test fun disabledAndOrdinaryPagesNeverAutoplayAndPendingTaskRechecksEnabled() {
        var enabled = false
        val controller = controller(urls = listOf(LIVE_A, STILL), enabled = { enabled })
        val live = page()
        val ordinary = page()
        controller.ready(0, live)
        controller.ready(1, ordinary)
        live.runPosts()
        assertEquals(0, live.postCount)
        verifyNoInteractions(playback)
        controller.replay(0)
        live.runPosts()
        verify(playback, never()).start(0, live, LIVE_A)

        enabled = true
        controller.replay(0)
        assertEquals(1, live.postCount)
        enabled = false
        live.runPosts()
        verify(playback, never()).start(0, live, LIVE_A)
        enabled = true
        controller.replay(0)
        live.runPosts()
        verify(playback).start(0, live, LIVE_A)
        controller.select(1)
        controller.replay(1)
        ordinary.runPosts()
        assertEquals(0, ordinary.postCount)
        verify(playback, never()).start(1, ordinary, STILL)
    }

    @Test fun detachCancelsPendingStartAttachRetriesButNeverReplaysCompletedVisit() {
        val controller = controller()
        val page = page()
        controller.ready(0, page)
        val beforeDetach = page.takePosts().single()
        host.removeView(page)
        verify(playback).stop(page)
        beforeDetach.run()
        verify(playback, never()).start(0, page, LIVE_A)
        host.addView(page)
        assertEquals(2, page.postCount)
        page.runPosts()
        verify(playback).start(0, page, LIVE_A)

        host.removeView(page)
        host.addView(page)
        controller.ready(0, page)
        page.layout(0, 0, 301, 400)
        page.runPosts()
        assertEquals(2, page.postCount)
        verify(playback, times(1)).start(0, page, LIVE_A)
        verify(playback, times(2)).stop(page)
    }

    @Test fun replacementAndUnavailableAreViewIdentityGuardedAndReleaseListeners() {
        val controller = controller()
        val old = page()
        val replacement = page()
        controller.ready(0, old)
        val stale = old.takePosts().single()
        controller.ready(0, replacement)
        verify(playback).stop(old)
        assertEquals(0, old.attachListenerCount)
        assertEquals(0, old.layoutListenerCount)
        assertSame(replacement, controller.currentView(0))
        controller.unavailable(0, old)
        stale.run()
        replacement.runPosts()
        verify(playback, never()).start(0, old, LIVE_A)
        verify(playback).start(0, replacement, LIVE_A)
        assertEquals(1, replacement.attachListenerCount)
        assertEquals(1, replacement.layoutListenerCount)

        controller.unavailable(0, replacement)
        verify(playback).stop(replacement)
        assertNull(controller.currentView(0))
        assertEquals(0, replacement.attachListenerCount)
        assertEquals(0, replacement.layoutListenerCount)
        clearInvocations(playback)
        controller.unavailable(0, replacement)
        host.removeView(replacement)
        host.addView(replacement)
        replacement.layout(0, 0, 302, 400)
        replacement.runPosts()
        verifyNoInteractions(playback)
    }

    @Test fun suspendLatchesThroughIdleReadyAndAttachmentUntilReplayOrDifferentSelection() {
        val controller = controller()
        val first = page()
        val second = page()
        controller.ready(0, first)
        controller.ready(1, second)
        controller.suspendCurrent()
        assertTrue(first.takePosts().isEmpty())
        verify(playback).stop(first)
        controller.scrolling(true)
        controller.scrolling(false)
        controller.ready(0, first)
        controller.select(0)
        host.removeView(first)
        host.addView(first)
        first.runPosts()
        verify(playback, never()).start(0, first, LIVE_A)

        controller.replay(1) // Offscreen menu callbacks are harmless.
        second.runPosts()
        verify(playback, never()).start(1, second, LIVE_B)
        controller.replay(0)
        first.runPosts()
        verify(playback).start(0, first, LIVE_A)
        controller.suspendCurrent()
        controller.select(1)
        second.runPosts()
        verify(playback).start(1, second, LIVE_B)
        controller.select(0)
        first.runPosts()
        verify(playback, times(2)).start(0, first, LIVE_A)
    }

    @Test fun recycledViewHasOnlyOneIndexOwnerAndInvalidCallbacksAreIgnored() {
        val controller = controller(urls = listOf(LIVE_A, LIVE_A))
        val page = page()
        controller.ready(-1, page)
        controller.ready(2, page)
        assertEquals(0, page.attachListenerCount)
        controller.ready(0, page)
        val stale = page.takePosts().single()
        controller.ready(1, page)
        assertNull(controller.currentView(0))
        assertSame(page, controller.currentView(1))
        assertEquals(1, page.attachListenerCount)
        controller.select(-1)
        controller.select(2)
        controller.unavailable(0, page)
        stale.run()
        controller.select(1)
        page.runPosts()
        verify(playback, never()).start(0, page, LIVE_A)
        verify(playback).start(1, page, LIVE_A)
        assertTrue(page.takePosts().isEmpty())
    }

    private fun controller(
        initial: Int = 0,
        urls: List<String> = listOf(LIVE_A, LIVE_B),
        enabled: () -> Boolean = { true },
    ) = FullscreenLivePhotoController(
        initialPosition = initial,
        urls = urls,
        enabled = enabled,
        start = { index, view, url -> playback.start(index, view, url) },
        stop = { view -> playback.stop(view) },
    ).also { controllers.add(it) }

    private fun page() = PostedView(activityController.get()).also {
        host.addView(it, FrameLayout.LayoutParams(300, 400))
        it.layout(0, 0, 300, 400)
        assertTrue(it.isAttachedToWindow)
    }

    /** Real Activity attachment/layout; only the post queue is deterministic and network-free. */
    private class PostedView(context: Context) : View(context) {
        private val posts = mutableListOf<Runnable>()
        private val attachListeners = mutableSetOf<OnAttachStateChangeListener>()
        private val layoutListeners = mutableSetOf<OnLayoutChangeListener>()
        var postCount = 0
            private set
        val attachListenerCount get() = attachListeners.size
        val layoutListenerCount get() = layoutListeners.size

        override fun post(action: Runnable): Boolean {
            postCount++
            posts.add(action)
            return true
        }

        override fun removeCallbacks(action: Runnable): Boolean = posts.remove(action)

        override fun addOnAttachStateChangeListener(listener: OnAttachStateChangeListener) {
            super.addOnAttachStateChangeListener(listener)
            attachListeners.add(listener)
        }

        override fun removeOnAttachStateChangeListener(listener: OnAttachStateChangeListener) {
            super.removeOnAttachStateChangeListener(listener)
            attachListeners.remove(listener)
        }

        override fun addOnLayoutChangeListener(listener: OnLayoutChangeListener) {
            super.addOnLayoutChangeListener(listener)
            layoutListeners.add(listener)
        }

        override fun removeOnLayoutChangeListener(listener: OnLayoutChangeListener) {
            super.removeOnLayoutChangeListener(listener)
            layoutListeners.remove(listener)
        }

        fun takePosts(): List<Runnable> = posts.toList().also { posts.clear() }
        fun runPosts() { takePosts().forEach { it.run() } }
    }

    interface Playback {
        fun start(index: Int, view: View, url: String)
        fun stop(view: View)
    }

    private companion object {
        const val LIVE_A = "https://image.coolapk.com/one-livepic@600x800.jpg"
        const val LIVE_B = "https://image.coolapk.com/two-livepic@800x600.jpg"
        const val STILL = "https://image.coolapk.com/ordinary@600x800.jpg"
    }
}
