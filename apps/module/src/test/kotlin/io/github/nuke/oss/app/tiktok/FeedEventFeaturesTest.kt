package io.github.nuke.oss.app.tiktok

import io.github.nuke.oss.app.shared.settings.MemoryFeatureMemory
import com.ss.android.ugc.aweme.feed.model.Aweme
import io.github.nuke.oss.R
import io.github.nuke.oss.app.tiktok.feature.feed.*
import io.github.nuke.oss.app.tiktok.feature.general.*
import io.github.nuke.oss.app.tiktok.feature.playback.*
import io.github.nuke.oss.app.tiktok.feature.playback.AutoPlayState
import io.github.nuke.oss.app.tiktok.feature.screen.*
import io.github.nuke.oss.app.tiktok.query.FeedQueries
import io.github.nuke.oss.app.tiktok.query.TikTokQueries
import io.github.nuke.oss.app.tiktok.query.OptionQueries
import io.github.nuke.oss.app.tiktok.sdk.feed.FeedEvents
import io.github.nuke.oss.app.tiktok.sdk.feed.FeedPager
import io.github.nuke.oss.core.Logger
import org.junit.Assert.*
import org.junit.Test

// Contract tests for the features driven by the feed's playback events, with stand-ins for the player, pager and
// video engine and recorded prompts. They prove the event handling and the rules, not a Douyin build.
class FeedEventFeaturesTest : HookHarness() {
    class Player { fun change(aweme: Aweme?, from: String?) {} }
    class PagerAdapter(private val items: List<Any?>) { fun getItem(index: Int): Any? = items.getOrNull(index) }
    class Pager(private val adapter: PagerAdapter) {
        var current = 0
        val moves = ArrayList<Int>()
        fun getAdapter() = adapter
        fun getCurrentItem() = current
        fun setCurrentItemInternal(item: Int, smooth: Boolean, always: Boolean, velocity: Int) { current = item }
        fun setCurrentItemWithDefaultVelocityOpt(item: Int) { moves += item }
    }
    class Engine {
        fun play() {}
        fun pause() {}
        fun marker() {}
    }
    class Listener { fun onCompletion(player: Any?) {} }

    private val change = method(Player::class.java, "change", Aweme::class.java, String::class.java)
    private val select = method(
        Pager::class.java, "setCurrentItemInternal",
        Int::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!,
    )
    private val play = method(Engine::class.java, "play")
    private val pause = method(Engine::class.java, "pause")
    private val scheduler = ManualScheduler()
    private val prompts = RecordingPrompts()

    private fun events(vararg extra: Pair<io.github.nuke.oss.app.shared.dex.DexQuery, List<java.lang.reflect.Method>>) = FeedEvents(
        resolver(
            FeedQueries.AWEME_CHANGED to listOf(change),
            FeedQueries.PAGER_SELECT to listOf(select),
            FeedQueries.VIDEO_ENGINE to listOf(method(Engine::class.java, "marker")),
            FeedQueries.PLAYBACK_COMPLETION to listOf(method(Listener::class.java, "onCompletion", Any::class.java)),
            *extra,
        ),
        loader,
    )

    @Test fun `a replaced idle timer ignores its old countdown and starts from the edit`() {
        val exit = RecordingExit()
        enable(timedClose(TimedClose.MODULE, exit))
        scheduler.advance(30 * 60_000L)
        assertTrue(prompts.countdowns.isEmpty())
        backend.call(resume, Lifecycle(), null)
        scheduler.advance(30 * 60_000L)
        val stale = prompts.countdowns.single()
        assertTrue(manager.replace(timedClose(TimedClose.MODULE, exit)))
        stale.onFinish()
        stale.onCancel()
        assertTrue(stale.closed)
        assertEquals(0, exit.exits)
        scheduler.advance(30 * 60_000L)
        assertEquals(2, prompts.countdowns.size)
        prompts.countdowns.last().apply { onFinish(); onFinish() }
        assertEquals(1, exit.exits)
    }

