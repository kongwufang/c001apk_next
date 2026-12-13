package com.example.c001apk.util.heartbeat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HeartbeatProtocolTest {
    private fun registration(
        endpoint: String = "https://edge.other.example:8443/beat?region=west",
        interval: String = "30",
    ) = """{"code":0,"time":1800000000,"endpoint":"$endpoint","requestid":"secret-register","interval":$interval,"retry_count":3,"retry_interval":5}"""

    @Test fun registrationUsesAnArbitraryHttpsHostAndAllServerControls() {
        val reply = HeartbeatProtocol.parseRegistration(registration(interval = "86400"))
        assertEquals("edge.other.example", reply.endpoint.host)
        assertEquals(8443, reply.endpoint.port)
        assertEquals("region=west", reply.endpoint.query)
        assertEquals(1_800_000_000L, reply.time)
        assertEquals(86400L, reply.intervalSeconds)
        assertEquals(3L, reply.retryCount)
        assertEquals(5L, reply.retryIntervalSeconds)
        assertEquals(0L, HeartbeatProtocol.parseRegistration(registration(interval = "0")).intervalSeconds)
        assertEquals(Long.MAX_VALUE, HeartbeatProtocol.parseRegistration(registration(interval = "${Long.MAX_VALUE}")).intervalSeconds)
        assertEquals(Long.MAX_VALUE, HeartbeatProtocol.milliseconds(Long.MAX_VALUE))
        assertEquals(86_400_000L, HeartbeatProtocol.milliseconds(86400))
    }

    @Test fun registrationRejectsMissingFieldsWrongTypesAndUnsafeEndpoints() {
        for (body in listOf(
            "{}",
            registration().replace("\"time\":1800000000,", ""),
            registration().replace("\"retry_count\":3,", ""),
            registration(interval = "-1"),
            registration(interval = "\"30\""),
            registration(interval = "1.5"),
            registration(interval = "9223372036854775808"),
            registration("http://edge.example/beat"),
            registration("//edge.example/beat"),
            registration("https://user:pass@edge.example/beat"),
            registration("https://@edge.example/beat"),
            registration("https://edge.example/beat#"),
            registration("https://edge.example/beat#token"),
        )) assertThrows(body, HeartbeatProtocolException::class.java) { HeartbeatProtocol.parseRegistration(body) }
    }

    @Test fun minimalReplyRotatesTokenWithoutResettingOptionalConfiguration() {
        val reply = HeartbeatProtocol.parseHeartbeat("""{"code":0,"requestid":"next"}""")
        assertEquals("next", reply.requestId)
        assertNull(reply.intervalSeconds)
        assertNull(reply.retryCount)
        assertNull(reply.retryIntervalSeconds)
        assertTrue(reply.commands.isEmpty())
    }

    @Test fun acceptsOnlyTheSixDeclaredCommandsAndPreservesTheirOrderAndContent() {
        val reply = HeartbeatProtocol.parseHeartbeat("""{"code":0,"requestid":"next","interval":0,"retry_count":0,"retry_interval":0,"commands":[{"id":"a","type":"refresh_notice"},{"id":"b","type":"check_update"},{"id":"c","type":"broadcast","title":"公告","message":"正文"},{"id":"d","type":"register"},{"id":"e","type":"offline"},{"id":"f","type":"exit"}]}""")
        assertEquals(0L, reply.intervalSeconds)
        assertEquals(0L, reply.retryCount)
        assertEquals(0L, reply.retryIntervalSeconds)
        assertEquals(listOf("a", "b", "c", "d", "e", "f"), reply.commands.map { it.id })
        assertEquals("公告", reply.commands[2].title)
        assertEquals("正文", reply.commands[2].message)
    }

    @Test fun registrationChallengeDoesNotNeedANextToken() {
        val reply = HeartbeatProtocol.parseHeartbeat("""{"code":409,"commands":[{"id":"register-1","type":"register"}]}""")
        assertNull(reply.requestId)
        assertEquals(409, reply.code)
        assertEquals(HeartbeatCommandType.REGISTER, reply.commands.single().type)
        assertNull(HeartbeatProtocol.parseHeartbeat("""{"code":0,"commands":[{"id":"r","type":"register"}]}""").requestId)
    }

    @Test fun malformedOrUnknownControlDataFailsInsteadOfAdvancingTheToken() {
        for (body in listOf(
            "not json",
            "[]",
            "{code:0,requestid:'next'}",
            """{"code":0,"requestid":"next"} trailing""",
            """{"code":0,"code":0,"requestid":"next"}""",
            """{"code":0,/*comment*/"requestid":"next"}""",
            """{"code":0}""",
            """{"code":403,"requestid":"next"}""",
            """{"code":409,"requestid":"next"}""",
            """{"code":"0","requestid":"next"}""",
            """{"code":0,"requestid":null}""",
            """{"code":0,"requestid":""}""",
            """{"code":0,"requestid":"secret\nheader"}""",
            """{"code":0,"requestid":"next","interval":-1}""",
            """{"code":0,"requestid":"next","retry_count":-1}""",
            """{"code":0,"requestid":"next","retry_interval":null}""",
            """{"code":0,"requestid":"next","commands":{}}""",
            """{"code":0,"requestid":"next","commands":[{"type":"offline"}]}""",
            """{"code":0,"requestid":"next","commands":[{"id":"x","type":"shell","message":"run"}]}""",
        )) assertThrows(body, HeartbeatProtocolException::class.java) { HeartbeatProtocol.parseHeartbeat(body) }
    }

    @Test fun legacyNoticesStayAvailableToTheHostWithoutCouplingToAndroidJson() {
        val reply = HeartbeatProtocol.parseHeartbeat("""{"code":0,"requestid":"next","notices":[{"title":"card","body":"message"}]}""")
        assertEquals("""[{"title":"card","body":"message"}]""", reply.noticesJson)
        val initial = HeartbeatProtocol.parseRegistration(registration().dropLast(1) + ",\"notices\":[]}")
        assertEquals("[]", initial.noticesJson)
    }

    @Test fun modelAndErrorStringsDoNotExposeTokensOrRawInput() {
        val registration = HeartbeatProtocol.parseRegistration(registration())
        val reply = HeartbeatProtocol.parseHeartbeat("""{"code":0,"requestid":"secret-next"}""")
        assertFalse(registration.toString().contains("secret-register"))
        assertFalse(reply.toString().contains("secret-next"))
        val error = assertThrows(HeartbeatProtocolException::class.java) {
            HeartbeatProtocol.parseHeartbeat("""{"code":0,"requestid":"secret-next","interval":"broken-secret"}""")
        }
        assertFalse(error.toString().contains("secret"))
        assertNull(error.cause)
    }
}
