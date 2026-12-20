package io.github.nuke.oss.app.tiktok

import io.github.nuke.oss.app.shared.settings.MemoryFeatureMemory
import io.github.nuke.oss.app.tiktok.feature.general.*
import io.github.nuke.oss.app.tiktok.feature.playback.*
import io.github.nuke.oss.app.tiktok.query.OptionQueries
import io.github.nuke.oss.app.tiktok.sdk.feed.FeedEvents
import io.github.nuke.oss.core.Logger
import org.junit.Assert.*
import org.junit.Test

// Contract tests for the autoplay, video quality and plugin features against stand-ins for the host classes. They
// prove the Hook semantics and the option handling, not that any Douyin build has these targets.
class PlaybackFeaturesTest : HookHarness() {
    open class BaseLiveData { fun postValue(value: Any?) { posted += value } }
    class FakeLiveData : BaseLiveData()
    class AutoPlayModel(val name: String) {
        private val autoplay = FakeLiveData()
        fun autoplay(): FakeLiveData = autoplay
        fun label(): String = name
    }
    class TwoLiveDataModel {
        fun first(): FakeLiveData = FakeLiveData()
        fun second(): FakeLiveData = FakeLiveData()
    }

    private fun autoplay(model: Class<*>) = KeepAutoPlayOn(
        loader, FeedEvents(resolver(), loader), ManualScheduler(), { RecordingAutoPlayButton() }, values(KeepAutoPlayOn.ID, KeepAutoPlayOn.OPTIONS), MemoryFeatureMemory(), model.name, FakeLiveData::class.java.name,
    )

    @Test fun `changing the autoplay button keeps the current host switch and invalidates old clicks`() {
        posted.clear()
        val memory = MemoryFeatureMemory()
        val state = AutoPlayState()
        fun make(ui: RecordingAutoPlayButton, button: Boolean, remember: Boolean) = KeepAutoPlayOn(
            loader, FeedEvents(resolver(), loader), ManualScheduler(), { ui },
            values(KeepAutoPlayOn.ID, KeepAutoPlayOn.OPTIONS, "button" to button, "remember" to remember),
            memory, AutoPlayModel::class.java.name, FakeLiveData::class.java.name, RightBar::class.java.name, state = state,
        )
        val old = RecordingAutoPlayButton()
        enable(make(old, true, false))
        backend.call(AutoPlayModel::class.java.getDeclaredConstructor(String::class.java), null, "model")
        val rail = RightBar::class.java.getDeclaredConstructor()
        backend.call(rail)
        old.attached.single().onClick()
        val updated = RecordingAutoPlayButton()
        assertTrue(manager.replace(make(updated, true, true)))
        backend.call(rail)
        old.attached.single().onClick()
        assertFalse(updated.attached.single().active())
        assertNull(memory.read(KeepAutoPlayOn.ID, "active"))
        updated.attached.single().onClick()
        updated.attached.single().onClick()
        assertTrue(manager.replace(make(RecordingAutoPlayButton(), false, false)))
        assertEquals(listOf(true, false, true, false, true), posted)
        assertEquals("false", memory.read(KeepAutoPlayOn.ID, "active"))
    }

    @Test fun `autoplay is switched on whenever the view model is created`() {
        posted.clear()
        val feature = autoplay(AutoPlayModel::class.java)
        enable(feature)
        val constructor = AutoPlayModel::class.java.getDeclaredConstructor(String::class.java)
        backend.call(constructor, null, "a")
        assertEquals(listOf<Any?>(true), posted)
        disable(feature)
        backend.call(constructor, null, "b")
        assertEquals(1, posted.size)
    }

    class RightBar

    @Test fun `the switch button turns Douyin's autoplay off and on`() {
        posted.clear()
        val ui = RecordingAutoPlayButton()
        enable(KeepAutoPlayOn(
            loader, FeedEvents(resolver(), loader), ManualScheduler(), { ui }, values(KeepAutoPlayOn.ID, KeepAutoPlayOn.OPTIONS, "button" to true), MemoryFeatureMemory(),
            AutoPlayModel::class.java.name, FakeLiveData::class.java.name, RightBar::class.java.name,
        ))
        val constructor = AutoPlayModel::class.java.getDeclaredConstructor(String::class.java)
        backend.call(constructor, null, "a")
        backend.call(RightBar::class.java.getDeclaredConstructor())
        val button = ui.attached.single()
        button.onClick()
        assertEquals(listOf<Any?>(true, false), posted)
        assertFalse(button.active())
        // A view model made while the switch is off does not turn autoplay back on.
        backend.call(constructor, null, "b")
        assertEquals(listOf<Any?>(true, false, false), posted)
        button.onClick()
        assertEquals(listOf<Any?>(true, false, false, true), posted)
        assertEquals(listOf(false, true), ui.updates)
    }

