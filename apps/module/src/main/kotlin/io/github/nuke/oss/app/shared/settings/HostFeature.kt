package io.github.nuke.oss.app.shared.settings

import io.github.nuke.oss.app.shared.process.MirrorStatus
import io.github.nuke.oss.core.FeatureState

// The switch and saved options describe intent. Only an active instance has running option values.
data class HostFeature(
    val id: String,
    val configured: Boolean,
    val state: FeatureState?,
    val reason: String? = null,
    val options: List<OptionEntry> = emptyList(),
    val group: String = id,
    val timing: ActivationTiming = ActivationTiming.RESTART,
    val hold: FeatureHold? = null,
    val revision: Long = 0,
    val mirror: MirrorStatus? = null,
    val earlierEventsPending: Boolean = false,
)

enum class FeatureHold { APPLYING, TIMEOUT, LISTEN_FAILED, WAITING_NETWORK, LOCKED, MISSING_ADAPTATION, OPTIONS_UNAVAILABLE, SAFE_MODE, APPLY_FAILED, SAVE_FAILED, WAITING_SHORTCUT, FALLBACK }

enum class FeatureDisplay {
    WAITING_NETWORK, ACTIVE, OFF, PRESET, OPTION_PRESET, APPLYING, NEXT_EVENT, REBIND, REFRESH, WAITING_SHORTCUT, FALLBACK,
    ON_AFTER_RESTART, OFF_AFTER_RESTART, OPTIONS_AFTER_RESTART, PARTIAL_RESTART,
    LOCKED, MISSING_ADAPTATION, SAFE_MODE, FAILED, UNAVAILABLE,
}

internal val HostFeature.editable: Boolean
    get() = hold != FeatureHold.LOCKED && hold != FeatureHold.MISSING_ADAPTATION &&
        (state == FeatureState.ACTIVE || state == FeatureState.DISABLED)

fun HostFeature.display(): FeatureDisplay {
    when (hold) {
        FeatureHold.APPLYING -> return FeatureDisplay.APPLYING
        FeatureHold.TIMEOUT, FeatureHold.LISTEN_FAILED -> return FeatureDisplay.FAILED
        FeatureHold.WAITING_NETWORK -> return FeatureDisplay.WAITING_NETWORK
        FeatureHold.WAITING_SHORTCUT -> return FeatureDisplay.WAITING_SHORTCUT
        FeatureHold.FALLBACK -> return FeatureDisplay.FALLBACK
        FeatureHold.LOCKED -> return FeatureDisplay.LOCKED
        FeatureHold.MISSING_ADAPTATION, FeatureHold.OPTIONS_UNAVAILABLE -> return FeatureDisplay.MISSING_ADAPTATION
        FeatureHold.SAFE_MODE -> return FeatureDisplay.SAFE_MODE
        FeatureHold.APPLY_FAILED, FeatureHold.SAVE_FAILED -> return FeatureDisplay.FAILED
        null -> Unit
    }
    return when {
        state == null || state == FeatureState.CLOSED -> FeatureDisplay.UNAVAILABLE
        state == FeatureState.FAILED -> FeatureDisplay.FAILED
        state == FeatureState.INSTALLING -> FeatureDisplay.APPLYING
        configured && state != FeatureState.ACTIVE -> FeatureDisplay.ON_AFTER_RESTART
        !configured && state == FeatureState.ACTIVE -> FeatureDisplay.OFF_AFTER_RESTART
        configured && options.any { it.pending } -> FeatureDisplay.OPTIONS_AFTER_RESTART
        earlierEventsPending -> FeatureDisplay.PARTIAL_RESTART
        !configured -> if (options.any { it.saved != it.option.defaultValue() }) FeatureDisplay.PRESET else FeatureDisplay.OFF
        timing == ActivationTiming.PRESET -> FeatureDisplay.OPTION_PRESET
        timing == ActivationTiming.NEXT_EVENT -> FeatureDisplay.NEXT_EVENT
        timing == ActivationTiming.REFRESH -> FeatureDisplay.REFRESH
        timing == ActivationTiming.REBIND -> FeatureDisplay.REBIND
        else -> FeatureDisplay.ACTIVE
    }
}
