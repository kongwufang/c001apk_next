package com.example.c001apk.util

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class EndpointConfigTest {
    private val keys = listOf(
        "update" to "update/",
        "antoupdate" to "antoupdate/",
        "emojipack" to "emojipack/stable.json",
        "notice" to "notice/",
        "userverify" to "userverify/",
        "reliablelink" to "reliablelink/",
        "report" to "report/",
        "heartbeat" to "heartbeat_registration_endpoint/",
        "stats" to "stats.php",
    )

    private fun payload(host: String = "api.example.test"): JSONObject {
        val endpoints = JSONObject()
        for ((key, path) in keys) endpoints.put(key, "https://$host/$path")
        return JSONObject().put("code", 0).put("endpoints", endpoints)
    }

    @After fun reset() {
        EndpointConfig.setCurrentForTest(null)
    }

    @Test fun parsesAllNineEndpointsAndCollectsTheirHosts() {
        val urls = EndpointConfig.parseConfig(payload().toString())!!
        assertEquals("https://api.example.test/update/", urls.update)
        assertEquals("https://api.example.test/antoupdate/", urls.antoupdate)
        assertEquals("https://api.example.test/emojipack/stable.json", urls.emojipack)
        assertEquals("https://api.example.test/notice/", urls.notice)
        assertEquals("https://api.example.test/userverify/", urls.userverify)
        assertEquals("https://api.example.test/reliablelink/", urls.reliablelink)
        assertEquals("https://api.example.test/report/", urls.report)
        assertEquals("https://api.example.test/heartbeat_registration_endpoint/", urls.heartbeat)
        assertEquals("https://api.example.test/stats.php", urls.stats)
        assertEquals(setOf("api.example.test"), urls.hosts)
    }

    @Test fun rejectsTheWholeConfigWhenAnyFieldIsMissing() {
        for ((key, _) in keys) {
            val obj = payload()
            obj.getJSONObject("endpoints").remove(key)
            assertNull("missing $key", EndpointConfig.parseConfig(obj.toString()))
        }
        assertNull(EndpointConfig.parseConfig(null))
        assertNull(EndpointConfig.parseConfig(""))
        assertNull(EndpointConfig.parseConfig("not json"))
        assertNull(EndpointConfig.parseConfig(JSONObject().put("endpoints", payload().getJSONObject("endpoints")).toString()))
        val badCode = payload().put("code", 1)
        assertNull(EndpointConfig.parseConfig(badCode.toString()))
    }

    @Test fun rejectsNonHttpsAndAmbiguousUrls() {
        for (bad in listOf(
            "http://api.example.test/update/",
            "https://user:password@api.example.test/update/",
            "https://api.example.test/update/#fragment",
            "ftp://api.example.test/update/",
            "not a url",
        )) {
            val obj = payload()
            obj.getJSONObject("endpoints").put("update", bad)
            assertNull(bad, EndpointConfig.parseConfig(obj.toString()))
        }
    }

    @Test fun currentConfigDrivesTheDynamicUrlsAndFirstPartyHosts() {
        val before = EndpointConfig.current()
        assertTrue(before.update.startsWith("https://service.houlangs.cn/c001apk/"))
        assertTrue(EndpointConfig.isFirstPartyHost("service.houlangs.cn"))
        assertFalse(EndpointConfig.isFirstPartyHost("api.example.test"))

        val parsed = EndpointConfig.parseConfig(payload().toString())!!
        EndpointConfig.setCurrentForTest(parsed)
        assertEquals(parsed, EndpointConfig.current())
        assertTrue(EndpointConfig.isFirstPartyHost("api.example.test"))
        assertTrue(EndpointConfig.isFirstPartyHost("sub.api.example.test"))
        // bootstrap host remains first-party so the config itself can always be fetched
        assertTrue(EndpointConfig.isFirstPartyHost("service.houlangs.cn"))
        assertFalse(EndpointConfig.isFirstPartyHost("evilapi.example.test"))
        assertFalse(EndpointConfig.isFirstPartyHost("api.example.test.example.org"))
    }

    @Test fun linkGuardTrustsConfiguredFirstPartyHostWithoutCloudListChange() {
        assertTrue(LinkGuard.isTrusted("https://service.houlangs.cn/c001apk/stats.php"))
        EndpointConfig.setCurrentForTest(EndpointConfig.parseConfig(payload().toString()))
        assertTrue(LinkGuard.isTrusted("https://api.example.test/stats.php"))
        assertFalse(LinkGuard.isTrusted("https://api.example.test.example.org/stats.php"))
    }
}