    @Test fun `only manual changes persist and a hidden or temporary switch starts on`() {
        val memory = MemoryFeatureMemory()
        fun installed(ui: RecordingAutoPlayButton, button: Boolean = true, remember: Boolean = true): AutoCloseable {
            val session = PlaybackFeaturesTest()
            val feature = KeepAutoPlayOn(
                loader, FeedEvents(resolver(), loader), ManualScheduler(), { ui },
                values(KeepAutoPlayOn.ID, KeepAutoPlayOn.OPTIONS, "button" to button, "remember" to remember, "button-style" to "embedded"),
                memory, AutoPlayModel::class.java.name, FakeLiveData::class.java.name, RightBar::class.java.name,
            )
            session.enable(feature)
            session.backend.call(AutoPlayModel::class.java.getDeclaredConstructor(String::class.java), null, "a")
            repeat(2) { session.backend.call(RightBar::class.java.getDeclaredConstructor()) }
            return AutoCloseable { session.disable(feature) }
        }
        val first = RecordingAutoPlayButton()
        val feature = installed(first)
        assertTrue(first.embedded)
        assertNull(memory.read(KeepAutoPlayOn.ID, "active"))
        first.attached.first().onClick()
        assertTrue(first.attached.none { it.active() })
        assertEquals("false", memory.read(KeepAutoPlayOn.ID, "active"))
        feature.close()
        assertTrue(first.closed)
        val second = RecordingAutoPlayButton()
        val restored = installed(second)
        assertFalse(second.attached.first().active())
        assertEquals(false, posted.last())
        restored.close()
        installed(RecordingAutoPlayButton(), button = false).close()
        assertEquals(true, posted.last())
        val temporary = RecordingAutoPlayButton()
        installed(temporary, remember = false).close()
        assertTrue(temporary.attached.all { it.active() })
        assertEquals("false", memory.read(KeepAutoPlayOn.ID, "active"))
        val third = RecordingAutoPlayButton()
        installed(third)
        third.attached.last().onClick()
        assertEquals("true", memory.read(KeepAutoPlayOn.ID, "active"))
    }

    @Test fun `an unavailable rail reports the missing button without disabling playback`() {
        val ui = RecordingAutoPlayButton()
        enable(KeepAutoPlayOn(
            loader, FeedEvents(resolver(), loader), ManualScheduler(), { ui },
            values(KeepAutoPlayOn.ID, KeepAutoPlayOn.OPTIONS, "button" to true, "button-style" to "embedded"),
            MemoryFeatureMemory(), AutoPlayModel::class.java.name, FakeLiveData::class.java.name, "missing.Rail",
        ))
        assertTrue(ui.unavailable)
        backend.call(AutoPlayModel::class.java.getDeclaredConstructor(String::class.java), null, "a")
        assertEquals(true, posted.last())
    }

    @Test fun `two live data getters make the autoplay setting ambiguous`() {
        failsToInstall(autoplay(TwoLiveDataModel::class.java), "found 2")
    }

    class UrlModel(@JvmField var url_list: MutableList<Any?>?, @JvmField var width: Int, @JvmField var height: Int, @JvmField var data_size: Long)
    class BitRate(@JvmField var play_addr: Any?, @JvmField var play_addr_265: Any? = null, @JvmField var play_addr_264: Any? = null)
    class Video(@JvmField var bit_rate: List<Any?>?, @JvmField var play_addr: Any? = null) {
        @JvmField var play_addr_265: Any? = null
        @JvmField var play_addr_h264: Any? = null
    }
    class FakeAweme(private val video: Video?, @JvmField var duration: Int = 30_000) { fun getVideo(): Video? = video }
    class FakeItemList {
        @JvmField var items: List<Any?>? = null
        fun setItems(list: List<Any?>?) { items = list }
    }
    class FeedAdapter(private val items: List<Any?>) {
        fun getItems(): List<Any?> = items
        fun notifyChanged() {}
    }
    class FeedResultHolder { @JvmField var list: FakeItemList? = null }
    class FeedStep { fun invokeSuspend(result: Any?): Any? = result }

