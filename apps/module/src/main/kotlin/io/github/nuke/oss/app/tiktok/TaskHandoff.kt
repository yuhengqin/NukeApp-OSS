package io.github.nuke.oss.app.tiktok

import io.github.nuke.oss.app.shared.settings.ActivationResult
import io.github.nuke.oss.app.shared.settings.FeatureChange
import io.github.nuke.oss.app.shared.settings.FeatureHold
import io.github.nuke.oss.app.tiktok.feature.chat.BackgroundRunner
import io.github.nuke.oss.core.FeatureState
import io.github.nuke.oss.runtime.FeatureManager
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.ReloadDeadline
import io.github.nuke.oss.runtime.RuntimeFeature
import io.github.nuke.oss.runtime.RuntimeLifetime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// One admission gate per installation. A queued callback has no permit until it actually runs.
// A submitted operation keeps its permit until the journal or the final result has been recorded.
internal class TaskWork : AutoCloseable {
    private val stopped = CountDownLatch(1)
    private val drained = CountDownLatch(1)
    private var count = 0
    private var workers = emptyList<Thread>()
    private var lifetime: RuntimeLifetime? = null
    private var waiting: ((Boolean) -> Unit)? = null
    private var scope: FeatureScope? = null
    val active get() = stopped.count != 0L && scope?.isClosed != true
    @Volatile var hold: FeatureHold? = null
        set(value) {
            if (field == value) return
            field = value
            changed()
        }
    var changed: () -> Unit = {}

    fun install(scope: FeatureScope) {
        this.scope = scope
        lifetime = scope.lifetime
        scope.own(this)
    }

    @Synchronized fun enter(): AutoCloseable? {
        if (!active) return null
        val permit = lifetime?.begin("feature_task") ?: return null
        count++
        var released = false
        return AutoCloseable {
            synchronized(this) {
                if (released) return@AutoCloseable
                released = true
                count--
                if (!active && count == 0) drained.countDown()
            }
            permit.close()
        }
    }

    // Wake delayed actions on stop. Their bodies must acquire admission after the delay.
    val background = BackgroundRunner { delay, task ->
        synchronized(this) {
            if (active) track(checkNotNull(lifetime).startThread("nuke-task") {
                if (delay > 0) sleep(delay)
                if (active) task()
            })
        }
    }

    @Synchronized fun track(thread: Thread) {
        workers = workers.filter(Thread::isAlive) + thread
    }

    // Wake an idle scheduler without interrupting an in-flight host request or a journal write.
    fun sleep(millis: Long) { stopped.await(millis, TimeUnit.MILLISECONDS) }

    @Synchronized override fun close() {
        stopped.countDown()
        if (count == 0) drained.countDown()
    }

    @Synchronized fun busy() = count != 0 || workers.any(Thread::isAlive)

    // Called only by the handoff worker after close. A timeout leaves this same barrier in place.
    fun await(timeout: Long): Boolean {
        val deadline = ReloadDeadline(timeout)
        if (!drained.await(deadline.remainingMillis(), TimeUnit.MILLISECONDS)) return false
        val retiring = synchronized(this) { workers }
        for (thread in retiring) {
            val left = deadline.remainingMillis()
            if (thread.isAlive && left > 0) thread.join(left)
            if (thread.isAlive) return false
        }
        return true
    }

    // Coalesce edits only for this retiring installation. A later installation has its own barrier.
    fun whenDrained(lifetime: RuntimeLifetime, id: String, timeout: Long, complete: (Boolean) -> Unit): ActivationResult {
        synchronized(this) {
            if (waiting != null) {
                waiting = complete
                return ActivationResult.APPLYING
            }
            val permit = lifetime.begin("task_handoff") ?: return ActivationResult.FAILED
            waiting = complete
            try {
                lifetime.startThread("nuke-handoff-$id") {
                    permit.use {
                        val ready = try {
                            await(timeout)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            false
                        }
                        val last = synchronized(this) { checkNotNull(waiting).also { waiting = null } }
                        last(ready)
                    }
                }
            } catch (failure: Throwable) {
                waiting = null
                permit.close()
                throw failure
            }
        }
        return ActivationResult.APPLYING
    }
}

internal interface TaskFeature : RuntimeFeature {
    val work: TaskWork
    val keepHooksUntilIdle get() = false
    fun reschedule(previous: TaskFeature? = null) = Unit
}

// The registered identity never changes. Install a fresh delegate only after the old scope and
// its admitted work have retired. The settings group serializes start, stop and completion.
internal class TaskBinding(
    original: TaskFeature,
    private val lifetime: RuntimeLifetime,
    private val changed: () -> Unit,
    private val timeout: Long = 45_000L,
) : RuntimeFeature {
    override val id = original.id
    @Volatile var feature = original
        private set

    override fun install(scope: FeatureScope) {
        feature.install(scope)
        feature.work.changed = changed
    }

    fun apply(
        manager: FeatureManager, change: FeatureChange, current: () -> Boolean, prepare: () -> TaskFeature?,
    ): ActivationResult {
        if (!current()) return ActivationResult.FAILED
        val retiring = feature.work
        retiring.close()
        val deferStop = feature.keepHooksUntilIdle && retiring.busy()
        fun stop() = manager.setEnabled(id, false, current).state == FeatureState.DISABLED
        if (!deferStop && !stop()) return ActivationResult.FAILED
        // A stricter rule must close admission even if preparing the replacement throws.
        val candidate = if (change.enabled) prepare()?.also { it.reschedule(feature) } else null
        fun start(): ActivationResult {
            if (!current() || (deferStop && !stop())) return ActivationResult.FAILED
            if (!change.enabled) return ActivationResult.APPLIED
            if (candidate == null) return ActivationResult.MISSING_TARGET
            val status = manager.setEnabled(id, true) {
                if (!current()) return@setEnabled false
                feature = candidate
                true
            }
            return if (status.state == FeatureState.ACTIVE) ActivationResult.APPLIED else ActivationResult.FAILED
        }
        if (!retiring.busy()) return start()
        val complete = { ready: Boolean ->
            change.finish { if (ready && !retiring.busy()) start() else ActivationResult.TIMEOUT }
        }
        return retiring.whenDrained(lifetime, id, timeout, complete)
    }
}
