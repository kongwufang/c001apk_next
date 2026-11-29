package com.example.c001apk.view

import android.app.Application
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import com.example.c001apk.MyApplication
import com.example.c001apk.R
import com.example.c001apk.databinding.FragmentFeedBinding
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 31], application = Application::class)
class FeedOverlayShadowTest {
    @Test fun topLayersKeepZOrderWithoutCastingShadowsInLightAndDark() {
        val app = RuntimeEnvironment.getApplication()
        MyApplication.context = app
        for (night in listOf(Configuration.UI_MODE_NIGHT_NO, Configuration.UI_MODE_NIGHT_YES)) {
            val config = Configuration(app.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
            }
            val context = ContextThemeWrapper(app.createConfigurationContext(config), R.style.Theme_C001apk)
            val binding = FragmentFeedBinding.inflate(LayoutInflater.from(context))
            // Z still provides drawing order. Null outlines, not lowering Z, remove the projection.
            binding.appBar.translationZ = 1f
            val overlayZ = maxOf(binding.appBar.z + 1f, 16f)
            binding.authorOverlay.translationZ = overlayZ
            binding.topMask.translationZ = overlayZ + 1f
            assertTrue(binding.topMask.z > binding.authorOverlay.z)
            assertTrue(binding.authorOverlay.z > binding.appBar.z)
            for (view in listOf(binding.appBar, binding.toolBar, binding.authorOverlay, binding.topMask)) {
                assertNull("Decorative layer ${view.id} must not cast an elevation shadow", view.outlineProvider)
            }
            assertFalse(binding.appBar.clipChildren)
            assertFalse(binding.authorOverlay.clipChildren)
            assertFalse(binding.authorOverlay.clipToPadding)
            assertNotNull(binding.topMask.background)
            assertEquals(View.INVISIBLE, binding.titleProfileAnchor.visibility)
            assertTrue(binding.titleProfile.parent === binding.authorOverlay)
            // AppBar's state animator may change elevation on modern phones; it must not restore an outline.
            binding.appBar.setLifted(true)
            binding.appBar.jumpDrawablesToCurrentState()
            assertNull(binding.appBar.outlineProvider)
        }
    }
}
