package io.github.nuke.oss.app.tiktok

import io.github.nuke.oss.core.Logger
import io.github.nuke.oss.hook.api.HookOwner
import io.github.nuke.oss.hook.runtime.DefaultHookService
import io.github.nuke.oss.hook.testing.FakeHookBackend
import io.github.nuke.oss.runtime.FeatureScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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

    @Test fun `guards both static boolean expand overloads without calling original`() {
        val backend = FakeHookBackend()
        val hooks = DefaultHookService(backend)
        val logs = ArrayList<String>()
        val guard = HotReloadDexCacheGuard(
            javaClass.classLoader!!,
            Logger { logs += it },
            targetClassName = FakeDexCacheExpandOpt::class.java.name,
        )
        val scope = FeatureScope(HookOwner(guard.id, "gen-1"), hooks)
        guard.install(scope)

        val oneArg = FakeDexCacheExpandOpt::class.java.getDeclaredMethod("expand", Int::class.javaPrimitiveType)
        val fourArg = FakeDexCacheExpandOpt::class.java.getDeclaredMethod(
            "expand",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
        )
        assertEquals(2, backend.attachments.get())
        assertTrue(logs.any { it == "feature=${HotReloadDexCacheGuard.ID} dex_cache_expand_guard_installed methods=2" })

        assertEquals(false, backend.call(oneArg, null, 4096))
        assertEquals(false, backend.call(fourArg, null, 4096, 4096, 4096, 4096))
        assertEquals(0, backend.originalCalls.get())

        scope.close()
        assertEquals(0, hooks.snapshot().sumOf { it.subscriptions })
        hooks.close()
        assertEquals(true, backend.call(oneArg, null, 4096))
        assertEquals(1, backend.originalCalls.get())
    }

    @Test fun `missing target class logs unavailable without throwing`() {
        val backend = FakeHookBackend()
        val hooks = DefaultHookService(backend)
        val logs = ArrayList<String>()
        val guard = HotReloadDexCacheGuard(
            javaClass.classLoader!!,
            Logger { logs += it },
            targetClassName = "com.example.missing.DexCacheExpandOpt",
        )
        val scope = FeatureScope(HookOwner(guard.id, "gen-1"), hooks)
        guard.install(scope)

        assertTrue(hooks.snapshot().isEmpty())
        assertTrue(logs.any { it.contains("dex_cache_expand_opt_unavailable") && it.contains("class_not_found") })
    }

    @Test fun `mismatched return type or instance methods are skipped safely`() {
        val backend = FakeHookBackend()
        val hooks = DefaultHookService(backend)
        val logs = ArrayList<String>()
        val guard = HotReloadDexCacheGuard(
            javaClass.classLoader!!,
            Logger { logs += it },
            targetClassName = MismatchedExpandOpt::class.java.name,
        )
        val scope = FeatureScope(HookOwner(guard.id, "gen-1"), hooks)
        guard.install(scope)

        assertTrue(hooks.snapshot().isEmpty())
        assertTrue(logs.any { it.contains("dex_cache_expand_opt_unavailable") && it.contains("no_matching_methods") })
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
        assertEquals(1, backend.attachments.get())
        scope.close()
    }
}
