package io.github.nuke.oss.app.tiktok.settings

import io.github.nuke.oss.app.shared.settings.FeatureDefault
import io.github.nuke.oss.app.shared.settings.FeatureDisplay
import io.github.nuke.oss.app.shared.settings.FeatureSwitches
import io.github.nuke.oss.app.shared.settings.HostSettingsController
import io.github.nuke.oss.app.shared.settings.MemoryConfigValues
import io.github.nuke.oss.app.shared.settings.MemoryOptionStore
import io.github.nuke.oss.app.shared.settings.ModuleConfig
import io.github.nuke.oss.app.shared.settings.display
import io.github.nuke.oss.app.tiktok.preferenceKind
import io.github.nuke.oss.core.FeatureState
import io.github.nuke.oss.core.FeatureStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortcutSwitchesTest {
    private val video = SettingsVideoEntry.ID
    private val sidebar = SettingsSidebarEntry.ID
    private val profile = SettingsProfileEntry.ID
    private val ids = listOf(video, sidebar, profile)
    private val legacy = mutableMapOf<String, Boolean>()
    private val switches = object : FeatureSwitches {
        override fun read(featureId: String, default: Boolean) = legacy[featureId] ?: default
        override fun write(featureId: String, enabled: Boolean) { legacy[featureId] = enabled }
    }
    private val options = MemoryOptionStore()
    private val choices = ShortcutSwitches(switches, options)

    @Test fun eachOldCombinationResolvesToOneShortcut() {
        for (mask in 0..7) {
            ids.forEachIndexed { i, id -> legacy[id] = mask and (1 shl i) != 0 }
            val selected = ids.firstOrNull { legacy[it] == true } ?: video
            assertEquals(listOf(selected), ids.filter { choices.read(it, it == video) })
        }
        legacy.remove(video)
        assertEquals(listOf(video), ids.filter { choices.read(it, it == video) })
    }

    @Test fun choicesReplaceEachOtherWithoutChangingTheRunningHook() {
        legacy.putAll(ids.associateWith { true })
        val controller = HostSettingsController(ids.map { FeatureDefault(it, it == video) }, choices) {
            ids.map { FeatureStatus(it, if (it == video) FeatureState.ACTIVE else FeatureState.DISABLED) }
        }
        for (id in listOf(sidebar, sidebar, profile, video)) {
            val rows = controller.set(id, true)
            assertEquals(id, rows.single { it.configured }.id)
            assertEquals(1, options.stored.size)
            val restarted = ShortcutSwitches(switches, options)
            assertEquals(listOf(id), ids.filter { restarted.read(it, it == video) })
            if (id != video) {
                assertEquals(FeatureDisplay.ON_AFTER_RESTART, rows.single { it.id == id }.display())
                assertEquals(FeatureDisplay.OFF_AFTER_RESTART, rows.single { it.id == video }.display())
            }
        }
        assertThrows(IllegalArgumentException::class.java) { controller.set(video, false) }
        assertTrue(choices.read(video, true))
        choices.write("Other", true)
        assertTrue(choices.read("Other", false))
        choices.write("Other", false)
        assertFalse(choices.read("Other", true))
    }

    @Test fun oldImportsAndExportsCannotRestoreMultipleEnabledShortcuts() {
        val values = MemoryConfigValues()
        val config = ModuleConfig("host", values, ::preferenceKind, {}, ShortcutSwitches::normalizeConfig) {}
        val key = "option.SettingsEntry.shortcut"
        val old = ModuleConfig("host", values, ::preferenceKind, {}) {}
        values.stored.putAll(mapOf("enabled.$video" to false, "enabled.$sidebar" to true, "enabled.$profile" to true))
        val imported = old.export()
        val normalized = config.export()
        assertFalse(normalized.contains("enabled."))
        values.put(key, profile)
        config.import(imported)
        assertEquals(mapOf(key to sidebar), values.all())
        assertEquals(normalized, config.export())
        values.put("enabled.$video", true)
        val roundTrip = config.export()
        config.import(roundTrip)
        assertEquals(mapOf(key to sidebar), values.all())
        values.clear()
        config.import(old.export())
        assertTrue(values.all().isEmpty())
    }
}
