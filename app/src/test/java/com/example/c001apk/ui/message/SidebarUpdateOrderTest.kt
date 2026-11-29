package com.example.c001apk.ui.message

import android.app.Activity
import android.app.Application
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.c001apk.MyApplication
import com.example.c001apk.R
import com.example.c001apk.util.NoticeRepo
import com.example.c001apk.util.UpdateChecker
import com.example.c001apk.util.UpdateState
import com.example.c001apk.view.MaxHeightNestedScrollView
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 31], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SidebarUpdateOrderTest {
    private lateinit var controller: ActivityController<Activity>
    private lateinit var activity: Activity
    private val downloaded = mutableListOf<UpdateChecker.UpdateInfo>()
    private val skipped = mutableListOf<Long>()
    private val installed = mutableListOf<Long>()
    private val opened = mutableListOf<String>()
    private val dismissed = mutableListOf<String>()

    @Before fun setUp() {
        MyApplication.context = RuntimeEnvironment.getApplication()
        MyApplication.context.getSharedPreferences("settings", Application.MODE_PRIVATE)
            .edit().remove("dismissedNotices").commit()
        controller = Robolectric.buildActivity(Activity::class.java)
        activity = controller.get()
        activity.setTheme(R.style.Theme_C001apk)
        controller.setup()
    }

    @After fun tearDown() {
        controller.pause().stop().destroy()
    }

    @Test fun splitAdaptersIgnoreTheOtherCardTypeWithoutEmittingRows() {
        val update = cards(includeNotices = false)
        val notices = cards(includeUpdate = false)
        val updateChanges = Changes().also(update::registerAdapterDataObserver)
        val noticeChanges = Changes().also(notices::registerAdapterDataObserver)
        val info = release()

        update.setNotices(listOf(notice()))
        notices.setUpdate(UpdateState.Manual(info))
        notices.setUpdate(UpdateState.Ready(info))
        notices.setUpdate(UpdateState.Idle)
        assertEquals(0, update.itemCount)
        assertEquals(0, notices.itemCount)
        assertTrue(updateChanges.events.isEmpty())
        assertTrue(noticeChanges.events.isEmpty())

        update.setUpdate(UpdateState.Manual(info))
        notices.setNotices(listOf(notice()))
        assertEquals(1, update.itemCount)
        assertEquals(1, notices.itemCount)
        assertEquals(listOf("insert:0:1"), updateChanges.events)
        assertEquals(listOf("insert:0:1"), noticeChanges.events)

        update.setUpdate(UpdateState.Idle)
        assertEquals(0, update.itemCount)
        assertEquals(1, notices.itemCount)
        assertEquals(listOf("insert:0:1", "remove:0:1"), updateChanges.events)

        // Existing callers still get both kinds unless they opt into separation.
        val combined = cards()
        combined.setUpdate(UpdateState.Manual(info))
        combined.setNotices(listOf(notice()))
        assertEquals(2, combined.itemCount)
    }

    @Test fun concatKeepsOneUpdateBeforeStatsAndNoticesOnlyBelowMenu() {
        val header = MarkerAdapter("header")
        val update = cards(includeNotices = false)
        val stats = MarkerAdapter("stats")
        val menu = MarkerAdapter("menu")
        val notices = cards(includeUpdate = false)
        val info = release()
        val announcement = notice()
        // Deliberately send both inputs to both adapters: neither can leak its excluded type.
        for (adapter in listOf(update, notices)) {
            adapter.setUpdate(UpdateState.Manual(info))
            adapter.setNotices(listOf(announcement))
        }
        val concat = sidebarContentAdapter(header, update, stats, menu, notices)
        assertEquals(listOf(header, update, stats, menu, notices), concat.adapters)
        assertEquals(5, concat.itemCount)
        val recycler = mount(concat, heightDp = 900)
        assertRows(recycler, listOf(header, update, stats, menu, notices))
        assertEquals(activity.getString(R.string.update_found_title, info.versionName),
            row(recycler, 1).findViewById<TextView>(R.id.title).text.toString())
        assertEquals(announcement.title,
            row(recycler, 4).findViewById<TextView>(R.id.title).text.toString())

        // Repeated emissions do not duplicate either card or relocate the announcement.
        for (adapter in listOf(update, notices)) {
            adapter.setUpdate(UpdateState.Ready(info))
            adapter.setNotices(listOf(announcement))
        }
        layout(recycler, 900)
        assertEquals(5, concat.itemCount)
        assertRows(recycler, listOf(header, update, stats, menu, notices))
        assertEquals(1, update.itemCount)
        assertEquals(1, notices.itemCount)

        val noticeRow = row(recycler, 4)
        val buttons = noticeRow.findViewById<ViewGroup>(R.id.buttons)
        assertTrue(buttons.getChildAt(0).performClick())
        assertEquals(listOf("https://example.invalid/notice"), opened)
        assertTrue(noticeRow.findViewById<View>(R.id.close).performClick())
        layout(recycler, 900)
        assertEquals(listOf(announcement.id), dismissed)
        assertEquals(0, notices.itemCount)
        assertEquals(1, update.itemCount)
        assertRows(recycler, listOf(header, update, stats, menu))
    }

    @Test fun idleUpdateHasNoPlaceholderBetweenHeaderAndStats() {
        val header = MarkerAdapter("header")
        val update = cards(includeNotices = false)
        val stats = MarkerAdapter("stats")
        val menu = MarkerAdapter("menu")
        val notices = cards(includeUpdate = false)
        notices.setNotices(listOf(notice()))
        update.setUpdate(UpdateState.Idle)
        val concat = sidebarContentAdapter(header, update, stats, menu, notices)
        val recycler = mount(concat)
        assertEquals(0, update.itemCount)
        assertEquals(4, concat.itemCount)
        assertRows(recycler, listOf(header, stats, menu, notices))
        assertEquals(row(recycler, 0).bottom, row(recycler, 1).top)

        update.setUpdate(UpdateState.Manual(release()))
        layout(recycler)
        assertEquals(5, concat.itemCount)
        assertSame(update, recycler.findViewHolderForAdapterPosition(1)!!.bindingAdapter)
        update.setUpdate(UpdateState.Idle)
        layout(recycler)
        assertEquals(4, concat.itemCount)
        assertRows(recycler, listOf(header, stats, menu, notices))
        assertEquals(row(recycler, 0).bottom, row(recycler, 1).top)
    }

    @Test fun longChangelogKeepsTopCardTitleAndExactManualReadyActionsInSmallViewport() {
        val info = release((1..80).joinToString("\n") { "Change $it: a regression fix" })
        val update = cards(includeNotices = false)
        update.setUpdate(UpdateState.Manual(info))
        val concat = sidebarContentAdapter(MarkerAdapter("header"), update,
            MarkerAdapter("stats"), MarkerAdapter("menu"), cards(includeUpdate = false))
        val recycler = mount(concat)
        val card = row(recycler, 1)
        val title = card.findViewById<TextView>(R.id.title)
        val changelog = card.findViewById<TextView>(R.id.changelog)
        val scroll = card.findViewById<MaxHeightNestedScrollView>(R.id.changelogScroll)
        val status = card.findViewById<TextView>(R.id.updateStatus)
        val progress = card.findViewById<LinearProgressIndicator>(R.id.updateProgress)
        val actions = card.findViewById<View>(R.id.updateActions)
        val skip = card.findViewById<MaterialButton>(R.id.skip)
        val action = card.findViewById<MaterialButton>(R.id.updateAction)
        assertEquals(activity.getString(R.string.update_found_title, info.versionName), title.text)
        assertEquals(info.changelog, changelog.text.toString())
        assertTrue(scroll.height in 1..scroll.maxContentHeight)
        assertTrue("Long logs must scroll inside the card", changelog.height > scroll.height)
        assertEquals(View.GONE, status.visibility)
        assertEquals(View.GONE, progress.visibility)
        assertEquals(View.VISIBLE, actions.visibility)
        assertEquals(activity.getString(R.string.download), action.text.toString())
        assertEquals(activity.getString(R.string.update_skip_version), skip.text.toString())
        assertFullyInside(recycler, title)
        assertFullyInside(recycler, skip)
        assertFullyInside(recycler, action)
        assertTrue(skip.performClick())
        assertTrue(action.performClick())
        assertEquals(listOf(info.versionCode), skipped)
        assertEquals(listOf(info), downloaded)
        assertTrue(installed.isEmpty())
        assertTrue(opened.isEmpty())

        scroll.scrollTo(0, dp(40))
        val logOffset = scroll.scrollY
        assertTrue(logOffset > 0)
        update.setUpdate(UpdateState.Downloading(info, 42))
        layout(recycler)
        assertSame(card, row(recycler, 1))
        assertEquals(logOffset, scroll.scrollY)
        assertEquals(View.VISIBLE, status.visibility)
        assertEquals(activity.getString(R.string.update_downloading_progress, 42), status.text)
        assertEquals(View.VISIBLE, progress.visibility)
        assertEquals(42, progress.progress)
        assertEquals(View.GONE, actions.visibility)
        // Hidden stale buttons must not invoke callbacks while automatic work owns the update.
        skip.performClick()
        action.performClick()
        assertEquals(listOf(info.versionCode), skipped)
        assertEquals(listOf(info), downloaded)
        assertTrue(installed.isEmpty())

        update.setUpdate(UpdateState.Waiting(info))
        layout(recycler)
        assertEquals(activity.getString(R.string.update_waiting_for_wifi), status.text)
        assertEquals(View.VISIBLE, status.visibility)
        assertEquals(View.GONE, progress.visibility)
        assertEquals(View.GONE, actions.visibility)
        assertEquals(logOffset, scroll.scrollY)

        update.setUpdate(UpdateState.Ready(info))
        layout(recycler)
        assertSame(card, row(recycler, 1))
        assertEquals(activity.getString(R.string.update_ready_to_install), status.text)
        assertEquals(View.VISIBLE, status.visibility)
        assertEquals(View.GONE, progress.visibility)
        assertEquals(View.VISIBLE, actions.visibility)
        assertEquals(activity.getString(R.string.download_install), action.text.toString())
        assertEquals(logOffset, scroll.scrollY)
        assertFullyInside(recycler, title)
        assertFullyInside(recycler, skip)
        assertFullyInside(recycler, action)
        assertTrue(action.performClick())
        assertTrue(skip.performClick())
        assertEquals(listOf(info.versionCode), installed)
        assertEquals(listOf(info.versionCode, info.versionCode), skipped)
        assertEquals("Ready must install, not start another download", listOf(info), downloaded)
        assertTrue(opened.isEmpty())
    }

    private fun cards(includeUpdate: Boolean = true, includeNotices: Boolean = true) =
        SideCardAdapter(
            onOpenUrl = { opened += it },
            onDownload = { downloaded += it },
            onSkipVersion = { skipped += it },
            onInstall = { installed += it },
            onNoticeDismissed = { dismissed += it },
            includeUpdate = includeUpdate,
            includeNotices = includeNotices,
        )

    private fun release(changelog: String = "A short update log") = UpdateChecker.UpdateInfo(
        versionName = "V99.0.0", versionCode = 990000L, changelog = changelog,
        lines = listOf(UpdateChecker.DownloadLine("Test only", "https://example.invalid/app.apk")),
    )

    private fun notice() = NoticeRepo.Card(
        id = "sidebar-order-regression", title = "Server announcement", body = "Notice body",
        bgColor = "", bgImage = "", accent = "", dismissible = true,
        buttons = listOf(NoticeRepo.Button("Details", "https://example.invalid/notice")),
        time = "", showTime = false, priority = 0,
    )

    private fun mount(adapter: ConcatAdapter, heightDp: Int = 400): RecyclerView =
        RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity)
            itemAnimator = null
            this.adapter = adapter
            activity.setContentView(this)
            this@SidebarUpdateOrderTest.layout(this, heightDp)
        }

    private fun layout(recycler: RecyclerView, heightDp: Int = 400) {
        recycler.requestLayout()
        recycler.measure(View.MeasureSpec.makeMeasureSpec(dp(360), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dp(heightDp), View.MeasureSpec.EXACTLY))
        recycler.layout(0, 0, recycler.measuredWidth, recycler.measuredHeight)
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    private fun row(recycler: RecyclerView, position: Int): View =
        checkNotNull(recycler.findViewHolderForAdapterPosition(position)) {
            "Missing visible row at global position $position"
        }.itemView

    private fun assertRows(recycler: RecyclerView, expected: List<RecyclerView.Adapter<*>>) {
        assertEquals(expected.size, recycler.adapter!!.itemCount)
        expected.forEachIndexed { position, adapter ->
            val holder = checkNotNull(recycler.findViewHolderForAdapterPosition(position))
            assertSame("Wrong child adapter at global position $position", adapter, holder.bindingAdapter)
            assertEquals(0, holder.bindingAdapterPosition)
        }
    }

    private fun assertFullyInside(recycler: RecyclerView, view: View) {
        assertEquals(View.VISIBLE, view.visibility)
        val bounds = Rect(0, 0, view.width, view.height)
        recycler.offsetDescendantRectToMyCoords(view, bounds)
        assertTrue("View has no measured area: $bounds", bounds.width() > 0 && bounds.height() > 0)
        assertTrue("View clipped by small viewport: $bounds in ${recycler.width}x${recycler.height}",
            bounds.left >= 0 && bounds.top >= 0 &&
                bounds.right <= recycler.width && bounds.bottom <= recycler.height)
    }

    private class MarkerAdapter(private val label: String) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = 1
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            object : RecyclerView.ViewHolder(TextView(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    (32 * resources.displayMetrics.density).toInt())
            }) {}
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            (holder.itemView as TextView).text = label
        }
    }

    private class Changes : RecyclerView.AdapterDataObserver() {
        val events = mutableListOf<String>()
        override fun onChanged() { events += "changed" }
        override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
            events += "insert:$positionStart:$itemCount"
        }
        override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
            events += "remove:$positionStart:$itemCount"
        }
        override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
            events += "change:$positionStart:$itemCount"
        }
        override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) {
            events += "move:$fromPosition:$toPosition:$itemCount"
        }
    }
}
