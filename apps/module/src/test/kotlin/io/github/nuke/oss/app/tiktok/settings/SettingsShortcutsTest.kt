package io.github.nuke.oss.app.tiktok.settings

import android.app.Activity
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.ss.android.ugc.aweme.feed.share.long_click.FrameLayoutHoldTouchListener
import com.ss.android.ugc.aweme.sidebar.panel.ui.SideBarNestedScrollView
import com.ss.android.ugc.aweme.sidebar.panel.ui.template.toparea.TopAreaHorizontalNoBgView
import io.github.nuke.oss.app.shared.activity.recoverHostViews
import io.github.nuke.oss.app.shared.settings.FeatureHold
import io.github.nuke.oss.app.shared.settings.MemoryFeatureMemory
import io.github.nuke.oss.app.tiktok.HookHarness
import io.github.nuke.oss.app.tiktok.testServices
import io.github.nuke.oss.core.FeatureState
import io.github.nuke.oss.core.Logger
import io.github.nuke.oss.hook.api.HookOwner
import io.github.nuke.oss.hook.runtime.DefaultHookService
import io.github.nuke.oss.hook.testing.FakeHookBackend
import io.github.nuke.oss.runtime.FeatureManager
import io.github.nuke.oss.runtime.FeatureScope
import io.github.nuke.oss.runtime.RuntimeFeature
import io.github.nuke.oss.runtime.RuntimeLifetime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SettingsShortcutsTest : HookHarness() {
    private val controller = Robolectric.buildActivity(Activity::class.java).setup()
    private val host = controller.get()
    private val main = shadowOf(Looper.getMainLooper())
    private val memory = MemoryFeatureMemory()
    private val shortcuts = SettingsShortcuts()
    private var opened = 0
    private val destination = SettingsShortcuts.Destination(host) { opened++; true }

    @Test fun liveSelectionRecoversTheFocusedPageAndDropsAQueuedScanAfterClose() {
        val rail = LinearLayout(host)
        val target = FrameLayoutHoldTouchListener(host)
        rail.addView(target)
        host.setContentView(rail)
        controller.windowFocusChanged(true)
        val service = DefaultHookService(FakeHookBackend())
        val found = mutableListOf<View>()
        val feature = object : RuntimeFeature {
            override val id = SettingsVideoEntry.ID
            override fun install(scope: FeatureScope) {
                recoverHostViews(scope, target.javaClass) { found.add(it) }
            }
        }
        FeatureManager("live", service, Logger {}, RuntimeLifetime(host.packageName)).use { runtime ->
            runtime.register(feature)
            assertTrue(runtime.replace(feature))
            main.idle()
            assertEquals(listOf(target), found)
            assertTrue(runtime.replace(feature))
            runtime.setEnabled(feature.id, false)
            main.idle()
            assertEquals(listOf(target), found)
        }
    }

    @Test fun aPendingSwitchCanBeSupersededOrCancelledWithoutLosingTheWorkingEntry() {
        fun entry(name: String) = object : RuntimeFeature {
            override val id = name
            override fun install(scope: FeatureScope) = Unit
        }
        val video = entry(SettingsVideoEntry.ID)
        val sidebar = entry(SettingsSidebarEntry.ID)
        val profile = entry(SettingsProfileEntry.ID)
        enable(video)
        manager.register(sidebar)
        manager.register(profile)
        fun active() = manager.snapshot().filter { it.state == FeatureState.ACTIVE }.map { it.id }.toSet()
        assertTrue(shortcuts.select(sidebar, manager, { true }))
        assertTrue(shortcuts.select(profile, manager, { true }))
        shortcuts.bound(sidebar.id)
        assertEquals(setOf(video.id, profile.id), active())
        assertEquals(FeatureHold.FALLBACK, shortcuts.hold(video.id))
        assertEquals(FeatureHold.WAITING_SHORTCUT, shortcuts.hold(profile.id))
        assertTrue(shortcuts.select(video, manager, { true }))
        shortcuts.bound(profile.id)
        assertEquals(setOf(video.id), active())
        assertNull(shortcuts.hold(video.id))
    }

    @Test fun videoShortcutSurvivesHiddenShareAndReattachWithoutDuplicating() {
        val bar = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        val share = FrameLayoutHoldTouchListener(host).apply { visibility = View.GONE }
        val autoplay = View(host)
        bar.addView(share)
        bar.addView(autoplay)
        val buttons = ShortcutButtons(shortcuts, Logger {})
        shortcuts.resolve = { destination }
        buttons.watch(bar)
        buttons.watch(bar)
        main.idle()
        assertEquals(2, bar.childCount)
        host.setContentView(bar)
        main.idle()
        assertEquals(3, bar.childCount)
        assertSame(share, bar.getChildAt(0))
        assertSame(autoplay, bar.getChildAt(2))
        val entry = bar.getChildAt(1)
        assertTrue(entry.performClick())
        assertEquals(1, opened)
        host.setContentView(View(host))
        host.setContentView(bar)
        main.idle()
        assertEquals(3, bar.childCount)
        shortcuts.resolve = null
        entry.performClick()
        assertEquals(1, opened)
        buttons.close()
        assertEquals(2, bar.childCount)
        assertFalse(entry.performClick())
    }

    @Test fun skipUnknownOrAmbiguousRailAndSidebarWithoutActions() {
        val group = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        shortcuts.resolve = { destination }
        val video = ShortcutButtons(shortcuts, Logger {})
        val sidebar = ShortcutButtons(shortcuts, Logger {}, sidebar = true)
        host.setContentView(group)
        video.watch(group)
        sidebar.watch(group)
        main.idle()
        assertEquals(0, group.childCount)
        repeat(2) { group.addView(FrameLayoutHoldTouchListener(host)) }
        group.layout(0, 0, 100, 200)
        main.idle()
        assertEquals(2, group.childCount)
        video.close()
        sidebar.close()
    }

    @Test fun preloadedSidebarUsesVisibleHeaderOnFirstAttachAndPreservesNativeAction() {
        val panel = SideBarNestedScrollView(host)
        val content = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
        panel.addView(content)
        fun actions(visible: Boolean): LinearLayout {
            val header = FrameLayout(host).apply { if (!visible) visibility = View.GONE }
            content.addView(header)
            val row = LinearLayout(host)
            header.addView(row)
            row.addView(TopAreaHorizontalNoBgView(host).apply { addView(TextView(host)) })
            return row
        }
        val hidden = actions(false)
        val visible = actions(true)
        val native = visible.getChildAt(0)
        val services = testServices(resolver(), loader)
        services.settings.resolve = { destination }
        val feature = SettingsSidebarEntry(services)
        val original = object : RuntimeFeature {
            override val id = SettingsVideoEntry.ID
            override fun install(scope: FeatureScope) = Unit
        }
        enable(original)
        manager.register(feature)
        assertTrue(services.settings.select(feature, manager, { true }))
        assertEquals(FeatureHold.FALLBACK, services.settings.hold(original.id))
        host.setContentView(panel)
        backend.call(method(panel.javaClass, "onAttachedToWindow"), panel)
        main.idle()
        assertEquals(FeatureState.DISABLED, manager.snapshot().single { it.id == original.id }.state)
        assertNull(services.settings.hold(feature.id))
        assertEquals(1, hidden.childCount)
        assertEquals(2, visible.childCount)
        assertSame(native, visible.getChildAt(1))
        visible.getChildAt(0).performClick()
        assertEquals(1, opened)
        disable(feature)
        assertSame(native, visible.getChildAt(0))
    }

    @Test fun recoveryFindsOnlyExistingTargetContainersAndOnlyOnce() {
        val rail = LinearLayout(host)
        val target = FrameLayoutHoldTouchListener(host)
        rail.addView(View(host))
        rail.addView(target)
        host.setContentView(rail)
        controller.windowFocusChanged(true)
        val lifetime = RuntimeLifetime(host.packageName)
        val hooks = DefaultHookService(FakeHookBackend())
        val found = mutableListOf<View>()
        FeatureScope(HookOwner("SettingsVideoEntry", "next"), hooks, lifetime, recovering = true).use { scope ->
            recoverHostViews(scope, target.javaClass) { found.add(it) }
            assertTrue(found.isEmpty())
            repeat(2) { lifetime.recoverCurrentState() }
            assertEquals(listOf(target), found)
        }
    }

    @Test fun onlyFirstSetupArmsTheLessonAndAnEarlyTapCompletesIt() {
        EntryLesson(memory).preparing(false)
        assertFalse(EntryLesson(memory).pending)
        EntryLesson(memory).preparing(true)
        val restarted = EntryLesson(memory)
        assertTrue(restarted.pending)
        val guide = EntryGuide(restarted)
        guide.learned()
        guide.close()
        EntryLesson(memory).preparing(true)
        assertFalse(EntryLesson(memory).pending)
    }

    @Test fun preloadedButtonDoesNotConsumeLessonAndTeardownRemovesVisibleHint() {
        val lesson = EntryLesson(memory)
        lesson.preparing(true)
        val guide = EntryGuide(lesson)
        val root = host.findViewById<FrameLayout>(android.R.id.content)
        val anchor = View(host).apply { isClickable = true; alpha = 0f }
        root.addView(anchor, FrameLayout.LayoutParams(60, 60, Gravity.END or Gravity.CENTER_VERTICAL))
        controller.windowFocusChanged(true)
        guide.watch(anchor, host)
        guide.onPreDraw()
        main.idleFor(600, TimeUnit.MILLISECONDS)
        assertTrue(lesson.pending)
        assertEquals(1, root.childCount)
        anchor.alpha = 1f
        guide.onPreDraw()
        main.idleFor(600, TimeUnit.MILLISECONDS)
        assertFalse(lesson.pending)
        assertNotNull(anchor.background)
        assertEquals(2, root.childCount)
        root.removeView(anchor)
        guide.close()
        main.idle()
        assertEquals(0, root.childCount)
        assertNull(anchor.background)
    }
}
