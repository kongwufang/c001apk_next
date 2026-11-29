package com.example.c001apk.util

import android.view.Menu
import com.example.c001apk.BuildConfig
import com.example.c001apk.R

/** Temporary debug-only same-window content comparison; never changes normal sharing. */
internal object ShareContentProbe {
    fun addTo(menu: Menu) {
        if (!BuildConfig.HTTP_LOG) return
        menu.add(Menu.NONE, R.id.shareProbeOfficial, Menu.NONE, "分享对照：官方链接")
        menu.add(Menu.NONE, R.id.shareProbeLegacy, Menu.NONE, "分享对照：10010旧域名")
        menu.add(Menu.NONE, R.id.shareProbePlain, Menu.NONE, "分享对照：普通文本")
    }

    fun content(itemId: Int, uid: String?): String? {
        if (!BuildConfig.HTTP_LOG) return null
        val official = CoolapkLinks.user(uid) ?: return null
        return when (itemId) {
            R.id.shareProbeOfficial -> official
            // Diagnostic payload only, never opened by this code or used for regular sharing.
            R.id.shareProbeLegacy -> official.replace("https://www.coolapk.com/", "https://www.coolapk1s.com/")
            R.id.shareProbePlain -> "c001apk system share animation test"
            else -> null
        }
    }
}
