package io.github.nuke.oss.app.tiktok

import io.github.nuke.oss.core.FeatureState
import io.github.nuke.oss.core.Logger
import io.github.nuke.oss.hook.api.BackendBinding
import io.github.nuke.oss.hook.api.BackendCallbacks
import io.github.nuke.oss.hook.api.CapabilitySupport
import io.github.nuke.oss.hook.api.HookBackend
import io.github.nuke.oss.hook.api.HookCapability
import io.github.nuke.oss.hook.api.HookOwner
import io.github.nuke.oss.hook.api.SupportLevel
import io.github.nuke.oss.hook.runtime.DefaultHookService
import io.github.nuke.oss.hook.testing.FakeHookBackend
import io.github.nuke.oss.runtime.FeatureManager
import io.github.nuke.oss.runtime.FeatureScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Executable

class HotReloadDexCacheGuardTest {
    private object FakeDexCacheExpandOpt {
        @JvmStatic fun expand(size: Int): Boolean = size > 1024
        @JvmStatic fun expand(a: Int, b: Int, c: Int, d: Int): Boolean = a > 1024
    }

    private object MismatchedExpandOpt {
        @JvmStatic fun expand(size: Int): Int = size
        fun expand(a: Int, b: Int, c: Int, d: Int): Boolean = a > 0
    }

    private object UninitTracker {
        var initialized = false
    }

    private object UninitProbe {
        init {
            UninitTracker.initialized = true
        }

        @JvmStatic fun expand(size: Int): Boolean = size > 0
    }

    @Test fun `guards both static boolean expand overloads and closes cleanly through FeatureManager`() {
        val backend = FakeHookBackend()
        val hooks = DefaultHookService(backend)
        val logs = ArrayList<String>()
        val logger = Logger { logs += it }
        val guard = HotReloadDexCacheGuard(
            javaClass.classLoader!!,
            logger,
            targetClassName = FakeDexCacheExpandOpt::class.java.name,
        )
        val manager = FeatureManager("gen-1", hooks, logger)
        manager.register(guard)
        val status = manager.setEnabled(guard.id, true)

        val oneArg = FakeDexCacheExpandOpt::class.java.getDeclaredMethod("expand", Int::class.javaPrimitiveType)
        val fourArg = FakeDexCacheExpandOpt::class.java.getDeclaredMethod(
            "expand",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        )
        assertEquals(FeatureState.ACTIVE, status.state)
        assertEquals(HotReloadDexCacheGuard.State.Active(2), guard.state)
        assertEquals(2, backend.attachments.get())
        assertTrue(logs.any { it == "feature=${HotReloadDexCacheGuard.ID} dex_cache_expand_guard_installed methods=2" })

        assertEquals(false, backend.call(oneArg, null, 4096))
        assertEquals(false, backend.call(fourArg, null, 4096, 4096, 4096, 4096))
        assertEquals(0, backend.originalCalls.get())

        manager.close()
        assertEquals(HotReloadDexCacheGuard.State.Closed, guard.state)
        assertEquals(0, hooks.snapshot().sumOf { it.subscriptions })
        hooks.close()
        assertEquals(true, backend.call(oneArg, null, 4096))
        assertEquals(1, backend.originalCalls.get())
    }

    @Test fun `missing target class marks guard FAILED as Unavailable instead of ACTIVE`() {
        val backend = FakeHookBackend()
        val hooks = DefaultHookService(backend)
        val logs = ArrayList<String>()
        val logger = Logger { logs += it }
        val guard = HotReloadDexCacheGuard(
            javaClass.classLoader!!,
            logger,
            targetClassName = "com.example.missing.DexCacheExpandOpt",
        )
        val manager = FeatureManager("gen-1", hooks, logger)
        manager.register(guard)
        val status = manager.setEnabled(guard.id, true)

        assertEquals(FeatureState.FAILED, status.state)
        assertEquals(HotReloadDexCacheGuard.State.Unavailable("class_not_found"), guard.state)
        assertTrue(status.reason.orEmpty().contains("DexCacheExpandUnavailableException"))
        assertTrue(status.reason.orEmpty().contains("class_not_found"))
        assertTrue(hooks.snapshot().isEmpty())
        assertEquals(0, backend.attachments.get())
        assertTrue(logs.any { it.contains("dex_cache_expand_opt_unavailable") && it.contains("class_not_found") })
    }

    @Test fun `mismatched return type or instance methods mark guard FAILED as Unavailable`() {
        val backend = FakeHookBackend()
        val hooks = DefaultHookService(backend)
        val logs = ArrayList<String>()
        val logger = Logger { logs += it }
        val guard = HotReloadDexCacheGuard(
            javaClass.classLoader!!,
            logger,
            targetClassName = MismatchedExpandOpt::class.java.name,
        )
        val manager = FeatureManager("gen-1", hooks, logger)
        manager.register(guard)
        val status = manager.setEnabled(guard.id, true)

        assertEquals(FeatureState.FAILED, status.state)
        assertEquals(HotReloadDexCacheGuard.State.Unavailable("no_matching_methods"), guard.state)
        assertTrue(status.reason.orEmpty().contains("no_matching_methods"))
        assertTrue(hooks.snapshot().isEmpty())
        assertEquals(0, backend.attachments.get())
        assertTrue(logs.any { it.contains("dex_cache_expand_opt_unavailable") && it.contains("no_matching_methods") })
    }

    @Test fun `hook install failure marks guard FAILED as InstallFailed distinct from Unavailable`() {
        val backend = object : HookBackend {
            override val id = "failing-test-only"
            var attached = 0
            override fun support(target: Executable, capability: HookCapability) = CapabilitySupport(
                if (capability == HookCapability.EARLY_RETURN) SupportLevel.UNAVAILABLE else SupportLevel.AVAILABLE,
                reason = "early return unsupported",
            )
            override fun attach(target: Executable, callbacks: BackendCallbacks): BackendBinding {
                attached++
                return object : BackendBinding { override fun retire() = Unit }
            }
        }
        val hooks = DefaultHookService(backend)
        val logs = ArrayList<String>()
        val logger = Logger { logs += it }
        val guard = HotReloadDexCacheGuard(
            javaClass.classLoader!!,
            logger,
            targetClassName = FakeDexCacheExpandOpt::class.java.name,
        )
        val manager = FeatureManager("gen-1", hooks, logger)
        manager.register(guard)
        val status = manager.setEnabled(guard.id, true)

        assertEquals(FeatureState.FAILED, status.state)
        assertTrue(guard.state is HotReloadDexCacheGuard.State.InstallFailed)
        assertEquals(0, backend.attached)
        assertTrue(hooks.snapshot().isEmpty())
        assertTrue(logs.any { it.contains("dex_cache_expand_guard_install_failed") })
    }

    @Test fun `uses initialize false when resolving target class`() {
        val backend = FakeHookBackend()
        val hooks = DefaultHookService(backend)
        val logs = ArrayList<String>()
        val guard = HotReloadDexCacheGuard(
            javaClass.classLoader!!,
            Logger { logs += it },
            targetClassName = UninitProbe::class.java.name,
        )
        val scope = FeatureScope(HookOwner(guard.id, "gen-1"), hooks)
        guard.install(scope)

        assertFalse(UninitTracker.initialized)
        assertEquals(HotReloadDexCacheGuard.State.Active(1), guard.state)
        assertEquals(1, backend.attachments.get())
        scope.close()
        assertEquals(HotReloadDexCacheGuard.State.Closed, guard.state)
    }
}