    @Test fun `dwell edits only cancel the affected timer and never catch up on the current post`() {
        val feed = FeedEvents(resolver(
            FeedQueries.AWEME_CHANGED to listOf(change), FeedQueries.PAGER_SELECT to listOf(select),
            *panelQueries, FeedQueries.VIDEO_ENGINE to listOf(method(Engine::class.java, "marker")),
            FeedQueries.PLAY_PROGRESS to listOf(progress),
        ), loader, HostPost::class.java.name)
        val feature = module(feed, false, "live-seconds" to 5L)
        enable(feature)
        val pager = Pager(PagerAdapter(listOf(HostPost("first", 101), HostPost("second", 101), HostPost("third", 101))))
        fun selectPost(index: Int) = backend.call(select, pager, index, true, false, 0)
        fun edit(live: Long) = checkNotNull(autoplayState.update)(values(KeepAutoPlayOn.ID, KeepAutoPlayOn.OPTIONS,
            "scheme" to KeepAutoPlayOn.MODULE, "live-seconds" to live, "images-seconds" to 30L))
        selectPost(0)
        scheduler.advance(3000)
        edit(5)
        scheduler.advance(2000)
        assertEquals(listOf(1), pager.moves)
        selectPost(1)
        scheduler.advance(3000)
        edit(0)
        edit(1)
        scheduler.advance(10000)
        assertEquals(listOf(1), pager.moves)
        selectPost(2)
        scheduler.advance(1000)
        assertEquals(listOf(1, 3), pager.moves)
        disable(feature)
        assertNull(autoplayState.update)
    }

    @Test fun `editing dwell cancels the old room and waits for the next page`() {
        val events = FeedEvents(
            resolver(
                FeedQueries.AWEME_CHANGED to listOf(method(LivePlayer::class.java, "change", LiveAweme::class.java, String::class.java)),
                FeedQueries.PAGER_SELECT to listOf(select), *panelQueries,
                FeedQueries.VIDEO_ENGINE to listOf(method(Engine::class.java, "marker")),
                FeedQueries.PLAY_PROGRESS to listOf(progress),
            ), loader, LiveAweme::class.java.name,
        )
        enable(module(events, false, "live-seconds" to 3L))
        val rooms = Pager(PagerAdapter(listOf(LiveAweme("a", aweme_type = 101), LiveAweme("b", aweme_type = 101))))
        backend.call(select, rooms, 0, true, false, 0)
        scheduler.advance(1000)
        assertTrue(manager.replace(module(events, false, "live-seconds" to 2L)))
        backend.call(select, rooms, 0, true, false, 0)
        scheduler.advance(5000)
        assertTrue(rooms.moves.isEmpty())
        backend.call(select, rooms, 1, true, false, 0)
        scheduler.advance(1999)
        assertTrue(rooms.moves.isEmpty())
        scheduler.advance(1)
        assertEquals(listOf(2), rooms.moves)
    }

    @Test fun `editing the long video threshold keeps the first event and last post checks`() {
        fun limit(minutes: Long) = values(LongVideoNotice.ID, LongVideoNotice.OPTIONS, "minutes" to minutes)
        val feature = LongVideoNotice(events(), prompts, limit(10))
        enable(feature)
        val player = Player()
        backend.call(change, player, Aweme("first", 300_000), "")
        feature.update(limit(3))
        backend.call(change, player, Aweme("first", 300_000), "")
        backend.call(change, player, Aweme("second", 360_000), "")
        assertEquals(listOf(R.string.host_notice_long_video to listOf<Any>("6:00")), prompts.toasts)
    }

