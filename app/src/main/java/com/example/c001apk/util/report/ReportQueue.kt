package com.example.c001apk.util.report

import com.google.gson.JsonArray
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.UUID

/** Immutable wire event; no generated toString exposing the identifier. */
class RotationReport private constructor(
    val eventId: String,
    val occurredAt: Long,
    val result: String,
    val szlmid: String?,
    val reason: String?,
) {
    fun json(): JsonObject = JsonObject().apply {
        addProperty("event_id", eventId)
        addProperty("occurred_at", occurredAt)
        addProperty("result", result)
        add("szlmid", szlmid?.let { com.google.gson.JsonPrimitive(it) } ?: JsonNull.INSTANCE)
        addProperty("source", "automatic")
        reason?.let { addProperty("reason", it) }
    }
    override fun toString() = "RotationReport(result=$result, szlmid=<redacted>)"

    companion object {
        fun create(result: String, szlmid: String?, reason: String?, now: Long): RotationReport {
            require(result in setOf("success", "failure", "discarded"))
            require(now >= 0)
            if (result == "success") require(!szlmid.isNullOrBlank() && szlmid.toByteArray(Charsets.UTF_8).size <= 4096)
            // Never retain an old ID in a failed or discarded event. Reasons are fixed
            // machine codes only: exception text might itself contain sensitive data.
            val safeReason = reason?.takeIf { it in setOf("generation_failed", "superseded", "refresh_disabled") }
            return RotationReport(UUID.randomUUID().toString(), now, result,
                szlmid.takeIf { result == "success" }, safeReason)
        }

        internal fun restore(o: JsonObject): RotationReport {
            val id = o.get("event_id").asString
            require(UUID.fromString(id).toString() == id)
            val result = o.get("result").asString
            val value = o.get("szlmid")?.takeUnless { it.isJsonNull }?.asString
            val event = create(result, value, o.get("reason")?.asString, o.get("occurred_at").asLong)
            return RotationReport(id, event.occurredAt, event.result, event.szlmid, event.reason)
        }
    }
}

/** Caller serializes access and persists every mutation before sending. */
internal class ReportQueue {
    private val events = ArrayList<RotationReport>()
    val size: Int get() = events.size
    fun first(): RotationReport? = events.firstOrNull()
    fun prune(now: Long) {
        events.removeAll { it.occurredAt > now || now - it.occurredAt >= TTL_SECONDS }
        while (events.size > MAX_EVENTS) events.removeAt(0)
    }
    fun add(event: RotationReport, now: Long) {
        events.add(event)
        prune(now)
    }
    fun remove(id: String) { events.removeAll { it.eventId == id } }
    fun nextExpiry(): Long? = events.minOfOrNull { it.occurredAt + TTL_SECONDS }
    fun encode(): String = JsonArray().apply { events.forEach { add(it.json()) } }.toString()
    fun restore(text: String, now: Long) {
        events.clear()
        require(text.toByteArray(Charsets.UTF_8).size <= MAX_FILE_BYTES)
        val array = JsonParser.parseString(text).asJsonArray
        require(array.size() <= MAX_EVENTS)
        array.forEach { element ->
            runCatching { RotationReport.restore(element.asJsonObject) }.getOrNull()?.let { event ->
                if (events.none { it.eventId == event.eventId }) events.add(event)
            }
        }
        prune(now)
    }
    companion object {
        const val MAX_EVENTS = 100
        const val TTL_SECONDS = 7 * 24 * 60 * 60L
        const val MAX_FILE_BYTES = 3 * 1024 * 1024
    }
}
