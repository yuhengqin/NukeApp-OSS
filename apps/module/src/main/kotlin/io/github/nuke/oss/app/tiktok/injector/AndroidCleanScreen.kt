package io.github.nuke.oss.app.tiktok.injector

import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.SeekBar
import android.widget.TextView
import io.github.nuke.oss.app.shared.activity.ResumedActivity
import io.github.nuke.oss.app.shared.activity.onMainForCleanup
import io.github.nuke.oss.app.tiktok.sdk.screen.CleanNode
import io.github.nuke.oss.app.tiktok.sdk.screen.CleanPlan
import io.github.nuke.oss.app.tiktok.sdk.screen.CleanScreen
import io.github.nuke.oss.runtime.FeatureScope
import java.lang.ref.WeakReference

private const val CONSTRAINT = "androidx.constraintlayout.widget.ConstraintLayout"

// Carries the plan out on the main thread. Only weak references to the Views are kept, with the look to bring back.
internal class AndroidCleanScreen(private val alphas: FeedAlphas) : CleanScreen {
    private val activities = ResumedActivity()
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private class Hidden(view: View) {
        val target = WeakReference(view)
    }
    private var faded = emptyList<Hidden>()
    private var gone = emptyList<Hidden>()
    private var transparent = false
    @Volatile private var closed = false

    private var refresh: (() -> Unit)? = null
    override fun onResume(refresh: () -> Unit) { this.refresh = refresh }

    override fun install(scope: FeatureScope, featureId: String) {
        activities.install(scope, featureId, resumedActivity = { refresh?.invoke() }, pausedActivity = { restoreNow() })
        scope.own(AutoCloseable {
            closed = true
            main.removeCallbacksAndMessages(null)
            onMainForCleanup {
                val changed = gone.isNotEmpty() || faded.isNotEmpty()
                restoreNow()
                if (changed) alphas.onControlsRestored?.invoke()
            }
        })
    }

    override fun snapshot(): CleanNode? {
        val root = activities.get()?.window?.decorView?.rootView ?: return null
        return snapshotOf(root)
    }

    override fun hide(plan: CleanPlan, keepClickable: Boolean) {
        val root = activities.get()?.window?.decorView ?: return
        main.post {
            if (closed || activities.get()?.window?.decorView !== root) return@post
            restoreNow()
            transparent = keepClickable
            faded = plan.fade.filterIsInstance<View>().map(::Hidden)
            gone = plan.gone.filterIsInstance<View>().map(::Hidden)
            for (entry in faded) entry.target.get()?.let { if (keepClickable) alphas.hide(it, true) else alphas.visibility(it, this, true) }
            for (entry in gone) entry.target.get()?.let { alphas.visibility(it, this, true) }
        }
    }

    override fun restore() {
        main.post {
            if (closed) return@post
            val changed = gone.isNotEmpty() || faded.isNotEmpty()
            restoreNow()
            if (changed) alphas.onControlsRestored?.invoke()
        }
    }

    private fun restoreNow() {
        fun restoreVisibility(entry: Hidden) {
            entry.target.get()?.let { alphas.visibility(it, this, false) }
        }
        for (entry in faded) {
            if (transparent) entry.target.get()?.let { alphas.hide(it, false) } else restoreVisibility(entry)
        }
        gone.forEach(::restoreVisibility)
        faded = emptyList()
        gone = emptyList()
    }

}

private fun idNameOf(view: View): String? =
    if (view.id == View.NO_ID) null else try { view.resources.getResourceEntryName(view.id) } catch (_: android.content.res.Resources.NotFoundException) { null }

// Takes a snapshot of a View and everything below it, for the rules in CleanRules to run on.
internal fun snapshotOf(view: View, include: (View) -> Boolean = { true }): CleanNode {
    val kind = when (view) {
        is SeekBar -> CleanNode.Kind.SEEK_BAR
        is EditText -> CleanNode.Kind.EDIT_TEXT
        is TextView -> CleanNode.Kind.TEXT
        is LinearLayout -> CleanNode.Kind.LINEAR
        is FrameLayout -> CleanNode.Kind.FRAME
        is RelativeLayout -> CleanNode.Kind.RELATIVE
        else -> if (view.javaClass.name == CONSTRAINT) CleanNode.Kind.CONSTRAINT else CleanNode.Kind.OTHER
    }
    val node = CleanNode(
        view.javaClass.simpleName, view.javaClass.name, (view as? TextView)?.text?.toString(),
        (view as? EditText)?.hint?.toString(), kind, view, idNameOf(view),
    )
    if (view is ViewGroup) for (index in 0 until view.childCount) {
        val child = view.getChildAt(index)
        if (include(child)) node.add(snapshotOf(child, include))
    }
    return node
}
