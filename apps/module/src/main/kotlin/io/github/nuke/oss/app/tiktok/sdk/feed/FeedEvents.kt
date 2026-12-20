package io.github.nuke.oss.app.tiktok.sdk.feed

import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.kavaref.condition.type.Modifiers
import com.highcapable.kavaref.extension.makeAccessible
import com.highcapable.kavaref.extension.toClass
import io.github.nuke.oss.app.shared.dex.DexQuery
import io.github.nuke.oss.app.shared.dex.DexResolver
import io.github.nuke.oss.app.shared.dex.methods
import io.github.nuke.oss.app.shared.reflect.ClassCache
import io.github.nuke.oss.app.shared.reflect.NamedCall
import io.github.nuke.oss.app.shared.reflect.NamedField
import io.github.nuke.oss.app.shared.reflect.NamedFieldAlias
import io.github.nuke.oss.app.tiktok.query.FeedQueries
import io.github.nuke.oss.app.tiktok.query.TikTokQueries
import io.github.nuke.oss.hook.api.CallOutcome
import io.github.nuke.oss.hook.api.HookSpec
import io.github.nuke.oss.runtime.FeatureScope
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicReference

// The feed's playback events: the current video changing, the player playing and
// pausing, and a video playing to its end. Each feature subscribes with its own hooks in its own scope, so turning a
// feature off removes only its subscriptions.
internal class FeedEvents(
    private val resolver: DexResolver,
    private val hostClassLoader: ClassLoader,
    private val awemeName: String = AWEME,
) {
    // The id is aid in the host model and aweme_id in its serialized form; it tells a repeated report of one video apart.
    private val awemeId = NamedFieldAlias("aid", "aweme_id")
    private val getAdapter = NamedCall("getAdapter")
    private val getItem = object : ClassCache<Method?>() {
        override fun computeValue(type: Class<*>): Method? = type.resolve().optional(silent = true).firstMethodOrNull {
            name = "getItem"
            parameters(Int::class)
            modifiers(Modifiers.PUBLIC)
            superclass(interfaces = true)
        }?.self?.apply { makeAccessible() }
    }

    // Only retain observations while at least one subscription covers the event. A staged
    // replacement overlaps the outgoing subscription, a disable/enable gap does not.
    private var videoObservers = 0
    private var playbackObservers = 0
    @Volatile private var video = WeakReference<Any>(null)
    @Volatile private var engine = WeakReference<Any>(null)
    @Volatile private var playing = false
    val isPlaying get() = engine.get() != null && playing
    val currentVideo get() = video.get()?.takeIf { idOf(it) != null }

    // The listener gets the video's Aweme once per change. The player reports the video it switches to; the pager
    // reports the page it settles on. Both may report the same video, which is passed on once.
    fun onVideoChanged(scope: FeatureScope, featureId: String, onUnknown: () -> Unit = {}, listener: (aweme: Any) -> Unit) {
        val aweme = awemeName.toClass(hostClassLoader)
        val (changed, page) = resolver.methods(hostClassLoader, VIDEO_CHANGED)
        synchronized(this) { videoObservers++ }
        scope.own(AutoCloseable {
            synchronized(this) { if (--videoObservers == 0) video.clear() }
        })
        val last = AtomicReference<String?>()
        val deliver = { video: Any? ->
            if (!scope.isClosed) {
                if (video != null && aweme.isInstance(video)) {
                    val id = idOf(video)
                    this.video = WeakReference(video.takeIf { id != null })
                    if (last.getAndSet(id) != id || id == null) listener(video)
                } else {
                    this.video.clear()
                    last.set(null)
                    onUnknown()
                }
            }
        }
        changed.isAccessible = true
        page.isAccessible = true
        scope.hooks.install(changed, HookSpec(id = "$featureId:VideoChanged", after = { call ->
            if (call.outcome is CallOutcome.Returned) deliver(call.argument(0))
        }))
        scope.hooks.install(page, HookSpec(id = "$featureId:PageSelected", after = { call ->
            val pager = call.receiver
            val index = call.argument(0) as? Int
            if (call.outcome is CallOutcome.Returned && pager != null && index != null) deliver(itemAt(pager, index))
        }))
    }

    // The feed pager the user is on, for features that move to the next video.
    fun pager(scope: FeatureScope, featureId: String): FeedPager {
        val page = resolver.methods(hostClassLoader, PAGER).single().apply { isAccessible = true }
        val tracked = FeedPager { view, index -> idOf(itemAt(view, index)) }
        scope.hooks.install(page, HookSpec(id = "$featureId:TrackPager", after = { call ->
            val index = call.argument(0) as? Int ?: return@HookSpec
            if (call.outcome is CallOutcome.Returned) call.receiver?.let { tracked.seen(it, index) }
        }))
        return tracked
    }

    fun onPlayback(scope: FeatureScope, featureId: String, onPlay: () -> Unit, onPause: () -> Unit) {
        val engine = resolver.methods(hostClassLoader, PLAYBACK).single().declaringClass
        val play = engine.noArgument("play")
        val pause = engine.noArgument("pause")
        synchronized(this) { playbackObservers++ }
        scope.own(AutoCloseable {
            synchronized(this) { if (--playbackObservers == 0) this.engine.clear() }
        })
        scope.hooks.install(play, HookSpec(id = "$featureId:Play", before = { call ->
            if (scope.isClosed) return@HookSpec
            this.engine = WeakReference(call.receiver)
            playing = true
            onPlay()
        }))
        scope.hooks.install(pause, HookSpec(id = "$featureId:Pause", before = { call ->
            if (scope.isClosed || this.engine.get()?.let { it !== call.receiver } == true) return@HookSpec
            playing = false
            onPause()
        }))
    }

    fun idOf(video: Any?): String? = video?.let { awemeId.of(it)?.get(it) as? String }?.takeIf { it.isNotBlank() }

    // The media engine's completion cannot identify the post. Only the panel event has both a
    // named post ID and a way to check the panel again when the main thread consumes the event.
    fun onPanelCompletion(scope: FeatureScope, pauseFeatureId: String, listener: (String, Boolean, () -> String?) -> Unit) {
        val (event, current) = resolver.methods(hostClassLoader, PANEL_COMPLETION)
        val type = event.parameterTypes.single()
        val status = type.getMethod("getStatus")
        val postId = type.getMethod("getAwemeId")
        current.isAccessible = true
        scope.hooks.install(event, HookSpec(id = "PanelCompletion", after = { call ->
            if (call.outcome !is CallOutcome.Returned) return@HookSpec
            val value = call.argument(0) ?: return@HookSpec
            if (status.invoke(value) != COMPLETED) return@HookSpec
            val id = postId.invoke(value) as? String ?: return@HookSpec
            val panel = WeakReference(call.receiver ?: return@HookSpec)
            if (id.isNotBlank()) listener(id, call.entered(pauseFeatureId)) { panel.get()?.let { idOf(current.invoke(it)) } }
        }))
    }

    fun onCompletion(scope: FeatureScope, featureId: String, listener: () -> Unit) {
        val completion = resolver.methods(hostClassLoader, COMPLETION).single().apply { isAccessible = true }
        scope.hooks.install(completion, HookSpec(id = "$featureId:Completed", after = { call ->
            if (call.outcome is CallOutcome.Returned) listener()
        }))
    }

    // The player's progress listener reports the video ID, the position and the duration in milliseconds; hosts differ
    // in argument order, (String, long, long) or (long, long, String).
    fun onProgress(scope: FeatureScope, featureId: String, listener: (videoId: String?, position: Long, duration: Long) -> Unit) {
        val progress = resolver.methods(hostClassLoader, PROGRESS).single().apply { isAccessible = true }
        val idFirst = progress.parameterTypes[0] == String::class.java
        scope.hooks.install(progress, HookSpec(id = "$featureId:Progress", before = { call ->
            val id = call.argument(if (idFirst) 0 else 2) as? String
            val position = call.argument(if (idFirst) 1 else 0) as? Long
            val duration = call.argument(if (idFirst) 2 else 1) as? Long
            if (position != null && duration != null) listener(id, position, duration)
        }))
    }

    private fun itemAt(pager: Any, index: Int): Any? {
        val adapter = getAdapter.of(pager)?.invoke(pager) ?: return null
        return getItem.get(adapter.javaClass)?.invoke(adapter, index)
    }

    private fun Class<*>.noArgument(name: String): Method =
        resolve().optional(silent = true).method {
            this.name = name
            emptyParameters()
            isSynthetic = false
        }.singleOrNull()?.self?.apply { makeAccessible() } ?: error("${this.name} declares no single $name()")

    companion object {
        const val AWEME = "com.ss.android.ugc.aweme.feed.model.Aweme"

        // The queries each subscription resolves, which a feature using it declares as its own (see UsesDexQueries).
        val VIDEO_CHANGED: List<DexQuery> = listOf(FeedQueries.AWEME_CHANGED, FeedQueries.PAGER_SELECT)
        val PAGER: List<DexQuery> = listOf(FeedQueries.PAGER_SELECT)
        val PLAYBACK: List<DexQuery> = listOf(FeedQueries.VIDEO_ENGINE)
        const val COMPLETED = 7
        val PANEL_COMPLETION = listOf(TikTokQueries.PLAYER_EVENT, TikTokQueries.CURRENT_AWEME)
        val COMPLETION: List<DexQuery> = listOf(FeedQueries.PLAYBACK_COMPLETION)
        val PROGRESS: List<DexQuery> = listOf(FeedQueries.PLAY_PROGRESS)
    }
}

