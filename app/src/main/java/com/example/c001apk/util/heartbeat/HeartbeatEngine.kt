package com.example.c001apk.util.heartbeat

import java.util.ArrayDeque
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield

enum class HeartbeatRunResult { RETRIES_EXHAUSTED, OFFLINE, EXIT }

/**
 * Own one instance for the process. The host launches runForeground in its foreground Job
 * and cancels that Job on background; cancellation also cancels an in-flight HTTP call.
 * Session, token, deduplication, and monotonic deadlines survive that cancellation.
 *
 * Exhaustion ends this run. The next foreground run gets a new retry budget and reuses
 * the last session/token, including after a lost reply. Only a register command clears it.
 * OFFLINE and EXIT are process-lifetime latches; create a new engine after process restart.
 * Callbacks run sequentially in the caller's context; the host selects Main for UI effects.
 */
class HeartbeatEngine(
    private val transport: HeartbeatTransport,
    private val onCommand: suspend (HeartbeatCommand) -> Unit,
    private val bootstrapRetryCount: Long = 3,
    private val bootstrapRetryIntervalSeconds: Long = 5,
    private val monotonicMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    private val onNotices: suspend (String) -> Unit = {},
) {
    init { require(bootstrapRetryCount >= 0 && bootstrapRetryIntervalSeconds >= 0) }

    private val foregroundMutex = Mutex()
    private var session: Registration? = null
    private var due: Wait? = null
    private var stopped: HeartbeatRunResult? = null
    private var retryCount = bootstrapRetryCount
    private var retryIntervalSeconds = bootstrapRetryIntervalSeconds
    private val commandIds = HashSet<String>()
    private val effects = ArrayDeque<Effect>()

    suspend fun runForeground(): HeartbeatRunResult = foregroundMutex.withLock {
        var failures = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            deliverEffects()
            stopped?.let { return@withLock it }
            awaitDue()
            val currentSession = session
            val result = try {
                if (currentSession == null) {
                    Exchange.Registered(transport.register())
                } else {
                    Exchange.Beat(transport.beat(currentSession.endpoint, currentSession.requestId))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (failures >= retryCount) {
                    due = null
                    return@withLock HeartbeatRunResult.RETRIES_EXHAUSTED
                }
                failures++ // Cannot overflow: failures < retryCount <= Long.MAX_VALUE.
                schedule(retryIntervalSeconds)
                yield()
                continue
            }
            failures = 0
            when (result) {
                is Exchange.Registered -> acceptRegistration(result.registration)
                is Exchange.Beat -> acceptReply(result.reply)
            }
            // interval=0 still awaits each request and cooperates with cancellation.
            yield()
        }
        @Suppress("UNREACHABLE_CODE")
        HeartbeatRunResult.RETRIES_EXHAUSTED
    }

    private fun acceptRegistration(registration: Registration) {
        session = registration
        retryCount = registration.retryCount
        retryIntervalSeconds = registration.retryIntervalSeconds
        due = null // Registration is followed immediately by the first heartbeat.
        registration.noticesJson?.let { effects.addLast(Effect.Notices(it)) }
    }

    private fun acceptReply(reply: HeartbeatReply) {
        val previous = checkNotNull(session)
        // Commit every rotating token and control field before any suspending effect.
        val updated = previous.copy(
            requestId = reply.requestId ?: previous.requestId,
            intervalSeconds = reply.intervalSeconds ?: previous.intervalSeconds,
            retryCount = reply.retryCount ?: previous.retryCount,
            retryIntervalSeconds = reply.retryIntervalSeconds ?: previous.retryIntervalSeconds,
        )
        session = updated
        retryCount = updated.retryCount
        retryIntervalSeconds = updated.retryIntervalSeconds
        schedule(updated.intervalSeconds)
        reply.noticesJson?.let { effects.addLast(Effect.Notices(it)) }
        for (command in reply.commands) {
            if (!commandIds.add(command.id)) continue
            when (command.type) {
                HeartbeatCommandType.REGISTER -> {
                    session = null
                    due = null
                }
                HeartbeatCommandType.OFFLINE -> stop(HeartbeatRunResult.OFFLINE)
                HeartbeatCommandType.EXIT -> stop(HeartbeatRunResult.EXIT)
                else -> Unit
            }
            effects.addLast(Effect.Command(command))
        }
    }

    private fun stop(reason: HeartbeatRunResult) {
        if (stopped == null) stopped = reason
        due = null
    }

    private suspend fun deliverEffects() {
        while (effects.isNotEmpty()) {
            val effect = effects.first
            try {
                when (effect) {
                    is Effect.Command -> onCommand(effect.value)
                    is Effect.Notices -> onNotices(effect.json)
                }
            } catch (e: CancellationException) {
                // Retain the pending effect for the next foreground instead of losing it.
                throw e
            } catch (_: Exception) {
                // An isolated UI/cache failure cannot roll back a token or retry HTTP.
            }
            effects.removeFirst()
        }
    }

    private fun schedule(seconds: Long) {
        due = Wait(monotonicMillis(), HeartbeatProtocol.milliseconds(seconds))
    }

    private suspend fun awaitDue() {
        while (true) {
            currentCoroutineContext().ensureActive()
            val wait = due ?: return
            val now = monotonicMillis()
            val elapsed = if (now <= wait.startedAt) 0L else {
                val difference = now - wait.startedAt
                if (difference < 0) Long.MAX_VALUE else difference
            }
            if (elapsed >= wait.durationMillis) {
                due = null
                return
            }
            delay(wait.durationMillis - elapsed)
        }
    }

    private data class Wait(val startedAt: Long, val durationMillis: Long)

    private sealed interface Effect {
        data class Command(val value: HeartbeatCommand) : Effect
        data class Notices(val json: String) : Effect
    }

    private sealed interface Exchange {
        data class Registered(val registration: Registration) : Exchange
        data class Beat(val reply: HeartbeatReply) : Exchange
    }
}
