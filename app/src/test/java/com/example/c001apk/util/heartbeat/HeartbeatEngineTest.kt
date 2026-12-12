package com.example.c001apk.util.heartbeat

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HeartbeatEngineTest {
    private fun registration(interval: Long = 30, retries: Long = 3, retryInterval: Long = 5) = Registration(
        HeartbeatProtocol.endpoint("https://other.example/heartbeat"), "first", 1_800_000_000,
        interval, retries, retryInterval,
    )

    private fun stop(token: String, id: String = "stop") = HeartbeatReply(token,
        commands = listOf(HeartbeatCommand(id, HeartbeatCommandType.OFFLINE)))

    private fun TestScope.engine(
        transport: HeartbeatTransport,
        onCommand: suspend (HeartbeatCommand) -> Unit = {},
        onNotices: suspend (String) -> Unit = {},
    ) = HeartbeatEngine(transport, onCommand, monotonicMillis = { testScheduler.currentTime }, onNotices = onNotices)

    @Test fun registersAndBeatsImmediatelyThenWaitsTheFullServerDay() = runTest {
        val fake = FakeTransport(registration(interval = 86400)) { testScheduler.currentTime }
        fake.onBeat = { _, n -> if (n == 1) HeartbeatReply("rotated") else stop("last") }
        val running = async { engine(fake).runForeground() }
        runCurrent()
        assertEquals(listOf(0L), fake.sent.map { it.at })
        advanceTimeBy(86_399_999)
        runCurrent()
        assertEquals(1, fake.sent.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(HeartbeatRunResult.OFFLINE, running.await())
        assertEquals(listOf(0L, 86_400_000L), fake.sent.map { it.at })
        assertEquals(listOf("first", "rotated"), fake.sent.map { it.token })
    }

    @Test fun zeroIntervalIsImmediateSequentialAwaitAndUsesEveryRotatedToken() = runTest {
        val fake = FakeTransport(registration(interval = 0)) { testScheduler.currentTime }
        fake.onBeat = { _, n ->
            delay(1)
            if (n == 3) stop("token-3") else HeartbeatReply("token-$n")
        }
        val running = async { engine(fake).runForeground() }
        advanceUntilIdle()
        assertEquals(HeartbeatRunResult.OFFLINE, running.await())
        assertEquals(listOf(0L, 1L, 2L), fake.sent.map { it.at })
        assertEquals(listOf("first", "token-1", "token-2"), fake.sent.map { it.token })
        assertEquals(1, fake.maxConcurrent)
    }

    @Test fun backgroundAndForegroundRetainRemainingDeadlineAndSession() = runTest {
        val fake = FakeTransport(registration(interval = 86400)) { testScheduler.currentTime }
        fake.onBeat = { _, n -> if (n == 1) HeartbeatReply("second") else stop("last") }
        val engine = engine(fake)
        val first = launch { engine.runForeground() }
        runCurrent()
        advanceTimeBy(10_000)
        first.cancelAndJoin()
        advanceTimeBy(20_000)
        val restarted = async { engine.runForeground() }
        runCurrent()
        assertEquals(1, fake.registrations)
        assertEquals(1, fake.sent.size)
        advanceTimeBy(86_369_999)
        runCurrent()
        assertEquals(1, fake.sent.size)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(HeartbeatRunResult.OFFLINE, restarted.await())
        assertEquals(86_400_000L, fake.sent.last().at)
        assertEquals("second", fake.sent.last().token)
    }

    @Test fun expiredTokenAfterLongBackgroundGets409AndImmediatelyRegistersAgain() = runTest {
        val initial = registration(interval = 10)
        val fake = FakeTransport(initial) { testScheduler.currentTime }
        fake.onRegister = { n -> if (n == 1) initial else initial.copy(requestId = "fresh-session") }
        fake.onBeat = { _, n -> when (n) {
            1 -> HeartbeatReply("second")
            2 -> HeartbeatReply(null, code = 409,
                commands = listOf(HeartbeatCommand("expired", HeartbeatCommandType.REGISTER)))
            else -> stop("last")
        } }
        val engine = engine(fake)
        val first = launch { engine.runForeground() }
        runCurrent()
        advanceTimeBy(1000)
        first.cancelAndJoin()
        advanceTimeBy(60_000)
        assertEquals(HeartbeatRunResult.OFFLINE, engine.runForeground())
        assertEquals(listOf(0L, 61_000L, 61_000L), fake.sent.map { it.at })
        assertEquals(listOf("first", "second", "fresh-session"), fake.sent.map { it.token })
        assertEquals(2, fake.registrations)
    }

    @Test fun bootstrapUsesInitialAttemptAndThreeFiveSecondRetriesThenStops() = runTest {
        val fake = FakeTransport(registration()) { testScheduler.currentTime }
        fake.onRegister = { throw IOException("unavailable") }
        val running = async { engine(fake).runForeground() }
        advanceUntilIdle()
        assertEquals(HeartbeatRunResult.RETRIES_EXHAUSTED, running.await())
        assertEquals(listOf(0L, 5000L, 10_000L, 15_000L), fake.registrationTimes)
        advanceTimeBy(3_600_000)
        runCurrent()
        assertEquals(4, fake.registrations)
        val restarted = async { engine(fake).runForeground() }
        advanceUntilIdle()
        assertEquals(HeartbeatRunResult.RETRIES_EXHAUSTED, restarted.await())
        assertEquals(8, fake.registrations)
    }

    @Test fun bootstrapRetryDefaultsAreConfigurableAndAllowZero() = runTest {
        val fake = FakeTransport(registration())
        fake.onRegister = { throw IOException() }
        val engine = HeartbeatEngine(fake, {}, bootstrapRetryCount = 0, bootstrapRetryIntervalSeconds = 0,
            monotonicMillis = { testScheduler.currentTime })
        assertEquals(HeartbeatRunResult.RETRIES_EXHAUSTED, engine.runForeground())
        assertEquals(1, fake.registrations)
    }

    @Test fun serverRetryPolicyIsExactAndExhaustionRetainsSessionAcrossForeground() = runTest {
        val fake = FakeTransport(registration(interval = 0, retries = 2, retryInterval = 7)) { testScheduler.currentTime }
        val engine = engine(fake)
        val running = async { engine.runForeground() }
        advanceUntilIdle()
        assertEquals(HeartbeatRunResult.RETRIES_EXHAUSTED, running.await())
        assertEquals(listOf(0L, 7000L, 14_000L), fake.sent.map { it.at })
        advanceTimeBy(100_000)
        runCurrent()
        assertEquals(3, fake.sent.size)
        fake.onBeat = { _, _ -> stop("recovered") }
        assertEquals(HeartbeatRunResult.OFFLINE, engine.runForeground())
        assertEquals(1, fake.registrations)
        assertEquals("first", fake.sent.last().token)
        assertEquals(114_000L, fake.sent.last().at)
    }

    @Test fun consumedTokenAfterLostReplyGets409ThenRegistersANewSession() = runTest {
        val initial = registration(interval = 0, retries = 3, retryInterval = 5)
        val fake = FakeTransport(initial) { testScheduler.currentTime }
        fake.onRegister = { n -> if (n == 1) initial else initial.copy(requestId = "new-session") }
        fake.onBeat = { _, n ->
            when (n) {
                1 -> HeartbeatReply("second")
                2 -> throw IOException("reply lost after remote token consumption")
                3 -> HeartbeatProtocol.parseHeartbeat("""{"code":409,"commands":[{"id":"consumed","type":"register"}]}""")
                else -> stop("last")
            }
        }
        val running = async { engine(fake).runForeground() }
        advanceUntilIdle()
        assertEquals(HeartbeatRunResult.OFFLINE, running.await())
        assertEquals(listOf("first", "second", "second", "new-session"), fake.sent.map { it.token })
        assertEquals(listOf(0L, 0L, 5000L, 5000L), fake.sent.map { it.at })
        assertEquals(listOf(0L, 5000L), fake.registrationTimes)
        assertEquals(2, fake.registrations)
    }

    @Test fun replyControlsApplyToTheVeryNextIntervalAndRetryWithoutClamps() = runTest {
        val fake = FakeTransport(registration(interval = 30)) { testScheduler.currentTime }
        fake.onBeat = { _, n ->
            if (n == 1) HeartbeatReply("second", intervalSeconds = 0, retryCount = 1, retryIntervalSeconds = 0)
            else throw IOException()
        }
        val running = async { engine(fake).runForeground() }
        advanceUntilIdle()
        assertEquals(HeartbeatRunResult.RETRIES_EXHAUSTED, running.await())
        assertEquals(listOf(0L, 0L, 0L), fake.sent.map { it.at })
        assertEquals(listOf("first", "second", "second"), fake.sent.map { it.token })
    }

    @Test fun malformedSuccessBodiesConsumeRetriesAndNeverAdvanceTheToken() = runTest {
        val fake = FakeTransport(registration(interval = 0, retries = 2, retryInterval = 1)) { testScheduler.currentTime }
        fake.onBeat = { _, _ -> HeartbeatProtocol.parseHeartbeat("""{"code":0,"requestid":"discard","interval":-1}""") }
        val running = async { engine(fake).runForeground() }
        advanceUntilIdle()
        assertEquals(HeartbeatRunResult.RETRIES_EXHAUSTED, running.await())
        assertEquals(listOf("first", "first", "first"), fake.sent.map { it.token })
        assertEquals(listOf(0L, 1000L, 2000L), fake.sent.map { it.at })
    }

    @Test fun registerCommandClearsSessionAndImmediatelyRegistersUsingLatestRetryPolicy() = runTest {
        val fake = FakeTransport(registration(interval = 86400, retries = 0)) { testScheduler.currentTime }
        fake.onRegister = { n -> if (n == 1) registration(interval = 86400, retries = 0) else throw IOException() }
        fake.onBeat = { _, _ -> HeartbeatProtocol.parseHeartbeat("""{"code":409,"retry_count":1,"retry_interval":2,"commands":[{"id":"r","type":"register"}]}""") }
        val seen = mutableListOf<HeartbeatCommandType>()
        val running = async { engine(fake, { seen += it.type }).runForeground() }
        advanceUntilIdle()
        assertEquals(HeartbeatRunResult.RETRIES_EXHAUSTED, running.await())
        assertEquals(listOf(HeartbeatCommandType.REGISTER), seen)
        assertEquals(listOf(0L, 0L, 2000L), fake.registrationTimes)
        assertEquals(1, fake.sent.size)
    }

    @Test fun successfulRegisterCommandReplacesEndpointAndToken() = runTest {
        val fake = FakeTransport(registration(interval = 86400))
        val replacement = registration(interval = 0).copy(
            endpoint = HeartbeatProtocol.endpoint("https://another.example/new"), requestId = "new-session")
        fake.onRegister = { n -> if (n == 1) registration(interval = 86400) else replacement }
        fake.onBeat = { _, n ->
            if (n == 1) HeartbeatReply(null, code = 409,
                commands = listOf(HeartbeatCommand("register", HeartbeatCommandType.REGISTER)))
            else stop("last")
        }
        assertEquals(HeartbeatRunResult.OFFLINE, engine(fake).runForeground())
        assertEquals(2, fake.registrations)
        assertEquals(listOf("other.example", "another.example"), fake.sent.map { it.endpoint.host })
        assertEquals(listOf("first", "new-session"), fake.sent.map { it.token })
    }

    @Test fun allUniqueCommandsAreDeliveredInOrderAndDeduplicatedAcrossReplies() = runTest {
        val fake = FakeTransport(registration(interval = 0))
        val commands = listOf(
            HeartbeatCommand("notice", HeartbeatCommandType.REFRESH_NOTICE),
            HeartbeatCommand("update", HeartbeatCommandType.CHECK_UPDATE),
            HeartbeatCommand("broadcast", HeartbeatCommandType.BROADCAST, "title", "message"),
        )
        fake.onBeat = { _, n -> HeartbeatReply("token-$n", commands =
            if (n == 1) commands + commands.first() else commands + HeartbeatCommand("off", HeartbeatCommandType.OFFLINE)) }
        val seen = mutableListOf<HeartbeatCommand>()
        assertEquals(HeartbeatRunResult.OFFLINE, engine(fake, { seen += it }).runForeground())
        assertEquals(commands + HeartbeatCommand("off", HeartbeatCommandType.OFFLINE), seen)
        assertEquals(listOf("first", "token-1"), fake.sent.map { it.token })
    }

    @Test fun offlineAndExitLatchAcrossRunsButANewEngineCanRegister() = runTest {
        for (type in listOf(HeartbeatCommandType.OFFLINE, HeartbeatCommandType.EXIT)) {
            val fake = FakeTransport(registration(interval = 0))
            fake.onBeat = { _, _ -> HeartbeatReply("last", commands = listOf(HeartbeatCommand("stop", type))) }
            val effects = mutableListOf<HeartbeatCommandType>()
            val engine = engine(fake, { effects += it.type })
            val expected = if (type == HeartbeatCommandType.EXIT) HeartbeatRunResult.EXIT else HeartbeatRunResult.OFFLINE
            assertEquals(expected, engine.runForeground())
            assertEquals(expected, engine.runForeground())
            assertEquals(1, fake.registrations)
            assertEquals(1, fake.sent.size)
            assertEquals(listOf(type), effects)
            assertEquals(expected, engine(fake).runForeground())
            assertEquals(2, fake.registrations)
        }
    }

    @Test fun pendingEffectsResumeAfterCancellationAndTokenWasAlreadyCommitted() = runTest {
        val fake = FakeTransport(registration(interval = 0))
        val gate = CompletableDeferred<Unit>()
        var callbacks = 0
        fake.onBeat = { _, n ->
            if (n == 1) HeartbeatReply("second", commands = listOf(
                HeartbeatCommand("notice", HeartbeatCommandType.REFRESH_NOTICE),
                HeartbeatCommand("broadcast", HeartbeatCommandType.BROADCAST)))
            else stop("last")
        }
        val seen = mutableListOf<String>()
        val engine = engine(fake, { command ->
            callbacks++
            if (callbacks == 1) gate.await()
            seen += command.id
        })
        val first = launch { engine.runForeground() }
        runCurrent()
        assertEquals(1, fake.sent.size)
        first.cancelAndJoin()
        gate.complete(Unit)
        assertEquals(HeartbeatRunResult.OFFLINE, engine.runForeground())
        assertEquals(listOf("notice", "broadcast", "stop"), seen)
        assertEquals(listOf("first", "second"), fake.sent.map { it.token })
    }

    @Test fun callbackFailuresDoNotRetryHttpAndNoticesAreDeliveredBeforeCommands() = runTest {
        val fake = FakeTransport(registration(interval = 0).copy(noticesJson = "[]"))
        fake.onBeat = { _, _ -> HeartbeatReply("next", commands = listOf(
            HeartbeatCommand("notice", HeartbeatCommandType.REFRESH_NOTICE),
            HeartbeatCommand("exit", HeartbeatCommandType.EXIT)), noticesJson = "[{\"title\":\"card\"}]") }
        val seen = mutableListOf<String>()
        val engine = engine(fake, { seen += it.id; throw IllegalStateException("UI unavailable") }, { seen += it })
        assertEquals(HeartbeatRunResult.EXIT, engine.runForeground())
        assertEquals(listOf("[]", "[{\"title\":\"card\"}]", "notice", "exit"), seen)
        assertEquals(1, fake.sent.size)
    }

    @Test fun cancellationReleasesMutexAndNeverOverlapsNetworkOperations() = runTest {
        val fake = FakeTransport(registration(interval = 0))
        var cancelled = false
        fake.onBeat = { _, n ->
            if (n == 1) try { awaitCancellation() } finally { cancelled = true }
            else stop("last")
        }
        val engine = engine(fake)
        val first = launch { engine.runForeground() }
        runCurrent()
        val waiting = async { engine.runForeground() }
        runCurrent()
        assertFalse(waiting.isCompleted)
        assertEquals(1, fake.sent.size)
        first.cancelAndJoin()
        runCurrent()
        assertTrue(cancelled)
        assertEquals(HeartbeatRunResult.OFFLINE, waiting.await())
        assertEquals(1, fake.maxConcurrent)
        assertEquals(1, fake.registrations)
        assertEquals(listOf("first", "first"), fake.sent.map { it.token })
    }

    @Test fun extremelyLongServerIntervalDoesNotOverflowIntoImmediateRequests() = runTest {
        val fake = FakeTransport(registration(interval = Long.MAX_VALUE))
        fake.onBeat = { _, _ -> HeartbeatReply("second") }
        val running = launch { engine(fake).runForeground() }
        runCurrent()
        advanceTimeBy(86_400_000)
        runCurrent()
        assertEquals(1, fake.sent.size)
        running.cancelAndJoin()
    }

    private data class SentBeat(val endpoint: HttpUrl, val token: String, val at: Long)

    private class FakeTransport(initial: Registration, private val now: () -> Long = { 0 }) : HeartbeatTransport {
        var registrations = 0
        val registrationTimes = mutableListOf<Long>()
        val sent = mutableListOf<SentBeat>()
        var onRegister: suspend (Int) -> Registration = { initial }
        var onBeat: suspend (String, Int) -> HeartbeatReply = { _, _ -> throw IOException("fixture failure") }
        var maxConcurrent = 0
        private var concurrent = 0

        override suspend fun register(): Registration {
            registrations++
            registrationTimes += now()
            return active { onRegister(registrations) }
        }

        override suspend fun beat(endpoint: HttpUrl, requestId: String): HeartbeatReply {
            sent += SentBeat(endpoint, requestId, now())
            return active { onBeat(requestId, sent.size) }
        }

        private suspend fun <T> active(block: suspend () -> T): T {
            concurrent++
            maxConcurrent = maxOf(maxConcurrent, concurrent)
            return try { block() } finally { concurrent-- }
        }
    }
}
