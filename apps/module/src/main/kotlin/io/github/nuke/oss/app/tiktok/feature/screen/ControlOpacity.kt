package io.github.nuke.oss.app.tiktok.feature.screen

import io.github.nuke.oss.app.shared.registry.HookEntry
import io.github.nuke.oss.app.shared.settings.NumberOption
import io.github.nuke.oss.app.shared.settings.OptionValues
import io.github.nuke.oss.app.shared.settings.ToggleOption
import io.github.nuke.oss.app.tiktok.feature.TikTokFeature
import io.github.nuke.oss.app.tiktok.feature.TikTokFeatureServices
import io.github.nuke.oss.app.tiktok.sdk.screen.CleanNode
import io.github.nuke.oss.app.tiktok.sdk.screen.planOpacity
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature

internal fun interface OpacityScreen {
    fun install(scope: FeatureScope, featureId: String, levels: OpacityLevels)
}

internal class OpacityLevels(options: OptionValues) {
    val bottom = options.number(ControlOpacity.BOTTOM) / 100f
    val caption = if (options.toggle(ControlOpacity.SEPARATE_CAPTION)) options.number(ControlOpacity.CAPTION) / 100f else bottom
    val top = options.number(ControlOpacity.TOP) / 100f
    val right = options.number(ControlOpacity.RIGHT) / 100f
    val hasPageLimits = bottom < 1f || caption < 1f || right < 1f

    fun limits(root: CleanNode): Map<Any, Float> {
        val plan = planOpacity(root, separateCaption = caption != bottom)
        return buildMap {
            if (top < 1f) plan.top.forEach { put(it, top) }
            if (bottom < 1f) plan.bottom.forEach { put(it, bottom) }
            if (caption < 1f) plan.caption.forEach { put(it, caption) }
            if (right < 1f) plan.right.forEach { put(it, right) }
        }
    }
}

@HookEntry
internal class ControlOpacity(private val screen: OpacityScreen, options: OptionValues) : RuntimeFeature {
    override val id = ID
    private val levels = OpacityLevels(options)

    override fun install(scope: FeatureScope) {
        if (levels.hasPageLimits || levels.top < 1f) screen.install(scope, ID, levels)
    }

    companion object : TikTokFeature {
        const val ID = "ControlOpacity"
        const val BOTTOM = "bottom"
        const val SEPARATE_CAPTION = "separate-caption"
        const val CAPTION = "caption"
        const val TOP = "top"
        const val RIGHT = "right"
        val OPTIONS = listOf(
            NumberOption(BOTTOM, default = 100, min = 1, max = 100),
            ToggleOption(SEPARATE_CAPTION),
            NumberOption(CAPTION, default = 100, min = 0, max = 100),
            NumberOption(TOP, default = 100, min = 1, max = 100),
            NumberOption(RIGHT, default = 100, min = 0, max = 100),
        )

        override fun create(services: TikTokFeatureServices) = with(services) {
            listOf(ControlOpacity(opacityScreen(), options(ID, OPTIONS)))
        }
    }
}