    @Test fun `a long video is announced once and the first video is not checked`() {
        val feature = LongVideoNotice(events(), prompts, values(LongVideoNotice.ID, LongVideoNotice.OPTIONS, "minutes" to 10L))
        enable(feature)
        backend.call(change, Player(), Aweme("first", 3_600_000), "")
        backend.call(change, Player(), Aweme("long", 754_000), "")
        backend.call(change, Player(), Aweme("long", 754_000), "")
        backend.call(change, Player(), Aweme("short", 30_000), "")
        val pager = Pager(PagerAdapter(listOf(Aweme("paged", 3_723_000))))
        backend.call(select, pager, 0, true, false, 0)
        assertEquals(1, prompts.installs)
        assertEquals(listOf(R.string.host_notice_long_video to listOf<Any>("12:34"), R.string.host_notice_long_video to listOf<Any>("1:02:03")), prompts.toasts)
    }

    @Test fun `the status bar hides on play and with the option comes back on a settled pause`() {
        val bars = RecordingBars()
        enable(HideStatusBar(events(), bars, scheduler, values(HideStatusBar.ID, HideStatusBar.OPTIONS, "only-while-playing" to true), scheduler::now))
        val engine = Engine()
        backend.call(play, engine)
        scheduler.advance(1000)
        backend.call(pause, engine)
        scheduler.advance(100)
        backend.call(play, engine)
        scheduler.advance(1000)
        backend.call(pause, engine)
        scheduler.advance(1000)
        assertEquals(listOf(false, false, true), bars.visible)
    }

    @Test fun `without the option a pause leaves the status bar hidden`() {
        val bars = RecordingBars()
        enable(HideStatusBar(events(), bars, scheduler, values(HideStatusBar.ID, HideStatusBar.OPTIONS), scheduler::now))
        backend.call(play, Engine())
        backend.call(pause, Engine())
        scheduler.advance(1000)
        assertEquals(listOf(false), bars.visible)
    }

    class Touchable { fun dispatchTouchEvent(event: Any?): Boolean = false }
    class Lifecycle {
        fun resume(activity: Any?) {}
        fun pause(activity: Any?) {}
    }

    private val touch = method(Touchable::class.java, "dispatchTouchEvent", Any::class.java)
    private val resume = method(Lifecycle::class.java, "resume", Any::class.java)
    private val pauseActivity = method(Lifecycle::class.java, "pause", Any::class.java)

    private fun timedClose(scheme: String, exit: RecordingExit, extra: List<Pair<io.github.nuke.oss.app.shared.dex.DexQuery, List<java.lang.reflect.Method>>> = emptyList()) = TimedClose(
        resolver(*extra.toTypedArray()), loader,
        values(TimedClose.ID, TimedClose.OPTIONS, "minutes" to 30L, "scheme" to scheme),
        prompts, exit, scheduler, Logger {},
    ) { ActivitySignals(touch, resume, pauseActivity) { it as? Int } }

    @Test fun `the module scheme counts down after a stretch without touches`() {
        val exit = RecordingExit()
        enable(timedClose(TimedClose.MODULE, exit))
        scheduler.advance(29 * 60_000L)
        backend.call(touch, Touchable(), android.view.MotionEvent.ACTION_DOWN)
        scheduler.advance(29 * 60_000L)
        assertTrue(prompts.countdowns.isEmpty())
        scheduler.advance(60_000L)
        val first = prompts.countdowns.single()
        assertEquals(10, first.seconds)
        backend.call(touch, Touchable(), android.view.MotionEvent.ACTION_UP)
        assertTrue(first.closed)
        backend.call(pauseActivity, Lifecycle(), null)
        scheduler.advance(60 * 60_000L)
        assertEquals(1, prompts.countdowns.size)
        backend.call(resume, Lifecycle(), null)
        scheduler.advance(30 * 60_000L)
        prompts.countdowns.last().onFinish()
        assertEquals(1, exit.exits)
    }

    @Test fun `turning timed close off cancels its timer`() {
        val feature = timedClose(TimedClose.MODULE, RecordingExit())
        enable(feature)
        disable(feature)
        scheduler.advance(60 * 60_000L)
        assertTrue(prompts.countdowns.isEmpty())
    }

