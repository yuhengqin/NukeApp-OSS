package io.github.nuke.oss.app.tiktok.injector

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import io.github.nuke.oss.app.shared.activity.onMainForCleanup
import io.github.nuke.oss.app.tiktok.feature.comment.CommentButtons
import io.github.nuke.oss.app.tiktok.feature.comment.commentButtonToHide

internal class AndroidCommentButtons : CommentButtons {
    private val hidden = java.util.WeakHashMap<View, Int>()
    private fun restore(view: View) {
        val visibility = hidden.remove(view) ?: return
        if (view.visibility == View.GONE) view.visibility = visibility
    }

    override fun close() = onMainForCleanup { hidden.keys.toList().forEach(::restore) }

    override fun hide(row: Any, like: Boolean, dislike: Boolean) {
        val root = row as? View ?: return
        val targets = mutableSetOf<View>()
        fun walk(view: View) {
            val parent = view.parent as? View
            if (parent != null && commentButtonToHide(view.contentDescription?.toString(), view is FrameLayout, view is LinearLayout, parent.javaClass.simpleName, like, dislike)) {
                targets += parent
            }
            if (view is ViewGroup) for (index in 0 until view.childCount) walk(view.getChildAt(index))
        }
        walk(root)
        hidden.keys.toList().filter { it !in targets && generateSequence(it) { v -> v.parent as? View }.any { v -> v === root } }
            .forEach(::restore)
        for (target in targets) if (target.visibility != View.GONE) {
            hidden[target] = target.visibility
            target.visibility = View.GONE
        }
    }
}
