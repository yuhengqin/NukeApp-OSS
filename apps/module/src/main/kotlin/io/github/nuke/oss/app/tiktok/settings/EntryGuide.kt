package io.github.nuke.oss.app.tiktok.settings

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.github.nuke.oss.R
import io.github.nuke.oss.app.shared.activity.onMainForCleanup
import io.github.nuke.oss.app.shared.settings.FeatureMemory
import java.util.WeakHashMap

// Feature memory stays on this installation when importing preferences. Arm before the first
// question is answered, so an interrupted analysis can resume. Shortcuts only run after restart.
internal class EntryLesson(private val memory: FeatureMemory) {
    private val key = "entryGuide"
    val pending get() = memory.read(SettingsEntry.ID, key) == "pending"

    fun preparing(firstSetup: Boolean) {
        if (firstSetup && memory.read(SettingsEntry.ID, key) == null) {
            memory.write(SettingsEntry.ID, key, "pending")
        }
    }

    fun shown() = memory.write(SettingsEntry.ID, key, "shown")
}

// The first rail the feed inflates is often a preloaded page. Wait for a stable, visible
// shortcut in the focused window. The hint takes no touches outside its own small bounds.
internal class EntryGuide(private val lesson: EntryLesson) : AutoCloseable, View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
    private val main = Handler(Looper.getMainLooper())
    private val anchors = WeakHashMap<View, Context>()
    private var candidate: View? = null
    private var bubble: View? = null
    private var shown = false

    fun watch(button: View, module: Context) {
        if (shown) return
        anchors[button] = module
        button.addOnAttachStateChangeListener(this)
        if (button.isAttachedToWindow) onViewAttachedToWindow(button)
    }

    override fun onViewAttachedToWindow(v: View) {
        v.viewTreeObserver.addOnPreDrawListener(this)
    }

    override fun onViewDetachedFromWindow(v: View) {
        v.viewTreeObserver.removeOnPreDrawListener(this)
        if (candidate === v) dismiss()
    }

    override fun onPreDraw(): Boolean {
        val current = candidate
        if (current != null && !visible(current)) dismiss()
        if (!shown && candidate == null) {
            val button = anchors.keys.firstOrNull(::visible) ?: return true
            candidate = button
            main.postDelayed({ if (candidate === button && visible(button)) show(button) else dismiss() }, 500L)
        }
        return true
    }

    private fun visible(button: View): Boolean {
        if (!button.isShown || !button.hasWindowFocus() || !button.isClickable || !button.isEnabled) return false
        var view: View? = button
        while (view != null) {
            if (view.alpha < 0.5f) return false
            view = view.parent as? View
        }
        val bounds = Rect()
        return button.getGlobalVisibleRect(bounds) && bounds.width() >= button.width * 0.9f &&
            bounds.height() >= button.height * 0.9f
    }

    private fun show(button: View) {
        val host = button.context
        val module = anchors[button] ?: return
        val content = button.rootView.findViewById<View>(android.R.id.content) as? FrameLayout ?: return
        val anchor = IntArray(2).also(button::getLocationInWindow)
        val origin = IntArray(2).also(content::getLocationInWindow)
        val right = anchor[0] - origin[0] - host.entryDp(6)
        val available = right - host.entryDp(12)
        if (available < host.entryDp(140)) return
        val hint = LinearLayout(host).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = host.entryDp(16).toFloat()
                setColor(0xF5252730.toInt())
            }
            setPaddingRelative(host.entryDp(16), 0, 0, 0)
            addView(TextView(host).apply {
                text = module.getString(R.string.host_entry_guide)
                setTextColor(Color.WHITE)
                textSize = 14f
                setPadding(0, host.entryDp(10), 0, host.entryDp(10))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(host).apply {
                text = module.getString(R.string.host_entry_guide_dismiss)
                setTextColor(0xff8acbff.toInt())
                textSize = 14f
                gravity = Gravity.CENTER
                minHeight = host.entryDp(48)
                setPadding(host.entryDp(12), 0, host.entryDp(14), 0)
                isFocusable = true
                setOnClickListener { dismiss() }
            })
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val width = minOf(available, host.entryDp(244))
        hint.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
        val top = anchor[1] - origin[1] + (button.height - hint.measuredHeight) / 2
        if (top < 0 || top + hint.measuredHeight > content.height) return
        content.addView(hint, FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = right - width
            topMargin = top
        })
        button.background = GradientDrawable().apply {
            cornerRadius = host.entryDp(16).toFloat()
            setColor(0x402c9fff)
            setStroke(host.entryDp(2), 0xff8acbff.toInt())
        }
        bubble = hint
        shown = true
        lesson.shown()
        main.postDelayed(::dismiss, 12_000L)
    }

    // A tap before the delay elapses already demonstrates that the user found the shortcut.
    fun learned() {
        if (!shown) {
            shown = true
            lesson.shown()
        }
        dismiss()
    }

    private fun dismiss() {
        main.removeCallbacksAndMessages(null)
        if (shown) {
            candidate?.background = null
            unsubscribe()
        }
        candidate = null
        bubble?.let { hint -> hint.post { (hint.parent as? ViewGroup)?.removeView(hint) } }
        bubble = null
    }

    private fun unsubscribe() {
        for (view in anchors.keys) {
            view.removeOnAttachStateChangeListener(this)
            if (view.isAttachedToWindow) view.viewTreeObserver.removeOnPreDrawListener(this)
        }
        anchors.clear()
    }

    override fun close() = onMainForCleanup {
        unsubscribe()
        dismiss()
    }
}
