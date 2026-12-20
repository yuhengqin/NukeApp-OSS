package io.github.nuke.oss.runtime

import org.junit.Assert.*
import org.junit.Test
import io.github.nuke.oss.core.FeatureState
import io.github.nuke.oss.core.Logger
import io.github.nuke.oss.hook.api.*
import io.github.nuke.oss.hook.runtime.DefaultHookService
import io.github.nuke.oss.hook.testing.ContractTargets
import io.github.nuke.oss.hook.testing.FakeHookBackend

class FeatureManagerTest {
    private val backend = FakeHookBackend()
    private val hooks = DefaultHookService(backend)
    private val manager = FeatureManager("g", hooks, Logger {})
    private val target = ContractTargets::class.java.getMethod("echo", String::class.java)

    @Test fun `staged replacement switches the entire owner once and rolls back rejected candidates`() {
        val events = mutableListOf<String>()
        fun version(name: String, prepare: () -> Unit = {}) = object : RuntimeFeature {
            override val id = "feature"
            override fun install(scope: FeatureScope) {
                scope.own(AutoCloseable { events += "close $name" })
                scope.hooks.install(target, HookSpec("rule", priority = 1, before = {
                    events += "enter $name"
                }, after = { events += "exit $name" }))
                prepare()
            }
        }
        manager.register(version("old"))
        manager.setEnabled("feature", true)
        val call = { backend.call(target, null, "original") }
        assertThrows(IllegalStateException::class.java) {
            manager.replace(version("broken") { call(); error("missing target") })
        }
        var current = true
        assertFalse(manager.replace(version("stale") { current = false }) { current })
        call()
        assertEquals(listOf("enter old", "exit old", "close broken", "close stale", "enter old", "exit old"), events)
        events.clear()
        var swap = true
        val other = hooks.install(HookOwner("other", "g"), target, HookSpec("rule", before = {
            events += "other"
            if (swap) {
                swap = false
                check(manager.replace(version("new")))
            }
        }))
        call()
        call()
        assertEquals(listOf("enter old", "other", "close old", "exit old", "enter new", "other", "exit new"), events)
        assertEquals(1, backend.attachments.get())
        assertEquals(2, hooks.snapshot().single().subscriptions)
        other.close()
        manager.setEnabled("feature", false)
        assertEquals(0, hooks.snapshot().single().subscriptions)
    }

    @Test fun `UI publication follows retirement and is skipped on rollback`() {
        val events = mutableListOf<String>()
        fun version(name: String) = object : RuntimeFeature {
            override val id = "screen"
            override fun install(scope: FeatureScope) {
                scope.own(AutoCloseable { events += "close $name" })
                scope.onActivated { events += "bind $name" }
                check(name != "rejected")
            }
        }
        manager.register(version("original"))
        manager.setEnabled("screen", true)
        assertThrows(IllegalStateException::class.java) { manager.replace(version("rejected")) }
        assertTrue(manager.replace(version("current")))
        manager.setEnabled("screen", false)
        assertEquals(listOf("bind original", "close rejected", "close original", "bind current", "close current"), events)
    }

    @Test fun `failed feature installation rolls back earlier subscriptions`() {
        manager.register(object : RuntimeFeature {
            override val id = "feature"
            override fun install(scope: FeatureScope) {
                scope.hooks.install(target, HookSpec("first", before = { it.returnEarly("bad") }))
                error("later target failed")
            }
        })
        assertEquals(FeatureState.FAILED, manager.setEnabled("feature", true).state)
        assertEquals("original", backend.call(target, null, "original"))
        assertEquals(0, hooks.snapshot().single().subscriptions)
    }

    @Test fun `install and close failures reach the failure sink with the error itself`() {
        val reported = mutableListOf<Triple<String, FailurePhase, Throwable>>()
        manager.failureSink = FeatureFailureSink { id, phase, error -> reported += Triple(id, phase, error) }
        val installError = IllegalStateException("target missing")
        manager.register(object : RuntimeFeature {
            override val id = "broken"
            override fun install(scope: FeatureScope) = throw installError
        })
        val closeError = IllegalStateException("release failed")
        manager.register(object : RuntimeFeature {
            override val id = "sticky"
            override fun install(scope: FeatureScope) { scope.own(AutoCloseable { throw closeError }) }
        })
        manager.setEnabled("broken", true)
        manager.setEnabled("sticky", true)
        assertThrows(IllegalStateException::class.java) { manager.setEnabled("sticky", false) }
        assertEquals(listOf("broken" to FailurePhase.INSTALL, "sticky" to FailurePhase.UNINSTALL), reported.map { it.first to it.second })
        assertSame(installError, reported[0].third)
        assertSame(closeError, reported[1].third)
    }

