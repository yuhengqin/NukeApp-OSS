package io.github.nuke.oss.app.tiktok

import io.github.nuke.oss.app.shared.settings.*
import io.github.nuke.oss.core.FeatureState
import io.github.nuke.oss.core.Logger
import io.github.nuke.oss.hook.api.HookFailureSink
import io.github.nuke.oss.hook.runtime.DefaultHookService
import io.github.nuke.oss.hook.testing.FakeHookBackend
import io.github.nuke.oss.runtime.FeatureManager
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeLifetime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class TaskHandoffTest {
    private val lifetime = RuntimeLifetime()
    private val manager = FeatureManager("task", DefaultHookService(FakeHookBackend(), HookFailureSink { error("unexpected hook") }), Logger {}, lifetime)
    private val installed = mutableListOf<Long>()
    private val original = Task(1)
    private val id = original.id
    private var ready = true
    private var preparation: () -> Unit = {}
    private var enabled = true
    private lateinit var binding: TaskBinding

    private inner class Task(val version: Long) : TaskFeature {
        override val id = "schedule"
        override val work = TaskWork()
        override fun install(scope: FeatureScope) {
            work.install(scope)
            installed += version
        }
    }

    private fun setup(timeout: Long = 5_000): HostSettingsController {
        binding = TaskBinding(original, lifetime, {}, timeout)
        manager.register(binding)
        manager.setEnabled(id, true)
        val options = listOf(NumberOption("version", 1, 1, 10))
        val coordinator = FeatureActivationCoordinator { change ->
            binding.apply(manager, change, change.isCurrent) {
                preparation()
                if (ready) Task(checkNotNull(change.saved).number("version")) else null
            }
        }
        return HostSettingsController(
            listOf(FeatureDefault(id, true, ActivationPolicy(ActivationTiming.HANDOFF))),
            object : FeatureSwitches {
                override fun read(featureId: String, default: Boolean) = enabled
                override fun write(featureId: String, enabled: Boolean) { this@TaskHandoffTest.enabled = enabled }
            },
            listOf(FeatureOptions(id, options, OptionValues.defaults(options))), MemoryOptionStore(), coordinator,
            snapshot = manager::snapshot,
        )
    }

    private fun HostSettingsController.edit(version: Int) = setOptions(id, mapOf("version" to version)).single()
    private fun HostSettingsController.settled() = runBlocking {
        withTimeout(5_000) { updates.first { it > 0 } }
        entries().single()
    }

    @Test fun `the last edit wins only after the submitted operation and its worker exit`() {
        val settings = setup()
        val permit = checkNotNull(original.work.enter())
        val blocked = CountDownLatch(1)
        val worker = lifetime.startThread("blocked-task") { blocked.await(5, TimeUnit.SECONDS) }
        original.work.track(worker)
        try {
            assertEquals(FeatureDisplay.APPLYING, settings.edit(2).display())
            assertNull(original.work.enter())
            assertEquals(FeatureDisplay.APPLYING, settings.set(id, false).single().display())
            settings.edit(3)
            settings.set(id, true)
            settings.edit(4)
            assertTrue(lifetime.prepare()!!.contains("task_handoff"))
            assertEquals(listOf(1L), installed)
            assertEquals(FeatureState.DISABLED, manager.snapshot().single().state)
        } finally {
            permit.close()
            blocked.countDown()
        }
        val row = settings.settled()
        assertFalse(worker.isAlive)
        assertEquals(FeatureDisplay.ACTIVE, row.display())
        assertEquals(4L, row.options.single().running)
        assertEquals(listOf(1L, 4L), installed)
        assertEquals(setOf(id), lifetime.expectedFeatures())
        assertEquals(FeatureState.DISABLED, settings.set(id, false).single().state)
        assertTrue(lifetime.expectedFeatures().isEmpty())
    }

    @Test fun `each installation waits for its own work even after rapid consecutive handoffs`() {
        val settings = setup()
        for (version in 2..8) {
            val previous = settings.updates.value
            val permit = checkNotNull(binding.feature.work.enter())
            assertEquals(FeatureDisplay.APPLYING, settings.edit(version).display())
            assertEquals(version - 1, installed.size)
            permit.close()
            permit.close()
            runBlocking { withTimeout(5_000) { settings.updates.first { it > previous } } }
            assertEquals(version.toLong(), settings.entries().single().options.single().running)
        }
        assertEquals((1L..8L).toList(), installed)
    }

    @Test fun `timeout preserves the barrier even across a second toggle`() {
        val settings = setup(20)
        val permit = checkNotNull(original.work.enter())
        settings.edit(2)
        assertEquals(FeatureHold.TIMEOUT, settings.settled().hold)
        settings.set(id, false)
        settings.set(id, true)
        assertEquals(listOf(1L), installed)
        permit.close()
        settings.edit(3)
        assertEquals(listOf(1L, 3L), installed)
        assertEquals(3L, settings.entries().single().options.single().running)
    }

    @Test fun `an invalidated generation cannot publish late`() {
        val settings = setup()
        val permit = checkNotNull(original.work.enter())
        settings.edit(2)
        settings.imported()
        permit.close()
        lifetime.close(io.github.nuke.oss.runtime.ReloadDeadline(5_000))
        assertEquals(listOf(1L), installed)
        assertEquals(FeatureState.DISABLED, manager.snapshot().single().state)
    }

    @Test fun `admission closes before preparation and stays closed if it fails`() {
        val settings = setup()
        preparation = {
            assertNull(original.work.enter())
            error("dependency unavailable")
        }
        assertEquals(FeatureDisplay.FAILED, settings.edit(2).display())
        assertEquals(FeatureState.DISABLED, manager.snapshot().single().state)
        preparation = {}
        assertEquals(FeatureDisplay.ACTIVE, settings.edit(3).display())
    }

    @Test fun `missing targets retire the old plan and correction can start a new one`() {
        val settings = setup()
        ready = false
        val missing = settings.edit(2)
        assertEquals(FeatureDisplay.MISSING_ADAPTATION, missing.display())
        assertEquals(FeatureState.DISABLED, missing.state)
        assertNull(original.work.enter())
        ready = true
        assertEquals(FeatureDisplay.ACTIVE, settings.edit(3).display())
        assertEquals(listOf(1L, 3L), installed)
    }
}
