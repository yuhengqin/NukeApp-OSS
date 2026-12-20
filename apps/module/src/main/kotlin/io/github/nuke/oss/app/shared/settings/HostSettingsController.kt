package io.github.nuke.oss.app.shared.settings

import io.github.nuke.oss.app.shared.diagnostics.DiagnosticsStore
import io.github.nuke.oss.app.shared.diagnostics.FailurePhases
import io.github.nuke.oss.app.shared.diagnostics.FailureRecord
import io.github.nuke.oss.app.shared.process.ChildSettings
import io.github.nuke.oss.core.FeatureStatus

interface FeatureSwitches {
    fun read(featureId: String, default: Boolean): Boolean
    fun write(featureId: String, enabled: Boolean)
    fun group(featureId: String): String = featureId
}

internal class FeatureDefault(
    val id: String,
    val default: Boolean,
    val policy: ActivationPolicy = ActivationPolicy(ActivationTiming.RESTART),
)

internal class SettingsProtection(
    val failures: Map<String, FailureRecord> = emptyMap(),
    val safeMode: Boolean = false,
) {
    constructor(store: DiagnosticsStore) : this(store.read().associateBy { it.featureId }, store.safeMode())

    fun hold(id: String): FeatureHold? = when {
        failures[id]?.phase == FailurePhases.DEX_FIND -> FeatureHold.MISSING_ADAPTATION
        id in failures -> FeatureHold.LOCKED
        safeMode -> FeatureHold.SAFE_MODE
        else -> null
    }
}

internal class SettingsBlocked : IllegalStateException("Feature is unavailable")

internal class HostSettingsController(
    features: List<FeatureDefault>,
    private val switches: FeatureSwitches,
    configurable: List<FeatureOptions> = emptyList(),
    private val optionStore: OptionStore? = null,
    private val coordinator: FeatureActivationCoordinator = FeatureActivationCoordinator(),
    private val validate: (String, OptionValues) -> Unit = { _, _ -> },
    private val children: ChildSettings? = null,
    private val snapshot: () -> List<FeatureStatus>,
) {
    private val defaults = features.associateBy { it.id }
    private val declarations = configurable.associateBy { it.featureId }
    private val groups = features.map { switches.group(it.id) }.distinct().associateWith { Any() }

    init {
        require(configurable.isEmpty() || optionStore != null) { "Features with options need an option store" }
        require(defaults.size == features.size && declarations.size == configurable.size) { "Duplicate feature" }
        for (id in declarations.keys) require(id in defaults) { "Options for unknown feature $id" }
    }

    val updates get() = coordinator.updates
    val promptKeywords = optionStore?.let(::PromptKeywords)

    fun entries(protection: SettingsProtection = SettingsProtection()): List<HostFeature> {
        fun read(): List<HostFeature> {
            val states = snapshot().associateBy { it.id }
            return defaults.values.map { feature -> entry(feature, states[feature.id], protection) }
        }
        // A handoff may complete between the manager snapshot and the corresponding option rows.
        val revision = updates.value
        val rows = read()
        return if (revision == updates.value) rows else read()
    }

    private fun entry(feature: FeatureDefault, status: FeatureStatus?, protection: SettingsProtection): HostFeature {
        val options = declarations[feature.id]
        return coordinator.describe(
            feature, switches.group(feature.id), switches.read(feature.id, feature.default), options,
            options?.let { checkNotNull(optionStore).load(feature.id, it.options) }, status, protection.hold(feature.id),
            if (feature.policy.timing.crossProcess) children?.status else null,
        )
    }

    fun set(featureId: String, enabled: Boolean, protection: SettingsProtection = SettingsProtection()): List<HostFeature> =
        edit(featureId, protection) { feature, before ->
            if (before.configured == enabled) return@edit
            val values = before.options.takeIf { it.isNotEmpty() }?.let { entries ->
                OptionValues(entries.associate { it.option.key to it.saved })
            }
            if (enabled && values != null) validate(featureId, values)
            try {
                switches.write(featureId, enabled)
                check(switches.read(featureId, feature.default) == enabled) { "Switch was not retained" }
            } catch (failure: SettingsWriteException) {
                throw failure
            } catch (invalid: IllegalArgumentException) {
                throw invalid
            } catch (failure: Exception) {
                throw SettingsWriteException(failure, restored = switches.read(featureId, feature.default) == before.configured)
            }
            if (feature.policy.timing.crossProcess) children?.sync()
            coordinator.saved(feature, before, enabled, values, groups.getValue(before.group))
        }

    fun setOptions(
        featureId: String, edits: Map<String, Any>, protection: SettingsProtection = SettingsProtection(),
    ): List<HostFeature> = edit(featureId, protection) { feature, before ->
        val declaration = requireNotNull(declarations[featureId]) { "Unknown feature with options: $featureId" }
        val previous = OptionValues(before.options.associate { it.option.key to it.saved })
        val next = declaration.edited(previous, edits)
        if (next == previous) return@edit
        validate(featureId, next)
        val changed = declaration.options.filter { next[it] != previous[it] }.associate { it.key to it.encode(next[it]) }
        require(changed.values.none { '\u0000' in it }) { "Embedded NUL in option" }
        checkNotNull(optionStore).save(featureId, changed)
        coordinator.saved(feature, before, before.configured, next, groups.getValue(before.group))
    }

    private inline fun edit(
        id: String, protection: SettingsProtection, save: (FeatureDefault, HostFeature) -> Unit,
    ): List<HostFeature> {
        val feature = requireNotNull(defaults[id]) { "Unknown host feature: $id" }
        synchronized(groups.getValue(switches.group(id))) {
            val before = entry(feature, snapshot().firstOrNull { it.id == id }, protection)
            if (!before.editable) throw SettingsBlocked()
            try {
                save(feature, before)
            } catch (failure: SettingsWriteException) {
                if (!failure.restored) coordinator.rollbackFailed(before.group)
                throw failure
            }
        }
        return entries(protection)
    }

    // A concurrent rescan or fault must never publish the intermediate removals of a whole-file import.
    fun importConfig(config: ModuleConfig, text: String): Int = synchronized(children ?: this) {
        config.import(text).also { imported() }
    }

    fun imported() {
        coordinator.invalidate()
        children?.sync()
    }

    fun protectionChanged(id: String? = null) {
        if (id == null || defaults[id]?.policy?.timing?.crossProcess == true) children?.sync()
    }

    fun prepareClean(): Boolean {
        if (children?.clear() == false) return false
        coordinator.invalidate()
        return true
    }
}
