package io.github.nuke.oss.app.tiktok.injector

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import io.github.nuke.oss.app.tiktok.sdk.ModuleStrings
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LiveBindingsRobolectricTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val main = shadowOf(Looper.getMainLooper())
    private class FixWidthFrameLayout(context: Context) : FrameLayout(context)

    @Test fun recycledChatRowsUpdateColorsAndDetachOldClickListeners() {
        val root = FrameLayout(activity)
        val column = LinearLayout(activity)
        column.addView(FixWidthFrameLayout(activity))
        root.addView(column)
        activity.setContentView(root)
        val times = AndroidMessageTimeLabels()
        val marks = AndroidRepeatMarks(ModuleStrings { _, _ -> "Repeat" })
        var clicks = 0
        repeat(3) {
            times.prepare(root, Color.BLUE)
            marks.prepare(root)
            marks.onTap(root) { clicks++ }
        }
        assertEquals(2, root.childCount)
        assertEquals(2, column.childCount)
        val label = column.getChildAt(1) as TextView
        assertEquals(Color.BLUE, label.currentTextColor)
        times.prepare(root, null)
        times.show(root, "12", false)
        assertEquals(Color.GRAY, label.currentTextColor)
        assertEquals("12", label.text.toString())
        val pill = root.getChildAt(1)
        main.idleFor(1, TimeUnit.SECONDS)
        pill.performClick()
        assertEquals(1, clicks)
        times.close()
        marks.close()
        assertEquals(1, root.childCount)
        assertEquals(1, column.childCount)
        assertFalse(pill.performClick())
        assertEquals(1, clicks)
    }

    @Test fun rebindingAuthorOrCommentRowsCancelsRetriesAndStaleClicks() {
        val root = LinearLayout(activity)
        val rows = InjectedRows()
        var attempts = 0
        var clicks = 0
        rows.bind(root, 5, 100) { attempts++; false }
        main.idle()
        fun add() = rows.bind(root, 0, 0) {
            val child = View(activity)
            child.setOnClickListener { if (current()) clicks++ }
            root.addView(child)
            track(child)
            true
        }
        add()
        val first = root.getChildAt(0)
        add()
        main.idleFor(1, TimeUnit.SECONDS)
        assertEquals(1, attempts)
        assertEquals(1, root.childCount)
        assertFalse(first.performClick())
        val second = root.getChildAt(0)
        second.performClick()
        rows.close()
        assertFalse(second.performClick())
        assertEquals(0, root.childCount)
        assertEquals(1, clicks)
    }

    @Test fun reusedShareListsDropOnlyStaleOrReplacedProxies() {
        val rows = InjectedShareRows()
        val native = Any()
        val other = Any()
        val previous = Any()
        val active = AtomicBoolean(true)
        rows.remember(previous, "details", AtomicBoolean(true))
        rows.remember(other, "copy", active)
        val reused = listOf(previous, other, native)
        assertEquals(listOf(other, native), rows.withoutPrevious(reused, "details"))
        active.set(false)
        assertEquals(listOf(native), rows.withoutPrevious(reused, "details"))
        assertEquals(3, reused.size)
        assertEquals(listOf(native), rows.withoutPrevious(listOf(native), "details"))
    }

    @Test fun overlappingHidesRestoreOriginalVisibilityAfterTheLastRequest() {
        val alphas = FeedAlphas()
        val control = View(activity).apply { visibility = View.INVISIBLE }
        val clean = Any()
        val permanent = Any()
        alphas.visibility(control, clean, true)
        alphas.visibility(control, permanent, true)
        alphas.visibility(control, clean, false)
        assertEquals(View.GONE, control.visibility)
        alphas.visibility(control, permanent, false)
        assertEquals(View.INVISIBLE, control.visibility)
        val row = FrameLayout(activity)
        val parent = LinearLayout(activity).apply { visibility = View.INVISIBLE }
        row.addView(parent)
        parent.addView(FrameLayout(activity).apply { contentDescription = "踩" })
        val buttons = AndroidCommentButtons()
        buttons.hide(row, like = false, dislike = true)
        assertEquals(View.GONE, parent.visibility)
        buttons.close()
        assertEquals(View.INVISIBLE, parent.visibility)
    }

    @Test fun reattachingToAPausedBarWaitsForTheFirstPlaybackSample() {
        val root = FrameLayout(activity)
        val bar = SeekBar(activity).apply { x = 10f }
        root.addView(bar)
        val before = AndroidProgressLabel()
        before.attach(bar)
        before.show("0:17/0:19")
        main.idle()
        before.close()
        val after = AndroidProgressLabel()
        after.attach(bar)
        main.idle()
        assertEquals(2, root.childCount)
        val text = root.getChildAt(1) as TextView
        assertTrue(text.text.isEmpty())
        after.show("0:18/0:19")
        main.idle()
        assertEquals("0:18/0:19", text.text.toString())
        after.close()
    }

    @Test fun progressUpdatesCannotRecreateTheLabelAfterClosure() {
        val root = FrameLayout(activity)
        val bar = SeekBar(activity).apply { x = 10f }
        root.addView(bar)
        val label = AndroidProgressLabel()
        label.attach(bar)
        label.show("1:00")
        main.idle()
        assertEquals("1:00", (root.getChildAt(1) as TextView).text.toString())
        label.show("2:00")
        label.close()
        main.idle()
        assertEquals(1, root.childCount)
    }
}
