package com.example.c001apk.util.report

import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import com.example.c001apk.util.SslVerify
import java.io.File
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient

/** Process singleton independent of the foreground heartbeat's cancellation/lifecycle. */
object ReportManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val queue = ReportQueue()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var pending = false
    private val sessions = ReportSessionBroker(SystemClock::elapsedRealtime)
    @Volatile private var initialized = false
    private var store: AtomicFile? = null
    private var expiry: Job? = null
    private val transport by lazy {
        ReportHttpTransport(SslVerify.apply(OkHttpClient.Builder())
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS).callTimeout(30, TimeUnit.SECONDS).build())
    }

    init {
        scope.launch {
            for (ignored in wake) {
                try { flush() } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Keep the outbox alive without exposing exception text or spinning.
                    // A future enqueue/session notification may retry the persisted event.
                }
            }
        }
    }

    /** Call once after application startup. Disk recovery never blocks the caller. */
    fun initialize(context: Context) {
        val app = context.applicationContext
        scope.launch {
            mutex.withLock {
                if (initialized) return@withLock
                // noBackupFilesDir is private and prevents cloud/device backup of queued IDs.
                store = AtomicFile(File(app.noBackupFilesDir, "szlmid-report-queue.json"))
                runCatching {
                    store!!.openRead().use { input ->
                        val bytes = ByteArray(ReportQueue.MAX_FILE_BYTES + 1)
                        var used = 0
                        while (used < bytes.size) {
                            val count = input.read(bytes, used, bytes.size - used)
                            if (count < 0) break
                            used += count
                        }
                        require(used <= ReportQueue.MAX_FILE_BYTES)
                        val saved = ReportQueue().apply { restore(String(bytes, 0, used, Charsets.UTF_8), now()) }
                        // Enqueues before initialize must not be lost on recovery.
                        val early = queue.encode()
                        queue.restore(saved.encode(), now())
                        val earlyArray = com.google.gson.JsonParser.parseString(early).asJsonArray
                        earlyArray.forEach { queue.add(RotationReport.restore(it.asJsonObject), now()) }
                    }
                }
                initialized = true
                persistAndPublish()
            }
            wake.trySend(Unit)
        }
    }

    fun enqueueSzlmRotation(result: String, szlmid: String?, reason: String? = null) {
        val event = runCatching { RotationReport.create(result, szlmid, reason, now()) }.getOrNull() ?: return
        scope.launch {
            mutex.withLock { queue.add(event, now()); persistAndPublish() }
            wake.trySend(Unit)
        }
    }

    fun needsSession(): Boolean = sessions.needsSession(pending)

    /** Callback does no disk/network work and cannot delay a heartbeat response. */
    fun acceptSession(session: ReportSession) {
        sessions.accept(session)
        wake.trySend(Unit)
    }

    private fun now() = System.currentTimeMillis() / 1000

    /** Called under mutex, including when the last acknowledged event is removed. */
    private fun persistAndPublish(): Boolean {
        queue.prune(now())
        pending = queue.size > 0
        expiry?.cancel()
        expiry = queue.nextExpiry()?.let { deadline ->
            scope.launch {
                delay(((deadline - now()).coerceAtLeast(1)) * 1000)
                mutex.withLock { persistAndPublish() }
            }
        }
        val file = store ?: return false
        return runCatching {
            if (queue.size == 0) file.delete()
            else {
                val output = file.startWrite()
                try {
                    output.write(queue.encode().toByteArray(Charsets.UTF_8))
                    file.finishWrite(output)
                } catch (e: Exception) {
                    file.failWrite(output)
                    throw e
                }
            }
            true
        }.getOrDefault(false)
    }

    private suspend fun flush() {
        if (!initialized) return
        // A single trigger drains at most the bounded queue, never a permanent retry loop.
        repeat(ReportQueue.MAX_EVENTS) {
            val event = mutex.withLock {
                if (!persistAndPublish()) return
                queue.first()
            } ?: return
            val outcome = deliverReport(send = {
                val current = sessions.current() ?: return@deliverReport ReportOutcome.UNAUTHORIZED
                transport.send(event, current).also {
                    if (it == ReportOutcome.UNAUTHORIZED) sessions.invalidate(current)
                }
            })
            if (outcome == ReportOutcome.SENT) {
                mutex.withLock { queue.remove(event.eventId); persistAndPublish() }
            } else {
                return // 401 asks on next ordinary heartbeat; never register/beat here.
            }
        }
    }
}
