package com.example.c001apk.util

import org.junit.Assert.*
import org.junit.Test

class ImageMenuItemsTest {
    @Test fun disabledLiveKeepsSaveAndEnableButRemovesReplayAndClose() {
        val items = ImageMenuItems.build(live = true, enabled = false)
        assertFalse(items.any { it.action == ImageMenuItems.Action.REPLAY || it.title == "重新播放" })
        assertEquals("开启实况", items.single { it.action == ImageMenuItems.Action.TOGGLE_LIVE }.title)
        assertTrue(items.any { it.action == ImageMenuItems.Action.SAVE_LIVE })
        assertFalse(items.any { it.title == "关闭实况" })
        assertEquals(ImageMenuItems.Action.TOGGLE_LIVE, items.last().action)
    }
    @Test fun enabledLiveOffersReplayAndActionsNeverDependOnRowNumber() {
        val items = ImageMenuItems.build(live = true, enabled = true)
        assertEquals("重新播放", items.single { it.action == ImageMenuItems.Action.REPLAY }.title)
        assertEquals("关闭实况", items.single { it.action == ImageMenuItems.Action.TOGGLE_LIVE }.title)
        for (enabled in listOf(true, false)) {
            assertEquals(listOf(ImageMenuItems.Action.SAVE, ImageMenuItems.Action.SAVE_ALL,
                ImageMenuItems.Action.SHARE, ImageMenuItems.Action.COPY),
                ImageMenuItems.build(false, enabled).map { it.action })
        }
    }
}