    enum class Mode { STABLE_TIME, OTHER }
    class CountdownTask {
        init { created += this }
        fun start(seconds: Long, mode: Mode, source: String) { started += listOf(seconds, mode, source) }
        companion object {
            val created = ArrayList<CountdownTask>()
            val started = ArrayList<List<Any>>()
        }
    }

    @Test fun `the host scheme starts Douyin's own timer with the chosen time`() {
        CountdownTask.started.clear()
        val start = method(CountdownTask::class.java, "start", Long::class.javaPrimitiveType!!, Mode::class.java, String::class.java)
        enable(timedClose(TimedClose.HOST, RecordingExit(), listOf(OptionQueries.COUNTDOWN_TASK to listOf(start))))
        backend.call(CountdownTask::class.java.getDeclaredConstructor())
        assertTrue(CountdownTask.started.isEmpty())
        scheduler.advance(1000)
        assertEquals(listOf(listOf<Any>(1800L, Mode.STABLE_TIME, "long_press")), CountdownTask.started)
    }

    @Test fun `the pager moves on by one page`() {
        val events = events()
        val pager = Pager(PagerAdapter(listOf(Aweme("a"), Aweme("b"))))
        lateinit var tracked: FeedPager
        val feature = object : io.github.nuke.oss.runtime.RuntimeFeature {
            override val id = "PagerTest"
            override fun install(scope: io.github.nuke.oss.runtime.FeatureScope) { tracked = events.pager(scope, id) }
        }
        enable(feature)
        assertNull(tracked.page)
        backend.call(select, pager, 0, false, false, 0)
        assertTrue(tracked.next(checkNotNull(tracked.page), "a") { true })
        assertEquals(listOf(1), pager.moves)
    }

    class Progress { fun onProgress(videoId: String?, position: Long, duration: Long) {} }
    class LiveAweme(@JvmField var aweme_id: String?, @JvmField var aweme_type: Int = 0, @JvmField var images: List<Any?>? = null)

    private val progress = method(Progress::class.java, "onProgress", String::class.java, Long::class.javaPrimitiveType!!, Long::class.javaPrimitiveType!!)

    class Status(val awemeId: String?, val status: Int = 7)
    class Panel(var currentAweme: Any? = Aweme("a")) {
        var duringEvent: () -> Unit = {}
        fun onEvent(event: Status) = duringEvent()
        var pauses = 0
        fun handlePause(user: Boolean) { pauses++ }
    }
    class RightBar
    private val panel = Panel()
    private val event = method(Panel::class.java, "onEvent", Status::class.java)
    private val panelQueries = arrayOf(
        TikTokQueries.PLAYER_EVENT to listOf(event),
        TikTokQueries.CURRENT_AWEME to listOf(method(Panel::class.java, "getCurrentAweme")),
        TikTokQueries.PAUSE to listOf(method(Panel::class.java, "handlePause", Boolean::class.javaPrimitiveType!!)),
    )
    private val page = object : PlaybackPage {
        var foreground = true
        lateinit var seek: (Any, SeekAction) -> Unit
        override fun observeSeek(scope: io.github.nuke.oss.runtime.FeatureScope, loader: ClassLoader, listener: (Any, SeekAction) -> Unit) {
            seek = listener
        }
        lateinit var active: (Boolean) -> Unit
        override fun install(scope: io.github.nuke.oss.runtime.FeatureScope, foreground: (Boolean) -> Unit) {
            active = foreground
            active(true)
        }
        override fun visible(pager: Any) = foreground
    }
    private val ui = RecordingAutoPlayButton()
    private val presenter = PauseOnCommentOpenTest.Presenter::class.java
    private val dialog = method(presenter, "onCommentDialogEvent", PauseOnCommentOpenTest.DialogEvent::class.java)
    private fun comments(state: Int) = backend.call(dialog, PauseOnCommentOpenTest.Presenter(), PauseOnCommentOpenTest.DialogEvent(state))
    private fun end(id: String? = "a", code: Int = 7) = backend.call(event, panel, Status(id, code))
    private fun tick(at: Long = 29_500L, total: Long = 30_000L, id: String? = "a") =
        backend.call(progress, Progress(), id, at, total)

