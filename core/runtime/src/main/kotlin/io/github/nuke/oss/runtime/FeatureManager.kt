package io.github.nuke.oss.runtime

import io.github.nuke.oss.common.closeAll
import io.github.nuke.oss.core.*
import io.github.nuke.oss.hook.api.HookFailure
import io.github.nuke.oss.hook.api.HookOwner
import io.github.nuke.oss.hook.api.HookService
import io.github.nuke.oss.hook.runtime.DefaultHookService

interface RuntimeFeature {
    val id: String
    fun install(scope: FeatureScope)
}

// Where a feature failed: installing or closing its scope, or one of its Hook callbacks.
enum class FailurePhase { INSTALL, UNINSTALL, BEFORE_CALLBACK, AFTER_CALLBACK }

// Receives every failure of a registered feature with the error itself, for the host's diagnostics. Called on the
// thread that failed, including Hook callback threads, so it must return quickly and must not throw.
fun interface FeatureFailureSink {
    fun report(featureId: String, phase: FailurePhase, error: Throwable)
    fun reportCallback(owner: HookOwner, phase: FailurePhase, error: Throwable) = report(owner.featureId, phase, error)
}

class FeatureManager(
    private val generationId: String,
    private val service: HookService,
    private val logger: Logger,
    private val lifetime: RuntimeLifetime = RuntimeLifetime(),
    private val recovering: Boolean = false,
) : AutoCloseable {
    private data class Entry(
        var feature: RuntimeFeature,
        var status: FeatureStatus,
        var scope: FeatureScope? = null,
    )
    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>()
    private var closed = false

    // The host adapter installs where failures go while it registers its features; until then they are only logged.
    @Volatile var failureSink: FeatureFailureSink = FeatureFailureSink { _, _, _ -> }

    fun reportFailure(featureId: String, phase: FailurePhase, error: Throwable) = notifySink(featureId) {
        it.report(featureId, phase, error)
    }

    fun reportCallbackFailure(failure: HookFailure) = notifySink(failure.owner.featureId) {
        val phase = if (failure.phase == "before") FailurePhase.BEFORE_CALLBACK else FailurePhase.AFTER_CALLBACK
        it.reportCallback(failure.owner, phase, failure.error)
    }

    // A sink that fails is logged and skipped, so diagnostics can never break a feature or a host call.
    private inline fun notifySink(featureId: String, report: (FeatureFailureSink) -> Unit) {
        try {
            report(failureSink)
        } catch (sinkError: Throwable) {
            if (sinkError is VirtualMachineError) throw sinkError
            logger.log("feature=$featureId failure_sink_failed $sinkError")
        }
    }

    fun register(feature: RuntimeFeature) = synchronized(lock) {
        check(!closed)
        require(feature.id.isNotBlank() && feature.id !in entries) { "Duplicate or blank feature ID" }
        entries[feature.id] = Entry(feature, FeatureStatus(feature.id, FeatureState.DISABLED))
    }

    // Each installation owns a distinct object, even within the same generation. Test by identity
    // under the same lock as the stop so delayed diagnostics cannot lock a replacement.
    fun disableIfCurrent(owner: HookOwner, record: () -> Unit) {
        setEnabled(owner.featureId, false) {
            if (entries[owner.featureId]?.scope?.owner !== owner) false else {
                record()
                true
            }
        }
    }

    @Suppress("DEPRECATION")
    fun setEnabled(id: String, enabled: Boolean, ifCurrent: () -> Boolean = { true }): FeatureStatus = checkNotNull(lifetime.begin("feature_change")) {
        "Runtime is not accepting feature changes"
    }.use { synchronized(lock) {
        check(!closed) { "Feature manager is closed" }
        val entry = entries[id] ?: error("Unknown feature: $id")
        if (!ifCurrent()) return@synchronized entry.status
        check(entry.status.state != FeatureState.INSTALLING) { "Feature is already installing: $id" }
        if (!enabled) {
            val scope = entry.scope
            entry.scope = null
            try {
                scope?.close()
                entry.status = FeatureStatus(id, FeatureState.DISABLED)
                lifetime.expect(id, false)
            } catch (error: Throwable) {
                entry.status = FeatureStatus(id, FeatureState.FAILED, error.toString())
                reportFailure(id, FailurePhase.UNINSTALL, error)
                throw error
            }
        } else if (entry.scope == null) {
            val scope = FeatureScope(HookOwner(id, generationId), service, lifetime, recovering && !lifetime.recovered)
            entry.status = FeatureStatus(id, FeatureState.INSTALLING)
            try {
                entry.feature.install(scope)
                check(!closed) { "Feature manager closed during installation" }
                entry.scope = scope
                entry.status = FeatureStatus(id, FeatureState.ACTIVE)
                lifetime.expect(id)
            } catch (error: Throwable) {
                try { scope.close() } catch (cleanup: Throwable) {
                    if (cleanup !== error) error.addSuppressed(cleanup)
                }
                entry.status = FeatureStatus(id, if (closed) FeatureState.CLOSED else FeatureState.FAILED, error.toString())
                if (!closed) reportFailure(id, FailurePhase.INSTALL, error)
                if (error is VirtualMachineError || error is ThreadDeath || error is LinkageError) throw error
            }
        }
        logger.log("feature=$id state=${entry.status.state} ${entry.status.reason.orEmpty()}")
        entry.status
    } }

    // For features whose install only prepares scoped callbacks and resources. No background work or
    // irreversible effects may start during preparation. A rejected candidate leaves the old scope active.
    @Suppress("DEPRECATION")
    fun replace(feature: RuntimeFeature, ifCurrent: () -> Boolean = { true }): Boolean =
        checkNotNull(lifetime.begin("feature_change")) { "Runtime is not accepting feature changes" }.use {
            val id = feature.id
            val previous = synchronized(lock) {
                check(!closed)
                val status = entries.getValue(id).status
                if (status.state !in setOf(FeatureState.ACTIVE, FeatureState.DISABLED) || !ifCurrent()) return false
                status
            }
            val owner = HookOwner(id, generationId)
            val batch = checkNotNull(service as? DefaultHookService) { "Hook service cannot stage subscriptions" }.Replacement(owner)
            val candidate = FeatureScope(owner, batch, lifetime, recovering && !lifetime.recovered, replacing = true)
            var accepted = false
            try {
                feature.install(candidate)
                val retired = synchronized(lock) {
                    val entry = entries.getValue(id)
                    if (closed || entry.status !== previous || !ifCurrent()) return false
                    val old = entry.scope
                    batch.publish(old?.owner)
                    entry.feature = feature
                    entry.scope = candidate
                    entry.status = FeatureStatus(id, FeatureState.ACTIVE)
                    lifetime.expect(id)
                    accepted = true
                    old
                }
                // The new subscriptions are already live. A cleanup failure cannot roll them back.
                try {
                    retired?.close()
                } catch (error: Throwable) {
                    reportFailure(id, FailurePhase.UNINSTALL, error)
                    if (error is VirtualMachineError || error is ThreadDeath) throw error
                }
                try {
                    candidate.activate()
                } catch (error: Throwable) {
                    disableIfCurrent(owner) { reportFailure(id, FailurePhase.INSTALL, error) }
                    throw error
                }
                true
            } finally {
                if (!accepted) candidate.close()
            }
        }

    fun snapshot(): List<FeatureStatus> = synchronized(lock) { entries.values.map { it.status } }

    override fun close() {
        val scopes = synchronized(lock) {
            if (closed) return
            closed = true
            entries.values.mapNotNull { entry ->
                entry.scope.also {
                    entry.scope = null
                    entry.status = FeatureStatus(entry.feature.id, FeatureState.CLOSED)
                }
            }
        }
        scopes.asReversed().closeAll()
    }
}
