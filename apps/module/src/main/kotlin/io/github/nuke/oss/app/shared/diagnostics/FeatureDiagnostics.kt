package io.github.nuke.oss.app.shared.diagnostics

import io.github.nuke.oss.app.shared.data.MiniJson
import io.github.nuke.oss.app.shared.dex.DexQueryUnavailable
import io.github.nuke.oss.common.fixedWorkerPool
import io.github.nuke.oss.common.releaseThreadFactory
import io.github.nuke.oss.core.Logger
import io.github.nuke.oss.hook.api.HookOwner
import io.github.nuke.oss.runtime.FailurePhase
import io.github.nuke.oss.runtime.FeatureManager
import io.github.nuke.oss.script.ScriptException
import io.github.nuke.oss.runtime.FeatureFailureSink
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor

// The last failure recorded for one feature, the way NukeApp's HookerDebugRecord keeps it. A feature with a record is
// locked: it is not installed at the next host start until the record is cleared on the debug page. Records stay in
// the host's private storage and are only shown there; they are never logged or sent anywhere.
internal data class FailureRecord(
    val featureId: String,
    val phase: String,
    val errorClass: String,
    val message: String?,
    val stackTrace: String,
    val timestamp: Long,
) {
    // FastKV rejects literal NUL bytes when reopening a string and can discard the entire
    // preferences file. Escape field contents, including control characters, in one JSON array.
    fun encode(): String = MiniJson.write(listOf(phase, errorClass, message, stackTrace, timestamp))

    companion object {
        private const val SEPARATOR = "\u0000"
        private const val NO_MESSAGE = "\u0001"

        fun decode(featureId: String, stored: String): FailureRecord? {
            if (stored.startsWith("[")) {
                val fields = MiniJson.array(MiniJson.parse(stored)) ?: return null
                if (fields.size != 5 || (fields[2] != null && fields[2] !is String)) return null
                return FailureRecord(
                    featureId, fields[0] as? String ?: return null, fields[1] as? String ?: return null,
                    fields[2] as? String, fields[3] as? String ?: return null, fields[4] as? Long ?: return null,
                )
            }
            // Legacy records already decoded by the store still hold a lock.
            val fields = stored.split(SEPARATOR)
            if (fields.size != 5) return null
            val time = fields[4].toLongOrNull() ?: return null
            return FailureRecord(featureId, fields[0], fields[1], fields[2].takeIf { it != NO_MESSAGE }, fields[3], time)
        }
    }
}

internal object FailurePhases {
    const val INSTALL = "install"
    const val DEX_FIND = "dex_find"
    const val UNINSTALL = "uninstall"
    const val BEFORE_CALLBACK = "before_callback"
    const val AFTER_CALLBACK = "after_callback"
    const val SCRIPT = "script"

    // A missing Dex query fails the install, but it is the host build that lacks it, so it is named apart; so is a
    // script that stopped while running, which the runtime reports against its feature's install.
    fun of(phase: FailurePhase, error: Throwable): String = when (phase) {
        FailurePhase.INSTALL -> when {
            error.causes().any { it is DexQueryUnavailable } -> DEX_FIND
            error.causes().any { it is ScriptException } -> SCRIPT
            else -> INSTALL
        }
        FailurePhase.UNINSTALL -> UNINSTALL
        FailurePhase.BEFORE_CALLBACK -> BEFORE_CALLBACK
        FailurePhase.AFTER_CALLBACK -> AFTER_CALLBACK
    }

    private fun Throwable.causes() = generateSequence(this) { it.cause?.takeIf { cause -> cause !== it } }.take(8)
}

// Where failure records live. The host adapter backs it with the host's private storage.
internal interface FailureStore {
    fun read(): List<FailureRecord>
    fun write(record: FailureRecord)
    fun clear(featureId: String)
}

// One daemon thread that writes records off the failing thread. It starts on the first failure and lives with the
// process, like the runtime it serves.
internal fun diagnosticsWorker(lifetime: io.github.nuke.oss.runtime.RuntimeLifetime): Executor {
    val worker = fixedWorkerPool(1) { task -> lifetime.track(Thread(task, "nuke-diagnostics").apply { isDaemon = true }) }
    lifetime.own { deadline ->
        worker.shutdown()
        check(worker.awaitTermination(deadline.remainingMillis(), java.util.concurrent.TimeUnit.MILLISECONDS)) { "Diagnostics worker is still running" }
        worker.releaseThreadFactory()
    }
    return worker
}