    private val autoplayState = AutoPlayState()
    private fun module(events: FeedEvents, button: Boolean = true, vararg options: Pair<String, Any>) = KeepAutoPlayOn(
        loader, events, scheduler, { ui },
        values(KeepAutoPlayOn.ID, KeepAutoPlayOn.OPTIONS, "scheme" to KeepAutoPlayOn.MODULE, "button" to button, *options),
        MemoryFeatureMemory(), rightBarName = RightBar::class.java.name, page = page, presenterName = presenter.name, state = autoplayState,
    )

    private val feed by lazy { events(FeedQueries.PLAY_PROGRESS to listOf(progress), *panelQueries) }
    private val adapter = mutableListOf(Aweme("a"), Aweme("b"))
    private val pager = Pager(PagerAdapter(adapter))
    private val engine = Engine()

    private fun start() {
        enable(module(feed))
        backend.call(RightBar::class.java.getDeclaredConstructor())
        backend.call(select, pager, 0, true, false, 0)
        backend.call(play, engine)
    }

    @Test fun `only the identified panel completion advances once and progress never schedules a move`() {
        start()
        tick()
        scheduler.advance(100_000)
        end(null)
        end("b")
        end(code = 6)
        scheduler.advance(0)
        assertTrue(pager.moves.isEmpty())
        end()
        end()
        scheduler.advance(0)
        tick()
        end()
        scheduler.advance(1000)
        assertEquals(listOf(1), pager.moves)
        assertTrue(failures.isEmpty())
    }

    @Test fun `rewinds speed changes and stalled progress cannot carry an old deadline or completion`() {
        start()
        tick(246_000, 250_000)
        tick(81_000, 250_000)
        scheduler.advance(6000)
        end()
        tick(37_400, 38_000)
        end()
        tick(8740, 38_000)
        tick(8990, 38_000)
        end()
        scheduler.advance(40_000)
        tick(37_400, 38_000)
        scheduler.advance(40_000)
        assertTrue(pager.moves.isEmpty())
        end()
        scheduler.advance(0)
        assertEquals(listOf(1), pager.moves)
    }

    @Test fun `an identified endpoint drag can bridge a missed last sample but cannot trigger autoplay`() {
        start()
        tick(89_647, 109_166)
        page.seek(pager, SeekAction.Start)
        tick(90_101, 109_166)
        page.seek(pager, SeekAction.Release(0.9967))
        scheduler.advance(200)
        end("b")
        scheduler.advance(0)
        assertTrue(pager.moves.isEmpty())
        end()
        end()
        scheduler.advance(0)
        assertEquals(listOf(1), pager.moves)
    }

    @Test fun `a stale endpoint or a rewind cannot validate a later completion`() {
        start()
        fun reject() {
            end()
            scheduler.advance(0)
            assertTrue(pager.moves.isEmpty())
        }
        page.seek(pager, SeekAction.Start)
        page.seek(pager, SeekAction.Release(0.9967))
        reject()
        tick(1000)
        page.seek(Any(), SeekAction.Start)
        page.seek(pager, SeekAction.Release(0.9967))
        reject()
        tick(29_980)
        page.seek(pager, SeekAction.Start)
        page.seek(pager, SeekAction.Release(0.9967))
        reject()
        tick(40_000, 600_000)
        page.seek(pager, SeekAction.Start)
        page.seek(pager, SeekAction.Release(0.995))
        reject()
        tick()
        page.seek(pager, SeekAction.Start)
        reject()
        page.seek(pager, SeekAction.Cancel)
        reject()
        tick(1000)
        page.seek(pager, SeekAction.Start)
        page.seek(pager, SeekAction.Release(0.9967))
        scheduler.advance(2000)
        reject()
        tick(1000)
        page.seek(pager, SeekAction.Start)
        page.seek(pager, SeekAction.Release(0.9967))
        tick(2800)
        reject()
        tick()
        page.seek(pager, SeekAction.Start)
        comments(1)
        comments(0)
        page.seek(pager, SeekAction.Release(0.9967))
        reject()
        tick()
        end()
        scheduler.advance(0)
        assertEquals(listOf(1), pager.moves)
    }

