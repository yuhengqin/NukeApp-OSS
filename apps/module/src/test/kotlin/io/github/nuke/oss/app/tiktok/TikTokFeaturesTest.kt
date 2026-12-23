package io.github.nuke.oss.app.tiktok

import io.github.nuke.oss.app.tiktok.query.TikTokQueries
import io.github.nuke.oss.app.shared.dex.mapSearch
import com.ss.android.ugc.aweme.requesttask.idle.CheckUpdateRequest
import com.ss.android.ugc.aweme.simkit.SimKitService
import io.github.nuke.oss.app.shared.dex.DexCache
import io.github.nuke.oss.app.shared.dex.DexQuery
import io.github.nuke.oss.app.shared.dex.DexResolver
import io.github.nuke.oss.app.tiktok.feature.comment.*
import io.github.nuke.oss.app.tiktok.feature.feed.*
import io.github.nuke.oss.app.tiktok.feature.general.*
import io.github.nuke.oss.app.tiktok.feature.playback.*
import io.github.nuke.oss.core.FeatureState
import io.github.nuke.oss.core.Logger
import io.github.nuke.oss.hook.api.HookFailure
import io.github.nuke.oss.hook.api.HookFailureSink
import io.github.nuke.oss.hook.runtime.DefaultHookService
import io.github.nuke.oss.hook.testing.FakeHookBackend
import io.github.nuke.oss.runtime.FeatureManager
import io.github.nuke.oss.runtime.RuntimeFeature
import org.junit.Assert.*
import org.junit.Test
import org.luckypray.dexkit.wrap.DexMethod

class TikTokFeaturesTest {
    class Aweme
    open class BaseVideoEvent(@JvmField val type: Int)
    class VideoEvent(type: Int, val aweme: Aweme?) : BaseVideoEvent(type)
    class PlayerEvent(private val code: Int) { fun getStatus(): Int = code }

    // Stands in for BaseListFragmentPanel; the String parameter replaces MotionEvent, which needs Android.
    class Panel {
        val events = ArrayList<VideoEvent>()
        val pauses = ArrayList<Boolean>()
        var current: Aweme? = Aweme()
        var broken = false
        var allowPlayback = true
        fun onStop() {}
        fun onResume() {}
        fun onDestroyView() {}
        fun checkCanPlay(video: Aweme, reason: Int): Boolean = allowPlayback
        fun onDoubleTap(event: String) {}
        fun handleVideoEvent(event: VideoEvent) { events += event }
        fun onVideoPlayerEvent(event: PlayerEvent) {}
        fun handlePause(fromUser: Boolean) { pauses += fromUser }
        fun getCurrentAweme(): Aweme? = if (broken) error("host state unavailable") else current
    }

    class AvatarPresenter {
        val states = ArrayList<Int>()
        fun updateFollowView(state: Int, animate: Boolean) { states += state }
    }

    private val panelType = Panel::class.java
    private val methods = mapOf(
        TikTokQueries.DOUBLE_TAP to panelType.getDeclaredMethod("onDoubleTap", String::class.java),
        TikTokQueries.VIDEO_EVENT to panelType.getDeclaredMethod("handleVideoEvent", VideoEvent::class.java),
        TikTokQueries.PLAYER_EVENT to panelType.getDeclaredMethod("onVideoPlayerEvent", PlayerEvent::class.java),
        TikTokQueries.PAUSE to panelType.getDeclaredMethod("handlePause", Boolean::class.javaPrimitiveType),
        TikTokQueries.CURRENT_AWEME to panelType.getDeclaredMethod("getCurrentAweme"),
        TikTokQueries.AVATAR_FOLLOW to AvatarPresenter::class.java.getDeclaredMethod(
            "updateFollowView", Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType,
        ),
    )
    private val loader: ClassLoader = checkNotNull(javaClass.classLoader)
    private val backend = FakeHookBackend()
    private val failures = ArrayList<HookFailure>()
    private val manager = FeatureManager("g", DefaultHookService(backend, HookFailureSink { failures += it }), Logger {})
    private val resolver = DexResolver(object : DexCache {
        val entries = HashMap<String, String>()
        override fun get(key: String) = entries[key]
        override fun put(key: String, descriptor: String) { entries[key] = descriptor }
    }, "scope", mapSearch { queries -> queries.mapValues { (_, query) -> DexMethod(methods.getValue(query)).serialize() } }, generatedDexQueries)

    private fun enable(feature: RuntimeFeature) {
        manager.register(feature)
        val status = manager.setEnabled(feature.id, true)
        assertEquals(status.reason, FeatureState.ACTIVE, status.state)
    }

