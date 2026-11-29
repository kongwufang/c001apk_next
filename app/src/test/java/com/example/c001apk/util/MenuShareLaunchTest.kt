package com.example.c001apk.util

import android.app.Application
import android.view.View
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34], application = Application::class)
class MenuShareLaunchTest {
    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
        init { registry.currentState = Lifecycle.State.RESUMED }
    }

    private class Fixture {
        val owner = Owner()
        val source = mock(View::class.java)
        val queue = mutableListOf<Runnable>()
        var calls = 0
        init {
            `when`(source.isAttachedToWindow).thenReturn(true)
            `when`(source.hasWindowFocus()).thenReturn(true)
            `when`(source.viewTreeObserver).thenReturn(View(RuntimeEnvironment.getApplication()).viewTreeObserver)
            doAnswer { queue += it.getArgument<Runnable>(0); true }.`when`(source).post(any(Runnable::class.java))
        }
        val pending by lazy { MenuShareLaunch(source, owner) { calls++ } }
        fun drain() { val jobs = queue.toList(); queue.clear(); jobs.forEach { it.run() } }
    }

    @Test fun leavesMenuCallbackStackAndRunsOnlyOnceWithoutFixedDelay() {
        val f = Fixture()
        f.pending.start()
        assertEquals(0, f.calls)
        assertEquals(1, f.queue.size)
        f.drain()
        assertEquals(1, f.calls)
        f.pending.onWindowFocusChanged(true)
        f.drain()
        assertEquals(1, f.calls)
    }

    @Test fun waitsForWindowFocusAndCancelsWhenPagePauses() {
        val f = Fixture()
        `when`(f.source.hasWindowFocus()).thenReturn(false)
        f.pending.start(); f.drain()
        assertEquals(0, f.calls)
        `when`(f.source.hasWindowFocus()).thenReturn(true)
        f.pending.onWindowFocusChanged(true)
        f.owner.registry.currentState = Lifecycle.State.STARTED
        f.drain()
        assertEquals(0, f.calls)
    }

    @Test fun regainedFocusLaunchesButDetachedViewDoesNot() {
        val f = Fixture()
        `when`(f.source.hasWindowFocus()).thenReturn(false)
        f.pending.start(); f.drain()
        `when`(f.source.hasWindowFocus()).thenReturn(true)
        f.pending.onWindowFocusChanged(true); f.drain()
        assertEquals(1, f.calls)
        val detached = Fixture()
        detached.pending.start()
        detached.pending.onViewDetachedFromWindow(detached.source)
        detached.drain()
        assertEquals(0, detached.calls)
    }
}