// The host's private storage for diagnostics: the failure records, and safe mode, under which no feature is installed
// at start except the settings entry and the init, as NukeApp's security mode keeps only its core hooks.
internal interface DiagnosticsStore : FailureStore {
    // Keep the summary outside failure.* so it cannot lock the feature again.
    fun archive(record: FailureRecord): Boolean
    fun history(): List<FailureRecord>
    fun safeMode(): Boolean
    fun setSafeMode(enabled: Boolean)
}

// Turns feature failures into records. The failing thread, which may be a Hook callback, only queues the work, so a
// callback never touches storage. The first failure of a feature in a process is kept and later ones dropped, so a
// callback failing on every frame cannot flood the store. A feature that may be locked and fails while running is also
// switched off at once, as NukeApp stops a locked hooker's callbacks; the settings entry and the init are exempt, so
// the screen that clears records can never lock itself out.
internal class FailureRecorder(
    private val store: FailureStore,
    private val exempt: Set<String>,
    private val manager: FeatureManager,
    private val logger: Logger,
    private val worker: Executor,
    private val onFailureProcessed: (String) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
) : FeatureFailureSink {
    private val reported = ConcurrentHashMap.newKeySet<String>()
    private val unrecorded = ConcurrentHashMap<String, String>()

    // Queued callbacks are keyed by installation identity. Retiring an old scope must not
    // consume the replacement's first failure or publish a lock against it.
    private val pending = java.util.Collections.synchronizedSet(
        java.util.Collections.newSetFromMap(java.util.IdentityHashMap<HookOwner, Boolean>()),
    )

    override fun reportCallback(owner: HookOwner, phase: FailurePhase, error: Throwable) {
        val id = owner.featureId
        if (!lockable(id)) return report(id, phase, error)
        if (id in reported || !pending.add(owner)) return
        val record = record(id, phase, error)
        worker.execute {
            var accepted = false
            try {
                // Claim the fault atomically with the stop, but keep storage I/O outside the manager lock.
                manager.disableIfCurrent(owner) {
                    accepted = reported.add(id)
                    if (accepted) unrecorded[id] = record.phase
                }
            } catch (disableError: RuntimeException) {
                logger.log("feature=$id lock_failed $disableError")
            } finally {
                pending.remove(owner)
                if (accepted) write(record)
            }
        }
    }

    override fun report(featureId: String, phase: FailurePhase, error: Throwable) {
        if (!reported.add(featureId)) return
        val record = record(featureId, phase, error)
        unrecorded[featureId] = record.phase
        worker.execute { write(record) }
    }

    private fun record(featureId: String, phase: FailurePhase, error: Throwable) =
        FailureRecord(
            featureId,
            FailurePhases.of(phase, error),
            error.javaClass.name,
            error.message?.take(MAX_MESSAGE),
            error.stackTraceToString().take(MAX_TRACE),
            clock(),
        )

    private fun write(record: FailureRecord) {
        try {
            store.write(record)
            unrecorded.remove(record.featureId)
        } catch (storeError: RuntimeException) {
            logger.log("feature=${record.featureId} diagnostics_write_failed ${storeError.javaClass.name}")
        }
        // Even if persistence failed, the pending hold still protects newly started children.
        onFailureProcessed(record.featureId)
    }

    // Cover the interval before the worker has persisted the lock, including a failed write.
    fun pendingPhase(featureId: String): String? = unrecorded[featureId]

    fun hasReported(featureId: String): Boolean = featureId in reported

    fun lockable(featureId: String): Boolean = featureId !in exempt

    // Read once while the host registers its features, before any of them is installed.
    fun locked(): Set<String> = store.read().map { it.featureId }.filter(::lockable).toSet()

    private companion object {
        const val MAX_MESSAGE = 2_000
        const val MAX_TRACE = 16_000
    }
}
