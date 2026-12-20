package io.github.nuke.oss.runtime

import java.util.concurrent.TimeUnit

// A deadline shared by all teardown stages. Waiting another full timeout per resource hides stuck workers.
class ReloadDeadline(timeoutMillis: Long) {
    private val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)

    fun remainingMillis(): Long = TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime()).coerceAtLeast(0)

    fun await(thread: Thread) {
        check(thread !== Thread.currentThread()) { "Cannot join the current thread ${thread.name}" }
        val remaining = remainingMillis()
        if (thread.isAlive && remaining > 0) thread.join(remaining)
        check(!thread.isAlive) { "Thread still alive: ${thread.name}" }
    }
}

// A generation owns its work admission, workers and resources. A task acquires admission before scheduling work.
// Participants additionally freeze task sources whose admission is implemented outside this JVM gate.
class RuntimeLifetime(val hostPackage: String? = null) {
    private val lock = Any()
    private var accepting = true
    private var closing = false
    private val tasks = LinkedHashMap<Any, String>()
    private val threads = LinkedHashSet<Thread>()
    private val resources = ArrayList<(ReloadDeadline) -> Unit>()
    private val participants = ArrayList<Participant>()
    private val recovery = ArrayList<() -> Unit>()
    @Volatile var pendingAdaptation: Int = 0
    @Volatile var activityRestored: Boolean? = null
    private val expected = LinkedHashSet<String>()

    class Participant(val pause: () -> String?, val resume: () -> Unit)

    fun begin(name: String): AutoCloseable? = synchronized(lock) {
        if (!accepting) return null
        val token = Any()
        tasks[token] = name
        AutoCloseable { synchronized(lock) { tasks.remove(token) } }
    }

    fun expect(id: String, enabled: Boolean = true) = synchronized(lock) {
        if (enabled) expected.add(id) else expected.remove(id)
    }
    fun expectedFeatures(): Set<String> = synchronized(lock) { expected.toSet() }

    @Volatile internal var recovered = false
        private set

    fun onRecovery(action: () -> Unit) = synchronized(lock) { recovery.add(action) }

    fun recoverCurrentState() {
        val actions = synchronized(lock) {
            recovered = true
            recovery.toList().also { recovery.clear() }
        }
        actions.forEach { it() }
    }

    fun own(close: (ReloadDeadline) -> Unit) = synchronized(lock) {
        check(!closing) { "Runtime is closing" }
        resources.add(close)
    }

    fun participate(pause: () -> String?, resume: () -> Unit) {
        synchronized(lock) {
            check(accepting) { "Runtime is not accepting participants" }
            participants += Participant(pause, resume)
        }
    }

    fun track(thread: Thread): Thread = synchronized(lock) {
        threads.removeAll { it.state == Thread.State.TERMINATED }
        threads += thread
        thread
    }

    fun startThread(name: String, work: Runnable): Thread = track(Thread(work, name).apply { isDaemon = true }).apply { start() }

    fun prepare(): String? {
        val sources = synchronized(lock) {
            if (!accepting) return "runtime_not_accepting"
            accepting = false
            if (tasks.isNotEmpty()) {
                accepting = true
                return tasks.values.distinct().sorted().joinToString(",")
            }
            participants.toList()
        }
        val paused = ArrayList<Participant>()
        try {
            for (source in sources) {
                paused += source
                val reason = source.pause()
                if (reason != null) {
                    paused.asReversed().forEach { it.resume() }
                    synchronized(lock) { accepting = true }
                    return reason
                }
            }
        } catch (error: Throwable) {
            paused.asReversed().forEach { source ->
                try { source.resume() } catch (resumeError: Throwable) { error.addSuppressed(resumeError) }
            }
            synchronized(lock) { accepting = true }
            throw error
        }
        return null
    }

    fun resume() {
        val sources = synchronized(lock) { participants.toList() }
        sources.asReversed().forEach { it.resume() }
        synchronized(lock) { if (!closing) accepting = true }
    }

    fun close(deadline: ReloadDeadline) {
        val owned = synchronized(lock) {
            if (closing) return
            closing = true
            accepting = false
            resources.asReversed().toList().also {
                resources.clear()
                participants.clear()
                recovery.clear()
            }
        }
        var failure: Throwable? = null
        fun attempt(action: () -> Unit) {
            try { action() } catch (error: Throwable) {
                if (failure == null) failure = error else if (failure !== error) failure!!.addSuppressed(error)
            }
        }
        owned.forEach { close -> attempt { close(deadline) } }
        val workers = synchronized(lock) { threads.toList() }
        workers.forEach { thread -> attempt { deadline.await(thread) } }
        synchronized(lock) {
            threads.clear()
            tasks.clear()
        }
        failure?.let { throw it }
    }
}
