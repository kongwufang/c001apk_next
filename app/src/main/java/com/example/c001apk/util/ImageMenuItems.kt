package com.example.c001apk.util

/** Stable actions prevent optional live-photo rows from shifting index-based dispatch. */
internal object ImageMenuItems {
    enum class Action { SAVE, SAVE_ALL, SHARE, COPY, SAVE_LIVE, REPLAY, TOGGLE_LIVE }
    data class Item(val action: Action, val title: String)
    fun build(live: Boolean, enabled: Boolean): List<Item> = buildList {
        add(Item(Action.SAVE, "保存图片"))
        add(Item(Action.SAVE_ALL, "保存全部图片"))
        add(Item(Action.SHARE, "图片分享"))
        add(Item(Action.COPY, "复制图片地址"))
        if (live) {
            add(Item(Action.SAVE_LIVE, "保存实况照片（封面和视频）"))
            if (enabled) add(Item(Action.REPLAY, "重新播放"))
            add(Item(Action.TOGGLE_LIVE, if (enabled) "关闭实况" else "开启实况"))
        }
    }
}