    @Test fun `a failing sink is logged and never breaks the feature`() {
        val logs = mutableListOf<String>()
        val logged = FeatureManager("g", hooks, Logger { logs += it })
        logged.failureSink = FeatureFailureSink { _, _, _ -> throw IllegalStateException("store down") }
        logged.register(object : RuntimeFeature {
            override val id = "broken"
            override fun install(scope: FeatureScope) = error("install failed")
        })
        assertEquals(FeatureState.FAILED, logged.setEnabled("broken", true).state)
        logged.reportFailure("broken", FailurePhase.AFTER_CALLBACK, IllegalStateException("callback"))
        assertEquals(2, logs.count { "failure_sink_failed" in it })
    }

    @Test fun `enable disable reenable lifecycle preserves ownership`() {
        manager.register(object : RuntimeFeature {
            override val id = "feature"
            override fun install(scope: FeatureScope) {
                scope.hooks.install(target, HookSpec("first", before = { it.returnEarly("on") }))
            }
        })
        assertEquals(FeatureState.ACTIVE, manager.setEnabled("feature", true).state)
        manager.setEnabled("feature", true)
        assertEquals("on", backend.call(target, null, "off"))
        assertEquals(FeatureState.DISABLED, manager.setEnabled("feature", false).state)
        assertEquals("off", backend.call(target, null, "off"))
        manager.setEnabled("feature", true)
        assertEquals("on", backend.call(target, null, "off"))
        assertEquals(1, backend.attachments.get())
    }

    @Test fun `replacing a subscription during a shared call preserves the old pair and the other owner`() {
        val order = mutableListOf<String>()
        var installs = 0
        manager.register(object : RuntimeFeature {
            override val id = "first"
            override fun install(scope: FeatureScope) {
                val number = ++installs
                scope.hooks.install(target, HookSpec("observe", priority = 1, before = {
                    order += "enter$number"
                    if (number == 1) {
                        manager.setEnabled(id, false)
                        manager.setEnabled(id, true)
                    }
                }, after = { order += "exit$number" }))
            }
        })
        manager.register(object : RuntimeFeature {
            override val id = "second"
            override fun install(scope: FeatureScope) {
                scope.hooks.install(target, HookSpec("observe", before = { order += "enter" }, after = { order += "exit" }))
            }
        })
        manager.setEnabled("second", true)
        manager.setEnabled("first", true)
        repeat(2) { assertEquals("host", backend.call(target, null, "host")) }
        assertEquals(listOf("enter1", "enter", "exit", "exit1", "enter2", "enter", "exit", "exit2"), order)
        assertEquals(1, backend.attachments.get())
        assertEquals(2, hooks.snapshot().single().subscriptions)
    }

    @Test fun `a failed subscription on a shared target does not affect another owner or its next call`() {
        val failures = mutableListOf<HookFailure>()
        val service = DefaultHookService(backend, HookFailureSink { failures += it })
        val features = FeatureManager("g", service, Logger {})
        features.register(object : RuntimeFeature {
            override val id = "broken"
            override fun install(scope: FeatureScope) {
                scope.hooks.install(target, HookSpec("same", priority = 1, before = {
                    it.returnEarly("broken")
                    error("rejected")
                }))
            }
        })
        features.register(object : RuntimeFeature {
            override val id = "healthy"
            override fun install(scope: FeatureScope) {
                scope.hooks.install(target, HookSpec("same", after = { it.returnValue("healthy") }))
            }
        })
        features.setEnabled("broken", true)
        features.setEnabled("healthy", true)
        assertEquals("healthy", backend.call(target, null, "host"))
        val failure = failures.single()
        assertEquals("before", failure.phase)
        features.disableIfCurrent(failure.owner) {}
        assertEquals("healthy", backend.call(target, null, "host"))
        assertEquals(1, failures.size)
        assertEquals(1, service.snapshot().single().subscriptions)
        assertEquals(1, backend.attachments.get())
    }

