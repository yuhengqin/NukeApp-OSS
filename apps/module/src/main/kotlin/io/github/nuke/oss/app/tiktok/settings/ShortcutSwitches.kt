package io.github.nuke.oss.app.tiktok.settings

import io.github.nuke.oss.app.shared.settings.FeatureSwitches
import io.github.nuke.oss.app.shared.settings.OptionStore
import io.github.nuke.oss.app.shared.settings.save

// The three hooks keep their own failure records and runtime states. Their configured state
// comes from a single preference so a change cannot leave two hooks enabled across a restart.
internal class ShortcutSwitches(
    private val switches: FeatureSwitches,
    private val options: OptionStore,
) : FeatureSwitches {
    override fun group(featureId: String) = if (featureId in ids) SettingsEntry.ID else switches.group(featureId)

    override fun read(featureId: String, default: Boolean): Boolean {
        if (featureId !in ids) return switches.read(featureId, default)
        val selected = resolve(options.read(SettingsEntry.ID, OPTION), switches::read)
        return featureId == selected
    }

    override fun write(featureId: String, enabled: Boolean) {
        if (featureId !in ids) return switches.write(featureId, enabled)
        require(enabled) { "Choose a shortcut instead of disabling it" }
        options.save(SettingsEntry.ID, mapOf(OPTION to featureId))
    }

    companion object {
        private const val OPTION = "shortcut"
        private const val KEY = "option.${SettingsEntry.ID}.$OPTION"
        private val ids = listOf(SettingsVideoEntry.ID, SettingsSidebarEntry.ID, SettingsProfileEntry.ID)

        // Match the old screen, including the implicit video default, then take the first enabled row.
        private fun resolve(saved: String?, legacy: (String, Boolean) -> Boolean): String =
            saved?.takeIf { it in ids }
                ?: ids.firstOrNull { legacy(it, it == SettingsVideoEntry.ID) }
                ?: SettingsVideoEntry.ID

        // Config files bypass FeatureSwitches. Drop obsolete flags on both import and export.
        fun normalizeConfig(values: MutableMap<String, Any>) {
            if (KEY !in values && ids.none { "enabled.$it" in values }) return
            values[KEY] = resolve(values[KEY] as? String) { id, default ->
                values["enabled.$id"] as? Boolean ?: default
            }
            for (id in ids) values.remove("enabled.$id")
        }
    }
}
