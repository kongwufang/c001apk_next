package com.example.c001apk.view

import org.junit.Assert.*
import org.junit.Test

class FeedPhotoBadgeTest {
    @Test fun mixedCoverPhotosClassifyOnlyActualHdrSourceAcrossThumbnailVariants() {
        for (marker in listOf("hdr", "uhdr", "xhdr", "UHDR")) {
            assertEquals("HDR", FeedPhotoBadge.label("https://image.coolapk.com/feed/a-$marker@1440x3168.jpg.s.jpg?x=1#v"))
        }
        assertNull(FeedPhotoBadge.label("https://image.coolapk.com/feed/a@1440x3168.jpg"))
        assertNull(FeedPhotoBadge.label("https://image.coolapk.com/feed/a@1440x3168.jpg?name=-uhdr@1440x3168.jpg"))
        assertNull(FeedPhotoBadge.label("https://image.coolapk.com/feed/a@1440x3168.jpg#-hdr@10x10.jpg"))
    }

    @Test fun longWideAndGifMatchStrictOfficialThresholdsAndLiveUsesItsOwnControls() {
        assertEquals("GIF/长图", FeedPhotoBadge.label("https://image.coolapk.com/a@100x1000.GIF.s.jpg"))
        assertEquals("GIF", FeedPhotoBadge.label("https://image.coolapk.com/a@2000x100.GIF"))
        assertEquals("长图", FeedPhotoBadge.label("file:///a@100x1000.jpg"))
        assertEquals("宽图", FeedPhotoBadge.label("file:///a@1000x100.jpg"))
        assertNull(FeedPhotoBadge.label("https://image.coolapk.com/a@900x2200.jpg"))
        assertNull(FeedPhotoBadge.label("https://image.coolapk.com/a@2200x900.jpg"))
        assertNull(FeedPhotoBadge.label("https://image.coolapk.com/a-livepic-hdr@100x1000.jpg"))
    }

    @Test fun absentOrMalformedSizesCannotInventPhotoType() {
        for (url in listOf(null, "", "  ", "https://x/normal.jpg", "file:///a@0x999.jpg", "file:///a@999x0.jpg", "file:///a@x0.jpg")) {
            assertNull(FeedPhotoBadge.label(url))
        }
        assertEquals("GIF", FeedPhotoBadge.label("https://image.coolapk.com/unknown.GIF?x=1"))
        assertEquals("HDR", FeedPhotoBadge.label("https://image.coolapk.com/a-uhdr@100x1000.jpg"))
    }
}