// The last feed pager seen settling on a page. Only a weak reference is kept.
internal class FeedPager(private val itemId: (Any, Int) -> String?) {
    class Page(view: Any, val index: Int) {
        val pager = WeakReference(view)
    }

    @Volatile var page: Page? = null
        private set
    private val currentItem = NamedCall("getCurrentItem")
    private val moveTo = object : ClassCache<Method?>() {
        override fun computeValue(type: Class<*>): Method? = type.resolve().optional(silent = true).firstMethodOrNull {
            name = "setCurrentItemWithDefaultVelocityOpt"
            parameters(Int::class)
            superclass()
        }?.self?.apply { makeAccessible() }
    }

    internal fun seen(view: Any, index: Int) {
        val last = page
        if (last?.pager?.get() !== view || last.index != index) page = Page(view, index)
    }

    fun matches(expected: Page, id: String, visible: (Any) -> Boolean): Boolean {
        val view = expected.pager.get() ?: return false
        if (page !== expected || !visible(view)) return false
        val index = currentItem.of(view)?.invoke(view) as? Int ?: return false
        return index == expected.index && itemId(view, index) == id
    }

    fun next(expected: Page, id: String, visible: (Any) -> Boolean): Boolean {
        val view = expected.pager.get() ?: return false
        if (!matches(expected, id, visible)) return false
        val move = moveTo.get(view.javaClass) ?: return false
        move.invoke(view, expected.index + 1)
        return true
    }
}
