package io.github.nuke.oss.app.shared.settings

import io.github.nuke.oss.core.FeatureState
import io.github.nuke.oss.core.FeatureStatus

enum class ActivationTiming(val needsRestart: Boolean) {
    RESTART(true), NEW_PROCESS(true), FORCE_STOP(true), NEXT_EVENT(false), REBIND(false), REFRESH(false), PRESET(false), IMMEDIATE(false),
}

internal class ActivationTarget(val enabled: Boolean, val options: OptionValues?)

internal class ActivationPolicy(
    val timing: ActivationTiming,
    private val options: Map<String, ActivationTiming> = emptyMap(),
    val project: ((Boolean, OptionValues?, OptionValues) -> ActivationTarget?)? = null,
) {
    // Until a feature explicitly separates independent groups, never publish half a draft.
    fun resolve(switchChanged: Boolean, keys: Set<String>): ActivationTiming {
        val timings = keys.mapTo(mutableSetOf()) { options[it] ?: timing }
        if (switchChanged || timings.isEmpty()) timings += timing
        if (timings.none { it.needsRestart }) {
            if (ActivationTiming.REBIND in timings) return ActivationTiming.REBIND
            if (ActivationTiming.REFRESH in timings) return ActivationTiming.REFRESH
        }
        return timings.singleOrNull() ?: ActivationTiming.RESTART
    }
}

internal class FeatureChange(
    val id: String,
    val revision: Long,
    val enabled: Boolean,
    val saved: OptionValues?,
    val previous: FeatureStatus,
    val running: OptionValues?,
    val changedKeys: Set<String>,
    val timing: ActivationTiming,
    val isCurrent: () -> Boolean,
)

internal enum class ActivationResult { APPLIED, PRESET, RESTART, MISSING_TARGET, FAILED }

// One coordinator per host generation. The caller serializes edits to the same switch group.
// An applier must not wait for a worker or the UI thread. It must use isCurrent at the point
// of mutation and return APPLIED only after accepting the complete option snapshot.
internal class FeatureActivationCoordinator(
    private val pendingHold: (String) -> FeatureHold? = { null },
    private val apply: (FeatureChange) -> ActivationResult = { ActivationResult.RESTART },
) {
    private class Revision(
        val number: Long,
        val timing: ActivationTiming,
        val failure: FeatureHold? = null,
    )

    private val revisions = mutableMapOf<String, Revision>()
    private val accepted = mutableMapOf<String, OptionValues>()
    private var sequence = 0L

    @Synchronized
    fun invalidate() {
        // A whole-file import replaces intent only. Existing instances retain their accepted options.
        revisions.clear()
    }

    @Synchronized
    fun describe(
        feature: FeatureDefault, group: String, enabled: Boolean, options: FeatureOptions?,
        saved: OptionValues?, status: FeatureStatus?, hold: FeatureHold?,
    ): HostFeature {
        val current = revisions[group]
        val running = if (status?.state == FeatureState.ACTIVE) accepted[feature.id] ?: options?.initial else null
        val rows = options?.options.orEmpty().map { OptionEntry(it, checkNotNull(saved)[it], running?.get(it)) }
        val timing = current?.timing ?: feature.policy.timing.takeIf { it.needsRestart } ?: ActivationTiming.IMMEDIATE
        return HostFeature(
            feature.id, enabled, status?.state, status?.reason, rows, group,
            timing, hold ?: pendingHold(feature.id) ?: current?.failure?.takeIf { enabled || group == feature.id }, current?.number ?: 0,
        )
    }

    @Synchronized
    fun rollbackFailed(group: String) {
        revisions[group] = Revision(++sequence, ActivationTiming.RESTART, FeatureHold.SAVE_FAILED)
    }

    fun saved(feature: FeatureDefault, before: HostFeature, enabled: Boolean, options: OptionValues?) {
        val active = before.state == FeatureState.ACTIVE
        val running = if (active && before.options.isNotEmpty()) {
            OptionValues(before.options.associate { it.option.key to checkNotNull(it.running) })
        } else null
        val project = feature.policy.project
        val projection = if (project != null && options != null && (active || enabled)) {
            project(enabled, running, options)
        } else ActivationTarget(enabled, options)
        val target = projection?.options
        val activate = projection?.enabled ?: enabled
        val keys = before.options.filter { it.running != null && it.running != target?.get(it.option) }
            .mapTo(linkedSetOf()) { it.option.key }
        val timing = if (projection == null) ActivationTiming.RESTART else feature.policy.resolve(active != activate, keys)
        val revision = synchronized(this) {
            Revision(++sequence, if (timing.needsRestart) timing else ActivationTiming.IMMEDIATE)
                .also { revisions[before.group] = it }
        }
        if (timing.needsRestart || before.hold == FeatureHold.SAFE_MODE) return
        if (active == activate && (!active || keys.isEmpty()) && feature.id == before.group) return
        val change = FeatureChange(
            feature.id, revision.number, activate, target, FeatureStatus(feature.id, checkNotNull(before.state), before.reason),
            running, keys, timing,
        ) {
            synchronized(this) {
                val current = revisions[before.group]
                current?.number == revision.number && current.failure == null && !current.timing.needsRestart
            }
        }
        val result = try {
            apply(change)
        } catch (_: Exception) {
            ActivationResult.FAILED
        }
        synchronized(this) {
            if (!change.isCurrent()) return
            revisions[before.group] = when (result) {
                ActivationResult.APPLIED, ActivationResult.PRESET -> {
                    if (activate && target != null) accepted[feature.id] = target
                    Revision(revision.number, if (result == ActivationResult.PRESET) ActivationTiming.PRESET else timing)
                }
                ActivationResult.RESTART -> Revision(revision.number, ActivationTiming.RESTART)
                ActivationResult.MISSING_TARGET -> Revision(revision.number, timing, FeatureHold.OPTIONS_UNAVAILABLE)
                ActivationResult.FAILED -> Revision(revision.number, timing, FeatureHold.APPLY_FAILED)
            }
        }
    }
}