    @Test fun `pause and a switch cycle cancel work and require fresh playback`() {
        start()
        tick()
        end()
        backend.call(pause, engine)
        scheduler.advance(5000)
        backend.call(play, engine)
        end()
        scheduler.advance(0)
        assertTrue(pager.moves.isEmpty())
        val button = ui.attached.single()
        tick()
        end()
        button.onClick()
        assertFalse(button.active())
        assertEquals(listOf(false), ui.updates)
        tick()
        end()
        button.onClick()
        end()
        scheduler.advance(5000)
        assertTrue(pager.moves.isEmpty())
        tick()
        tick(id = "b")
        end()
        scheduler.advance(0)
        assertEquals(listOf(1), pager.moves)
    }

    @Test fun `comment open and background consume the completion without catch-up`() {
        start()
        tick()
        end()
        comments(1)
        tick()
        end()
        comments(0)
        scheduler.advance(0)
        tick()
        end()
        page.active(false)
        tick()
        end()
        page.active(true)
        scheduler.advance(0)
        tick()
        end()
        page.foreground = false
        scheduler.advance(0)
        page.foreground = true
        end()
        scheduler.advance(0)
        assertTrue(pager.moves.isEmpty())
        tick()
        end()
        scheduler.advance(0)
        assertEquals(listOf(1), pager.moves)
        assertTrue(failures.isEmpty())
    }

    @Test fun `main thread rechecks panel adapter pager index and page generation`() {
        start()
        tick()
        end()
        panel.currentAweme = null
        scheduler.advance(0)
        panel.currentAweme = Aweme("a")
        tick()
        end()
        adapter[0] = Aweme("b")
        scheduler.advance(0)
        adapter[0] = Aweme("a")
        tick()
        end()
        pager.current = 1
        scheduler.advance(0)
        pager.current = 0
        tick()
        end()
        backend.call(select, pager, 1, true, false, 0)
        backend.call(select, pager, 0, true, false, 0)
        end()
        scheduler.advance(0)
        assertTrue(pager.moves.isEmpty())
        tick()
        end()
        scheduler.advance(0)
        assertEquals(listOf(1), pager.moves)
    }

    @Test fun `disabling pause during completion never gives the same event to autoplay too`() {
        start()
        val pauser = PauseOnPlaybackCompleted(resolver(*panelQueries), loader)
        enable(pauser)
        panel.duringEvent = { disable(pauser) }
        tick()
        end()
        scheduler.advance(0)
        assertEquals(1, panel.pauses)
        assertTrue(pager.moves.isEmpty())
        panel.duringEvent = {}
        tick()
        end()
        scheduler.advance(0)
        assertEquals(listOf(1), pager.moves)
        assertTrue(failures.isEmpty())
    }

    @Test fun `enabling pause during completion takes priority starting with the next event`() {
        start()
        val pauser = PauseOnPlaybackCompleted(resolver(*panelQueries), loader)
        panel.duringEvent = { enable(pauser) }
        tick()
        end()
        scheduler.advance(0)
        assertEquals(0, panel.pauses)
        assertEquals(listOf(1), pager.moves)
        panel.duringEvent = {}
        end()
        scheduler.advance(0)
        assertEquals(1, panel.pauses)
        assertEquals(listOf(1), pager.moves)
        assertTrue(failures.isEmpty())
    }

