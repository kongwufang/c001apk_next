package com.example.c001apk.util.report

import org.junit.Assert.*
import org.junit.Test

class ReportQueueTest {
    @Test fun failureAndDiscardNeverKeepRetainedIdentifier() {
        for (result in listOf("failure", "discarded")) {
            val event = RotationReport.create(result, "OLD-RETAINED-SECRET", "generation_failed", 100)
            assertNull(event.szlmid)
            assertTrue(event.json().get("szlmid").isJsonNull)
            assertFalse(event.json().toString().contains("OLD-RETAINED-SECRET"))
            assertFalse(event.toString().contains("OLD-RETAINED-SECRET"))
        }
    }

    @Test fun successContainsOnlyExplicitNewIdAndStableUuidSurvivesRecovery() {
        val event = RotationReport.create("success", "NEW-SECRET", null, 100)
        val queue = ReportQueue().apply { add(event, 100) }
        val restored = ReportQueue().apply { restore(queue.encode(), 101) }
        assertEquals(event.eventId, restored.first()!!.eventId)
        assertEquals("NEW-SECRET", restored.first()!!.json().get("szlmid").asString)
        assertEquals("automatic", event.json().get("source").asString)
        assertFalse(event.toString().contains("NEW-SECRET"))
        restored.remove(event.eventId)
        assertEquals("[]", restored.encode())
    }

    @Test fun boundedQueueEvictsOldestAndExpiresAfterSevenDays() {
        val queue = ReportQueue()
        val first = RotationReport.create("failure", null, null, 100)
        queue.add(first, 100)
        repeat(100) { queue.add(RotationReport.create("failure", null, null, 100), 100) }
        assertEquals(100, queue.size)
        assertFalse(queue.encode().contains(first.eventId))
        queue.prune(100 + ReportQueue.TTL_SECONDS)
        assertEquals(0, queue.size)
        assertEquals("[]", queue.encode())
    }

    @Test fun invalidSuccessAndUnboundedDataAreRejectedAndReasonTextIsDropped() {
        assertThrows(IllegalArgumentException::class.java) { RotationReport.create("success", null, null, 100) }
        assertThrows(IllegalArgumentException::class.java) { RotationReport.create("success", "x".repeat(4097), null, 100) }
        assertThrows(IllegalArgumentException::class.java) { RotationReport.create("other", null, null, 100) }
        assertNull(RotationReport.create("failure", null, "Exception: secret ID", 100).reason)
        assertNull(RotationReport.create("failure", null, "OLD_RETAINED_ID", 100).reason)
        assertEquals("generation_failed", RotationReport.create("failure", null, "generation_failed", 100).reason)
    }

    @Test fun bearerValidatesTtlAndNeverAppearsInToString() {
        val session = ReportSession("r1.secret", 86_500, 100)
        assertEquals(86_400L, session.ttlSeconds)
        assertFalse(session.toString().contains("r1.secret"))
        assertThrows(IllegalArgumentException::class.java) { ReportSession("secret", 100, 100) }
        assertThrows(IllegalArgumentException::class.java) { ReportSession("secret", 86_501, 100) }
        assertThrows(IllegalArgumentException::class.java) { ReportSession("secret\r\n", 101, 100) }
    }
}
