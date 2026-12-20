package io.github.nuke.oss.app.shared.diagnostics

import io.github.nuke.oss.app.shared.dex.DexQueryUnavailable
import io.github.nuke.oss.core.FeatureState
import io.github.nuke.oss.core.Logger
import io.github.nuke.oss.hook.api.HookOwner
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.hook.runtime.DefaultHookService
import io.github.nuke.oss.hook.testing.ContractTargets
import io.github.nuke.oss.hook.testing.FakeHookBackend
import io.github.nuke.oss.runtime.FeatureManager
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature
import io.github.nuke.oss.runtime.FailurePhase
import io.github.nuke.oss.runtime.ReloadDeadline
import io.github.nuke.oss.runtime.RuntimeLifetime
import io.github.nuke.oss.script.ScriptException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

class FeatureDiagnosticsTest {
    private val store = MemoryDiagnosticsStore()
    private val disabled = mutableListOf<String>()
    private val logs = mutableListOf<String>()
    private val queued = ArrayList<Runnable>()
    private val manager = FeatureManager("generation", DefaultHookService(FakeHookBackend()), Logger {})
    private lateinit var owner: HookOwner
    private val target = ContractTargets::class.java.getMethod("echo", String::class.java)
    init {
        manager.register(object : RuntimeFeature {
            override val id = "f"
            override fun install(scope: FeatureScope) {
                owner = scope.hooks.install(target, HookSpec("observe", after = {})).owner
                scope.own(AutoCloseable { disabled += id })
            }
        })
        manager.setEnabled("f", true)
    }
    private val recorder = FailureRecorder(store, setOf("settings"), manager, Logger { logs += it }, Executor { queued += it }) { 42L }

    private fun drain() = queued.toList().also { queued.clear() }.forEach(Runnable::run)

    @Test fun `runtime close drains diagnostics and releases the generation thread factory`() {
        val lifetime = RuntimeLifetime()
        val worker = diagnosticsWorker(lifetime) as ThreadPoolExecutor
        val thread = worker.submit<Thread> { Thread.currentThread() }.get(5, TimeUnit.SECONDS)
        lifetime.close(ReloadDeadline(5_000))
        assertEquals("nuke-diagnostics", thread.name)
        assertFalse(thread.isAlive)
        assertTrue(worker.isTerminated)
        assertNull(worker.threadFactory.javaClass.classLoader)
    }

    @Test fun `a record survives storage, with or without a message`() {
        val full = FailureRecord("f", FailurePhases.INSTALL, "java.lang.IllegalStateException", "line one\nline two", "at a\nat b", 7)
        assertEquals(full, FailureRecord.decode("f", full.encode()))
        val bare = full.copy(message = null)
        assertEquals(bare, FailureRecord.decode("f", bare.encode()))
    }

    @Test fun `a separator inside the text cannot split a record`() {
        val record = FailureRecord("f", FailurePhases.INSTALL, "E", "a\u0000b", "trace", 7)
        assertFalse(record.encode().contains('\u0000'))
        assertEquals(record, FailureRecord.decode("f", record.encode()))
        assertEquals(record.copy(message = "ab"), FailureRecord.decode("f", "install\u0000E\u0000ab\u0000trace\u00007"))
        assertNull(FailureRecord.decode("f", "[1,2,null,4,5]"))
        assertNull(FailureRecord.decode("f", "garbage"))
        assertNull(FailureRecord.decode("f", "a\u0000b\u0000c\u0000d\u0000not-a-time"))
    }

    @Test fun `a missing Dex query is named apart from other install failures`() {
        assertEquals(FailurePhases.DEX_FIND, FailurePhases.of(FailurePhase.INSTALL, DexQueryUnavailable("gone")))
        assertEquals(FailurePhases.DEX_FIND, FailurePhases.of(FailurePhase.INSTALL, RuntimeException("wrapped", DexQueryUnavailable("gone"))))
        assertEquals(FailurePhases.SCRIPT, FailurePhases.of(FailurePhase.INSTALL, ScriptException(ScriptException.TIMEOUT, "spun")))
        assertEquals(FailurePhases.INSTALL, FailurePhases.of(FailurePhase.INSTALL, IllegalStateException("bug")))
        assertEquals(FailurePhases.BEFORE_CALLBACK, FailurePhases.of(FailurePhase.BEFORE_CALLBACK, DexQueryUnavailable("gone")))
    }

    @Test fun `the failing thread only queues, and the first failure of a feature is kept`() {
        recorder.reportCallback(owner, FailurePhase.AFTER_CALLBACK, IllegalStateException("first"))
        recorder.reportCallback(owner, FailurePhase.AFTER_CALLBACK, IllegalStateException("second"))
        assertTrue(store.read().isEmpty())
        assertTrue(disabled.isEmpty())
        drain()
        val record = store.read().single()
        assertEquals(FailurePhases.AFTER_CALLBACK, record.phase)
        assertEquals("first", record.message)
        assertEquals(42L, record.timestamp)
        assertEquals(listOf("f"), disabled)
    }

    @Test fun `queued failures and late callbacks cannot stop a new installation or consume its first failure`() {
        val old = owner
        recorder.reportCallback(old, FailurePhase.BEFORE_CALLBACK, IllegalStateException("queued"))
        manager.setEnabled("f", false)
        manager.setEnabled("f", true)
        drain()
        assertTrue(store.read().isEmpty())
        assertEquals(FeatureState.ACTIVE, manager.snapshot().single().state)
        recorder.reportCallback(old, FailurePhase.AFTER_CALLBACK, IllegalStateException("late"))
        recorder.reportCallback(owner, FailurePhase.AFTER_CALLBACK, IllegalStateException("current"))
        drain()
        assertEquals("current", store.read().single().message)
        assertEquals(FeatureState.DISABLED, manager.snapshot().single().state)
    }

    @Test fun `an install failure is recorded without switching anything off`() {
        recorder.report("f", FailurePhase.INSTALL, IllegalStateException("install"))
        drain()
        assertEquals(FailurePhases.INSTALL, store.read().single().phase)
        assertTrue(disabled.isEmpty())
    }

    @Test fun `an exempt feature is recorded but never locked`() {
        recorder.reportCallback(HookOwner("settings", "generation"), FailurePhase.BEFORE_CALLBACK, IllegalStateException("click"))
        recorder.report("f", FailurePhase.INSTALL, IllegalStateException("install"))
        drain()
        assertTrue(disabled.isEmpty())
        assertEquals(setOf("settings", "f"), store.read().map { it.featureId }.toSet())
        assertEquals(setOf("f"), recorder.locked())
    }

    @Test fun `a store that fails is logged and the feature is still locked`() {
        val broken = object : DiagnosticsStore by MemoryDiagnosticsStore() {
            override fun write(record: FailureRecord) = throw IllegalStateException("disk full")
        }
        val failing = FailureRecorder(broken, emptySet(), manager, Logger { logs += it }, Executor { it.run() })
        failing.reportCallback(owner, FailurePhase.AFTER_CALLBACK, IllegalStateException("boom"))
        assertEquals(listOf("f"), disabled)
        assertTrue(logs.any { "diagnostics_write_failed" in it })
    }

    @Test fun `very long traces and messages are bounded`() {
        val error = IllegalStateException("m".repeat(10_000))
        recorder.report("f", FailurePhase.INSTALL, error)
        drain()
        val record = store.read().single()
        assertTrue(record.message!!.length <= 2_000)
        assertTrue(record.stackTrace.length <= 16_000)
    }
}
