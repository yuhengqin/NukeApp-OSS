package io.github.nuke.oss.app.tiktok.injector

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Looper
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.nuke.oss.app.tiktok.feature.playback.DanmakuDetails
import io.github.nuke.oss.core.BuildIdentity
import io.github.nuke.oss.core.Logger
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "zh-rCN")
class DanmakuMenuRobolectricTest {
    class DanmakuDetailPanelCommonItemView(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
        val titleTextView = TextView(context).also { addView(it) }
        val iconImageView = ImageView(context).also { addView(it) }
        val arrowTailImageView = View(context).also { it.visibility = GONE; addView(it) }
        val bottomDivider = View(context).also { it.visibility = GONE; addView(it) }
        val switchTail = View(context).also { addView(it) }
        val customTailContainer = View(context).also { addView(it) }
    }

    private val host = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val clipboard = host.getSystemService(ClipboardManager::class.java)!!
    private val panel = ScrollView(host).also { host.setContentView(it) }
    private val column = LinearLayout(host).also { it.orientation = LinearLayout.VERTICAL; panel.addView(it) }
    private val card = FrameLayout(host).also { column.addView(it) }
    private val copy = DanmakuDetailPanelCommonItemView(host, null).also {
        it.titleTextView.text = "复制该弹幕"
        card.addView(it, FrameLayout.LayoutParams(-1, 120))
    }
    private val settings = View(host).also { column.addView(it) }
    private val hidden = View(host).also { it.visibility = View.GONE; column.addView(it) }
    private val details = DanmakuDetails("test", "234", "567", "DanmakuStruct(danmakuId=567, userId=234, text=test)")
    private val build = BuildIdentity(host.packageName, host.packageManager.getPackageInfo(host.packageName, 0).versionName!!, "test")
    private val log = ArrayList<String>()
    private val ui = AndroidDanmakuMenu(build, Logger { log += it })
    private val main = shadowOf(Looper.getMainLooper())

    private fun attach(selected: DanmakuDetails = details) {
        ui.attach(panel, selected)
        main.idle()
        assertEquals(log.toString(), if (selected.senderId == null) 2 else 3, card.childCount)
    }

    private fun open(): ViewGroup {
        assertTrue(card.getChildAt(card.childCount - 1).performClick())
        assertEquals(View.GONE, card.visibility)
        assertEquals(View.GONE, settings.visibility)
        return column.getChildAt(column.childCount - 1) as ViewGroup
    }

