package io.github.nuke.oss.app.tiktok.feature.playback

import io.github.nuke.oss.app.shared.dex.DexResolver
import io.github.nuke.oss.app.shared.dex.UsesDexQueries
import io.github.nuke.oss.app.shared.dex.methods
import io.github.nuke.oss.app.shared.registry.HookEntry
import io.github.nuke.oss.app.tiktok.feature.TikTokFeature
import io.github.nuke.oss.app.tiktok.feature.TikTokFeatureServices
import io.github.nuke.oss.app.tiktok.query.TikTokQueries
import io.github.nuke.oss.hook.api.CallOutcome
import io.github.nuke.oss.hook.api.HookCapability
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.WeakHashMap

// A surface-available event also initializes the first video's controls. Leave that event
// intact and use the panel's own pause action when returning to the same video.
@HookEntry
internal class BlockForegroundPlaybackResume(
    private val resolver: DexResolver,
    private val hostClassLoader: ClassLoader,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) : RuntimeFeature, UsesDexQueries {
    override val id = "BlockForegroundPlaybackResume"
    override val dexQueries = listOf(TikTokQueries.CURRENT_AWEME, TikTokQueries.PAUSE)

    private class Stopped(video: Any) {
        val video = WeakReference(video)
        val thread = Thread.currentThread()
        var resumedAt: Long? = null
        var paused = false
    }

    override fun install(scope: FeatureScope) {
        val (current, pause) = resolver.methods(hostClassLoader, dexQueries)
        val panel = current.declaringClass
        check(current.parameterCount == 0 && !current.returnType.isPrimitive &&
            pause.declaringClass == panel && pause.returnType == Void.TYPE &&
            pause.parameterTypes.singleOrNull() == Boolean::class.javaPrimitiveType) {
            "Unexpected current video or pause signature on ${panel.name}"
        }
        current.isAccessible = true
        pause.isAccessible = true
        val stop = panel.getDeclaredMethod("onStop")
        val resume = panel.getDeclaredMethod("onResume")
        val destroy = panel.getDeclaredMethod("onDestroyView")
        val gate = panel.getDeclaredMethod("checkCanPlay", current.returnType, Int::class.javaPrimitiveType)
        check(gate.returnType == Boolean::class.javaPrimitiveType) { "Unexpected playback gate on ${panel.name}" }

        val stopped = Collections.synchronizedMap(WeakHashMap<Any, Stopped>())
        scope.hooks.install(stop, HookSpec(id = "RememberStoppedVideo", after = { call ->
            val owner = call.receiver ?: return@HookSpec
            stopped.remove(owner)
            if (call.outcome is CallOutcome.Returned) {
                current.invoke(owner)?.let { stopped[owner] = Stopped(it) }
            }
        }))
        scope.hooks.install(destroy, HookSpec(id = "ForgetStoppedVideo", before = { call ->
            stopped.remove(call.receiver)
        }))
        scope.hooks.install(resume, HookSpec(id = "ReturningVideo", after = { call ->
            val owner = call.receiver ?: return@HookSpec
            val state = stopped.remove(owner) ?: return@HookSpec
            val video = state.video.get() ?: return@HookSpec
            if (state.resumedAt == null && call.outcome is CallOutcome.Returned && current.invoke(owner) === video) {
                state.resumedAt = clock()
                stopped[owner] = state
            }
        }))
        // On return the panel asks to resume, then surfaces for the current and adjacent
        // videos arrive in any order. Only decline automatic playback of the stopped one.
        scope.hooks.install(gate, HookSpec(
            id = "BlockReturningPlayback",
            requiredCapabilities = setOf(HookCapability.OUTCOME_REWRITE),
            after = { call ->
                val owner = call.receiver ?: return@HookSpec
                val state = stopped[owner] ?: return@HookSpec
                // Only the lifecycle thread may inspect the selected holder or pause the player.
                if (Thread.currentThread() !== state.thread) return@HookSpec
                val since = state.resumedAt ?: return@HookSpec
                val video = state.video.get()
                if (video == null || clock() - since > RETURN_MS || current.invoke(owner) !== video) {
                    stopped.remove(owner)
                    return@HookSpec
                }
                if (call.argument(0) !== video) return@HookSpec
                val reason = call.argument(1)
                // A single resume may be followed by a surface check. A new playback
                // request or a page change ends the handoff even if no surface arrived.
                if (reason != RESUME || state.paused) {
                    stopped.remove(owner)
                    if (reason != SURFACE) return@HookSpec
                }
                if ((call.outcome as? CallOutcome.Returned)?.value != true) return@HookSpec
                if (!state.paused) {
                    state.paused = true
                    pause.invoke(owner, true)
                }
                call.returnValue(false)
            },
        ))
    }

    companion object : TikTokFeature {
        private const val RESUME = 1
        private const val SURFACE = 3
        // Do not carry an unused resume decision into later interaction on the same page.
        private const val RETURN_MS = 1_000L

        override fun create(services: TikTokFeatureServices) = with(services) {
            listOf(BlockForegroundPlaybackResume(resolver, hostClassLoader))
        }
    }
}
