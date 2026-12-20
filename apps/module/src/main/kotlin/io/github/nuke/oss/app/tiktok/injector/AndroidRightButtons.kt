package io.github.nuke.oss.app.tiktok.injector

import android.os.Handler
import android.os.Looper
import android.view.View
import io.github.nuke.oss.app.shared.activity.onMainForCleanup
import io.github.nuke.oss.app.tiktok.feature.feed.HideFeedComponents
import io.github.nuke.oss.app.tiktok.feature.feed.RightButtons
import io.github.nuke.oss.app.tiktok.sdk.screen.planRightButtons
import io.github.nuke.oss.core.Logger
import java.util.WeakHashMap

// A rail can be preloaded, detached and reused without another constructor or Activity resume.
internal class AndroidRightButtons(private val logger: Logger) : RightButtons {
    private val main = Handler(Looper.getMainLooper())
    private val bindings = WeakHashMap<View, Binding>()
    private var reportedMissing = false
    @Volatile private var closed = false

    override fun attach(bar: Any, comment: Boolean, share: Boolean) {
        if (bar !is View) return logger.log("feature=${HideFeedComponents.ID} right_bar_unavailable")
        main.post {
            if (closed || bar in bindings) return@post
            val binding = Binding(comment, share)
            bindings[bar] = binding
            bar.addOnLayoutChangeListener(binding)
            bar.addOnAttachStateChangeListener(binding)
            if (bar.isAttachedToWindow) binding.applyTo(bar)
        }
    }

    override fun close() {
        closed = true
        main.removeCallbacksAndMessages(null)
        onMainForCleanup {
            for ((bar, binding) in bindings) {
                bar.removeOnLayoutChangeListener(binding)
                bar.removeOnAttachStateChangeListener(binding)
                binding.restore()
            }
            bindings.clear()
        }
    }

    private inner class Binding(val comment: Boolean, val share: Boolean) :
        View.OnAttachStateChangeListener, View.OnLayoutChangeListener {
        private val hidden = WeakHashMap<View, Int>()

        fun applyTo(bar: View) {
            if (closed || !bar.isAttachedToWindow) return
            val tree = snapshotOf(bar)
            val matches = planRightButtons(tree, comment, share)
            if (bar.isLaidOut && tree.children.isNotEmpty()) {
                val expected = listOf(comment, share).count { it }
                if (matches.size < expected && !reportedMissing) {
                    reportedMissing = true
                    logger.log("feature=${HideFeedComponents.ID} right_actions_missing expected=$expected found=${matches.size}")
                }
            }
            for (view in hidden.keys.toList()) if (view !in matches) release(view)
            for (view in matches.filterIsInstance<View>()) {
                if (view.visibility != View.GONE) {
                    hidden[view] = view.visibility
                    view.visibility = View.GONE
                }
            }
        }

        private fun release(view: View) {
            val original = hidden.remove(view) ?: return
            if (view.visibility == View.GONE) view.visibility = original
        }

        fun restore() = hidden.keys.toList().forEach(::release)
        override fun onViewAttachedToWindow(v: View) = applyTo(v)
        override fun onViewDetachedFromWindow(v: View) = restore()
        override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) = applyTo(v)
    }
}
