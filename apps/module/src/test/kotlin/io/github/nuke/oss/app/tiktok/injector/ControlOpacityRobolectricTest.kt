package io.github.nuke.oss.app.tiktok.injector

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.res.Resources
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.TextView
import com.ss.android.ugc.aweme.feed.adapter.VideoViewHolder
import com.ss.android.ugc.aweme.feed.desc.ui.FeedDescFrameLayout
import com.ss.android.ugc.aweme.feed.ui.AwemeIntroInfoLayout
import com.ss.android.ugc.aweme.homepage.tab.bottom.ui.tabbar.container.MainBottomTabContainer
import io.github.nuke.oss.app.tiktok.HookHarness
import io.github.nuke.oss.app.tiktok.feature.screen.ControlOpacity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ControlOpacityRobolectricTest : HookHarness() {
    private class VideoViewHolderRootView(context: Context) : FrameLayout(context)
    private class FeedRightScaleView(context: Context) : FrameLayout(context)

    private val host = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val pager = FrameLayout(host).also { host.setContentView(it) }
    private val main = shadowOf(Looper.getMainLooper())
    private val alphas = FeedAlphas()
    private val feature = ControlOpacity(
        AndroidOpacityScreen(loader, alphas),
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
        root.addView(AwemeIntroInfoLayout(host) {})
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

    private fun select(root: View, during: () -> Unit = {}) {
        backend.call(method(VideoViewHolder::class.java, "onPageSelected"), VideoViewHolder(root, during))
        assertTrue(failures.toString(), failures.isEmpty())
    }

    private inline fun <reified T : View> createView(): T {
        lateinit var view: T
        val created: (T) -> Unit = { view = it }
        backend.call(T::class.java.declaredConstructors.single(), null, host, created)
        return view
    }

    @Test fun aLateFirstPageGetsItsInitialValuesEvenIfSelectionNeverFires() {
        enable(feature)
        lifecycle("callActivityOnResume")
        main.idle()
        val root = VideoViewHolderRootView(host)
        root.addView(FeedRightScaleView(host))
        root.addView(createView<AwemeIntroInfoLayout>())
        pager.addView(root)
        draw()
        assertEquals(0.25f, root.getChildAt(0).alpha)
        assertEquals(0.18f, root.getChildAt(1).alpha)
        disable(feature)
        assertEquals(1f, root.getChildAt(0).alpha)
    }

    @Test fun aBottomBarCreatedAfterResumeIsCappedOnItsFirstAttachment() {
        enable(feature)
        lifecycle("callActivityOnResume")
        main.idle()
        val bar = createView<MainBottomTabContainer>()
        pager.addView(bar)
        draw()
        assertEquals(0.18f, bar.alpha)
        disable(feature)
        assertEquals(1f, bar.alpha)
    }

    @Test fun selectionCapsTheIncomingHolderSynchronouslyAndLeavesThePreviousPageAlone() {
        val current = page(0)
        val next = page(600)
        val other = SeekBar(host)
        pager.addView(other, FrameLayout.LayoutParams(100, 60).apply { topMargin = 1200 })
        enable(feature)
        lifecycle("callActivityOnResume")
        draw()
        select(current)
        assertTrue(current.getChildAt(0).getGlobalVisibleRect(Rect()))
        assertFalse(next.getChildAt(0).getGlobalVisibleRect(Rect()))
        assertEquals(0.25f, current.getChildAt(0).alpha)
        assertEquals(1f, next.getChildAt(0).alpha)
        select(next) { next.getChildAt(0).alpha = 0.8f }
        assertEquals(0.25f, next.getChildAt(0).alpha)
        assertEquals(0.18f, next.getChildAt(1).alpha)
        assertEquals(1f, other.alpha)

        pager.scrollTo(0, 600)
        draw()
        assertEquals(0.25f, current.getChildAt(0).alpha)
        assertEquals(0.18f, current.getChildAt(1).alpha)
        disable(feature)
        assertEquals(1f, current.getChildAt(0).alpha)
        assertEquals(0.8f, next.getChildAt(0).alpha)
        assertEquals(1f, next.getChildAt(1).alpha)
    }

    @Test fun drawsAndTimeDoNotReapplyUntilTheHolderIsSelectedAgain() {
        val current = page(0)
        val rail = current.getChildAt(0)
        enable(feature)
        lifecycle("callActivityOnResume")
        draw()
        main.idle()
        select(current)
        assertEquals(0.25f, rail.alpha)
        rail.alpha = 0.75f
        repeat(20) { pager.viewTreeObserver.dispatchOnPreDraw() }
        main.idleFor(2, TimeUnit.SECONDS)
        assertEquals(0.75f, rail.alpha)
        select(current)
        assertEquals(0.25f, rail.alpha)
        disable(feature)
        assertEquals(0.75f, rail.alpha)
        select(current)
        assertEquals(0.75f, rail.alpha)
    }

    @Test fun failedSelectionDoesNotApplyOpacity() {
        val page = page(0)
        enable(feature)
        assertThrows(IllegalStateException::class.java) { select(page) { error("selection failed") } }
        assertEquals(1f, page.getChildAt(0).alpha)
        disable(feature)
    }

    @Test fun aPreviouslySelectedHolderKeepsItsCapsInTheRecyclePoolUntilDisabled() {
        val root = page(0)
        val rail = root.getChildAt(0)
        rail.alpha = 0.85f
        enable(feature)
        select(root)
        pager.removeView(root)
        pager.addView(root)
        assertEquals(0.25f, rail.alpha)
        pager.removeView(root)
        disable(feature)
        assertEquals(0.85f, rail.alpha)
    }

    @Test fun resumingRecoversTheVisiblePageAndSharedControlsWithoutSelectingTheNextPage() {
        val current = page(0)
        val next = page(600)
        val seek = SeekBar(host)
        pager.addView(seek, FrameLayout.LayoutParams(100, 60))
        enable(feature)
        draw()
        lifecycle("callActivityOnResume")
        main.idle()
        assertEquals(0.18f, seek.alpha)
        assertEquals(0.25f, current.getChildAt(0).alpha)
        assertEquals(1f, next.getChildAt(0).alpha)
        seek.alpha = 1f
        select(next)
        assertEquals(0.18f, seek.alpha)
        lifecycle("callActivityOnPause")
        assertEquals(1f, seek.alpha)
        assertEquals(1f, next.getChildAt(0).alpha)
        disable(feature)
    }

    private fun captionBody(): TextView {
        // Stand in for the host's desc resource, which the module APK does not declare.
        @Suppress("DEPRECATION")
        val ids = object : Resources(host.assets, host.resources.displayMetrics, host.resources.configuration) {
            override fun getResourceEntryName(id: Int) = if (id == android.R.id.text1) "desc" else super.getResourceEntryName(id)
        }
        return object : TextView(host) {
            override fun getResources(): Resources = ids
        }.apply { id = android.R.id.text1 }
    }

    @Test fun aCaptionInflatedAfterSelectionSplitsTheAlreadyCappedIntro() {
        val current = page(0)
        val intro = current.getChildAt(1) as FrameLayout
        val author = View(host)
        intro.addView(author)
        enable(feature)
        select(current)
        assertEquals(0.18f, intro.alpha)
        val frame = createView<FeedDescFrameLayout>()
        frame.addView(captionBody().apply { text = "late" })
        intro.addView(frame)
        draw()
        assertEquals(1f, intro.alpha)
        assertEquals(0.18f, author.alpha)
        assertEquals(0.22f, frame.alpha)
        disable(feature)
    }

    @Test fun aReusedCaptionCanBecomeIdentifiableWithoutChangingTheViewHierarchy() {
        val current = page(0)
        val intro = current.getChildAt(1) as FrameLayout
        val author = View(host)
        val frame = FeedDescFrameLayout(host) {}
        val body = captionBody()
        frame.addView(body)
        intro.addView(author)
        intro.addView(frame)
        enable(feature)
        lifecycle("callActivityOnResume")
        draw()
        select(current)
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
        body.text = "after disable"
        assertEquals(1f, author.alpha)
        assertEquals(1f, frame.alpha)
    }

    @Test fun reselectingARecycledPageRespectsCleanModeAndHostFades() {
        val current = page(0)
        val rail = current.getChildAt(0)
        enable(feature)
        lifecycle("callActivityOnResume")
        draw()
        select(current)
        assertEquals(0.25f, rail.alpha)
        pager.removeView(current)
        pager.addView(current)
        select(current) { rail.alpha = 1f }
        assertEquals(0.25f, rail.alpha)
        alphas.hide(rail, true)
        select(current)
        assertEquals(0f, rail.alpha)
        alphas.hide(rail, false)
        assertEquals(0.25f, rail.alpha)
        rail.alpha = 0.12f
        select(current)
        assertEquals(0.12f, rail.alpha)
        disable(feature)
        rail.alpha = 1f
        draw()
        assertEquals(1f, rail.alpha)
    }
}
