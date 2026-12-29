package io.github.nuke.oss.app.tiktok

import android.app.Activity
import android.os.Bundle
import android.view.View
import io.github.nuke.oss.app.tiktok.feature.playback.DanmakuDetails
import io.github.nuke.oss.app.tiktok.feature.playback.DanmakuMoreInfo
import io.github.nuke.oss.app.tiktok.query.FeedQueries
import io.github.nuke.oss.core.Logger
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DanmakuMoreInfoTest : HookHarness() {
    class Danmaku(private val raw: String) {
        override fun toString() = raw
        fun marker() = Unit
    }

    interface Item { fun getText(): String? }
    class Inner(val model: Danmaku?)
    class WrappedItem(private val text: String?, val inner: Inner) : Item {
        override fun getText() = text
    }

    class DanmakuDetailPanelParams(val item: Item?, val source: String = "bubble")
    class Panel(val params: DanmakuDetailPanelParams?) {
        fun onViewCreated(view: View, state: Bundle?) = Unit
    }
    class NoParams { fun onViewCreated(view: View, state: Bundle?) = Unit }

    private val view = View(Robolectric.buildActivity(Activity::class.java).setup().get())
    private val created = method(Panel::class.java, "onViewCreated", View::class.java, Bundle::class.java)
    private val ui = RecordingDanmakuMenu()
    private val logged = ArrayList<String>()
    private fun feature(type: Class<*> = Panel::class.java) = DanmakuMoreInfo(
        resolver(FeedQueries.DANMAKU_STRUCT to listOf(method(Danmaku::class.java, "marker"))),
        loader, { ui }, Logger { logged += it }, type.name,
    )

    private fun panel(text: String?, raw: String?) =
        Panel(DanmakuDetailPanelParams(WrappedItem(text, Inner(raw?.let(::Danmaku)))))

    @Test fun panelsReadTheirOwnSelectedItemEvenWhenTheyOpenOutOfOrder() {
        val feature = feature()
        enable(feature)
        val first = panel("first", "DanmakuStruct(danmakuId=1, userId=21, text=first)")
        val second = panel("second", "DanmakuStruct(danmakuId=2, userId=22, text=second)")
        backend.call(created, second, view, null)
        backend.call(created, first, view, null)
        assertTrue(failures.toString(), failures.isEmpty())
        assertEquals(listOf("22", "21"), ui.attached.map { it.second?.senderId })
        assertEquals("first", ui.attached.last().second?.text)
        assertSame(view, ui.attached.last().first)
        assertEquals(1, backend.attachments.get())
        disable(feature)
        backend.call(created, second, view, null)
        assertEquals(2, ui.attached.size)
    }

    @Test fun missingItemClearsTheBindingAndDoesNotLogUserContent() {
        enable(feature())
        backend.call(created, panel("hello", "DanmakuStruct(danmakuId=23, text=hello)"), view, null)
        backend.call(created, panel("unavailable", null), view, null)
        backend.call(created, Panel(null), view, null)
        assertEquals(listOf("23", null, null), ui.attached.map { it.second?.danmakuId })
        assertEquals(listOf("feature=DanmakuMoreInfo entry_skipped no danmaku in panel"), logged)
        assertTrue(failures.toString(), failures.isEmpty())
    }

    @Test fun missingParametersFailBeforeAttachingAnyHook() {
        failsToInstall(feature(NoParams::class.java), "danmaku parameters")
    }

    @Test fun idsAreReadOnlyFromTheHeaderAndTheRawDataIsPreserved() {
        val text = "example, userId=55, status=0, danmakuId=44)"
        val raw = "DanmakuStruct(danmakuId=1234567890123456789, aid=2, userId=null, offsetTime=0, text=$text, status=1)"
        assertEquals(DanmakuDetails(text, null, "1234567890123456789", raw), DanmakuDetails.read(text, raw))
        val missing = DanmakuDetails.read("  ", "DanmakuStruct(danmakuId=0, userId=, text=$text)")
        assertNull(missing.senderId)
        assertNull(missing.danmakuId)
        assertNull(missing.text)
    }

    @Test fun onlyAnUnambiguousNumericSenderCanOpenAProfile() {
        for (uid in listOf("-1", "0", "null", "123?uid=9", "12 34", "12, userId=34")) {
            assertNull(DanmakuDetails.read("test", "DanmakuStruct(danmakuId=1, userId=$uid, text=test)").senderId)
        }
        assertNull(DanmakuDetails.read("userId=42", "userId=42").senderId)
        assertNull(DanmakuDetails.read("hello, userId=42", "DanmakuStruct(text=hello, userId=42)").senderId)
    }
}
