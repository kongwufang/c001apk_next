package com.example.c001apk.util.report

import kotlinx.coroutines.delay

/** One finite delivery round. Lifecycle/heartbeat changes never reset its attempt budget. */
internal suspend fun deliverReport(
    send: suspend () -> ReportOutcome,
    pause: suspend (Long) -> Unit = { delay(it) },
): ReportOutcome {
    repeat(3) { attempt ->
        when (val outcome = send()) {
            ReportOutcome.SENT, ReportOutcome.UNAUTHORIZED -> return outcome
            ReportOutcome.RETRY -> if (attempt < 2) pause(5_000)
        }
    }
    return ReportOutcome.RETRY
}
