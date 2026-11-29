package com.example.c001apk.util

import android.view.View
import android.view.ViewTreeObserver
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner

/** Leave the popup's click/dismiss stack before handing the window to the system chooser. */
internal class MenuShareLaunch(
    private val source: View,
    private val owner: LifecycleOwner,
    private val launch: () -> Unit,
) : DefaultLifecycleObserver, View.OnAttachStateChangeListener,
    ViewTreeObserver.OnWindowFocusChangeListener {
    private var finished = false
    private var observer: ViewTreeObserver? = null
    private val check = Runnable { tryLaunch() }

    fun start() {
        if (finished || !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        owner.lifecycle.addObserver(this)
        source.addOnAttachStateChangeListener(this)
        observer = source.viewTreeObserver.also { it.addOnWindowFocusChangeListener(this) }
        // No sleep/fixed delay: the Toolbar callback must return so the menu can dismiss.
        source.post(check)
    }

    private fun tryLaunch() {
        if (finished) return
        if (!source.isAttachedToWindow || !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            cancel()
            return
        }
        if (!source.hasWindowFocus()) return
        cancel()
        launch()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (hasFocus && !finished) source.post(check)
    }

    fun cancel() {
        if (finished) return
        finished = true
        source.removeCallbacks(check)
        observer?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(this)
        observer = null
        source.removeOnAttachStateChangeListener(this)
        owner.lifecycle.removeObserver(this)
    }

    override fun onPause(owner: LifecycleOwner) = cancel()
    override fun onDestroy(owner: LifecycleOwner) = cancel()
    override fun onViewDetachedFromWindow(v: View) = cancel()
    override fun onViewAttachedToWindow(v: View) = Unit
}
