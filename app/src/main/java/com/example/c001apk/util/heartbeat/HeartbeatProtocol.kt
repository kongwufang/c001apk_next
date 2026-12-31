package com.example.c001apk.util.heartbeat

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.IOException
import java.io.StringReader
import java.net.URI
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import com.example.c001apk.util.EndpointConfig
import com.example.c001apk.util.report.ReportSession

interface HeartbeatTransport {
    suspend fun register(): Registration
    suspend fun beat(endpoint: HttpUrl, requestId: String): HeartbeatReply
}

data class Registration(
    val endpoint: HttpUrl,
    val requestId: String,
    val time: Long,
    val intervalSeconds: Long = 30,
    val retryCount: Long = 3,
    val retryIntervalSeconds: Long = 5,
    val noticesJson: String? = null,
) {
    init {
        HeartbeatProtocol.requireEndpoint(endpoint)
        HeartbeatProtocol.requireRequestId(requestId)
        require(time >= 0 && intervalSeconds >= 0 && retryCount >= 0 && retryIntervalSeconds >= 0)
    }

    override fun toString(): String = "Registration(requestId=<redacted>)"
}

enum class HeartbeatCommandType(val wireName: String) {
    REGISTER("register"),
    OFFLINE("offline"),
    REFRESH_NOTICE("refresh_notice"),
    CHECK_UPDATE("check_update"),
    BROADCAST("broadcast"),
    EXIT("exit"),
    SET_SZLMID("set_szlmid"),
}

data class HeartbeatCommand(
    val id: String,
    val type: HeartbeatCommandType,
    val title: String? = null,
    val message: String? = null,
    val szlmid: String? = null,
) {
    init {
        require(id.isNotBlank())
        if (type == HeartbeatCommandType.SET_SZLMID) {
            require(isValidSzlmId(szlmid)) { "Invalid heartbeat identifier command" }
        } else require(szlmid == null) { "Unexpected heartbeat identifier field" }
    }

    override fun toString(): String = "HeartbeatCommand(type=$type, szlmid=<redacted>)"

    companion object {
        fun isValidSzlmId(value: String?): Boolean = !value.isNullOrEmpty() && value.length <= 4096 &&
            value.all { it.code in 0x21..0x7e && it != ';' }
    }
}

data class HeartbeatReply(
    val requestId: String?,
    val intervalSeconds: Long? = null,
    val retryCount: Long? = null,
    val retryIntervalSeconds: Long? = null,
    val commands: List<HeartbeatCommand> = emptyList(),
    val code: Int = 0,
    val noticesJson: String? = null,
) {
    init {
        requestId?.let(HeartbeatProtocol::requireRequestId)
        require(intervalSeconds == null || intervalSeconds >= 0)
        require(retryCount == null || retryCount >= 0)
        require(retryIntervalSeconds == null || retryIntervalSeconds >= 0)
        require(code == 0 || code == 409)
        require(code != 409 || commands.any { it.type == HeartbeatCommandType.REGISTER })
        require(requestId != null || commands.any { it.type == HeartbeatCommandType.REGISTER })
    }

    override fun toString(): String = "HeartbeatReply(code=$code, requestId=<redacted>, commands=${commands.size})"
}

/** Messages deliberately exclude response bodies, URLs, and rotating tokens. */
class HeartbeatProtocolException(message: String) : IOException(message)

object HeartbeatProtocol {
    val REGISTER_URL: String get() = EndpointConfig.current().heartbeat
    const val MAX_BODY_BYTES = 256 * 1024

    fun parseRegistration(body: String): Registration = parseSafely {
        val root = root(body)
        if (root.requiredLong("code") != 0L) invalid("Registration rejected")
        Registration(
            endpoint = endpoint(root.requiredString("endpoint")),
            requestId = root.requiredString("requestid").also(::requireRequestId),
            time = root.requiredLong("time"),
            intervalSeconds = root.requiredLong("interval"),
            retryCount = root.requiredLong("retry_count"),
            retryIntervalSeconds = root.requiredLong("retry_interval"),
            noticesJson = root.notices(),
        )
    }

    fun parseHeartbeat(body: String): HeartbeatReply = parseSafely {
        val root = root(body)
        val code = root.requiredLong("code")
        if (code != 0L && code != 409L) invalid("Heartbeat rejected")
        val commands = root.commands()
        val registrationRequested = commands.any { it.type == HeartbeatCommandType.REGISTER }
        if (code == 409L && !registrationRequested) invalid("Missing registration command")
        val requestId = if (root.has("requestid")) {
            root.requiredString("requestid").also(::requireRequestId)
        } else {
            if (!registrationRequested) invalid("Missing heartbeat token")
            null
        }
        HeartbeatReply(
            requestId = requestId,
            intervalSeconds = root.optionalLong("interval"),
            retryCount = root.optionalLong("retry_count"),
            retryIntervalSeconds = root.optionalLong("retry_interval"),
            commands = commands,
            code = code.toInt(),
            noticesJson = root.notices(),
        )
    }

    /** Optional capability: a malformed/expired pair must not reject a valid heartbeat. */
    fun parseReportSession(body: String): ReportSession? = runCatching {
        val root = root(body)
        val token = root.requiredString("session")
        val expires = root.requiredLong("session_expires_at")
        val time = root.requiredLong("time")
        ReportSession(token, expires, time)
    }.getOrNull()