    private fun disable(feature: RuntimeFeature) = manager.setEnabled(feature.id, false)

    private fun call(query: DexQuery, receiver: Any, vararg arguments: Any?) =
        backend.call(methods.getValue(query), receiver, *arguments)

    @Test fun `double tap posts the open-comment event for the current video`() {
        val feature = DoubleTapOpenComment(resolver, loader)
        enable(feature)
        val panel = Panel()
        call(TikTokQueries.DOUBLE_TAP, panel, "tap")
        val event = panel.events.single()
        assertEquals(7, event.type)
        assertSame(panel.current, event.aweme)

        panel.current = null
        call(TikTokQueries.DOUBLE_TAP, panel, "tap")
        assertEquals(1, panel.events.size)
        disable(feature)
        panel.current = Aweme()
        call(TikTokQueries.DOUBLE_TAP, panel, "tap")
        assertEquals(1, panel.events.size)
        assertTrue(failures.isEmpty())
    }

    @Test fun `only the completion status pauses playback`() {
        val feature = PauseOnPlaybackCompleted(resolver, loader)
        enable(feature)
        val panel = Panel()
        call(TikTokQueries.PLAYER_EVENT, panel, PlayerEvent(3))
        assertTrue(panel.pauses.isEmpty())
        call(TikTokQueries.PLAYER_EVENT, panel, PlayerEvent(7))
        assertEquals(listOf(true), panel.pauses)
        disable(feature)
        call(TikTokQueries.PLAYER_EVENT, panel, PlayerEvent(7))
        assertEquals(1, panel.pauses.size)
    }

    private fun Panel.lifecycle(name: String) {
        backend.call(panelType.getDeclaredMethod(name), this)
    }

    private fun Panel.canPlay(video: Aweme, reason: Int): Boolean {
        val gate = panelType.getDeclaredMethod("checkCanPlay", Aweme::class.java, Int::class.javaPrimitiveType)
        return backend.call(gate, this, video, reason) as Boolean
    }

    @Test fun `cold start and adjacent surfaces reach the feed even when automatic resume is blocked`() {
        enable(BlockForegroundPlaybackResume(resolver, loader))
        val panel = Panel()
        panel.lifecycle("onResume")
        val first = VideoEvent(0, panel.current)
        val adjacent = VideoEvent(0, Aweme())
        val comment = VideoEvent(7, panel.current)
        for (event in listOf(first, adjacent, comment)) call(TikTokQueries.VIDEO_EVENT, panel, event)
        assertEquals(listOf(first, adjacent, comment), panel.events)
        assertTrue(panel.canPlay(panel.current!!, 3))
        assertTrue(panel.canPlay(panel.current!!, 1))
        assertTrue(panel.pauses.isEmpty())
        assertTrue(failures.isEmpty())
    }

    @Test fun `returning to the stopped video pauses it once without discarding surface events`() {
        val feature = BlockForegroundPlaybackResume(resolver, loader)
        enable(feature)
        val panel = Panel()
        panel.lifecycle("onStop")
        val other = Panel().also { it.current = panel.current }
        other.lifecycle("onResume")
        assertTrue(other.canPlay(other.current!!, 1))
        assertTrue(other.pauses.isEmpty())
        panel.lifecycle("onResume")
        val adjacent = VideoEvent(0, Aweme())
        val current = VideoEvent(0, panel.current)
        assertFalse(panel.canPlay(panel.current!!, 1))
        call(TikTokQueries.VIDEO_EVENT, panel, adjacent)
        assertTrue(panel.canPlay(adjacent.aweme!!, 3))
        call(TikTokQueries.VIDEO_EVENT, panel, current)
        assertFalse(panel.canPlay(panel.current!!, 3))
        assertTrue(panel.canPlay(panel.current!!, 1))
        assertTrue(panel.canPlay(panel.current!!, 3))
        panel.lifecycle("onResume")
        assertEquals(listOf(true), panel.pauses)
        assertEquals(listOf(adjacent, current), panel.events)
        panel.lifecycle("onStop")
        disable(feature)
        assertEquals(FeatureState.ACTIVE, manager.setEnabled(feature.id, true).state)
        panel.lifecycle("onResume")
        assertTrue(panel.canPlay(panel.current!!, 1))
        assertEquals(listOf(true), panel.pauses)
        assertTrue(failures.isEmpty())
    }

