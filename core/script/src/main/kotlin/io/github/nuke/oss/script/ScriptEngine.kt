package io.github.nuke.oss.script

import io.github.nuke.oss.common.fixedWorkerPool
import io.github.nuke.oss.common.releaseThreadFactory
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

// Owns the sessions, including ones whose stopped notifications preceded native teardown.
class ScriptEngine(private val limits: ScriptLimits = ScriptLimits()) : AutoCloseable {
    private val lock = java.lang.Object()
    private val sessions = LinkedHashSet<ScriptSession>()
    private val starting = HashSet<ScriptSession>()
    private var cleanupFailure: Throwable? = null
    private var accepting = true
    private var closed = false
    @Volatile private var watchdogThread: Thread? = null
    private val watchdog = ScheduledThreadPoolExecutor(1) { runnable ->
        Thread(runnable, "nuke-script-watchdog").apply { isDaemon = true; watchdogThread = this }
    }
    private val ioThreads = ConcurrentHashMap.newKeySet<Thread>()
    private val ioExecutor = fixedWorkerPool(IO_PARALLELISM) { runnable ->
        Thread(runnable, "nuke-script-io").apply { isDaemon = true; ioThreads += this }
    }
    private val ioDispatcher = ioExecutor.asCoroutineDispatcher()

    init {
        watchdog.scheduleWithFixedDelay({
            val now = System.nanoTime()
            val tracked = synchronized(lock) { sessions.filter { it !in starting } }
            tracked.forEach { it.checkBusy(now) }
            synchronized(lock) { reapClosed() }
        }, WATCH_MILLIS, WATCH_MILLIS, TimeUnit.MILLISECONDS)
    }

    // Pause is reversible until teardown begins. A startup in progress prevents reload.
    fun pause(): String? = synchronized(lock) {
        if (closed || !accepting) return "script_engine_unavailable"
        accepting = false
        if (starting.isNotEmpty()) "script_start_in_progress" else null
    }

    fun resume() = synchronized(lock) { if (!closed) accepting = true }

    fun start(definition: ScriptDefinition, modules: List<ScriptModule>, listener: ScriptSessionListener): ScriptSession {
        val session = synchronized(lock) {
            check(accepting && !closed) { "The script engine is not accepting new sessions" }
            ScriptSession(definition, modules, limits, listener, ioDispatcher).also { sessions += it; starting += it }
        }
        try {
            session.start()
            return session
        } finally {
            synchronized(lock) {
                starting.remove(session)
                if (closed) session.close()
                lock.notifyAll()
            }
        }
    }

    private fun reapClosed() {
        val completed = sessions.filter { it !in starting && it.isFullyClosed }
        for (session in completed) {
            try { session.awaitClosed(1) } catch (error: Throwable) {
                if (cleanupFailure == null) cleanupFailure = error
            }
            sessions.remove(session)
        }
    }

    override fun close() = close(10_000)

    // A timed out close leaves its tracked sessions available for another wait. Cleanup errors remain fatal.
    fun close(timeoutMillis: Long) {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        fun remaining(): Long = TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime()).coerceAtLeast(0)
        val tracked = synchronized(lock) {
            accepting = false
            closed = true
            watchdog.shutdownNow()
            sessions.filter { it !in starting }.forEach { it.close() }
            while (starting.isNotEmpty()) {
                val time = remaining()
                check(time > 0) { "Script startup did not stop before the deadline" }
                lock.wait(time)
            }
            sessions.toList()
        }
        tracked.forEach { it.close() }
        var failure: Throwable? = null
        fun attempt(action: () -> Unit) {
            try { action() } catch (error: Throwable) {
                if (failure == null) failure = error else if (failure !== error) failure!!.addSuppressed(error)
            }
        }
        tracked.forEach { session -> attempt { session.awaitClosed(remaining()) } }
        // Dispatchers.IO owns classloader-local scheduler threads that survive script cancellation.
        // Keep blocking bindings on a generation-owned pool and shut it down after the sessions have drained.
        attempt {
            ioDispatcher.close()
            check(ioExecutor.awaitTermination(remaining(), TimeUnit.MILLISECONDS)) { "Script I/O pool did not terminate" }
            ioExecutor.releaseThreadFactory()
            ioThreads.forEach { thread ->
                val time = remaining()
                if (thread.isAlive && time > 0) thread.join(time)
                check(!thread.isAlive) { "Script I/O thread is still alive" }
            }
        }
        attempt {
            check(watchdog.awaitTermination(remaining(), TimeUnit.MILLISECONDS)) { "Script watchdog did not terminate" }
            watchdog.releaseThreadFactory()
            watchdogThread?.let { thread ->
                val time = remaining()
                if (thread.isAlive && time > 0) thread.join(time)
                check(!thread.isAlive) { "Script watchdog thread is still alive" }
            }
        }
        synchronized(lock) {
            reapClosed()
            cleanupFailure?.let { stored -> attempt { throw stored } }
        }
        failure?.let { throw it }
    }

    private companion object {
        const val WATCH_MILLIS = 250L
        const val IO_PARALLELISM = 8
    }
}