    @Test fun `pause at completion owns the event while installed`() {
        start()
        val pauser = PauseOnPlaybackCompleted(resolver(*panelQueries), loader)
        enable(pauser)
        tick()
        end()
        scheduler.advance(0)
        assertEquals(1, panel.pauses)
        assertTrue(pager.moves.isEmpty())
        disable(pauser)
        tick()
        end()
        scheduler.advance(0)
        assertEquals(listOf(1), pager.moves)
    }

    @Test fun `no button is added unless the option is on`() {
        enable(module(feed, false))
        backend.call(RightBar::class.java.getDeclaredConstructor())
        assertTrue(ui.attached.isEmpty())
    }

    @Test fun `a button kept after the feature is turned off does nothing`() {
        val feature = module(feed)
        enable(feature)
        backend.call(RightBar::class.java.getDeclaredConstructor())
        disable(feature)
        ui.attached.single().onClick()
        assertTrue(ui.attached.single().active())
        assertTrue(ui.updates.isEmpty())
    }

    @Test fun `live rooms and image posts move on after their own time`() {
        val events = FeedEvents(
            resolver(
                FeedQueries.AWEME_CHANGED to listOf(method(LivePlayer::class.java, "change", LiveAweme::class.java, String::class.java)),
                FeedQueries.PAGER_SELECT to listOf(select),
                *panelQueries,
                FeedQueries.VIDEO_ENGINE to listOf(method(Engine::class.java, "marker")),
                FeedQueries.PLAY_PROGRESS to listOf(progress),
            ),
            loader, LiveAweme::class.java.name,
        )
        enable(module(events, false, "live-seconds" to 20L, "images-seconds" to 0L))
        val pager = Pager(PagerAdapter(listOf(LiveAweme("photos", images = listOf("x")), LiveAweme("room", aweme_type = 101))))
        backend.call(select, pager, 0, true, false, 0)
        backend.call(play, Engine())
        backend.call(progress, Progress(), "photos", 29_000L, 30_000L)
        scheduler.advance(60_000)
        assertTrue(pager.moves.isEmpty())
        backend.call(select, pager, 1, true, false, 0)
        backend.call(pause, Engine())
        scheduler.advance(20_000)
        assertEquals(listOf(2), pager.moves)
    }

    class LivePlayer { fun change(aweme: LiveAweme?, from: String?) {} }

    class HostPost(@JvmField val aid: String, @JvmField val awemeType: Int)

    @Test fun `a live timer restarts on re-enable and a video with a host aid can resume`() {
        val events = FeedEvents(
            resolver(
                FeedQueries.AWEME_CHANGED to listOf(change),
                FeedQueries.PAGER_SELECT to listOf(select),
                *panelQueries,
                FeedQueries.VIDEO_ENGINE to listOf(method(Engine::class.java, "marker")),
                FeedQueries.PLAY_PROGRESS to listOf(progress),
            ), loader, HostPost::class.java.name,
        )
        enable(module(events, true, "live-seconds" to 5L))
        backend.call(RightBar::class.java.getDeclaredConstructor())
        val button = ui.attached.single()
        val pager = Pager(PagerAdapter(listOf(HostPost("room", 101), HostPost("video", 0))))
        backend.call(select, pager, 0, true, false, 0)
        scheduler.advance(1_000)
        button.onClick()
        scheduler.advance(6_000)
        assertTrue(pager.moves.isEmpty())
        button.onClick()
        scheduler.advance(5_000)
        assertEquals(listOf(1), pager.moves)
        backend.call(select, pager, 1, true, false, 0)
        backend.call(play, Engine())
        backend.call(progress, Progress(), "video", 29_000L, 30_000L)
        panel.currentAweme = HostPost("video", 0)
        end("video")
        scheduler.advance(1_000)
        assertEquals(listOf(1, 2), pager.moves)
    }

    class FeedSeekBar {
        fun setProgress(progress: Int) {}
        fun setProgress(progress: Int, animate: Boolean) {}
    }