    fun endpoint(value: String): HttpUrl = parseSafely {
        // Check the original URI too: HttpUrl normalizes an empty userinfo component away.
        val uri = URI(value)
        if (!uri.isAbsolute || !uri.scheme.equals("https", ignoreCase = true) ||
            uri.rawAuthority.isNullOrEmpty() || uri.rawUserInfo != null || uri.rawFragment != null
        ) invalid("Invalid heartbeat endpoint")
        val url = value.toHttpUrlOrNull() ?: invalid("Invalid heartbeat endpoint")
        requireEndpoint(url)
        url
    }

    internal fun requireEndpoint(endpoint: HttpUrl) {
        require(endpoint.isHttps && endpoint.host.isNotEmpty() && endpoint.username.isEmpty() &&
            endpoint.password.isEmpty() && endpoint.fragment == null && endpoint.toUri().rawUserInfo == null
        ) { "Invalid heartbeat endpoint" }
    }

    internal fun requireRequestId(requestId: String) {
        require(requestId.isNotBlank() && requestId.all { it.code in 0x21..0x7e }) {
            "Invalid heartbeat token"
        }
    }

    /** Preserve every nonnegative server value; saturate only when milliseconds cannot fit. */
    internal fun milliseconds(seconds: Long): Long {
        require(seconds >= 0)
        return if (seconds > Long.MAX_VALUE / 1000) Long.MAX_VALUE else seconds * 1000
    }

    private fun root(body: String): JsonObject {
        if (body.length > MAX_BODY_BYTES) invalid("Heartbeat response too large")
        val reader = JsonReader(StringReader(body)).apply { isLenient = false }
        return reader.use {
            val element = readValue(it, 0)
            if (it.peek() != JsonToken.END_DOCUMENT || !element.isJsonObject) {
                invalid("Invalid heartbeat response")
            }
            element.asJsonObject
        }
    }

    // Read strictly instead of Gson's lenient JsonParser (comments, NaN, or duplicate fields
    // must not become a successful response and advance the rotating token).
    private fun readValue(reader: JsonReader, depth: Int): JsonElement {
        if (depth > 32) invalid("Heartbeat response nesting too deep")
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> JsonObject().apply {
                reader.beginObject()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    if (has(name)) invalid("Duplicate heartbeat field")
                    add(name, readValue(reader, depth + 1))
                }
                reader.endObject()
            }
            JsonToken.BEGIN_ARRAY -> JsonArray().apply {
                reader.beginArray()
                while (reader.hasNext()) add(readValue(reader, depth + 1))
                reader.endArray()
            }
            JsonToken.STRING -> JsonPrimitive(reader.nextString())
            JsonToken.NUMBER -> JsonPrimitive(reader.nextString().toBigDecimal())
            JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
            JsonToken.NULL -> { reader.nextNull(); JsonNull.INSTANCE }
            else -> invalid("Invalid heartbeat response")
        }
    }

    private fun JsonObject.requiredString(name: String): String {
        val value = get(name) ?: invalid("Missing heartbeat field")
        if (!value.isJsonPrimitive || !value.asJsonPrimitive.isString) invalid("Invalid heartbeat field")
        return value.asString
    }

    private fun JsonObject.requiredLong(name: String): Long {
        val value = get(name) ?: invalid("Missing heartbeat number")
        if (!value.isJsonPrimitive || !value.asJsonPrimitive.isNumber) invalid("Invalid heartbeat number")
        return try {
            value.asBigDecimal.longValueExact().also { if (it < 0) invalid("Negative heartbeat number") }
        } catch (_: ArithmeticException) {
            invalid("Invalid heartbeat number")
        }
    }

    private fun JsonObject.optionalLong(name: String): Long? = if (has(name)) requiredLong(name) else null

    private fun JsonObject.optionalString(name: String): String? = if (has(name)) requiredString(name) else null

    private fun JsonObject.commands(): List<HeartbeatCommand> {
        if (!has("commands")) return emptyList()
        val array = get("commands")
        if (!array.isJsonArray) invalid("Invalid heartbeat commands")
        return array.asJsonArray.map { value ->
            if (!value.isJsonObject) invalid("Invalid heartbeat command")
            val item = value.asJsonObject
            val type = item.requiredString("type")
            HeartbeatCommand(
                id = item.requiredString("id"),
                type = HeartbeatCommandType.entries.firstOrNull { it.wireName == type }
                    ?: invalid("Unknown heartbeat command"),
                title = item.optionalString("title"),
                message = item.optionalString("message"),
                szlmid = item.optionalString("szlmid"),
            )
        }
    }

    private fun JsonObject.notices(): String? {
        if (!has("notices")) return null
        val value = get("notices")
        if (!value.isJsonArray) invalid("Invalid heartbeat notices")
        return value.toString()
    }

    private inline fun <T> parseSafely(block: () -> T): T = try {
        block()
    } catch (e: HeartbeatProtocolException) {
        throw e
    } catch (_: Exception) {
        // Do not retain a parser exception as cause: it can include the input/token.
        invalid("Invalid heartbeat response")
    }

    private fun invalid(message: String): Nothing = throw HeartbeatProtocolException(message)
}
