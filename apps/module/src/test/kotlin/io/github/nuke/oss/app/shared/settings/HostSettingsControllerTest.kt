package io.github.nuke.oss.app.shared.settings

import io.github.nuke.oss.core.FeatureState
import io.github.nuke.oss.core.FeatureStatus
import org.junit.Assert.*
import org.junit.Test

class HostSettingsControllerTest {
    private val stored = LinkedHashMap<String, Boolean>()
    private val switches = object : FeatureSwitches {
        override fun read(featureId: String, default: Boolean) = stored[featureId] ?: default
        override fun write(featureId: String, enabled: Boolean) { stored[featureId] = enabled }
    }
    private var running = listOf(
        FeatureStatus("a", FeatureState.ACTIVE),
        FeatureStatus("b", FeatureState.DISABLED),
        FeatureStatus("c", FeatureState.FAILED, "found 0"),
    )
    private val controller = HostSettingsController(
        listOf(FeatureDefault("a", true), FeatureDefault("b", false), FeatureDefault("c", true)), switches,
    ) { running }

    @Test fun `entries join stored switches, defaults and running states`() {
        assertEquals(listOf(
            HostFeature("a", true, FeatureState.ACTIVE),
            HostFeature("b", false, FeatureState.DISABLED),
            HostFeature("c", true, FeatureState.FAILED, "found 0"),
        ), controller.entries())
    }

    @Test fun `a write is stored and reported as pending, not active`() {
        val after = controller.set("b", true).single { it.id == "b" }
        assertEquals(mapOf("b" to true), stored)
        assertEquals(FeatureDisplay.ON_AFTER_RESTART, after.display())
        val off = controller.set("a", false).single { it.id == "a" }
        assertEquals(FeatureDisplay.OFF_AFTER_RESTART, off.display())
    }

    @Test fun `writing the same switch leaves an absent default absent`() {
        controller.set("a", true)
        controller.set("b", false)
        assertTrue(stored.isEmpty())
    }

    @Test fun `unknown features are rejected without a write`() {
        assertThrows(IllegalArgumentException::class.java) { controller.set("SettingsEntry", false) }
        assertTrue(stored.isEmpty())
    }

    @Test fun `a feature missing from the snapshot reads as not running`() {
        running = emptyList()
        assertEquals(FeatureDisplay.UNAVAILABLE, controller.entries().first().display())
    }

    @Test fun `display separates configured intent from the running state`() {
        fun show(configured: Boolean, state: FeatureState?) = HostFeature("x", configured, state).display()
        assertEquals(FeatureDisplay.ACTIVE, show(true, FeatureState.ACTIVE))
        assertEquals(FeatureDisplay.FAILED, show(true, FeatureState.FAILED))
        assertEquals(FeatureDisplay.ON_AFTER_RESTART, show(true, FeatureState.DISABLED))
        assertEquals(FeatureDisplay.APPLYING, show(true, FeatureState.INSTALLING))
        assertEquals(FeatureDisplay.UNAVAILABLE, show(true, null))
        assertEquals(FeatureDisplay.OFF_AFTER_RESTART, show(false, FeatureState.ACTIVE))
        assertEquals(FeatureDisplay.FAILED, show(false, FeatureState.FAILED))
        assertEquals(FeatureDisplay.UNAVAILABLE, show(false, FeatureState.CLOSED))
    }

    @Test fun `a batch publishes one complete normalized snapshot and ignores stale work`() {
        val store = MemoryOptionStore()
        val options = listOf(NumberOption("low", 1, 0, 100), NumberOption("high", 5, 0, 100), LinesOption("words"))
        val changes = mutableListOf<FeatureChange>()
        val coordinator = FeatureActivationCoordinator { change ->
            assertEquals(store.load("a", options), change.saved)
            changes += change
            ActivationResult.APPLIED
        }
        val controller = HostSettingsController(
            listOf(FeatureDefault("a", true, ActivationPolicy(ActivationTiming.REBIND))), switches,
            listOf(FeatureOptions("a", options, OptionValues.defaults(options))), store, coordinator,
            validate = { _, values -> require(values.number("low") <= values.number("high")) },
        ) { running }
        assertThrows(IllegalArgumentException::class.java) {
            controller.setOptions("a", mapOf("low" to 8, "high" to 6))
        }
        assertTrue(store.stored.isEmpty())
        assertTrue(changes.isEmpty())
        val edits = mapOf("low" to 8, "high" to 12, "words" to listOf(" a ", ""))
        val applied = controller.setOptions("a", edits).single()
        assertEquals(FeatureDisplay.REBIND, applied.display())
        assertTrue(applied.options.all { it.saved == it.running })
        assertEquals(listOf("a"), applied.options.last().running)
        val first = changes.single()
        assertEquals(setOf("low", "high", "words"), first.changedKeys)
        assertEquals(1L, first.running!!.number("low"))
        assertEquals(applied, controller.setOptions("a", edits).single())
        assertEquals(1, changes.size)
        controller.setOptions("a", mapOf("low" to 9))
        assertFalse(first.isCurrent())
        assertEquals(first.saved, changes.last().running)
        assertTrue(changes.last().isCurrent())
        controller.imported()
        assertFalse(changes.last().isCurrent())
        assertEquals(9L, controller.entries().single().options.first().running)
    }