    private fun url(name: String, width: Int, height: Int, size: Long) = UrlModel(mutableListOf(name), width, height, size)

    private fun quality(level: String, longer: Long = 0, larger: Long = 0) = SetVideoQuality(
        resolver(
            OptionQueries.FEED_ADAPTER_CHANGED to listOf(method(FeedAdapter::class.java, "notifyChanged")),
            OptionQueries.FEED_RESULT to listOf(method(FeedStep::class.java, "invokeSuspend", Any::class.java)),
        ),
        loader,
        values(SetVideoQuality.ID, SetVideoQuality.OPTIONS, "level" to level, "skip-longer-than" to longer, "skip-larger-than" to larger),
        FakeAweme::class.java.name, FakeItemList::class.java.name,
    )

    private fun Video.selected(): List<UrlModel> = bit_rate!!.filterIsInstance<BitRate>().flatMap { rate ->
        listOfNotNull(rate.play_addr, rate.play_addr_265, rate.play_addr_264).filterIsInstance<UrlModel>()
    }

    @Test fun `every address of a video points at the chosen rendition`() {
        enable(quality(SetVideoQuality.HIGHEST))
        val low = url("low", 540, 960, 10)
        val high = url("high", 1080, 1920, 50)
        val highSmall = url("high-small", 1080, 1920, 40)
        val main = url("main", 720, 1280, 20)
        val video = Video(listOf(BitRate(low), BitRate(high, play_addr_265 = highSmall)), main)
        val items = FakeItemList()
        backend.call(method(FakeItemList::class.java, "setItems", List::class.java), items, listOf<Any?>(FakeAweme(video), "not a video"))
        assertEquals(listOf<Any?>("low"), low.url_list)
        assertEquals(540, low.width)
        assertEquals(10L, low.data_size)
        assertEquals(3, video.selected().size)
        for (model in video.selected()) {
            assertEquals(listOf<Any?>("high"), model.url_list)
            assertEquals(1080, model.width)
            assertEquals(50L, model.data_size)
        }
        video.selected().first().url_list!!.clear()
        assertEquals(listOf<Any?>("high"), high.url_list)
        assertEquals(listOf<Any?>("high"), video.selected().last().url_list)
        // The video's own play address carries no bitrate list of its own here, so it is not one of the renditions.
        assertEquals(listOf<Any?>("main"), main.url_list)
    }

    @Test fun `limits keep the host choice and the adapter and feed result paths apply too`() {
        enable(quality(SetVideoQuality.LOWEST, longer = 60, larger = 1))
        val longVideo = FakeAweme(Video(listOf(BitRate(url("a", 1080, 1920, 5)), BitRate(url("b", 540, 960, 3)))), duration = 61_000)
        val low = url("small", 540, 960, 3)
        val high = url("big", 1080, 1920, 5)
        val huge = url("huge", 540, 960, 2L * 1024 * 1024)
        val bigger = url("bigger", 1080, 1920, 3L * 1024 * 1024)
        val eligible = Video(listOf(BitRate(high), BitRate(low)))
        val oversized = Video(listOf(BitRate(huge), BitRate(bigger)))
        val adapter = FeedAdapter(listOf(longVideo, FakeAweme(eligible), FakeAweme(oversized)))
        backend.call(method(FeedAdapter::class.java, "notifyChanged"), adapter)
        assertEquals(listOf<Any?>("a"), ((longVideo.getVideo()!!.bit_rate!![0] as BitRate).play_addr as UrlModel).url_list)
        assertEquals(listOf("small", "small"), eligible.selected().map { it.url_list!!.first() })
        assertEquals(listOf(huge, bigger), oversized.selected())
        val small = url("tiny", 540, 960, 2)
        val other = url("other", 1080, 1920, 3)
        val result = Video(listOf(BitRate(small), BitRate(other)))
        val holder = FeedResultHolder().apply { list = FakeItemList().apply { items = listOf(FakeAweme(result)) } }
        backend.call(method(FeedStep::class.java, "invokeSuspend", Any::class.java), FeedStep(), holder)
        assertEquals(listOf("tiny", "tiny"), result.selected().map { it.url_list!!.first() })
    }