    private fun labels(view: View): List<TextView> = when (view) {
        is TextView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { labels(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun find(text: String) = labels(panel).single { it.isShown && (it.text == text || it.contentDescription == text) }
    private fun row(index: Int) = card.getChildAt(index) as DanmakuDetailPanelCommonItemView
    private fun copied() = clipboard.primaryClip?.getItemAt(0)?.text?.toString()

    @Test fun addsTwoNativeRowsBelowCopyAndBackRestoresOnlyTheVisibleControls() {
        var copies = 0
        copy.setOnClickListener { copies++ }
        attach()
        val profile = row(1)
        val entry = row(2)
        assertEquals("查看发送者主页", profile.titleTextView.text)
        assertEquals("弹幕详情", entry.titleTextView.text)
        for (index in 1..2) {
            val item = row(index)
            assertEquals(index * 120, (item.layoutParams as FrameLayout.LayoutParams).topMargin)
            assertTrue(item.iconImageView.drawable.intrinsicWidth > 0)
            assertTrue(item.iconImageView.drawable.intrinsicHeight > 0)
            assertEquals(View.VISIBLE, item.arrowTailImageView.visibility)
            assertEquals(View.GONE, item.switchTail.visibility)
            assertEquals(View.GONE, item.customTailContainer.visibility)
        }
        assertEquals(View.VISIBLE, copy.bottomDivider.visibility)
        assertEquals(View.VISIBLE, profile.bottomDivider.visibility)
        assertEquals(View.GONE, entry.bottomDivider.visibility)
        val page = open()
        assertTrue(page.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
        assertEquals(View.VISIBLE, settings.visibility)
        assertEquals(View.GONE, hidden.visibility)
        copy.performClick()
        assertEquals(1, copies)
        entry.performClick()
        find("返回").performClick()
        assertEquals(3, column.childCount)
        assertEquals(View.VISIBLE, card.visibility)
        ui.close()
        assertSame(copy, card.getChildAt(0))
        assertEquals(View.GONE, copy.bottomDivider.visibility)
        assertEquals(1, card.childCount)
        assertFalse(entry.performClick())
        assertFalse(profile.performClick())
    }

    @Test fun profileOpensFromTheMenuInTheSameTaskAndKeepsTheMenuVisible() {
        attach()
        assertTrue(row(1).performClick())
        val intent = shadowOf(host).nextStartedActivity
        assertEquals(host.packageName, intent.component?.packageName)
        assertEquals("com.ss.android.ugc.aweme.profile.ui.UserProfileActivity", intent.component?.className)
        assertEquals(Uri.parse("aweme://user/profile"), intent.data)
        assertEquals("234", intent.getStringExtra("uid"))
        assertEquals(0, intent.flags)
        assertNull(copied())
        assertTrue(card.isShown)
        assertTrue(find("弹幕详情").isShown)
        assertEquals(3, column.childCount)
    }

    @Test fun anUnavailableProfileKeepsTheSenderAvailableForCopying() {
        attach()
        shadowOf(host.application).checkActivities(true)
        row(1).performClick()
        assertEquals("无法打开主页，可在弹幕详情中复制发送者 ID。", ShadowToast.getTextOfLatestToast())
        assertTrue(card.isShown)
        open()
        find("复制发送者 ID").performClick()
        assertEquals("234", copied())
    }

    @Test fun detailsShowRawDataImmediatelyAndCopyOriginalValuesWithoutRepeatingTheQuote() {
        attach()
        open()
        val visible = labels(panel).filter { it.isShown }
        assertFalse(visible.any { it.text in listOf("弹幕内容", "test", "查看原始数据", "收起原始数据", "查看发送者主页") })
        assertEquals(3, visible.count { it.text == "复制" })
        assertTrue(find("DanmakuStruct(\n  danmakuId=567,\n  userId=234,\n  text=test\n)").isShown)
        assertSame(find("原始数据").parent, find("复制原始数据").parent)
        assertTrue(find("复制发送者 ID").performClick())
        assertNull(shadowOf(host).nextStartedActivity)
        assertEquals("234", copied())
        assertEquals("已复制发送者 ID", ShadowToast.getTextOfLatestToast())
        find("复制弹幕 ID").performClick()
        assertEquals("567", copied())
        assertEquals("已复制弹幕 ID", ShadowToast.getTextOfLatestToast())
        find("复制原始数据").performClick()
        assertEquals(details.raw, copied())
        assertEquals("已复制原始数据", ShadowToast.getTextOfLatestToast())
    }

    @Test fun displayLineBreaksDoNotSplitFieldLikeTextInTheSelectedDanmaku() {
        val text = "hello, userId=999, status=2) [test]"
        val raw = "DanmakuStruct(danmakuId=10, userId=234, text=$text, status=1)"
        attach(DanmakuDetails.read(text, raw))
        open()
        assertTrue(find("DanmakuStruct(\n  danmakuId=10,\n  userId=234,\n  text=$text,\n  status=1\n)").isShown)
        find("复制原始数据").performClick()
        assertEquals(raw, copied())
    }

    @Test fun withoutIdsTheMenuHasOnlyTheDetailsShortcutAndUnrecognizedRawDataStaysIntact() {
        val raw = "OtherFormat(text=test, value=1)"
        attach(DanmakuDetails.read("test", raw))
        assertEquals(120, (row(1).layoutParams as FrameLayout.LayoutParams).topMargin)
        assertEquals("弹幕详情", row(1).titleTextView.text)
        open()
        assertTrue(find(raw).isShown)
        assertEquals(1, labels(panel).count { it.isShown && it.text == "复制" })
        find("复制原始数据").performClick()
        assertEquals(raw, copied())
    }

    @Test fun rebindAndCloseReleaseThePageAndInvalidateOldActions() {
        attach()
        val stale = row(1)
        open()
        val oldButton = find("复制发送者 ID")
        attach(DanmakuDetails.read("next", "DanmakuStruct(danmakuId=789, text=next)"))
        assertEquals(View.VISIBLE, card.visibility)
        open()
        assertFalse(labels(panel).any { it.isShown && it.text == "发送者 ID" })
        find("复制弹幕 ID").performClick()
        stale.performClick()
        oldButton.performClick()
        assertNull(shadowOf(host).nextStartedActivity)
        assertEquals("789", copied())
        ui.attach(panel, null)
        assertEquals(1, card.childCount)
        assertEquals(3, column.childCount)
        attach()
        open()
        val button = find("复制弹幕 ID")
        ui.close()
        assertEquals(View.VISIBLE, card.visibility)
        assertEquals(1, card.childCount)
        assertEquals(3, column.childCount)
        button.performClick()
        assertEquals("789", copied())
    }

    @Test fun waitsForTheNativeCopyRowAndIgnoresMatchingTextInTheQuote() {
        card.removeView(copy)
        column.addView(TextView(host).apply { text = "复制该弹幕" }, 0)
        ui.attach(panel, details)
        main.idle()
        card.addView(copy)
        main.idleFor(300, TimeUnit.MILLISECONDS)
        assertEquals(log.toString(), 3, card.childCount)
        assertTrue(log.isEmpty())
    }

    @Test fun aDifferentNativeActionIsNeverUsedAsTheAnchor() {
        copy.titleTextView.text = "举报"
        ui.attach(panel, details)
        main.idleFor(500, TimeUnit.MILLISECONDS)
        assertEquals(1, card.childCount)
        assertEquals(1, log.size)
    }
}