    @Test fun `failed activation keeps previous accepted options and reports a stopped instance separately`() {
        val store = MemoryOptionStore()
        val options = listOf(ToggleOption("one"), ToggleOption("two"))
        val policy = ActivationPolicy(ActivationTiming.RESTART, mapOf("one" to ActivationTiming.NEXT_EVENT))
        val changes = mutableListOf<FeatureChange>()
        val coordinator = FeatureActivationCoordinator {
            changes += it
            if (changes.size == 1) ActivationResult.APPLIED else error("apply failed")
        }
        val controller = HostSettingsController(
            listOf(FeatureDefault("a", true, policy)), switches,
            listOf(FeatureOptions("a", options, OptionValues.defaults(options))), store, coordinator,
        ) { running }
        val first = controller.setOptions("a", mapOf("one" to true)).single()
        assertEquals(FeatureDisplay.NEXT_EVENT, first.display())
        val failed = controller.setOptions("a", mapOf("one" to false)).single()
        assertEquals(FeatureDisplay.FAILED, failed.display())
        assertFalse(changes.last().isCurrent())
        assertEquals(FeatureState.ACTIVE, failed.state)
        assertEquals(false, failed.options.first().saved)
        assertEquals(true, failed.options.first().running)
        val deferred = controller.setOptions("a", mapOf("two" to true)).single()
        assertEquals(FeatureDisplay.OPTIONS_AFTER_RESTART, deferred.display())
        assertEquals(2, changes.size)
        running = listOf(FeatureStatus("a", FeatureState.DISABLED))
        assertTrue(controller.entries().single().options.all { it.running == null })
    }

    @Test fun `switch activation reads back manager state and safe mode never invokes the applier`() {
        val changes = mutableListOf<FeatureChange>()
        val controller = HostSettingsController(
            listOf(FeatureDefault("b", false, ActivationPolicy(ActivationTiming.NEXT_EVENT))), switches,
            coordinator = FeatureActivationCoordinator { change ->
                changes += change
                assertEquals(change.enabled, stored.getValue(change.id))
                running = listOf(FeatureStatus(change.id, if (change.enabled) FeatureState.ACTIVE else FeatureState.DISABLED))
                ActivationResult.APPLIED
            },
        ) { running }
        assertEquals(FeatureDisplay.NEXT_EVENT, controller.set("b", true).single().display())
        assertEquals(FeatureDisplay.OFF, controller.set("b", false).single().display())
        assertEquals(FeatureDisplay.SAFE_MODE, controller.set("b", true, SettingsProtection(safeMode = true)).single().display())
        assertEquals(listOf(true, false), changes.map { it.enabled })
        assertFalse(changes.last().isCurrent())
    }

    @Test fun `a switch write that silently fails cannot publish to the applier`() {
        val broken = object : FeatureSwitches by switches {
            override fun write(featureId: String, enabled: Boolean) = Unit
        }
        val controller = HostSettingsController(
            listOf(FeatureDefault("b", false, ActivationPolicy(ActivationTiming.NEXT_EVENT))), broken,
            coordinator = FeatureActivationCoordinator { fail("unexpected activation"); ActivationResult.FAILED },
        ) { running }
        val failure = assertThrows(SettingsWriteException::class.java) { controller.set("b", true) }
        assertTrue(failure.restored)
        assertEquals(0L, controller.entries().single().revision)
    }
}
