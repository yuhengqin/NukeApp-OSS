package io.github.nuke.oss.app.tiktok.feature.comment

import com.highcapable.kavaref.KavaRef.Companion.resolve
import io.github.nuke.oss.app.shared.activity.Foreground
import io.github.nuke.oss.app.shared.dex.DexResolver
import io.github.nuke.oss.app.shared.dex.UsesDexQueries
import io.github.nuke.oss.app.shared.dex.methods
import io.github.nuke.oss.app.shared.registry.HookEntry
import io.github.nuke.oss.app.tiktok.feature.TikTokFeature
import io.github.nuke.oss.app.tiktok.feature.TikTokFeatureServices
import io.github.nuke.oss.app.tiktok.query.FeedQueries
import io.github.nuke.oss.app.tiktok.sdk.feed.CommentDialog
import io.github.nuke.oss.app.tiktok.sdk.feed.FeedEvents
import io.github.nuke.oss.core.Logger
import io.github.nuke.oss.hook.api.CallOutcome
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature
import java.lang.ref.WeakReference
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

// Pauses the video while the comment panel is open and plays it again when the panel closes, ("打开/关闭
// 暂停/播放视频"). The player is the video engine that last started playing. Only a video this feature paused is
// played again, so a video you paused yourself stays paused. The panel's state comes from the feed comment presenter's
// dialog event: its one final int field is 1 when the panel opens.
@HookEntry
internal class PauseOnCommentOpen(
    private val resolver: DexResolver,
    private val hostClassLoader: ClassLoader,
    private val logger: Logger,
    private val events: FeedEvents,
    private val foreground: Foreground,
    private val presenterName: String = PRESENTER,
) : RuntimeFeature, UsesDexQueries {
    override val id = "PauseOnCommentOpen"
    override val dexQueries = listOf(FeedQueries.VIDEO_ENGINE) + FeedEvents.VIDEO_CHANGED

    // The engine the user last saw play, whether it is playing, and the one this feature paused. Engines are held weakly.
    private class PlayerState {
        var current = WeakReference<Any>(null)
        var playing = false
        var videoId: String? = null
        var pausedByUs = WeakReference<Any>(null)
    }

    override fun install(scope: FeatureScope) {
        val engine = resolver.methods(hostClassLoader, FeedQueries.VIDEO_ENGINE).single().declaringClass
        val play = noArgument(engine, "play")
        val pause = noArgument(engine, "pause")
        val state = PlayerState()
        val pausing = ThreadLocal<Boolean>()
        foreground.install(scope, id)
        fun changed(videoId: String?) = synchronized(state) {
            state.videoId = videoId
            state.current.clear()
            state.pausedByUs.clear()
            state.playing = false
        }
        fun handle(opened: Boolean) {
            val (target, method) = synchronized(state) {
                val current = state.current.get()
                if (state.videoId == null || events.idOf(events.currentVideo) != state.videoId ||
                    foreground.activityName()?.substringAfterLast('.') !in FEED_ACTIVITIES) {
                    state.pausedByUs.clear()
                    return
                }
                when {
                    opened && current != null && state.playing -> {
                        state.pausedByUs = WeakReference(current)
                        current to pause
                    }
                    !opened && current != null && !state.playing && state.pausedByUs.get() === current -> {
                        state.pausedByUs = WeakReference(null)
                        current to play
                    }
                    else -> {
                        if (!opened) state.pausedByUs = WeakReference(null)
                        return
                    }
                }
            }
            try {
                if (opened) pausing.set(true)
                method.invoke(target)
                synchronized(state) {
                    if (state.current.get() === target) state.playing = !opened
                }
            } catch (failure: InvocationTargetException) {
                synchronized(state) { state.pausedByUs.clear() }
                logger.log("feature=$id ${method.name}_failed ${failure.targetException.javaClass.simpleName}")
            } finally {
                if (opened) pausing.remove()
            }
        }
        CommentDialog.observe(scope, hostClassLoader, presenterName) { if (!scope.isClosed) handle(it) }
        events.onVideoChanged(scope, id, onUnknown = { changed(null) }) { changed(events.idOf(it)) }
        scope.own(AutoCloseable { handle(false) })
        scope.hooks.install(play, HookSpec(id = "Play", after = { call ->
            if (call.outcome is CallOutcome.Returned) synchronized(state) {
                state.pausedByUs.clear()
                state.current = WeakReference(call.receiver)
                state.playing = true
            }
        }))
        scope.hooks.install(pause, HookSpec(id = "Pause", after = { call ->
            if (call.outcome is CallOutcome.Returned) synchronized(state) {
                if (state.current.get() === call.receiver) {
                    if (pausing.get() != true) state.pausedByUs.clear()
                    state.playing = false
                }
            }
        }))
    }

    private fun noArgument(type: Class<*>, name: String): Method =
        type.resolve().optional(silent = true).method { this.name = name; emptyParameters(); isSynthetic = false }
            .singleOrNull()?.self?.apply { isAccessible = true } ?: error("${type.name} declares no single $name()")

    companion object : TikTokFeature {
        private val FEED_ACTIVITIES = setOf("MainActivity", "DetailActivity", "UltraDetailActivity")
        const val PRESENTER = CommentDialog.PRESENTER

        override fun create(services: TikTokFeatureServices) = with(services) { listOf(PauseOnCommentOpen(resolver, hostClassLoader, logger, events, foreground())) }
    }
}