    @Test fun `repeated changes use the original candidates and never restore over host replacements`() {
        val feature = quality(SetVideoQuality.HIGHEST)
        enable(feature)
        val low = url("low", 540, 960, 7)
        val high = url("high", 1080, 1920, 2L * 1024 * 1024)
        val original = listOf(BitRate(low), BitRate(high))
        val video = Video(original)
        val items = FakeItemList()
        val submit = method(FakeItemList::class.java, "setItems", List::class.java)
        fun reload(vararg expected: String) {
            backend.call(submit, items, listOf(FakeAweme(video)))
            assertEquals(expected.toList(), video.selected().map { it.url_list!!.first() })
            assertSame(low, original.first().play_addr)
            assertSame(high, original.last().play_addr)
            assertEquals(540, low.width)
            assertEquals(2L * 1024 * 1024, high.data_size)
            assertTrue(failures.isEmpty())
        }
        fun change(level: String, mb: Long = 0, seconds: Long = 0) {
            feature.update(values(SetVideoQuality.ID, SetVideoQuality.OPTIONS,
                "level" to level, "skip-larger-than" to mb, "skip-longer-than" to seconds))
        }
        reload("high", "high")
        change(SetVideoQuality.LOWEST)
        reload("low", "low")
        change(SetVideoQuality.HIGHEST, mb = 1)
        reload("low", "high")
        change(SetVideoQuality.HIGHEST)
        reload("high", "high")
        change(SetVideoQuality.LOWEST, seconds = 20)
        reload("low", "high")
        change(SetVideoQuality.LOWEST)
        reload("low", "low")
        disable(feature)
        assertSame(original, video.bit_rate)
        manager.setEnabled(feature.id, true)
        reload("low", "low")
        val fresh = listOf(BitRate(high))
        video.bit_rate = fresh
        disable(feature)
        assertSame(fresh, video.bit_rate)
    }

    @Test fun `renditions are ranked by area and the largest file of a size wins`() {
        val renditions = listOf(Rendition(720, 1280, 5), Rendition(1080, 1920, 8), Rendition(1080, 1920, 9), Rendition(540, 960, 2))
        assertEquals(Rendition(1080, 1920, 9), chooseRendition(renditions, SetVideoQuality.HIGHEST))
        assertEquals(Rendition(720, 1280, 5), chooseRendition(renditions, SetVideoQuality.MEDIUM))
        assertEquals(Rendition(540, 960, 2), chooseRendition(renditions, SetVideoQuality.LOWEST))
        assertNull(chooseRendition(emptyList(), SetVideoQuality.HIGHEST))
    }

    class PluginLoader {
        var loads = 0
        fun load(pkg: String?, flags: Int): Boolean { loads++; return true }
    }
    class WrongLoader { fun load(pkg: String?, flags: Int): Int = 0 }

    private fun plugins(blocked: List<String>, target: java.lang.reflect.Method, logged: MutableList<String> = ArrayList()) = BlockPluginUpdates(
        resolver(OptionQueries.PLUGIN_LOAD to listOf(target)), loader,
        values(BlockPluginUpdates.ID, BlockPluginUpdates.OPTIONS, "blocked" to blocked), Logger { logged += it },
    )

    @Test fun `listed plugins are refused and every plugin is logged once`() {
        val logged = ArrayList<String>()
        val load = method(PluginLoader::class.java, "load", String::class.java, Int::class.javaPrimitiveType!!)
        enable(plugins(listOf("com.ss.plugin.live"), load, logged))
        val host = PluginLoader()
        assertEquals(false, backend.call(load, host, "com.ss.plugin.live", 0))
        assertEquals(true, backend.call(load, host, "com.ss.plugin.other", 0))
        assertEquals(true, backend.call(load, host, "com.ss.plugin.other", 0))
        assertEquals(2, host.loads)
        assertEquals(2, logged.size)
        assertTrue(logged[0].contains("package=com.ss.plugin.live blocked=true"))
    }

    @Test fun `a loader that does not answer with a boolean fails the install`() {
        failsToInstall(plugins(emptyList(), method(WrongLoader::class.java, "load", String::class.java, Int::class.javaPrimitiveType!!)), "is not a boolean")
    }

    companion object {
        val posted = ArrayList<Any?>()
    }
}
