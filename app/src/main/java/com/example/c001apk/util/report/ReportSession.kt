package com.example.c001apk.util.report

/** Separate reusable bearer, never a heartbeat requestid; intentionally redacted. */
class ReportSession(val token: String, val expiresAtSeconds: Long, val serverTimeSeconds: Long) {
    init {
        require(token.length in 1..4096 && token.all { it.code in 0x21..0x7e })
        require(serverTimeSeconds >= 0 && expiresAtSeconds > serverTimeSeconds)
        require(expiresAtSeconds - serverTimeSeconds <= 24 * 60 * 60)
    }
    val ttlSeconds: Long get() = expiresAtSeconds - serverTimeSeconds
    override fun toString() = "ReportSession(token=<redacted>)"
}
