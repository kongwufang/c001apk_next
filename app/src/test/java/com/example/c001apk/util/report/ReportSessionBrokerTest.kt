package com.example.c001apk.util.report

import org.junit.Assert.*
import org.junit.Test

class ReportSessionBrokerTest {
    @Test fun requestOnlyForPendingQueueWithoutValidBearerAndReuseAcrossEvents() {
        var elapsed = 1_000L
        val broker = ReportSessionBroker { elapsed }
        assertFalse(broker.needsSession(false))
        assertTrue(broker.needsSession(true))
        val session = ReportSession("secret", 86_500, 100)
        broker.accept(session)
        assertSame(session, broker.current())
        assertFalse(broker.needsSession(true))
        assertFalse(broker.needsSession(false))
        elapsed += 12 * 60 * 60 * 1000
        // No foreground/registration hook resets the independent bearer.
        assertSame(session, broker.current())
        assertFalse(broker.needsSession(true))
        elapsed = 1_000L + 86_400_000L - 5_000L
        assertNull(broker.current())
        assertFalse(broker.needsSession(false))
        assertTrue(broker.needsSession(true))
    }

    @Test fun unauthorizedInvalidatesOnlyTheBearerUsedByThatRequest() {
        val broker = ReportSessionBroker { 1_000 }
        val old = ReportSession("old", 200, 100)
        val fresh = ReportSession("fresh", 300, 100)
        broker.accept(old)
        broker.accept(fresh)
        broker.invalidate(old)
        assertSame(fresh, broker.current())
        broker.invalidate(fresh)
        assertTrue(broker.needsSession(true))
    }
}