    @Test fun `a new video or recreated view never inherits a previous stop`() {
        enable(BlockForegroundPlaybackResume(resolver, loader))
        val panel = Panel()
        panel.lifecycle("onStop")
        panel.current = Aweme()
        panel.lifecycle("onResume")
        assertTrue(panel.canPlay(panel.current!!, 3))
        panel.lifecycle("onStop")
        panel.lifecycle("onDestroyView")
        panel.lifecycle("onResume")
        assertTrue(panel.canPlay(panel.current!!, 3))
        panel.current = null
        panel.lifecycle("onStop")
        panel.lifecycle("onResume")
        assertTrue(panel.pauses.isEmpty())
        assertTrue(failures.isEmpty())
    }

    @Test fun `a surface can be the only return request but later playback and scrolling are unaffected`() {
        var now = 0L
        enable(BlockForegroundPlaybackResume(resolver, loader) { now })
        val panel = Panel()
        val video = panel.current!!
        panel.lifecycle("onStop")
        now += 60_000
        panel.lifecycle("onResume")
        now += 50
        assertFalse(panel.canPlay(video, 3))
        assertTrue(panel.canPlay(video, 3))
        panel.lifecycle("onStop")
        panel.lifecycle("onResume")
        assertTrue(panel.canPlay(video, 4))
        assertTrue(panel.canPlay(video, 3))
        panel.lifecycle("onStop")
        panel.lifecycle("onResume")
        now += 5_000
        assertTrue(panel.canPlay(video, 1))
        assertEquals(listOf(true), panel.pauses)
        assertTrue(failures.isEmpty())
    }

    @Test fun `a denied or off-thread playback check cannot pause the visible player`() {
        enable(BlockForegroundPlaybackResume(resolver, loader))
        val panel = Panel()
        val video = panel.current!!
        panel.lifecycle("onStop")
        panel.lifecycle("onResume")
        val background = java.util.concurrent.FutureTask { panel.canPlay(video, 3) }
        Thread(background).start()
        assertTrue(background.get())
        panel.allowPlayback = false
        assertFalse(panel.canPlay(video, 3))
        assertTrue(panel.pauses.isEmpty())
        assertTrue(failures.isEmpty())
    }

    @Test fun `the not-followed state is reported as followed`() {
        val feature = HideFeedAvatarFollow(resolver, loader)
        enable(feature)
        val presenter = AvatarPresenter()
        call(TikTokQueries.AVATAR_FOLLOW, presenter, 0, false)
        call(TikTokQueries.AVATAR_FOLLOW, presenter, 2, false)
        assertEquals(listOf(1, 2), presenter.states)
        disable(feature)
        call(TikTokQueries.AVATAR_FOLLOW, presenter, 0, false)
        assertEquals(listOf(1, 2, 0), presenter.states)
    }

    @Test fun `update requests are skipped while enabled`() {
        val feature = DisableUpdateChecks(loader)
        enable(feature)
        val request = CheckUpdateRequest()
        val method = CheckUpdateRequest::class.java.getDeclaredMethod("request")
        backend.call(method, request)
        assertEquals(0, request.requests)
        disable(feature)
        backend.call(method, request)
        assertEquals(1, request.requests)
    }

    @Test fun `bitrate quality is written and reported as high`() {
        val feature = ForceHighVideoQuality(loader)
        enable(feature)
        val service = SimKitService()
        val set = SimKitService::class.java.getDeclaredMethod("setBitrateQuality", Int::class.javaPrimitiveType)
        val get = SimKitService::class.java.getDeclaredMethod("getBitrateQuality")
        backend.call(set, service, 0)
        assertEquals(1, service.quality)
        service.quality = 0
        assertEquals(1, backend.call(get, service))
        disable(feature)
        assertEquals(0, backend.call(get, service))
    }

    @Test fun `a mismatched panel contract fails before attaching lifecycle hooks`() {
        val missing = DexResolver(object : DexCache {
            override fun get(key: String): String? = null
            override fun put(key: String, descriptor: String) {}
        }, "scope", mapSearch { queries -> queries.mapValues { DexMethod(methods.getValue(TikTokQueries.DOUBLE_TAP)).serialize() } }, generatedDexQueries)
        val feature = BlockForegroundPlaybackResume(missing, loader)
        manager.register(feature)
        val status = manager.setEnabled(feature.id, true)
        assertEquals(FeatureState.FAILED, status.state)
        assertTrue(status.reason!!.contains("pause signature"))
        assertEquals(0, backend.attachments.get())
    }

    @Test fun `a failing host call inside a callback is reported and the tap still completes`() {
        enable(DoubleTapOpenComment(resolver, loader))
        val panel = Panel().apply { broken = true }
        assertNull(call(TikTokQueries.DOUBLE_TAP, panel, "tap"))
        assertTrue(panel.events.isEmpty())
        val failure = failures.single()
        assertEquals("OpenComment", failure.subscriptionId)
        assertEquals("after", failure.phase)
    }
}
