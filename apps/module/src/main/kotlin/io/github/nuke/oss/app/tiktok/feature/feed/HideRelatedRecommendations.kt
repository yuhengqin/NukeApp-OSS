package io.github.nuke.oss.app.tiktok.feature.feed

import io.github.nuke.oss.app.shared.dex.DexResolver
import io.github.nuke.oss.app.shared.dex.UsesDexQueries
import io.github.nuke.oss.app.shared.dex.methods
import io.github.nuke.oss.app.shared.registry.HookEntry
import io.github.nuke.oss.app.tiktok.feature.TikTokFeature
import io.github.nuke.oss.app.tiktok.feature.TikTokFeatureServices
import io.github.nuke.oss.app.tiktok.query.FeedQueries
import io.github.nuke.oss.hook.api.HookCapability
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature
import java.lang.reflect.Modifier

// The panel and the two-column home feed share C2Adapter. Decline the panel action instead of emptying that adapter.
@HookEntry
internal class HideRelatedRecommendations(
    private val resolver: DexResolver,
    private val hostClassLoader: ClassLoader,
) : RuntimeFeature, UsesDexQueries {
    override val id = "HideRelatedRecommendations"
    override val dexQueries = listOf(FeedQueries.CAPTION_RELATED_PANEL)

    override fun install(scope: FeatureScope) {
        val panel = resolver.methods(hostClassLoader, dexQueries).single()
        val types = panel.parameterTypes
        check(Modifier.isStatic(panel.modifiers) && panel.returnType.isEnum && types.size == 4 &&
            types[2] == String::class.java && types[3] == String::class.java) {
            "${panel.declaringClass.name}.${panel.name} is not a caption panel handler"
        }
        scope.hooks.install(panel, HookSpec(
            id = "SkipCaptionRecommendations",
            requiredCapabilities = setOf(HookCapability.EARLY_RETURN),
            before = { call ->
                // A null result lets Mensa continue to its ordinary text expansion handler.
                when (call.argument(2)) {
                    "click_caption", "click_btn", "click_blank" -> call.returnEarly(null)
                }
            },
        ))
    }

    companion object : TikTokFeature {
        override fun create(services: TikTokFeatureServices) = with(services) {
            listOf(HideRelatedRecommendations(resolver, hostClassLoader))
        }
    }
}
