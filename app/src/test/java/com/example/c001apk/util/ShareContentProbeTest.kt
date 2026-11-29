package com.example.c001apk.util

import com.example.c001apk.BuildConfig
import com.example.c001apk.R
import org.junit.Assert.*
import org.junit.Test

class ShareContentProbeTest {
    @Test fun eachContentVariantChangesOnlyTextAndNeverNormalCanonicalBuilder() {
        if (!BuildConfig.HTTP_LOG) {
            assertNull(ShareContentProbe.content(R.id.shareProbePlain, "123"))
            return
        }
        assertEquals("https://www.coolapk.com/u/123", ShareContentProbe.content(R.id.shareProbeOfficial, "123"))
        assertEquals("https://www.coolapk1s.com/u/123", ShareContentProbe.content(R.id.shareProbeLegacy, "123"))
        assertEquals("c001apk system share animation test", ShareContentProbe.content(R.id.shareProbePlain, "123"))
        assertEquals("https://www.coolapk.com/u/123", CoolapkLinks.user("123"))
        assertNull(ShareContentProbe.content(R.id.shareProbeLegacy, "123/path"))
        assertNull(ShareContentProbe.content(-1, "123"))
    }
}
