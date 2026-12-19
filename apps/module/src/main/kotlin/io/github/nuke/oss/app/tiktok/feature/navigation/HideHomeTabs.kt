package io.github.nuke.oss.app.tiktok.feature.navigation

import io.github.nuke.oss.app.shared.dex.DexResolver
import io.github.nuke.oss.app.shared.dex.UsesDexQueries
import io.github.nuke.oss.app.shared.dex.methods
import io.github.nuke.oss.app.shared.registry.HookEntry
import io.github.nuke.oss.app.shared.settings.MultiOption
import io.github.nuke.oss.app.shared.settings.OptionValues
import io.github.nuke.oss.app.tiktok.feature.TikTokFeature
import io.github.nuke.oss.app.tiktok.feature.TikTokFeatureServices
import io.github.nuke.oss.app.tiktok.query.OptionQueries
import io.github.nuke.oss.hook.api.CallOutcome
import io.github.nuke.oss.hook.api.HookCapability
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature

// The two features subscribe to disjoint, source-verified builders. Even a very short top
// strip stays a top strip after filtering. Never mutate a list the host may reuse.
@HookEntry
internal class HideHomeTabs(
    override val id: String,
    private val resolver: DexResolver,
    private val hostClassLoader: ClassLoader,
    options: OptionValues,
) : RuntimeFeature, UsesDexQueries {
    override val dexQueries = listOf(when (id) {
        TOP_ID -> OptionQueries.TOP_TABS
        BOTTOM_ID -> OptionQueries.BOTTOM_TABS
        else -> error("Unknown tab feature $id")
    })
    private val hidden = options.multi(HIDDEN)

    override fun install(scope: FeatureScope) {
        if (hidden.isEmpty()) return
        val builder = resolver.methods(hostClassLoader, dexQueries).single()
        check(builder.parameterCount == 0 && builder.returnType.isAssignableFrom(ArrayList::class.java)) {
            "${builder.declaringClass.name}.${builder.name} is not a list builder"
        }
        builder.isAccessible = true
        scope.hooks.install(builder, HookSpec(
            id = "HideTabs",
            requiredCapabilities = setOf(HookCapability.OUTCOME_REWRITE),
            after = { call ->
                val tabs = (call.outcome as? CallOutcome.Returned)?.value as? List<*>
                if (tabs != null) {
                    val kept = withoutHidden(tabs, hidden)
                    if (kept.size != tabs.size) call.returnValue(kept)
                }
            },
        ))
    }

    companion object : TikTokFeature {
        const val BOTTOM_ID = "HideHomeBottomTabs"
        const val TOP_ID = "HideHomeTopTabs"
        const val HIDDEN = "hidden"

        // Tab ids as the host names them.
        val BOTTOM_TABS = listOf(
            "homepage_home", "homepage_familiar", "homepage_publish", "homepage_notification", "homepage_profile",
            "homepage_lucky_bag", "homepage_ai_search", "homepage_duoshan_discovery", "homepage_mall", "homepage_theater",
            "homepage_follow", "homepage_nearby",
        )
        val TOP_TABS = listOf(
            "homepage_hot_container", "homepage_mediumvideo", "homepage_hangout", "homepage_tablive", "homepage_nearby",
            "homepage_follow", "homepage_mall", "homepage_groupon", "homepage_pad_hot", "homepage_learn", "homepage_pad_game",
            "homepage_pad_campaign", "homepage_pad_web", "homepage_xtab", "homepage_shopping_lite", "homepage_pad_cinema",
            "homepage_pad_kids_v2", "homepage_novel_lite", "homepage_multiple_content", "homepage_video_hotsoon",
            "homepage_playlet_stream",
        )
        val BOTTOM_OPTIONS = listOf(MultiOption(HIDDEN, BOTTOM_TABS))
        val TOP_OPTIONS = listOf(MultiOption(HIDDEN, TOP_TABS))

        internal fun withoutHidden(tabs: List<*>, hidden: Set<String>): List<Any?> {
            val kept = tabs.filter { it !in hidden }
            return if (kept.isEmpty() && tabs.isNotEmpty()) arrayListOf(tabs.last()) else ArrayList(kept)
        }

        override fun create(services: TikTokFeatureServices) = with(services) {
            listOf(
                HideHomeTabs(BOTTOM_ID, resolver, hostClassLoader, options(BOTTOM_ID, BOTTOM_OPTIONS)),
                HideHomeTabs(TOP_ID, resolver, hostClassLoader, options(TOP_ID, TOP_OPTIONS)),
            )
        }
    }
}
