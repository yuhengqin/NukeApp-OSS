package io.github.nuke.oss.app.tiktok.injector

import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import io.github.nuke.oss.app.shared.activity.onMainForCleanup
import java.lang.ref.WeakReference
import java.util.WeakHashMap

// One binding per recycled host root. A late layout retry may only finish its own binding.
internal class InjectedRows : AutoCloseable {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val bindings = WeakHashMap<View, Binding>()
    @Volatile private var closed = false

    inner class Binding(root: View) {
        private val owner = WeakReference(root)
        private val added = mutableListOf<WeakReference<View>>()
        var restore: (() -> Unit)? = null

        fun current() = !closed && owner.get()?.let { bindings[it] === this } == true

        fun track(view: View) {
            added += WeakReference(view)
        }

        fun remove() {
            for (ref in added) {
                val row = ref.get() ?: continue
                if (row is ViewGroup) for (i in 0 until row.childCount) row.getChildAt(i).setOnClickListener(null)
                row.setOnClickListener(null)
                (row.parent as? ViewGroup)?.removeView(row)
            }
            restore?.invoke()
        }
    }

    fun clear(root: View) {
        bindings.remove(root)?.remove()
    }

    fun bind(root: View, attempts: Int, delay: Long, insert: Binding.(View) -> Boolean) {
        if (closed) return
        clear(root)
        val binding = Binding(root)
        bindings[root] = binding
        val weak = WeakReference(root)
        fun attempt(left: Int) {
            val view = weak.get() ?: return
            if (binding.current() && !binding.insert(view) && left > 0) main.postDelayed({ attempt(left - 1) }, delay)
        }
        if (attempts == 0) attempt(0) else main.post { attempt(attempts) }
    }

    override fun close() {
        closed = true
        main.removeCallbacksAndMessages(null)
        onMainForCleanup {
            bindings.values.toList().forEach { it.remove() }
            bindings.clear()
        }
    }
}
