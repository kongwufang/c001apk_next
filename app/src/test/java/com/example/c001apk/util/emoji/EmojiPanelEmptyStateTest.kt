package com.example.c001apk.util.emoji

import android.app.Activity
import android.app.Application
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.viewpager2.widget.ViewPager2
import com.example.c001apk.MyApplication
import com.example.c001apk.R
import com.example.c001apk.ui.feed.reply.emoji.EmojiPanelBinder
import com.google.android.material.button.MaterialButton
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class EmojiPanelEmptyStateTest {
    @Before fun reset() {
        MyApplication.context = RuntimeEnvironment.getApplication()
        EmojiPackStore.root(MyApplication.context).deleteRecursively()
        EmojiPackStore.load(MyApplication.context)
    }

    @Test fun missingLibraryShowsRecoveryAndProgressAndFailure() {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        activity.setTheme(R.style.Theme_C001apk)
        controller.setup()
        val parent = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val pager = ViewPager2(activity)
        val indicator = LinearLayout(activity)
        val empty = LayoutInflater.from(activity).inflate(R.layout.view_emoji_empty_state, parent, false)
            .apply { id = R.id.emojiEmptyState }
        parent.addView(pager); parent.addView(indicator); parent.addView(empty)
        activity.setContentView(parent)
        val binder = EmojiPanelBinder(activity, pager, indicator, {}, {}, {})
        binder.bind()
        val message = empty.findViewById<TextView>(R.id.emojiEmptyMessage)
        val button = empty.findViewById<MaterialButton>(R.id.emojiDownloadNow)
        binder.updateDownloadState(EmojiPackUpdater.State.WaitingForWifi(3))
        assertEquals(View.VISIBLE, empty.visibility)
        assertEquals(View.INVISIBLE, pager.visibility)
        assertEquals(View.GONE, indicator.visibility)
        assertTrue(message.text.contains("等待 Wi-Fi"))
        assertTrue(button.isEnabled)
        binder.updateDownloadState(EmojiPackUpdater.State.Checking)
        assertTrue(button.isEnabled) // Explicit consent can join an in-flight manifest check.
        binder.updateDownloadState(EmojiPackUpdater.State.Downloading(3, 42))
        assertTrue(message.text.contains("42%"))
        assertFalse(button.isEnabled)
        binder.updateDownloadState(EmojiPackUpdater.State.Failed(3))
        assertTrue(message.text.contains("失败"))
        assertTrue(button.isEnabled)

        val index = """{"schema":1,"version":3,"groups":[{"id":"default","title":"默认","codes":["[哈哈]"]}],"files":{"[哈哈]":"images/a.webp"}}"""
        val folder = File(EmojiPackStore.root(activity), "v3").apply { mkdirs() }
        EmojiPackStore.activate(activity, folder, EmojiPack.parse(index)!!)
        binder.refresh()
        assertEquals(View.GONE, empty.visibility)
        assertEquals(View.VISIBLE, pager.visibility)
        assertEquals(View.VISIBLE, indicator.visibility)
        binder.updateRecent(emptyList())
        binder.updateDownloadState(EmojiPackUpdater.State.WaitingForWifi(4))
        assertEquals(View.GONE, empty.visibility) // Empty recent list is not a missing library.
        controller.destroy()
    }
}
