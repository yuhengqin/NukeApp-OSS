package io.github.nuke.oss.app.tiktok.feature.general

import io.github.nuke.oss.app.shared.dex.DexResolver
import io.github.nuke.oss.app.shared.dex.UsesDexQueries
import io.github.nuke.oss.app.shared.dex.methods
import io.github.nuke.oss.app.shared.registry.HookEntry
import io.github.nuke.oss.app.shared.settings.LinesOption
import io.github.nuke.oss.app.shared.settings.OptionValues
import io.github.nuke.oss.app.tiktok.feature.LiveRule
import io.github.nuke.oss.app.tiktok.feature.TikTokFeature
import io.github.nuke.oss.app.tiktok.feature.TikTokFeatureServices
import io.github.nuke.oss.app.tiktok.query.OptionQueries
import io.github.nuke.oss.core.Logger
import io.github.nuke.oss.hook.api.HookCapability
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature

// Stops Douyin from loading the hot-update plugins the user lists. Plugin package names are only known once the host
// loads them, so each one is logged the first time it is seen; the list is then filled in from the log.
@HookEntry
internal class BlockPluginUpdates(
    private val resolver: DexResolver,
    private val hostClassLoader: ClassLoader,
    options: OptionValues,
    private val logger: Logger,
) : RuntimeFeature, UsesDexQueries, LiveRule {
    override val id = ID
    override val dexQueries = listOf(OptionQueries.PLUGIN_LOAD)
    private var blocked = options.lines(BLOCKED).toSet()
    private var installed = false
    private var gap = false
    private val seen = mutableMapOf<String, Int>()
    private var untrackedRules: Set<String>? = null
    private var conflictingLoads = false

    // A late enable missed any loads while the subscription was absent. Do not preinstall
    // a hook just to observe them. Keep the same bounded decision history across edits.
    @Synchronized
    override fun update(options: OptionValues) {
        if (!installed) gap = true
        blocked = options.lines(BLOCKED).toSet()
    }

    @Synchronized
    fun restartNeeded(): Boolean {
        val rules = if (installed) blocked else emptySet()
        if (conflictingLoads || (untrackedRules != null && untrackedRules != rules)) return true
        return (gap && rules.isNotEmpty()) || seen.any { (name, decisions) ->
            decisions != if (name in rules) BLOCK else ALLOW
        }
    }

    private fun reject(name: String): Boolean {
        val reject: Boolean
        val first: Boolean
        synchronized(this) {
            reject = name in blocked
            val previous = seen[name]
            first = previous == null && seen.size < MAX_LOGGED
            if (first || previous != null) {
                seen[name] = (previous ?: 0) or if (reject) BLOCK else ALLOW
            } else {
                if (untrackedRules == null) untrackedRules = blocked
                else if (untrackedRules != blocked) conflictingLoads = true
            }
        }
        if (first) logger.log("feature=$ID plugin_seen package=$name blocked=$reject")
        return reject
    }

    override fun install(scope: FeatureScope) {
        val load = resolver.methods(hostClassLoader, OptionQueries.PLUGIN_LOAD).single()
        val packageAt = load.parameterTypes.indexOf(String::class.java)
        check(load.returnType == Boolean::class.javaPrimitiveType && load.parameterCount == 2 && packageAt >= 0) {
            "${load.declaringClass.name}.${load.name} is not a boolean (package, ...) loader"
        }
        load.isAccessible = true
        scope.hooks.install(load, HookSpec(
            id = "BlockPlugins",
            requiredCapabilities = setOf(HookCapability.EARLY_RETURN),
            before = { call ->
                val name = call.argument(packageAt) as? String
                if (name != null && reject(name)) call.returnEarly(false)
            },
        ))
        synchronized(this) { installed = true }
        scope.own(AutoCloseable { synchronized(this) { installed = false } })
    }

    companion object : TikTokFeature {
        const val ID = "BlockPluginUpdates"
        const val BLOCKED = "blocked"
        private const val MAX_LOGGED = 256
        private const val ALLOW = 1
        private const val BLOCK = 2
        val OPTIONS = listOf(LinesOption(BLOCKED))

        override fun create(services: TikTokFeatureServices) = with(services) {
            listOf(BlockPluginUpdates(resolver, hostClassLoader, options(ID, OPTIONS), logger))
        }
    }
}
