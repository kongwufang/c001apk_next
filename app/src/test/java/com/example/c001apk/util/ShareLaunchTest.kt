package com.example.c001apk.util

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Bundle
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 31, 34], application = Application::class)
class ShareLaunchTest {
    private class RecordingActivity : Activity() {
        var launched: Intent? = null
        var withOptions = false
        override fun startActivity(intent: Intent) { launched = intent }
        override fun startActivity(intent: Intent, options: Bundle?) {
            launched = intent
            withOptions = true
        }
    }

    @Suppress("DEPRECATION")
    @Test fun activityUsesLegacyPayloadTaskHintWithoutForcingChooserTaskOrAnimation() {
        val activity = RecordingActivity()
        // A bare Activity has no attached base; wrap only the resource lookup for the helper.
        val attach = ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java)
        attach.isAccessible = true
        attach.invoke(activity, RuntimeEnvironment.getApplication())
        val url = requireNotNull(CoolapkLinks.user("123456"))
        IntentUtil.shareText(activity, url)
        val chooser = requireNotNull(activity.launched)
        val payload = requireNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        assertEquals(0, chooser.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
        assertEquals(Intent.ACTION_SEND, payload.action)
        assertEquals("text/plain", payload.type)
        assertEquals(url, payload.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals(activity.getString(com.example.c001apk.R.string.share), payload.getStringExtra(Intent.EXTRA_SUBJECT))
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, payload.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
        assertNull(payload.`package`)
        assertFalse(activity.withOptions)
    }

    @Suppress("DEPRECATION")
    @Test fun nonActivityStillGetsSafeChooserTaskFlagAndSameOfficialPayload() {
        val app = RuntimeEnvironment.getApplication()
        var launched: Intent? = null
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) { launched = intent }
            override fun startActivity(intent: Intent, options: Bundle?) = error("Must not override system share animation")
        }
        val url = requireNotNull(CoolapkLinks.feed("123456"))
        IntentUtil.shareText(context, url)
        val chooser = requireNotNull(launched)
        val payload = requireNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, chooser.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, payload.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
        assertEquals(url, payload.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals(app.getString(com.example.c001apk.R.string.share), payload.getStringExtra(Intent.EXTRA_SUBJECT))
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
    }
}
