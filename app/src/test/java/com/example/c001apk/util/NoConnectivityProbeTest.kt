package com.example.c001apk.util

import java.io.IOException
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test

/** Removed probe must not silently return as an alternate connectivity verdict. */
class NoConnectivityProbeTest {
    @Test fun obsoleteGlobalProbeAndWebObserverAreNotPackaged() {
        for (name in listOf("MiuiConnectivityProbe", "NetworkHealth", "NetworkHealthWebViewClient")) {
            assertThrows(ClassNotFoundException::class.java) {
                Class.forName("com.example.c001apk.util.$name")
            }
        }
    }

    @Test fun actualHttpAndTransportFailuresStillReachCallersWithoutExtraProbeRequests() {
        MockWebServer().use { server ->
            val client = OkHttpClient.Builder().retryOnConnectionFailure(false).build()
            val request = Request.Builder().url(server.url("/actual-request")).build()
            server.enqueue(MockResponse().setResponseCode(503).setBody("unavailable"))
            client.newCall(request).execute().use {
                assertFalse(it.isSuccessful)
                assertEquals(503, it.code)
                assertEquals("unavailable", it.body!!.string())
            }
            assertEquals(1, server.requestCount)
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
            assertTrue(runCatching { client.newCall(request).execute().close() }.exceptionOrNull() is IOException)
            assertEquals(2, server.requestCount)
        }
    }
}
