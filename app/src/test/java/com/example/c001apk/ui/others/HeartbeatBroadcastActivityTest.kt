package com.example.c001apk.ui.others

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34], application = Application::class)
class HeartbeatBroadcastActivityTest {
    @Test fun serverMessageUsesPrivateSeparateProcessAndPlainText() {
        val app = RuntimeEnvironment.getApplication()
        val target = ComponentName(app, HeartbeatBroadcastActivity::class.java)
        val info = app.packageManager.getActivityInfo(target, PackageManager.GET_META_DATA)
        assertFalse(info.exported)
        assertEquals(app.packageName + ":heartbeat_broadcast", info.processName)
        HeartbeatBroadcastActivity.show(app, "维护提示", "<b>服务端自定义内容</b>", exit = false)
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(target, intent.component)
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
        val controller = Robolectric.buildActivity(HeartbeatBroadcastActivity::class.java, intent)
            .setup().visible()
        val activity = controller.get()
        val labels = texts(activity.window.decorView)
        assertTrue(labels.contains("维护提示"))
        assertTrue(labels.contains("<b>服务端自定义内容</b>"))
        assertTrue(labels.contains("关闭"))
        assertFalse(activity.isFinishing)
        controller.pause().stop().destroy()
    }

    private fun texts(view: View): List<String> = buildList {
        if (view is TextView) add(view.text.toString())
        if (view is ViewGroup) for (i in 0 until view.childCount) addAll(texts(view.getChildAt(i)))
    }
}