    private class RecordingLabel : ProgressLabel {
        val attached = ArrayList<Any>()
        val shown = ArrayList<String>()
        override fun attach(seekBar: Any) { attached += seekBar }
        override fun show(text: String) { shown += text }
    }

    @Test fun `the progress bar gets the played and total time`() {
        val label = RecordingLabel()
        val events = events(FeedQueries.PLAY_PROGRESS to listOf(progress))
        enable(ProgressTime(loader, events, { label }, listOf("missing.SeekBar", FeedSeekBar::class.java.name)))
        val bar = FeedSeekBar()
        backend.call(method(FeedSeekBar::class.java, "setProgress", Int::class.javaPrimitiveType!!), bar, 3)
        backend.call(method(FeedSeekBar::class.java, "setProgress", Int::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!), bar, 4, true)
        backend.call(progress, Progress(), "a", 65_000L, 3_725_000L)
        backend.call(progress, Progress(), "a", 0L, 0L)
        assertEquals(listOf<Any>(bar, bar), label.attached)
        assertEquals(listOf("1:05/1:02:05"), label.shown)
    }

    @Test fun `no known progress bar fails the install`() {
        failsToInstall(ProgressTime(loader, events(), { RecordingLabel() }, listOf("missing.SeekBar")), "No known progress bar class")
    }

    @Test fun `the navigation bar is made transparent for every new video`() {
        val bars = RecordingBars()
        enable(TransparentNavigationBar(events(), bars))
        backend.call(change, Player(), Aweme("a"), "")
        backend.call(change, Player(), Aweme("a"), "")
        backend.call(change, Player(), Aweme("b"), "")
        assertEquals(2, bars.transparentNavigation)
    }

    class IntroLayout { var built = 0 }
    private class RecordingInfoLabels : BottomInfoLabels {
        val attached = ArrayList<Any>()
        val shown = ArrayList<String>()
        override fun attach(layout: Any) { attached += layout }
        override fun show(text: String) { shown += text }
    }

    private val timeZoneGuard = java.util.TimeZone.getDefault()

    @Test fun `the bottom line is attached to each intro layout and follows the video and its position`() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
        try {
            val labels = RecordingInfoLabels()
            val feature = VideoBottomInfo(
                resolver(), loader, events(FeedQueries.PLAY_PROGRESS to listOf(progress)),
                values(VideoBottomInfo.ID, VideoBottomInfo.OPTIONS, "template" to "{published} {duration}|{played}/{remaining}", "time-pattern" to "yyyy-MM-dd"),
                { labels }, IntroLayout::class.java.name,
            )
            enable(feature)
            val layout = IntroLayout::class.java.getDeclaredConstructor()
            backend.call(layout)
            assertEquals(1, labels.attached.size)
            backend.call(change, Player(), Aweme("a", duration = 90_000, create_time = 1_700_000_000), "")
            backend.call(progress, Progress(), "a", 30_000L, 90_000L)
            assertEquals(listOf("2023-11-14 1:30|0:00/1:30", "2023-11-14 1:30|0:30/1:00"), labels.shown)
        } finally {
            java.util.TimeZone.setDefault(timeZoneGuard)
        }
    }

    @Test fun `a bad time pattern falls back to the default and no video shows nothing`() {
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("UTC"))
        try {
            assertEquals("2023-11-14 22:13:20", renderBottomInfo("{published}", 1_700_000_000_000, "not a pattern!!", 0, 0))
            val labels = RecordingInfoLabels()
            enable(VideoBottomInfo(resolver(), loader, events(FeedQueries.PLAY_PROGRESS to listOf(progress)), values(VideoBottomInfo.ID, VideoBottomInfo.OPTIONS), { labels }, IntroLayout::class.java.name))
            backend.call(progress, Progress(), "a", 1_000L, 5_000L)
            assertTrue(labels.shown.isEmpty())
        } finally {
            java.util.TimeZone.setDefault(timeZoneGuard)
        }
    }
}
