package io.github.nuke.oss.app.tiktok.injector

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.res.Resources
import android.graphics.Rect
import android.view.View
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.TextView
import com.ss.android.ugc.aweme.feed.model.Aweme
import io.github.nuke.oss.app.tiktok.HookHarness
import io.github.nuke.oss.app.tiktok.ManualScheduler
import io.github.nuke.oss.app.tiktok.feature.screen.ControlOpacity
import io.github.nuke.oss.app.tiktok.query.FeedQueries
import io.github.nuke.oss.app.tiktok.sdk.feed.FeedEvents
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ControlOpacityRobolectricTest : HookHarness() {
    private class VideoViewHolderRootView(context: Context) : FrameLayout(context)
    private class FeedRightScaleView(context: Context) : FrameLayout(context)
    private class AwemeIntroInfoLayout(context: Context) : FrameLayout(context)
    private class FeedDescFrameLayout(context: Context) : FrameLayout(context)
    class Player {
        fun change(aweme: Aweme, from: String) {}
        fun select(index: Int) {}
    }

    private val host = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val pager = FrameLayout(host).also { host.setContentView(it) }
    private val scheduler = ManualScheduler()
    private val alphas = FeedAlphas()
    private val feature = ControlOpacity(
        FeedEvents(resolverOf(
            FeedQueries.AWEME_CHANGED to method(Player::class.java, "change", Aweme::class.java, String::class.java),
            FeedQueries.PAGER_SELECT to method(Player::class.java, "select", Int::class.javaPrimitiveType!!),
        ), loader),
        AndroidOpacityScreen(loader, alphas), scheduler,
        values(ControlOpacity.ID, ControlOpacity.OPTIONS, "right" to 25L, "bottom" to 18L, "separate-caption" to true, "caption" to 22L),
    )

    private fun lifecycle(name: String) {
        val instrumentation = object : Instrumentation() {
            override fun callActivityOnResume(activity: Activity) = Unit
            override fun callActivityOnPause(activity: Activity) = Unit
        }
        backend.call(method(Instrumentation::class.java, name, Activity::class.java), instrumentation, host)
        assertTrue(failures.toString(), failures.isEmpty())
    }

    private fun page(offset: Int): FrameLayout {
        val root = VideoViewHolderRootView(host)
        root.addView(FeedRightScaleView(host))
        root.addView(AwemeIntroInfoLayout(host))
        pager.addView(root, FrameLayout.LayoutParams(300, 600).apply { topMargin = offset })
        return root
    }

    private fun draw() {
        pager.measure(
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
        )
        pager.layout(0, 0, 300, 600)
        pager.viewTreeObserver.dispatchOnGlobalLayout()
        pager.viewTreeObserver.dispatchOnPreDraw()
    }

    @Test fun adjacentPagesAreCappedBeforeSelectionAndStayCappedOffscreen() {
        val current = page(0)
        val next = page(600)
        val other = SeekBar(host)
        pager.addView(other, FrameLayout.LayoutParams(100, 60).apply { topMargin = 1200 })
        enable(feature)
        lifecycle("callActivityOnResume")
        draw()
        scheduler.advance(2_000)
        assertTrue(current.getChildAt(0).getGlobalVisibleRect(Rect()))
        assertFalse(next.getChildAt(0).getGlobalVisibleRect(Rect()))
        assertEquals(0.25f, next.getChildAt(0).alpha)
        assertEquals(0.18f, next.getChildAt(1).alpha)
        assertEquals(1f, other.alpha)

        pager.scrollTo(0, 600)
        backend.call(method(Player::class.java, "change", Aweme::class.java, String::class.java), Player(), Aweme("new"), "")
        scheduler.advance(2_000)
        assertEquals(0.25f, current.getChildAt(0).alpha)
        assertEquals(0.18f, current.getChildAt(1).alpha)
        disable(feature)
        assertEquals(1f, current.getChildAt(0).alpha)
        assertEquals(1f, next.getChildAt(1).alpha)
    }

    @Test fun lateAndRecycledPagesAreCappedByTheirFirstDrawWithoutAnotherVideoEvent() {
        page(0)
        enable(feature)
        lifecycle("callActivityOnResume")
        draw()
        scheduler.advance(2_000)
        val next = page(600)
        val rail = next.getChildAt(0)
        draw()
        assertEquals(0.25f, rail.alpha)
        pager.removeView(next)
        assertEquals(1f, rail.alpha)
        rail.alpha = 0.75f
        pager.addView(next)
        draw()
        assertEquals(0.25f, rail.alpha)
        lifecycle("callActivityOnPause")
        draw()
        assertEquals(0.75f, rail.alpha)
        disable(feature)
    }

    @Test fun aReusedCaptionCanBecomeIdentifiableWithoutChangingTheViewHierarchy() {
        val intro = page(600).getChildAt(1) as FrameLayout
        val author = View(host)
        val frame = FeedDescFrameLayout(host)
        // Stand in for the host's desc resource, which the module APK does not declare.
        @Suppress("DEPRECATION")
        val ids = object : Resources(host.assets, host.resources.displayMetrics, host.resources.configuration) {
            override fun getResourceEntryName(id: Int) = if (id == android.R.id.text1) "desc" else super.getResourceEntryName(id)
        }
        val body = object : TextView(host) {
            override fun getResources(): Resources = ids
        }.apply { id = android.R.id.text1 }
        frame.addView(body)
        intro.addView(author)
        intro.addView(frame)
        enable(feature)
        lifecycle("callActivityOnResume")
        draw()
        scheduler.advance(2_000)
        assertEquals(0.18f, intro.alpha)
        body.text = "caption"
        draw()
        assertEquals(1f, intro.alpha)
        assertEquals(0.18f, author.alpha)
        assertEquals(0.22f, frame.alpha)
        body.text = ""
        draw()
        assertEquals(0.18f, intro.alpha)
        assertEquals(1f, frame.alpha)
        disable(feature)
    }

    @Test fun aRebindCannotShowAnUncappedFrameOrOverrideCleanMode() {
        val rail = page(0).getChildAt(0)
        enable(feature)
        lifecycle("callActivityOnResume")
        draw()
        scheduler.advance(2_000)
        assertEquals(0.25f, rail.alpha)
        rail.alpha = 1f
        pager.viewTreeObserver.dispatchOnPreDraw()
        assertEquals(0.25f, rail.alpha)
        alphas.hide(rail, true)
        pager.viewTreeObserver.dispatchOnPreDraw()
        assertEquals(0f, rail.alpha)
        alphas.hide(rail, false)
        assertEquals(0.25f, rail.alpha)
        rail.alpha = 0.12f
        pager.viewTreeObserver.dispatchOnPreDraw()
        assertEquals(0.12f, rail.alpha)
        disable(feature)
        rail.alpha = 1f
        draw()
        assertEquals(1f, rail.alpha)
    }
}
