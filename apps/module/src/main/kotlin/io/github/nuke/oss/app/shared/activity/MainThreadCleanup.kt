package io.github.nuke.oss.app.shared.activity

import android.os.Handler
import android.os.Looper
import io.github.nuke.oss.runtime.ReloadDeadline
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

// Ordinary feature closure may run under a caller's lock. Generation teardown calls it from a main-thread barrier.
internal fun onMainForCleanup(action: () -> Unit) {
    if (Looper.myLooper() == Looper.getMainLooper()) action()
    else Handler(Looper.getMainLooper()).post { action() }
}

internal fun <T> onMainAndWait(deadline: ReloadDeadline, action: () -> T): T {
    if (Looper.myLooper() == Looper.getMainLooper()) return action()
    val handler = Handler(Looper.getMainLooper())
    val task = FutureTask(action)
    check(handler.post(task)) { "Main thread no longer accepts work" }
    try {
        return task.get(deadline.remainingMillis(), TimeUnit.MILLISECONDS)
    } finally {
        handler.removeCallbacks(task)
        task.cancel(false)
    }
}