    @Test fun `reload admission and expectations follow accepted changes within one generation`() {
        val lifetime = RuntimeLifetime()
        val features = FeatureManager("g", hooks, Logger {}, lifetime, recovering = true)
        val recovering = mutableListOf<Boolean>()
        features.register(object : RuntimeFeature {
            override val id = "feature"
            override fun install(scope: FeatureScope) {
                recovering += scope.recovering
                assertEquals("feature_change", lifetime.prepare())
                scope.hooks.install(target, HookSpec("observe", after = {}))
            }
        })
        features.setEnabled("feature", true)
        lifetime.recoverCurrentState()
        assertEquals(setOf("feature"), lifetime.expectedFeatures())
        features.setEnabled("feature", false) { false }
        assertEquals(setOf("feature"), lifetime.expectedFeatures())
        features.setEnabled("feature", false)
        assertTrue(lifetime.expectedFeatures().isEmpty())
        assertNull(lifetime.prepare())
        assertThrows(IllegalStateException::class.java) { features.setEnabled("feature", true) }
        assertTrue(lifetime.expectedFeatures().isEmpty())
        lifetime.resume()
        features.setEnabled("feature", true)
        assertEquals(listOf(true, false), recovering)
        assertEquals(setOf("feature"), lifetime.expectedFeatures())
    }

    @Test fun `closing scope is idempotent and prevents further installs`() {
        val scope = FeatureScope(HookOwner("f", "g"), hooks)
        scope.hooks.install(target, HookSpec("first", before = {}))
        scope.close(); scope.close()
        assertThrows(IllegalStateException::class.java) { scope.hooks.install(target, HookSpec("next", before = {})) }
    }

    @Test fun `owned resources close with the scope newest first and only once`() {
        val closed = ArrayList<String>()
        val scope = FeatureScope(HookOwner("f", "g"), hooks)
        scope.hooks.install(target, HookSpec("first", before = { it.returnEarly("on") }))
        scope.own(AutoCloseable { closed += "timer" })
        scope.own(AutoCloseable { closed += "task" })
        scope.close(); scope.close()
        assertEquals(listOf("task", "timer"), closed)
        assertEquals("off", backend.call(target, null, "off"))
        scope.own(AutoCloseable { closed += "late" })
        assertEquals(listOf("task", "timer", "late"), closed)
    }

    @Test fun `scope closes every hook even if a release fails`() {
        var released = 0
        val service = object : HookService {
            override fun install(owner: HookOwner, target: java.lang.reflect.Executable, spec: HookSpec) = object : HookHandle {
                override val id = spec.id
                override val owner = owner
                override fun close() { released++; error("release-$id") }
            }
        }
        val scope = FeatureScope(HookOwner("f", "g"), service)
        scope.hooks.install(target, HookSpec("a", before = {}))
        scope.hooks.install(target, HookSpec("b", before = {}))
        val failure = assertThrows(IllegalStateException::class.java) { scope.close() }
        assertEquals(2, released)
        assertEquals(1, failure.suppressed.size)
    }

    @Test fun `closed manager cannot enable old features`() {
        manager.register(object : RuntimeFeature {
            override val id = "feature"
            override fun install(scope: FeatureScope) {}
        })
        manager.close()
        assertEquals(FeatureState.CLOSED, manager.snapshot().single().state)
        assertThrows(IllegalStateException::class.java) { manager.setEnabled("feature", true) }
    }

    @Test fun `recursive feature installation fails and rolls back`() {
        manager.register(object : RuntimeFeature {
            override val id = "feature"
            override fun install(scope: FeatureScope) {
                scope.hooks.install(target, HookSpec("a", before = { it.returnEarly("on") }))
                manager.setEnabled(id, true)
            }
        })
        assertEquals(FeatureState.FAILED, manager.setEnabled("feature", true).state)
        assertEquals("off", backend.call(target, null, "off"))
    }

    @Test fun `closing manager during installation cannot publish an active feature`() {
        manager.register(object : RuntimeFeature {
            override val id = "feature"
            override fun install(scope: FeatureScope) {
                scope.hooks.install(target, HookSpec("a", before = { it.returnEarly("on") }))
                manager.close()
            }
        })
        assertEquals(FeatureState.CLOSED, manager.setEnabled("feature", true).state)
        assertEquals("off", backend.call(target, null, "off"))
    }
}
