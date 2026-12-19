package com.example.c001apk.util.report

/** Memory-only reusable lease, independent of heartbeat's rotating token and lifecycle. */
internal class ReportSessionBroker(private val monotonicMillis: () -> Long) {
    private class Lease(val session: ReportSession, val untilMillis: Long)
    @Volatile private var lease: Lease? = null

    fun current(): ReportSession? = lease?.takeIf { monotonicMillis() < it.untilMillis }?.session
    fun needsSession(pending: Boolean): Boolean = pending && current() == null
    @Synchronized fun accept(session: ReportSession) {
        // Server-relative TTL + monotonic passage tolerates local wall-clock skew.
        // Leave five seconds for transit before treating the bearer as expired.
        val ttlMillis = (session.ttlSeconds * 1000 - 5_000).coerceAtLeast(0)
        if (ttlMillis == 0L) return
        lease = Lease(session, monotonicMillis() + ttlMillis)
    }
    @Synchronized fun invalidate(session: ReportSession) {
        if (lease?.session === session) lease = null
    }
}
