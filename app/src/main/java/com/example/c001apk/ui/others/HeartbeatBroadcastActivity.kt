package com.example.c001apk.ui.others

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Plain text from the heartbeat control channel, isolated from the main app process. */
class HeartbeatBroadcastActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private val terminateSource = Runnable {
        val pid = intent.getIntExtra(EXTRA_SOURCE_PID, -1)
        if (pid > 0 && pid != Process.myPid()) Process.killProcess(pid)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render()
        if (intent.getBooleanExtra(EXTRA_EXIT, false)) {
            // The independent window is drawn before terminating the app's main process.
            window.decorView.postOnAnimation { handler.post(terminateSource) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handler.removeCallbacks(terminateSource)
        render()
        if (intent.getBooleanExtra(EXTRA_EXIT, false)) {
            window.decorView.postOnAnimation { handler.post(terminateSource) }
        }
    }

    private fun render() {
        fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        content.addView(TextView(this).apply {
            text = intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: "广播"
            textSize = 22f
            setPadding(0, 0, 0, dp(20))
            setTextAppearance(android.R.style.TextAppearance_Material_Headline)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        })
        content.addView(TextView(this).apply {
            text = intent.getStringExtra(EXTRA_MESSAGE).orEmpty()
            textSize = 16f
            setTextIsSelectable(true)
        })
        val close = android.widget.Button(this).apply {
            text = "关闭"
            setOnClickListener { finishAndRemoveTask() }
        }
        content.addView(close, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(24); gravity = Gravity.END })
        setContentView(ScrollView(this).apply { addView(content) })
    }

    override fun onDestroy() {
        handler.removeCallbacks(terminateSource)
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_TITLE = "heartbeat_title"
        private const val EXTRA_MESSAGE = "heartbeat_message"
        private const val EXTRA_EXIT = "heartbeat_exit"
        private const val EXTRA_SOURCE_PID = "heartbeat_source_pid"

        fun show(context: Context, title: String?, message: String?, exit: Boolean) {
            context.startActivity(Intent(context, HeartbeatBroadcastActivity::class.java).apply {
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_MESSAGE, message)
                putExtra(EXTRA_EXIT, exit)
                putExtra(EXTRA_SOURCE_PID, Process.myPid())
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            })
        }
    }
}
