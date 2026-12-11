package com.example.c001apk.ui.publish

import android.app.Application
import android.view.ContextThemeWrapper
import android.widget.RadioButton
import com.example.c001apk.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34], application = Application::class)
class FeedPhotoModeSelectorTest {
    @Test fun forcedRenderingKeepsUserChoiceAndRestoresItWhenTargetRemoved() {
        val ctx = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_C001apk)
        var calls = 0
        val view = FeedPhotoModeSelector(ctx, 0) { calls++ }
        val grid = view.findViewById<RadioButton>(R.id.photoModeGrid)
        val large = view.findViewById<RadioButton>(R.id.photoModeLarge)
        view.render(PublishDestination(PublishTarget("product_phone", "1", "phone"), PublishSubTab("4", "样张")))
        assertTrue(large.isChecked); assertFalse(grid.isEnabled); assertEquals(0, calls)
        assertEquals(0, view.choice)
        view.render(PublishDestination())
        assertTrue(grid.isChecked); assertTrue(large.isEnabled)
        large.performClick()
        assertEquals(2, view.choice); assertEquals(1, calls)
        view.render(PublishDestination(PublishTarget("apk", "a", "app")))
        assertTrue(grid.isChecked); assertFalse(large.isEnabled)
        assertEquals(2, view.choice)
        view.render(PublishDestination())
        assertTrue(large.isChecked)
    }
}
