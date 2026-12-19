package com.example.c001apk.util.report

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ReportDeliveryTest {
    @Test fun allRetriesAreBoundedToThreeWithTwoFiveSecondDelays() = runBlocking {
        var sends = 0
        val delays = mutableListOf<Long>()
        assertEquals(ReportOutcome.RETRY, deliverReport({ sends++; ReportOutcome.RETRY }, { delays += it }))
        assertEquals(3, sends)
        assertEquals(listOf(5_000L, 5_000L), delays)
    }

    @Test fun unauthorizedStopsImmediatelyWithoutRetryOrDelay() = runBlocking {
        var sends = 0
        val delays = mutableListOf<Long>()
        assertEquals(ReportOutcome.UNAUTHORIZED, deliverReport({ sends++; ReportOutcome.UNAUTHORIZED }, { delays += it }))
        assertEquals(1, sends)
        assertTrue(delays.isEmpty())
    }

    @Test fun successOnThirdTryAcknowledgesOnlyOnce() = runBlocking {
        var sends = 0
        val delays = mutableListOf<Long>()
        assertEquals(ReportOutcome.SENT, deliverReport({
            sends++
            if (sends == 3) ReportOutcome.SENT else ReportOutcome.RETRY
        }, { delays += it }))
        assertEquals(3, sends)
        assertEquals(2, delays.size)
    }
}
