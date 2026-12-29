package io.github.nuke.oss.app.tiktok.feature.screen

import io.github.nuke.oss.app.shared.activity.TaskScheduler
import io.github.nuke.oss.app.shared.activity.Timers
import io.github.nuke.oss.app.shared.dex.UsesDexQueries
import io.github.nuke.oss.app.shared.registry.HookEntry
import io.github.nuke.oss.app.shared.settings.NumberOption
import io.github.nuke.oss.app.shared.settings.OptionValues
import io.github.nuke.oss.app.shared.settings.ToggleOption
import io.github.nuke.oss.app.tiktok.feature.TikTokFeature
import io.github.nuke.oss.app.tiktok.feature.TikTokFeatureServices
import io.github.nuke.oss.app.tiktok.sdk.feed.FeedEvents
import io.github.nuke.oss.app.tiktok.sdk.screen.CleanNode
import io.github.nuke.oss.app.tiktok.sdk.screen.planOpacity
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature

// The screen in front, for the opacity setting: a snapshot to plan from and the means to set and undo opacities.
internal interface OpacityScreen {
    fun install(scope: FeatureScope, featureId: String, capTitle: Boolean, refresh: () -> Unit, preload: (() -> Unit)?)
    fun snapshot(): CleanNode?
    fun bind(limits: Map<Any, Float>)
}

// Bind controls as the host populates a page. The title setter continues to respect the cap
// between page changes without walking the view tree on every frame.
@HookEntry
internal class ControlOpacity(
    private val events: FeedEvents,
    private val screen: OpacityScreen,
    private val scheduler: TaskScheduler,
    options: OptionValues,
) : RuntimeFeature, UsesDexQueries {
    override val id = ID
    private val bottom = options.number(BOTTOM) / 100f
    private val caption = if (options.toggle(SEPARATE_CAPTION)) options.number(CAPTION) / 100f else bottom
    private val top = options.number(TOP) / 100f
    private val right = options.number(RIGHT) / 100f

    override val dexQueries = if (bottom == 1f && caption == 1f && top == 1f && right == 1f) emptyList() else FeedEvents.VIDEO_CHANGED

    override fun install(scope: FeatureScope) {
        if (dexQueries.isEmpty()) return
        val timers = scope.own(Timers(scheduler))
        fun refresh() {
            for ((index, delay) in REAPPLY_MS.withIndex()) timers.replace("apply-$index", delay) { sweep() }
        }
        val preload = bottom < 1f || caption < 1f || right < 1f
        screen.install(scope, ID, top < 1f, ::refresh, if (preload) ::sweep else null)
        events.onVideoChanged(scope, ID) { refresh() }
    }

    private fun sweep() {
        val root = screen.snapshot() ?: return
        val plan = planOpacity(root, separateCaption = caption != bottom)
        screen.bind(buildMap {
            if (top < 1f) plan.top.forEach { put(it, top) }
            if (bottom < 1f) plan.bottom.forEach { put(it, bottom) }
            if (caption < 1f) plan.caption.forEach { put(it, caption) }
            if (right < 1f) plan.right.forEach { put(it, right) }
        })
    }

    companion object : TikTokFeature {
        const val ID = "ControlOpacity"
        const val BOTTOM = "bottom"
        const val SEPARATE_CAPTION = "separate-caption"
        const val CAPTION = "caption"
        const val TOP = "top"
        const val RIGHT = "right"
        private val REAPPLY_MS = listOf(0L, 300L, 800L, 1500L)
        val OPTIONS = listOf(
            NumberOption(BOTTOM, default = 100, min = 1, max = 100),
            ToggleOption(SEPARATE_CAPTION),
            NumberOption(CAPTION, default = 100, min = 0, max = 100),
            NumberOption(TOP, default = 100, min = 1, max = 100),
            NumberOption(RIGHT, default = 100, min = 0, max = 100),
        )

        override fun create(services: TikTokFeatureServices) = with(services) {
            listOf(ControlOpacity(events, opacityScreen(), scheduler, options(ID, OPTIONS)))
        }
    }
}
